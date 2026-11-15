package com.uvpro.plugin.repeater;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Client for the RepeaterBook export API.
 *
 * <p>RepeaterBook requires an approved application, a per-user {@code rbuapp_} token sent in
 * {@code X-RB-App-Token}, and the exact User-Agent registered for the application. Redirects
 * are refused so the token is never forwarded to another host. Results for the last search of
 * each region are cached on the phone so the list still works off-grid; nothing is
 * redistributed.</p>
 */
public final class RepeaterBookClient {

    public static final String PREF_TOKEN = "uvpro_repeaterbook_token";
    public static final String PREF_USER_AGENT = "uvpro_repeaterbook_user_agent";
    public static final String PREF_LAST_REGION = "uvpro_repeaterbook_last_region";
    public static final String PREF_LAST_COUNTRY = "uvpro_repeaterbook_last_country";

    private static final String BASE = "https://www.repeaterbook.com/api/";
    private static final int TIMEOUT_MS = 20_000;
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    /** Result of a fetch: JSON text, or an error, plus where it came from. */
    public static final class Fetch {
        public final String json;
        public final String error;
        public final boolean fromCache;
        public final long cacheTimeMs;

        Fetch(String json, String error, boolean fromCache, long cacheTimeMs) {
            this.json = json;
            this.error = error;
            this.fromCache = fromCache;
            this.cacheTimeMs = cacheTimeMs;
        }
    }

    private final Context context;

    public RepeaterBookClient(Context context) {
        this.context = context;
    }

    public String token() {
        return prefs().getString(PREF_TOKEN, "").trim();
    }

    public String userAgent() {
        return prefs().getString(PREF_USER_AGENT, "").trim();
    }

    public boolean isConfigured() {
        return !token().isEmpty() && !userAgent().isEmpty();
    }

    public void saveCredentials(String token, String userAgent) {
        prefs().edit()
                .putString(PREF_TOKEN, token == null ? "" : token.trim())
                .putString(PREF_USER_AGENT, userAgent == null ? "" : userAgent.trim())
                .apply();
    }

    /** North America search by RepeaterBook state_id (FIPS, CA##, MX##). Blocking. */
    public Fetch fetchNorthAmerica(String stateId) {
        return fetch("export.php?state_id=" + enc(stateId), "na_" + stateId);
    }

    /** Rest-of-world search by country name. Blocking. */
    public Fetch fetchCountry(String country) {
        return fetch("exportROW.php?country=" + enc(country),
                "row_" + country.replaceAll("[^A-Za-z0-9]", "_"));
    }

    /** Last cached response for a region, or null. */
    public Fetch cached(String cacheKey) {
        File f = cacheFile(cacheKey);
        if (!f.isFile()) {
            return null;
        }
        try {
            return new Fetch(readAll(new FileInputStream(f)), null, true, f.lastModified());
        } catch (IOException e) {
            return null;
        }
    }

    public static String naCacheKey(String stateId) {
        return "na_" + stateId;
    }

    public static String rowCacheKey(String country) {
        return "row_" + country.replaceAll("[^A-Za-z0-9]", "_");
    }

    private Fetch fetch(String pathAndQuery, String cacheKey) {
        if (!isConfigured()) {
            Fetch c = cached(cacheKey);
            if (c != null) return c;
            return new Fetch(null, "RepeaterBook token and User-Agent are not set. "
                    + "Open API Settings.", false, 0);
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(BASE + pathAndQuery);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", userAgent());
            conn.setRequestProperty("X-RB-App-Token", token());
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                return fallback(cacheKey, "RepeaterBook answered with a redirect (HTTP " + code
                        + "). Not following it, to protect your token.");
            }
            if (code == 429) {
                String retry = conn.getHeaderField("Retry-After");
                return fallback(cacheKey, "RepeaterBook rate limit reached"
                        + (retry != null ? ", retry after " + retry + " s" : "") + ".");
            }
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = in == null ? "" : readAll(in);
            if (code >= 400) {
                RepeaterParsers.Result parsed = RepeaterParsers.parseRepeaterBookJson(body);
                String why = parsed.error != null ? parsed.error : "HTTP " + code;
                return fallback(cacheKey, why);
            }
            RepeaterParsers.Result parsed = RepeaterParsers.parseRepeaterBookJson(body);
            if (!parsed.ok()) {
                return fallback(cacheKey, parsed.error);
            }
            writeCache(cacheKey, body);
            return new Fetch(body, null, false, System.currentTimeMillis());
        } catch (IOException e) {
            return fallback(cacheKey, "Network error: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private Fetch fallback(String cacheKey, String error) {
        Fetch c = cached(cacheKey);
        if (c != null) {
            return new Fetch(c.json, error + " Showing saved list.", true, c.cacheTimeMs);
        }
        return new Fetch(null, error, false, 0);
    }

    private void writeCache(String key, String body) {
        File f = cacheFile(key);
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            return;
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private File cacheFile(String key) {
        String safe = key.replaceAll("[^A-Za-z0-9_]", "_").toLowerCase(Locale.US);
        return new File(new File(context.getFilesDir(), "uvpro_repeaterbook"), safe + ".json");
    }

    private SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s.trim(), "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "";
        }
    }

    static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_BYTES) {
                    throw new IOException("response too large");
                }
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
