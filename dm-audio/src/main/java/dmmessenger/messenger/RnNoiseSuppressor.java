package dmmessenger.messenger;

import de.maxhenkel.rnnoise4j.Denoiser;
import java.util.Objects;

/** Native 48 kHz mono model. JNI classes/resources deliberately retain upstream names. */
final class RnNoiseSuppressor implements AutoCloseable {
    private final Denoiser denoiser;
    private final short[] frame;
    private boolean closed;

    RnNoiseSuppressor() throws Exception {
        denoiser = new Denoiser();
        int size = denoiser.getFrameSize();
        if (size != 480) {
            denoiser.close();
            throw new IllegalStateException("Unsupported RNNoise frame size: " + size);
        }
        frame = new short[size];
    }

    void process(short[] pcm) {
        Objects.requireNonNull(pcm, "pcm");
        if (closed) throw new IllegalStateException("RNNoise is closed");
        if (pcm.length % frame.length != 0) throw new IllegalArgumentException("Expected 10 ms PCM frames");
        for (int offset = 0; offset < pcm.length; offset += frame.length) {
            System.arraycopy(pcm, offset, frame, 0, frame.length);
            denoiser.denoiseInPlace(frame);
            System.arraycopy(frame, 0, pcm, offset, frame.length);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        denoiser.close();
    }
}
