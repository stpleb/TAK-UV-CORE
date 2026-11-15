package com.uvpro.plugin.relay;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Raw AX.25 address-path view used by the RF relay mesh.
 *
 * <p>{@link com.uvpro.plugin.ax25.Ax25Frame} skips digipeater addresses on decode and never
 * writes them on encode. The relay mesh needs to read and rewrite the digipeater path while
 * leaving every other byte of the frame untouched (control, PID and info, which may be
 * AES-GCM ciphertext). This class splits a frame into its address fields and the remainder,
 * and rebuilds it with a new digipeater list.</p>
 *
 * <p>Pure Java, no Android dependencies, so it can be unit tested off-device.</p>
 */
public final class Ax25Path {

    /** AX.25 allows at most 8 digipeater addresses. */
    public static final int MAX_DIGIS = 8;

    /** One address field (destination, source or digipeater). */
    public static final class Address {
        public final String callsign;
        public final int ssid;
        /** For digipeaters: the H ("has been repeated") bit. For dest/src: the C bit. */
        public final boolean highBit;

        public Address(String callsign, int ssid, boolean highBit) {
            this.callsign = callsign == null ? "" : callsign.trim().toUpperCase(Locale.US);
            this.ssid = ssid & 0x0F;
            this.highBit = highBit;
        }

        public String label() {
            return ssid == 0 ? callsign : callsign + "-" + ssid;
        }

        @Override
        public String toString() {
            return label() + (highBit ? "*" : "");
        }
    }

    public final Address dest;
    public final Address src;
    public final List<Address> digis;
    /** Control byte, PID byte (when present) and info field, exactly as received. */
    public final byte[] remainder;

    private Ax25Path(Address dest, Address src, List<Address> digis, byte[] remainder) {
        this.dest = dest;
        this.src = src;
        this.digis = Collections.unmodifiableList(digis);
        this.remainder = remainder;
    }

    /** Parse a raw AX.25 frame (no KISS framing, no FCS). Returns null when malformed. */
    public static Ax25Path parse(byte[] frame) {
        if (frame == null || frame.length < 15) {
            return null;
        }
        Address dest = readAddress(frame, 0);
        Address src = readAddress(frame, 7);
        List<Address> digis = new ArrayList<>();
        int pos = 14;
        boolean last = (frame[13] & 0x01) != 0;
        while (!last) {
            if (pos + 7 > frame.length || digis.size() >= MAX_DIGIS) {
                return null;
            }
            digis.add(readAddress(frame, pos));
            last = (frame[pos + 6] & 0x01) != 0;
            pos += 7;
        }
        if (pos >= frame.length) {
            return null; // no control byte
        }
        byte[] rest = new byte[frame.length - pos];
        System.arraycopy(frame, pos, rest, 0, rest.length);
        return new Ax25Path(dest, src, digis, rest);
    }

    /** Rebuild this frame with a different digipeater list. Returns null if the list is too long. */
    public byte[] withDigis(List<Address> newDigis) {
        if (newDigis == null) {
            newDigis = Collections.emptyList();
        }
        if (newDigis.size() > MAX_DIGIS) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(14 + 7 * newDigis.size()
                + remainder.length);
        writeAddress(out, dest, false);
        writeAddress(out, src, newDigis.isEmpty());
        for (int i = 0; i < newDigis.size(); i++) {
            writeAddress(out, newDigis.get(i), i == newDigis.size() - 1);
        }
        out.write(remainder, 0, remainder.length);
        return out.toByteArray();
    }

    /** Number of digipeaters that have already repeated this frame (H bit set). */
    public int repeatedCount() {
        int n = 0;
        for (Address a : digis) {
            if (a.highBit) n++;
        }
        return n;
    }

    /** Callsign of the station whose transmission we actually heard. */
    public String lastTransmitter() {
        for (int i = digis.size() - 1; i >= 0; i--) {
            Address a = digis.get(i);
            if (a.highBit) {
                return a.label();
            }
        }
        return src.label();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(src.label()).append('>').append(dest.label());
        for (Address a : digis) {
            sb.append(',').append(a);
        }
        return sb.toString();
    }

    private static Address readAddress(byte[] data, int offset) {
        StringBuilder sb = new StringBuilder(6);
        for (int i = 0; i < 6; i++) {
            char c = (char) ((data[offset + i] & 0xFF) >> 1);
            if (c != ' ') {
                sb.append(c);
            }
        }
        int ssidByte = data[offset + 6] & 0xFF;
        return new Address(sb.toString(), (ssidByte >> 1) & 0x0F, (ssidByte & 0x80) != 0);
    }

    private static void writeAddress(ByteArrayOutputStream out, Address a, boolean isLast) {
        String padded = (a.callsign + "      ").substring(0, 6);
        for (int i = 0; i < 6; i++) {
            out.write((padded.charAt(i) << 1) & 0xFF);
        }
        int ssidByte = 0x60 | ((a.ssid & 0x0F) << 1);
        if (a.highBit) {
            ssidByte |= 0x80;
        }
        if (isLast) {
            ssidByte |= 0x01;
        }
        out.write(ssidByte);
    }
}
