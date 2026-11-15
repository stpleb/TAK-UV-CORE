package com.uvpro.plugin.repeater;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parsers for repeater lists: the RepeaterBook export API (JSON), RepeaterBook's website CSV
 * export, and CHIRP CSV files. Pure Java.
 */
public final class RepeaterParsers {

    private RepeaterParsers() {
    }

    /** Parse outcome: records, or an error message from the source. */
    public static final class Result {
        public final List<RepeaterRecord> records;
        public final String error;
        public final int reportedCount;

        Result(List<RepeaterRecord> records, String error, int reportedCount) {
            this.records = records;
            this.error = error;
            this.reportedCount = reportedCount;
        }

        public boolean ok() {
            return error == null;
        }
    }

    // ------------------------------------------------------------------ RepeaterBook JSON

    @SuppressWarnings("unchecked")
    public static Result parseRepeaterBookJson(String json) {
        Object root;
        try {
            root = MiniJson.parse(json);
        } catch (IllegalArgumentException e) {
            return new Result(new ArrayList<>(), "Not a RepeaterBook JSON response ("
                    + e.getMessage() + ")", 0);
        }
        if (!(root instanceof Map)) {
            return new Result(new ArrayList<>(), "Unexpected RepeaterBook response", 0);
        }
        Map<String, Object> m = (Map<String, Object>) root;
        Object results = m.get("results");
        if (!(results instanceof List)) {
            StringBuilder sb = new StringBuilder("RepeaterBook error");
            for (String k : new String[]{"code", "error", "status", "message", "detail"}) {
                Object v = m.get(k);
                if (v instanceof Map) {
                    Object inner = ((Map<String, Object>) v).get("message");
                    Object code = ((Map<String, Object>) v).get("code");
                    if (code != null) sb.append(": ").append(code);
                    if (inner != null) sb.append(": ").append(inner);
                } else if (v != null && !"error".equals(String.valueOf(v))) {
                    sb.append(": ").append(v);
                }
            }
            Object count = m.get("count");
            if (count instanceof Number && ((Number) count).intValue() == 0) {
                return new Result(new ArrayList<>(), null, 0);
            }
            return new Result(new ArrayList<>(), sb.toString(), 0);
        }
        List<RepeaterRecord> out = new ArrayList<>();
        for (Object o : (List<Object>) results) {
            if (!(o instanceof Map)) continue;
            RepeaterRecord r = fromJsonRow((Map<String, Object>) o);
            if (r != null) out.add(r);
        }
        int count = m.get("count") instanceof Number ? ((Number) m.get("count")).intValue()
                : out.size();
        return new Result(out, null, count);
    }

    private static RepeaterRecord fromJsonRow(Map<String, Object> j) {
        double out = num(j.get("Frequency"));
        double in = num(j.get("Input Freq"));
        if (Double.isNaN(out) || out <= 0) return null;
        if (Double.isNaN(in) || in <= 0) in = out;
        boolean dmr = yes(j.get("DMR")), dstar = yes(j.get("D-Star")), nxdn = yes(j.get("NXDN"));
        boolean p25 = yes(j.get("APCO P-25")), ysf = yes(j.get("System Fusion"));
        boolean m17 = yes(j.get("M17")), tetra = yes(j.get("Tetra"));
        boolean anyDigital = dmr || dstar || nxdn || p25 || ysf || m17 || tetra;
        boolean analog = j.containsKey("FM Analog") ? yes(j.get("FM Analog")) : !anyDigital;
        StringBuilder modes = new StringBuilder();
        if (analog) modes.append("FM");
        appendMode(modes, dmr, "DMR");
        appendMode(modes, dstar, "D-STAR");
        appendMode(modes, ysf, "YSF");
        appendMode(modes, nxdn, "NXDN");
        appendMode(modes, p25, "P25");
        appendMode(modes, m17, "M17");
        appendMode(modes, tetra, "TETRA");
        String state = str(j.get("State"));
        if (state.isEmpty()) state = str(j.get("Region"));
        String id = str(j.get("State ID")) + ":" + str(j.get("Rptr ID"));
        return new RepeaterRecord(str(j.get("Callsign")), out, in, str(j.get("PL")),
                str(j.get("TSQ")), str(j.get("Nearest City")), state, str(j.get("Country")),
                num(j.get("Lat")), num(j.get("Long")), analog, modes.toString(),
                str(j.get("Operational Status")), str(j.get("Use")), str(j.get("Notes")),
                "rb:" + id);
    }

    // ------------------------------------------------------------------ HearHam JSON

