package com.uvpro.plugin.audio;

/**
 * Automatic level control for the phone microphone: brings quiet speech up, turns loud speech
 * down, and never lets a sample past {@link #CEILING}. Pauses keep the current gain, so
 * background noise is not turned up between words.
 *
 * <p>Works in 4 ms blocks with one block of look-ahead, so gain is already down when a loud
 * sound arrives. Pure Java, one instance per transmission.</p>
 */
public final class VoiceLevel {

    /** Highest output sample, about 75% of full scale. */
    public static final int CEILING = 24500;
    /** Speech peaks are steered here, about half of full scale. */
    static final int TARGET = 16000;
    /** Blocks quieter than this are treated as a pause. */
    static final int GATE = 250;
    static final float MAX_GAIN = 8f;
    private static final float START_GAIN = 2f;
    private static final int BLOCK = 128;
    /** Per 4 ms block: gain up about 10 dB a second, gain down within about 50 ms. */
    private static final float RISE = 1.0046f;
    private static final float FALL = 0.90f;
    /** Speech level estimate falls to half in about 0.7 s, so gain is steady within words. */
    private static final float LEVEL_DECAY = 0.996f;

    private final short[] held = new short[BLOCK];
    private float heldLimit = MAX_GAIN;
    /** Gain at the start of the held block. */
    private float edge = START_GAIN;
    private float gain = START_GAIN;
    private float level;

    /** Levels {@code pcm} in place. Its length must be a multiple of 128. Output is 4 ms late. */
    public void process(short[] pcm) {
        if (pcm.length % BLOCK != 0) {
            throw new IllegalArgumentException("length must be a multiple of " + BLOCK);
        }
        short[] next = new short[BLOCK];
        for (int at = 0; at < pcm.length; at += BLOCK) {
            System.arraycopy(pcm, at, next, 0, BLOCK);
            int peak = peak(next);
            steer(peak);
            float limit = peak == 0 ? MAX_GAIN : Math.min(MAX_GAIN, (float) CEILING / peak);
            // Both ends of the held block stay within its limit, so everything between does too.
            float end = Math.min(gain, Math.min(heldLimit, limit));
            float step = (end - edge) / BLOCK;
            for (int i = 0; i < BLOCK; i++) {
                pcm[at + i] = (short) Math.round(held[i] * (edge + step * (i + 1)));
            }
            System.arraycopy(next, 0, held, 0, BLOCK);
            heldLimit = limit;
            edge = end;
            gain = Math.min(gain, Math.max(end, TARGET / 32768f));
        }
    }

    private void steer(int peak) {
        if (peak < GATE) {
            return;
        }
        level = Math.max(peak, level * LEVEL_DECAY);
        float want = Math.min(MAX_GAIN, TARGET / level);
        gain = want < gain ? Math.max(want, gain * FALL) : Math.min(want, gain * RISE);
    }

    public static int peak(short[] pcm) {
        int p = 0;
        for (short v : pcm) {
            p = Math.max(p, Math.abs((int) v));
        }
        return p;
    }
}
