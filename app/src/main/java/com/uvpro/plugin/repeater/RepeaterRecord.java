package com.uvpro.plugin.repeater;

import java.util.Locale;

/** One repeater from RepeaterBook (API or CSV) or a CHIRP file. Immutable. */
public final class RepeaterRecord {

    public final String callsign;
    /** Repeater output, what the radio receives (MHz). */
    public final double outputMHz;
    /** Repeater input, what the radio transmits (MHz). */
    public final double inputMHz;
    /** Uplink tone the radio sends: "100.0", "D023", or "" for none. */
    public final String uplinkTone;
    /** Downlink tone squelch: same format, "" for none. */
    public final String downlinkTone;
    public final String city;
    public final String state;
    public final String country;
    public final double lat;
    public final double lon;
    public final boolean analogFm;
    public final String modesSummary;
    /** "On-air", "Off-air", "Unknown" or "". */
    public final String status;
    /** "OPEN", "CLOSED", "PRIVATE" or "". */
    public final String use;
    public final String notes;
    public final String sourceId;

    public RepeaterRecord(String callsign, double outputMHz, double inputMHz, String uplinkTone,
                          String downlinkTone, String city, String state, String country,
                          double lat, double lon, boolean analogFm, String modesSummary,
                          String status, String use, String notes, String sourceId) {
        this.callsign = nz(callsign);
        this.outputMHz = outputMHz;
        this.inputMHz = inputMHz;
        this.uplinkTone = normTone(uplinkTone);
        this.downlinkTone = normTone(downlinkTone);
        this.city = nz(city);
        this.state = nz(state);
        this.country = nz(country);
        this.lat = lat;
        this.lon = lon;
        this.analogFm = analogFm;
        this.modesSummary = nz(modesSummary);
        this.status = nz(status);
        this.use = nz(use).toUpperCase(Locale.US);
        this.notes = nz(notes);
        this.sourceId = nz(sourceId);
    }

    public boolean hasLocation() {
        return !Double.isNaN(lat) && !Double.isNaN(lon) && !(lat == 0 && lon == 0);
    }

    public double offsetMHz() {
        return inputMHz - outputMHz;
    }

    public boolean isOnAir() {
        return !"Off-air".equalsIgnoreCase(status);
    }

    public boolean isOpen() {
        return use.isEmpty() || "OPEN".equals(use);
    }

    /** Ten-character channel name for the radio. */
    public String channelName() {
        String n = callsign.isEmpty() ? city : callsign;
        n = n.replaceAll("[^A-Za-z0-9 /.-]", "").trim();
        if (n.isEmpty()) n = String.format(Locale.US, "%.4f", outputMHz);
        return n.length() > 10 ? n.substring(0, 10) : n;
    }

    public String summaryLine() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%.4f", outputMHz));
        double off = offsetMHz();
        if (Math.abs(off) > 0.0001) {
            sb.append(String.format(Locale.US, " %s%.3f", off > 0 ? "+" : "-", Math.abs(off)));
        }
        if (!uplinkTone.isEmpty()) sb.append(" T").append(uplinkTone);
        if (!callsign.isEmpty()) sb.append("  ").append(callsign);
        return sb.toString();
    }

    public String placeLine() {
        StringBuilder sb = new StringBuilder(city);
        if (!state.isEmpty()) sb.append(sb.length() > 0 ? ", " : "").append(state);
        if (!modesSummary.isEmpty()) sb.append("  [").append(modesSummary).append(']');
        if (!isOnAir()) sb.append("  OFF-AIR");
        if (!isOpen()) sb.append("  ").append(use);
        return sb.toString();
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    /** Normalise tone text: CTCSS "100" to "100.0", DCS "D23N" to "D023", none to "". */
    static String normTone(String t) {
        String s = nz(t).toUpperCase(Locale.US);
        if (s.isEmpty() || s.equals("CSQ") || s.equals("NONE") || s.equals("0")
                || s.equals("0.0")) {
            return "";
        }
        if (s.startsWith("D")) {
            String digits = s.substring(1).replaceAll("[^0-9]", "");
            if (digits.isEmpty()) return "";
            while (digits.length() < 3) digits = "0" + digits;
            return "D" + digits;
        }
        try {
            double hz = Double.parseDouble(s.replaceAll("[^0-9.]", ""));
            if (hz < 60 || hz > 260) return "";
            return String.format(Locale.US, "%.1f", hz);
        } catch (NumberFormatException e) {
            return "";
        }
    }
}
