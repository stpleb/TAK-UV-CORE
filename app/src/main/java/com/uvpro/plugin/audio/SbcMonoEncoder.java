/*
 * Port to Java of the SBC encoder in HTCommander (https://github.com/Ylianst/HTCommander),
 * Copyright 2026 Ylian Saint-Hilaire, itself after Google libsbc
 * (https://github.com/google/libsbc), Copyright Google LLC.
 * Licensed under the Apache License, Version 2.0; see docs/licenses/Apache-2.0.txt.
 * Changes: Java, reduced to the one format the UV-PRO audio link uses.
 */
package com.uvpro.plugin.audio;

/**
 * SBC encoder for the UV-PRO audio link: 32 kHz mono, 16 blocks, 8 subbands, loudness
 * allocation, bitpool 18. One frame is {@value #SAMPLES} samples (4 ms) and
 * {@value #FRAME_BYTES} bytes. Pure Java; checked bit for bit against Google libsbc output in
 * tools/tests/RadioAudioTest. Not thread safe: use one instance per transmission.
 */
public final class SbcMonoEncoder {

    public static final int SAMPLE_RATE = 32000;
    private static final int BLOCKS = 16;
    private static final int SUBBANDS = 8;
    private static final int BITPOOL = 18;
    public static final int SAMPLES = BLOCKS * SUBBANDS;
    /** Header 4, scale factors 4, samples 16 x 18 bits. */
    public static final int FRAME_BYTES = 44;

    private static final int[][] WINDOW_0 = {
            {0, 185, 2228, -2228, -185, 0, 185, 2228, -2228, -185},
            {27, 480, 4039, -480, 30, 27, 480, 4039, -480, 30},
            {5, 263, 2719, -1743, -115, 5, 263, 2719, -1743, -115},
            {58, 502, 4764, 290, 69, 58, 502, 4764, 290, 69},
            {11, 343, 3197, -1280, -54, 11, 343, 3197, -1280, -54},
            {48, 532, 4612, 96, 65, 48, 532, 4612, 96, 65},
            {18, 418, 3644, -856, -6, 18, 418, 3644, -856, -6},
            {37, 521, 4367, -161, 53, 37, 521, 4367, -161, 53}
    };
    private static final int[][] WINDOW_1 = {
            {66, 424, 4815, 424, 66, 66, 424, 4815, 424, 66},
            {30, -480, 4039, 480, 27, 30, -480, 4039, 480, 27},
            {69, 290, 4764, 502, 58, 69, 290, 4764, 502, 58},
            {-115, -1743, 2719, 263, 5, -115, -1743, 2719, 263, 5},
            {65, 96, 4612, 532, 48, 65, 96, 4612, 532, 48},
            {-54, -1280, 3197, 343, 11, -54, -1280, 3197, 343, 11},
            {53, -161, 4367, 521, 37, 53, -161, 4367, 521, 37},
            {-6, -856, 3644, 418, 18, -6, -856, 3644, 418, 18}
    };
    private static final int[][] COS = {
            {5793, 6811, 7568, 8035, 4551, 3135, 1598, 8192},
            {-5793, -1598, 3135, 6811, -8035, -7568, -4551, 8192},
            {-5793, -8035, -3135, 4551, 1598, 7568, 6811, 8192},
            {5793, -4551, -7568, 1598, 6811, -3135, -8035, 8192},
            {5793, 4551, -7568, -1598, -6811, -3135, 8035, 8192},
            {-5793, 8035, -3135, -4551, -1598, 7568, -6811, 8192},
            {-5793, 1598, 3135, -6811, 8035, -7568, 4551, 8192},
            {5793, -6811, 7568, -8035, -4551, 3135, -1598, 8192}
    };
    /** Loudness offsets for 8 subbands at 32 kHz. */
    private static final int[] LOUDNESS = {-3, 0, 0, 0, 0, 0, 1, 2};
    /** Offset within a block of the PCM sample loaded into each analysis row. */
    private static final int[] LOAD_ORDER = {7, 3, 6, 0, 5, 1, 4, 2};

    private final int[][][] x = new int[2][SUBBANDS][5];
    private final int[] carry = new int[4];
    private int index;

    private final int[] sb = new int[SAMPLES];
    private final int[] scale = new int[SUBBANDS];
    private final int[] bits = new int[SUBBANDS];
    private final int[] need = new int[SUBBANDS];
    private final int[] y = new int[SUBBANDS];

    private byte[] out;
    private int bitPos;

    /** Encodes {@link #SAMPLES} samples from {@code pcm} at {@code offset} into one frame. */
    public byte[] encode(short[] pcm, int offset) {
        if (pcm.length - offset < SAMPLES) {
            throw new IllegalArgumentException("need " + SAMPLES + " samples");
        }
        for (int blk = 0; blk < BLOCKS; blk++) {
            analyze(pcm, offset + blk * SUBBANDS, blk * SUBBANDS);
        }
        scaleFactors();
        allocate();

        out = new byte[FRAME_BYTES];
        out[0] = (byte) 0x9C;
        // 32 kHz (1), 16 blocks (3), mono (0), loudness (0), 8 subbands (1)
        out[1] = (byte) ((1 << 6) | (3 << 4) | 1);
        out[2] = (byte) BITPOOL;
        bitPos = 32;
        for (int i = 0; i < SUBBANDS; i++) {
            put(scale[i], 4);
        }
        // CRC covers header bytes 1 and 2 and the scale factors.
        int crc = crc8(crc8(0x0F, out[1]), out[2]);
        for (int i = 4; i < 8; i++) {
            crc = crc8(crc, out[i]);
        }
        out[3] = (byte) crc;
        for (int blk = 0; blk < BLOCKS; blk++) {
            for (int i = 0; i < SUBBANDS; i++) {
                int n = bits[i];
                if (n == 0) {
                    continue;
                }
                int range = (1 << n) - 1;
                put((((sb[blk * SUBBANDS + i] * range) >> (scale[i] + 1)) + range) >> 1, n);
            }
        }
        return out;
    }