    /**
     * HearHam open repeater list (https://hearham.com/api/repeaters/v1): a JSON array of
     * {callsign, latitude, longitude, city, group, mode, encode, decode, frequency (Hz),
     * offset (Hz), description, operational (1/0), restriction}.
     */
    @SuppressWarnings("unchecked")
    public static Result parseHearHamJson(String json) {
        Object root;
        try {
            root = MiniJson.parse(json);
        } catch (RuntimeException e) {
            return new Result(new ArrayList<>(), "HearHam returned data that is not JSON.", 0);
        }
        if (!(root instanceof List)) {
            return new Result(new ArrayList<>(), "HearHam returned an unexpected format.", 0);
        }
        List<Object> rows = (List<Object>) root;
        List<RepeaterRecord> out = new ArrayList<>(rows.size());
        for (Object o : rows) {
            if (o instanceof Map) {
                RepeaterRecord r = fromHearHamRow((Map<String, Object>) o);
                if (r != null) out.add(r);
            }
        }
        return new Result(out, null, rows.size());
    }

    private static RepeaterRecord fromHearHamRow(Map<String, Object> j) {
        double hz = num(j.get("frequency"));
        if (Double.isNaN(hz) || hz <= 0) return null;
        double offHz = num(j.get("offset"));
        if (Double.isNaN(offHz)) offHz = 0;
        double outMHz = hz / 1e6;
        double inMHz = (hz + offHz) / 1e6;
        String mode = str(j.get("mode")).replaceAll("\\s+", "").toUpperCase(java.util.Locale.US);
        if (mode.isEmpty()) mode = "FM";
        boolean analog = mode.contains("FM");
        String encode = str(j.get("encode"));
        String decode = str(j.get("decode"));
        String colorCode = encode.toUpperCase(java.util.Locale.US).startsWith("CC") ? encode : "";
        String modes = mode.replace("D-STAR", "D-STAR").replace("DSTAR", "D-STAR")
                + (colorCode.isEmpty() ? "" : " " + colorCode.toUpperCase(java.util.Locale.US));
        String group = str(j.get("group"));
        String node = str(j.get("internet_node"));
        StringBuilder notes = new StringBuilder(str(j.get("description")));
        if (!group.isEmpty()) {
            if (notes.length() > 0) notes.append('\n');
            notes.append("Group: ").append(group);
            if (!node.isEmpty()) notes.append(" node ").append(node);
        }
        String restriction = str(j.get("restriction"));
        boolean operational = !"0".equals(str(j.get("operational")).replace(".0", ""));
        return new RepeaterRecord(str(j.get("callsign")), outMHz, inMHz,
                hearHamTone(encode), hearHamTone(decode), str(j.get("city")), "", "",
                num(j.get("latitude")), num(j.get("longitude")), analog, modes,
                operational ? "On-air" : "Off-air", restriction.isEmpty() ? "OPEN" : restriction,
                notes.toString(), "hh:" + str(j.get("id")));
    }

    /** Keeps CTCSS ("100.0", "88.5") and DCS ("D023"); drops DMR colour codes and blanks. */
    public static String hearHamTone(String t) {
        String s = t == null ? "" : t.trim().toUpperCase(java.util.Locale.US);
        if (s.matches("\\d{2,3}(\\.\\d+)?")) {
            double v = Double.parseDouble(s);
            return v >= 60 && v <= 260 ? String.format(java.util.Locale.US, "%.1f", v) : "";
        }
        if (s.matches("D\\d{3}[NI]?")) return s;
        return "";
    }

    // ------------------------------------------------------------------ CSV (RepeaterBook or CHIRP)

    public static Result parseCsv(String text) {
        List<List<String>> rows = csvRows(text);
        if (rows.isEmpty()) {
            return new Result(new ArrayList<>(), "Empty file", 0);
        }
        Map<String, Integer> h = new HashMap<>();
        List<String> header = rows.get(0);
        for (int i = 0; i < header.size(); i++) {
            h.put(header.get(i).trim().replace("﻿", "").toLowerCase(Locale.US), i);
        }
        List<RepeaterRecord> out = new ArrayList<>();
        if (h.containsKey("frequency (mhz)")) {
            for (int r = 1; r < rows.size(); r++) {
                RepeaterRecord rec = fromRbCsv(rows.get(r), h, r);
                if (rec != null) out.add(rec);
            }
            return new Result(out, null, out.size());
        }
        if (h.containsKey("frequency") && h.containsKey("duplex")) {
            for (int r = 1; r < rows.size(); r++) {
                RepeaterRecord rec = fromChirpCsv(rows.get(r), h, r);
                if (rec != null) out.add(rec);
            }
            return new Result(out, null, out.size());
        }
        return new Result(out, "Unrecognised CSV. Use a RepeaterBook CSV export or a CHIRP CSV.",
                0);
    }

