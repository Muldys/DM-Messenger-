package dmmessenger.messenger;

/** Display-only RMS power average. Never used to delay or control the transmission gate. */
public final class SmoothedMicrophoneLevel {
    private static final double AVERAGING_SECONDS = .3;
    private double power = Double.NaN;

    public double update(short[] pcm, int sampleRate) {
        if (sampleRate <= 0 || pcm.length == 0) throw new IllegalArgumentException("Expected PCM samples and a positive rate");
        double frameDb = LiveMicrophoneProcessor.levelDb(pcm);
        double framePower = Math.pow(10, frameDb / 10);
        double retained = Math.exp(-pcm.length / (sampleRate * AVERAGING_SECONDS));
        power = Double.isNaN(power) ? framePower : retained * power + (1 - retained) * framePower;
        return Math.max(-120, 10 * Math.log10(Math.max(1e-12, power)));
    }

    public void reset() { power = Double.NaN; }
}
