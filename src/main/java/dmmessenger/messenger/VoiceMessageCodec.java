package dmmessenger.messenger;

import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusException;
import io.github.jaredmdobson.concentus.OpusPacketInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public final class VoiceMessageCodec {
    public static final int DEFAULT_SAMPLE_RATE = 48_000;
    public static final int MAX_DURATION_MS = 300_000;

    // Big-endian header: magic, version, rate in kHz, pre-skip, original samples.
    // The following packets each have a big-endian unsigned 16-bit length.
    private static final int MAGIC = 0x444D4F50; // DMOP
    private static final int VERSION = 1;
    private static final int HEADER_BYTES = 12;
    private static final int MAX_CONTAINER_BYTES = 1_048_576;
    private static final int MAX_PACKET_BYTES = 120; // 48 kbps at 50 packets per second
    private static final byte[] EMPTY = new byte[0];

    private VoiceMessageCodec() {
    }

    public record Decoded(byte[] pcm, int sampleRate) {
    }

    private record Header(int rate, int samples, int preSkip, boolean legacy) {
        int durationMs() {
            return (int) ((samples * 1000L + rate - 1) / rate);
        }
    }

    public static byte[] encode(byte[] pcm16LE, int sampleRate) {
        if (pcm16LE == null || (pcm16LE.length & 1) != 0 || !supportedRate(sampleRate)) return EMPTY;
        int samples = pcm16LE.length / 2;
        if (!validSampleCount(samples, sampleRate)) return EMPTY;

        try {
            OpusEncoder encoder = new OpusEncoder(sampleRate, 1, OpusApplication.OPUS_APPLICATION_RESTRICTED_LOWDELAY);
            encoder.setUseVBR(false);
            encoder.setComplexity(5);
            int preSkip = encoder.getLookahead();
            int frameSize = sampleRate / 50;
            int frames = (samples + preSkip + frameSize - 1) / frameSize;
            int packetBytes = Math.min(MAX_PACKET_BYTES, (MAX_CONTAINER_BYTES - HEADER_BYTES) / frames - 2);
            encoder.setBitrate(packetBytes * 50 * 8);
            ByteBuffer output = ByteBuffer.allocate(HEADER_BYTES + frames * (2 + packetBytes));
            output.putInt(MAGIC).put((byte) VERSION).put((byte) (sampleRate / 1000));
            output.putShort((short) preSkip).putInt(samples);

            ByteBuffer input = ByteBuffer.wrap(pcm16LE).order(ByteOrder.LITTLE_ENDIAN);
            short[] frame = new short[frameSize];
            for (int i = 0; i < frames; i++) {
                int inputSamples = Math.min(input.remaining() / 2, frameSize);
                for (int j = 0; j < inputSamples; j++) frame[j] = input.getShort();
                Arrays.fill(frame, inputSamples, frameSize, (short) 0);
                int packetStart = output.position() + 2;
                int length = encoder.encode(frame, 0, frameSize, output.array(), packetStart, packetBytes);
                output.putShort((short) length).position(packetStart + length);
            }
            return output.position() == output.capacity()
                    ? output.array()
                    : Arrays.copyOf(output.array(), output.position());
        } catch (OpusException ex) {
            return EMPTY;
        }
    }

    public static Decoded decode(byte[] audio) {
        Header header = inspect(audio, MAX_DURATION_MS);
        if (header == null) return new Decoded(EMPTY, DEFAULT_SAMPLE_RATE);
        if (header.legacy()) return new Decoded(AdpcmCodec.decode(audio), header.rate());

        try {
            OpusDecoder decoder = new OpusDecoder(header.rate(), 1);
            short[] frame = new short[header.rate() / 50];
            ByteBuffer pcm = ByteBuffer.allocate(header.samples() * 2).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer input = ByteBuffer.wrap(audio).position(HEADER_BYTES);
            int skip = header.preSkip();
            while (input.hasRemaining()) {
                int length = Short.toUnsignedInt(input.getShort());
                int decoded = decoder.decode(audio, input.position(), length, frame, 0, frame.length, false);
                if (decoded != frame.length) return new Decoded(EMPTY, header.rate());
                for (int i = skip; i < decoded && pcm.hasRemaining(); i++) pcm.putShort(frame[i]);
                skip = 0;
                input.position(input.position() + length);
            }
            return new Decoded(pcm.array(), header.rate());
        } catch (OpusException | RuntimeException ex) {
            return new Decoded(EMPTY, header.rate());
        }
    }

    public static int durationMs(byte[] audio) {
        Header header = inspect(audio, MAX_DURATION_MS);
        return header == null ? 0 : header.durationMs();
    }

    public static boolean isValid(byte[] audio, int maxDurationMs) {
        return inspect(audio, maxDurationMs) != null;
    }

    private static Header inspect(byte[] audio, int maxDurationMs) {
        if (audio == null || audio.length < Integer.BYTES || maxDurationMs <= 0) return null;
        ByteBuffer input = ByteBuffer.wrap(audio);
        int prefix = input.getInt();
        if (prefix != MAGIC) {
            int rate = AdpcmCodec.SAMPLE_RATE;
            if (!validSampleCount(prefix, rate) || audio.length != 4 + (prefix + 1) / 2) return null;
            Header legacy = new Header(rate, prefix, 0, true);
            return legacy.durationMs() <= maxDurationMs ? legacy : null;
        }

        if (audio.length < HEADER_BYTES || audio.length > MAX_CONTAINER_BYTES || input.get() != VERSION) return null;
        int rate = Byte.toUnsignedInt(input.get()) * 1000;
        int preSkip = Short.toUnsignedInt(input.getShort());
        int samples = input.getInt();
        if (!supportedRate(rate) || !validSampleCount(samples, rate)) return null;
        int frameSize = rate / 50;
        if (preSkip >= frameSize) return null;
        Header header = new Header(rate, samples, preSkip, false);
        if (header.durationMs() > maxDurationMs) return null;
        int frames = (samples + preSkip + frameSize - 1) / frameSize;
        if (input.remaining() > frames * (2 + MAX_PACKET_BYTES)) return null;
        for (int i = 0; i < frames; i++) {
            if (input.remaining() < 2) return null;
            int length = Short.toUnsignedInt(input.getShort());
            int offset = input.position();
            if (length < 2 || length > MAX_PACKET_BYTES || length > input.remaining()
                    || !hasSingleFrame(audio, offset, length)
                    || OpusPacketInfo.getNumEncodedChannels(audio, offset) != 1
                    || OpusPacketInfo.getNumSamples(audio, offset, length, rate) != frameSize) {
                return null;
            }
            input.position(offset + length);
        }
        return input.hasRemaining() ? null : header;
    }

    private static boolean hasSingleFrame(byte[] audio, int offset, int length) {
        int frameCode = audio[offset] & 3;
        if (frameCode == 0) return true;
        if (frameCode != 3 || (audio[offset + 1] & 0x3f) != 1) return false;

        // Code 3 can represent a single frame with padding. The packet size
        // limit precludes a valid 255-byte padding continuation.
        if ((audio[offset + 1] & 0x40) != 0) {
            return length > 3 && Byte.toUnsignedInt(audio[offset + 2]) < length - 3;
        }
        return length > 2;
    }

    private static boolean supportedRate(int rate) {
        return rate == 16_000 || rate == 24_000 || rate == DEFAULT_SAMPLE_RATE;
    }

    private static boolean validSampleCount(int samples, int rate) {
        return samples > 0 && samples <= rate * (MAX_DURATION_MS / 1000);
    }
}