    /** One byte of CRC-8, polynomial 1D. */
    private static int crc8(int crc, byte b) {
        crc ^= b & 0xFF;
        for (int i = 0; i < 8; i++) {
            crc = (crc & 0x80) != 0 ? ((crc << 1) ^ 0x1D) & 0xFF : (crc << 1) & 0xFF;
        }
        return crc;
    }

    private void analyze(short[] pcm, int in, int outOffset) {
        int idx = index >> 1;
        int[][] h = x[index & 1];
        int slot = idx != 0 ? 5 - idx : 0;
        for (int i = 0; i < SUBBANDS; i++) {
            h[i][slot] = pcm[in + LOAD_ORDER[i]];
        }
        y[0] = round15(carry[0] + mac(h[0], WINDOW_0[0], idx));
        y[1] = round15(mac(h[2], WINDOW_0[2], idx) + mac(h[3], WINDOW_0[3], idx));
        y[2] = round15(mac(h[4], WINDOW_0[4], idx) + mac(h[5], WINDOW_0[5], idx));
        y[3] = round15(mac(h[6], WINDOW_0[6], idx) + mac(h[7], WINDOW_0[7], idx));
        y[4] = round15(carry[1]);
        y[5] = round15(carry[2]);
        y[6] = round15(carry[3]);
        y[7] = round15(mac(h[1], WINDOW_0[1], idx));
        carry[0] = mac(h[0], WINDOW_1[0], idx);
        carry[1] = mac(h[2], WINDOW_1[2], idx) - mac(h[3], WINDOW_1[3], idx);
        carry[2] = mac(h[4], WINDOW_1[4], idx) - mac(h[5], WINDOW_1[5], idx);
        carry[3] = mac(h[6], WINDOW_1[6], idx) - mac(h[7], WINDOW_1[7], idx);
        index = index < 9 ? index + 1 : 0;
        for (int i = 0; i < SUBBANDS; i++) {
            int s = 0;
            for (int j = 0; j < SUBBANDS; j++) {
                s += y[j] * COS[i][j];
            }
            sb[outOffset + i] = sat16((s + (1 << 12)) >> 13);
        }
    }

    private static int mac(int[] h, int[] w, int idx) {
        return h[0] * w[idx] + h[1] * w[idx + 1] + h[2] * w[idx + 2] + h[3] * w[idx + 3]
                + h[4] * w[idx + 4];
    }

    private static int round15(int v) {
        return sat16((v + (1 << 14)) >> 15);
    }

    private static int sat16(int v) {
        return Math.max(-32768, Math.min(32767, v));
    }

    private void scaleFactors() {
        for (int i = 0; i < SUBBANDS; i++) {
            int m = 0;
            for (int blk = 0; blk < BLOCKS; blk++) {
                int s = sb[blk * SUBBANDS + i];
                m |= s < 0 ? ~s : s;
            }
            scale[i] = m != 0 ? 31 - Integer.numberOfLeadingZeros(m) : 0;
        }
    }

    private void allocate() {
        int max = 0;
        for (int i = 0; i < SUBBANDS; i++) {
            int n = scale[i] != 0 ? scale[i] - LOUDNESS[i] : -5;
            need[i] = n > 0 ? n >> 1 : n;
            max = Math.max(max, need[i]);
        }
        int count = 0;
        int slice = max + 1;
        for (int total = 0; total < BITPOOL; ) {
            int level = slice--;
            count = total;
            for (int i = 0; i < SUBBANDS; i++) {
                total += (need[i] >= level && need[i] < level + 15 ? 1 : 0)
                        + (need[i] == level ? 1 : 0);
            }
        }
        for (int i = 0; i < SUBBANDS; i++) {
            int n = need[i] - slice;
            bits[i] = n < 2 ? 0 : Math.min(n, 16);
        }
        for (int i = 0; i < SUBBANDS && count < BITPOOL; i++) {
            int n = bits[i] > 0 && bits[i] < 16 ? 1
                    : need[i] == slice + 1 && BITPOOL > count + 1 ? 2 : 0;
            bits[i] += n;
            count += n;
        }
        for (int i = 0; i < SUBBANDS && count < BITPOOL; i++) {
            int n = bits[i] < 16 ? 1 : 0;
            bits[i] += n;
            count += n;
        }
    }

    private void put(int value, int n) {
        for (int i = n - 1; i >= 0; i--) {
            if (((value >> i) & 1) != 0) {
                out[bitPos >> 3] |= (byte) (0x80 >> (bitPos & 7));
            }
            bitPos++;
        }
    }
}