    private static RepeaterRecord fromRbCsv(List<String> row, Map<String, Integer> h, int n) {
        double out = num(cell(row, h, "frequency (mhz)"));
        if (Double.isNaN(out) || out <= 0) return null;
        double in = num(cell(row, h, "input frequency (mhz)"));
        if (Double.isNaN(in) || in <= 0) {
            double off = num(cell(row, h, "offset (mhz)"));
            in = Double.isNaN(off) ? out : out + off;
        }
        String up = cell(row, h, "pl tone");
        if (up.isEmpty()) up = cell(row, h, "tone");
        String fm = cell(row, h, "fm (analog)");
        boolean analog = fm.isEmpty() ? !yes(cell(row, h, "dmr")) : yes(fm);
        StringBuilder modes = new StringBuilder();
        if (analog) modes.append("FM");
        appendMode(modes, yes(cell(row, h, "dmr")), "DMR");
        appendMode(modes, yes(cell(row, h, "system fusion")), "YSF");
        appendMode(modes, yes(cell(row, h, "p25")), "P25");
        appendMode(modes, yes(cell(row, h, "nxdn")), "NXDN");
        return new RepeaterRecord(cell(row, h, "callsign"), out, in, up,
                cell(row, h, "tsq tone"), cell(row, h, "city"), cell(row, h, "state"),
                cell(row, h, "country"), num(cell(row, h, "latitude")),
                num(cell(row, h, "longitude")), analog, modes.toString(), "", "", "",
                "csv:" + n);
    }

    private static RepeaterRecord fromChirpCsv(List<String> row, Map<String, Integer> h, int n) {
        double out = num(cell(row, h, "frequency"));
        if (Double.isNaN(out) || out <= 0) return null;
        String duplex = cell(row, h, "duplex");
        double off = num(cell(row, h, "offset"));
        if (Double.isNaN(off)) off = 0;
        double in;
        switch (duplex) {
            case "+": in = out + off; break;
            case "-": in = out - off; break;
            case "split": in = off > 0 ? off : out; break;
            default: in = out;
        }
        String mode = cell(row, h, "tone");
        String up = "", down = "";
        if ("Tone".equalsIgnoreCase(mode)) {
            up = cell(row, h, "rtonefreq");
        } else if ("TSQL".equalsIgnoreCase(mode)) {
            up = cell(row, h, "ctonefreq");
            down = up;
        } else if ("DTCS".equalsIgnoreCase(mode)) {
            String code = cell(row, h, "dtcscode");
            up = code.isEmpty() ? "" : "D" + code;
            down = up;
        }
        String m = cell(row, h, "mode").toUpperCase(Locale.US);
        boolean analog = m.isEmpty() || m.equals("FM") || m.equals("NFM");
        String name = cell(row, h, "name");
        return new RepeaterRecord(name, out, in, up, down, cell(row, h, "comment"), "", "",
                Double.NaN, Double.NaN, analog, m.isEmpty() ? "FM" : m, "", "", "",
                "chirp:" + n);
    }

    // ------------------------------------------------------------------ helpers

    static List<List<String>> csvRows(String text) {
        List<List<String>> rows = new ArrayList<>();
        if (text == null) return rows;
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i++);
            if (quoted) {
                if (c == '"') {
                    if (i < text.length() && text.charAt(i) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i < text.length() && text.charAt(i) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    private static String cell(List<String> row, Map<String, Integer> h, String key) {
        Integer idx = h.get(key);
        if (idx == null || idx >= row.size()) return "";
        return row.get(idx).trim();
    }

    private static void appendMode(StringBuilder sb, boolean on, String name) {
        if (!on) return;
        if (sb.length() > 0) sb.append('/');
        sb.append(name);
    }

    static boolean yes(Object v) {
        if (v == null) return false;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        String s = String.valueOf(v).trim();
        return s.equalsIgnoreCase("yes") || s.equals("1") || s.equalsIgnoreCase("true");
    }

    static String str(Object v) {
        if (v == null) return "";
        if (v instanceof Double) {
            double d = (Double) v;
            if (d == Math.rint(d)) return String.valueOf((long) d);
        }
        return String.valueOf(v).trim();
    }

    static double num(Object v) {
        if (v == null) return Double.NaN;
        if (v instanceof Number) return ((Number) v).doubleValue();
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return Double.NaN;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }
}
