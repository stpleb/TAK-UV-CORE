package com.uvpro.plugin.repeater;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Filtering and sorting of repeater lists. Pure Java. */
public final class RepeaterQuery {

    public enum Band { ALL, VHF_2M, UHF_70CM, UVPRO }

    public String text = "";
    public Band band = Band.UVPRO;
    public boolean analogOnly = true;
    public boolean onAirOnly = true;
    public boolean openOnly = false;
    /** Search centre; NaN for none. */
    public double centerLat = Double.NaN;
    public double centerLon = Double.NaN;
    /** Radius in km; 0 or less for no limit. Ignored without a centre. */
    public double radiusKm = 0;
    public int limit = 200;

    /** Filtered, sorted (nearest first with a centre, else by frequency). */
    public List<Hit> apply(List<RepeaterRecord> all) {
        List<Hit> hits = new ArrayList<>();
        String q = text == null ? "" : text.trim().toLowerCase(Locale.US);
        boolean hasCenter = !Double.isNaN(centerLat) && !Double.isNaN(centerLon);
        for (RepeaterRecord r : all) {
            if (!inBand(r.outputMHz) || !inBand(r.inputMHz)) continue;
            if (analogOnly && !r.analogFm) continue;
            if (onAirOnly && !r.isOnAir()) continue;
            if (openOnly && !r.isOpen()) continue;
            if (!q.isEmpty() && !matches(r, q)) continue;
            double km = Double.NaN;
            if (hasCenter && r.hasLocation()) {
                km = distanceKm(centerLat, centerLon, r.lat, r.lon);
                if (radiusKm > 0 && km > radiusKm) continue;
            } else if (hasCenter && radiusKm > 0) {
                continue; // no location, cannot be inside the radius
            }
            hits.add(new Hit(r, km));
        }
        Comparator<Hit> cmp = hasCenter
                ? (a, b) -> Double.compare(nanLast(a.distanceKm), nanLast(b.distanceKm))
                : (a, b) -> Double.compare(a.record.outputMHz, b.record.outputMHz);
        Collections.sort(hits, cmp);
        if (limit > 0 && hits.size() > limit) {
            return new ArrayList<>(hits.subList(0, limit));
        }
        return hits;
    }

    private boolean inBand(double mhz) {
        switch (band) {
            case VHF_2M: return mhz >= 144 && mhz <= 148;
            case UHF_70CM: return mhz >= 420 && mhz <= 450;
            case UVPRO: return (mhz >= 136 && mhz <= 174) || (mhz >= 400 && mhz <= 520);
            default: return true;
        }
    }

    private static boolean matches(RepeaterRecord r, String q) {
        if (r.callsign.toLowerCase(Locale.US).contains(q)) return true;
        if (r.city.toLowerCase(Locale.US).contains(q)) return true;
        if (r.notes.toLowerCase(Locale.US).contains(q)) return true;
        String f = String.format(Locale.US, "%.4f", r.outputMHz);
        return f.startsWith(q) || f.replace(".", "").startsWith(q.replace(".", ""));
    }

    private static double nanLast(double d) {
        return Double.isNaN(d) ? Double.MAX_VALUE : d;
    }

    public static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0088;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    public static final class Hit {
        public final RepeaterRecord record;
        public final double distanceKm;

        Hit(RepeaterRecord record, double distanceKm) {
            this.record = record;
            this.distanceKm = distanceKm;
        }
    }
}
