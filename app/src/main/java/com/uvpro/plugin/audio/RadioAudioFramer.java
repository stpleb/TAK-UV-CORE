package com.uvpro.plugin.audio;

import java.io.ByteArrayOutputStream;

/**
 * Packets on the UV-PRO audio channel: {@code 7E type payload 7E}, with 7D and 7E inside
 * escaped as {@code 7D (byte ^ 20)}. Type 00 carries SBC frames, type 01 ends a transmission.
 */
public final class RadioAudioFramer {

    /** SBC frames per packet (24 ms of audio). */
    public static final int FRAMES_PER_PACKET = 6;
    public static final int SAMPLES_PER_PACKET = FRAMES_PER_PACKET * SbcMonoEncoder.SAMPLES;

    private RadioAudioFramer() {
    }

    /** Encodes {@link #SAMPLES_PER_PACKET} samples into one audio packet. */
    public static byte[] audioPacket(SbcMonoEncoder encoder, short[] pcm) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(300);
        o.write(0x7E);
        o.write(0x00);
        for (int f = 0; f < FRAMES_PER_PACKET; f++) {
            for (byte b : encoder.encode(pcm, f * SbcMonoEncoder.SAMPLES)) {
                int v = b & 0xFF;
                if (v == 0x7D || v == 0x7E) {
                    o.write(0x7D);
                    v ^= 0x20;
                }
                o.write(v);
            }
        }
        o.write(0x7E);
        return o.toByteArray();
    }

    /** Tells the radio the transmission is over. */
    public static byte[] endPacket() {
        return new byte[]{0x7E, 0x01, 0x00, 0x01, 0, 0, 0, 0, 0, 0, 0x7E};
    }
}
