package com.uvpro.plugin.repeater;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * HearHam open repeater list: one worldwide JSON file, free to use in apps, no key.
 * https://hearham.com/repeaters ("JSON API"). The download is saved on the phone and reused
 * for a week, and whenever the network is not there.
 */
public final class HearHamClient {

    public static final String URL_ALL = "https://hearham.com/api/repeaters/v1";
    public static final String SITE = "https://hearham.com/repeaters";
    private static final int TIMEOUT_MS = 30_000;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final long FRESH_MS = 7L * 24 * 60 * 60 * 1000;

    private final Context context;

    public HearHamClient(Context context) {
        this.context = context;
    }

    /** Saved copy if it is under a week old, else a fresh download (saved copy on failure). */
    public RepeaterBookClient.Fetch load(boolean forceRefresh) {
        File f = cacheFile();
        if (!forceRefresh && f.isFile()
                && System.currentTimeMillis() - f.lastModified() < FRESH_MS) {
            RepeaterBookClient.Fetch c = cached();
            if (c != null) return c;
        }
        return download();
    }

    public RepeaterBookClient.Fetch cached() {
        File f = cacheFile();
        if (!f.isFile()) return null;
        try {
            String body = readLimited(new FileInputStream(f));
            return body == null ? null
                    : new RepeaterBookClient.Fetch(body, null, true, f.lastModified());
        } catch (IOException e) {
            return null;
        }
    }

    private RepeaterBookClient.Fetch download() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(URL_ALL).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "UV-CORE ATAK plugin");
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code != 200) {
                return fallback("HearHam answered HTTP " + code + ".");
            }
            String body = readLimited(conn.getInputStream());
            if (body == null) {
                return fallback("HearHam list is larger than expected; not loaded.");
            }
            RepeaterParsers.Result parsed = RepeaterParsers.parseHearHamJson(body);
            if (!parsed.ok()) {
                return fallback(parsed.error);
            }
            write(body);
            return new RepeaterBookClient.Fetch(body, null, false, System.currentTimeMillis());
        } catch (IOException e) {
            return fallback("Network error: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private RepeaterBookClient.Fetch fallback(String error) {
        RepeaterBookClient.Fetch c = cached();
        if (c != null) {
            return new RepeaterBookClient.Fetch(c.json, error + " Showing saved list.", true,
                    c.cacheTimeMs);
        }
        return new RepeaterBookClient.Fetch(null, error, false, 0);
    }

    private static String readLimited(InputStream in) throws IOException {
        try (InputStream is = in) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_BYTES) return null;
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void write(String body) {
        File f = cacheFile();
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private File cacheFile() {
        return new File(new File(context.getFilesDir(), "uvpro_repeaterbook"), "hearham_all.json");
    }
}
