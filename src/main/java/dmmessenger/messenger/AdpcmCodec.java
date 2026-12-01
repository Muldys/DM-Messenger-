package dmmessenger.messenger;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Compact 4-bit IMA-ADPCM codec for 16 kHz 16-bit mono voice messages (~8 KB/sec).
 */
public final class AdpcmCodec {
    public static final int SAMPLE_RATE = 16_000;

    private static final int[] STEP_TABLE = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
            19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
            876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
            5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    };

    private static final int[] INDEX_TABLE = {
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8
    };

    private AdpcmCodec() {
    }

    public static byte[] encode(byte[] pcm16LittleEndian) {
        int samples = pcm16LittleEndian.length / 2;
        if (samples == 0) return new byte[0];

        ByteBuffer in = ByteBuffer.wrap(pcm16LittleEndian).order(ByteOrder.LITTLE_ENDIAN);
        ByteArrayOutputStream out = new ByteArrayOutputStream(4 + (samples + 1) / 2);

        // Store total sample count in the first 4 bytes.
        out.write((samples >>> 24) & 0xFF);
        out.write((samples >>> 16) & 0xFF);
        out.write((samples >>> 8) & 0xFF);
        out.write(samples & 0xFF);

        int predictor = 0;
        int index = 0;
        int packedByte = 0;
        boolean lowNibble = true;

        for (int i = 0; i < samples; i++) {
            int sample = in.getShort();
            int step = STEP_TABLE[index];
            int diff = sample - predictor;
            int nibble = 0;
            if (diff < 0) {
                nibble = 8;
                diff = -diff;
            }
            if (diff >= step) {
                nibble |= 4;
                diff -= step;
            }
            if (diff >= (step >> 1)) {
                nibble |= 2;
                diff -= (step >> 1);
            }
            if (diff >= (step >> 2)) {
                nibble |= 1;
            }

            int delta = step >> 3;
            if ((nibble & 4) != 0) delta += step;
            if ((nibble & 2) != 0) delta += (step >> 1);
            if ((nibble & 1) != 0) delta += (step >> 2);
            if ((nibble & 8) != 0) predictor -= delta;
            else predictor += delta;
            predictor = Math.max(-32768, Math.min(32767, predictor));

            index = Math.max(0, Math.min(88, index + INDEX_TABLE[nibble]));

            if (lowNibble) {
                packedByte = nibble & 0x0F;
                lowNibble = false;
            } else {
                packedByte |= (nibble & 0x0F) << 4;
                out.write(packedByte);
                lowNibble = true;
            }
        }
        if (!lowNibble) {
            out.write(packedByte);
        }
        return out.toByteArray();
    }

    public static byte[] decode(byte[] adpcm) {
        if (adpcm == null || adpcm.length < 4) return new byte[0];
        int samples = ((adpcm[0] & 0xFF) << 24)
                | ((adpcm[1] & 0xFF) << 16)
                | ((adpcm[2] & 0xFF) << 8)
                | (adpcm[3] & 0xFF);
        if (samples <= 0 || samples > AdpcmCodec.SAMPLE_RATE * 300) return new byte[0];

        ByteBuffer out = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        int predictor = 0;
        int index = 0;
        int byteIdx = 4;
        boolean lowNibble = true;

        for (int i = 0; i < samples && byteIdx < adpcm.length; i++) {
            int nibble;
            if (lowNibble) {
                nibble = adpcm[byteIdx] & 0x0F;
                lowNibble = false;
            } else {
                nibble = (adpcm[byteIdx] >> 4) & 0x0F;
                byteIdx++;
                lowNibble = true;
            }
            int step = STEP_TABLE[index];
            int delta = step >> 3;
            if ((nibble & 4) != 0) delta += step;
            if ((nibble & 2) != 0) delta += (step >> 1);
            if ((nibble & 1) != 0) delta += (step >> 2);
            if ((nibble & 8) != 0) predictor -= delta;
            else predictor += delta;
            predictor = Math.max(-32768, Math.min(32767, predictor));
            index = Math.max(0, Math.min(88, index + INDEX_TABLE[nibble]));
            out.putShort((short) predictor);
        }
        return out.array();
    }
}
