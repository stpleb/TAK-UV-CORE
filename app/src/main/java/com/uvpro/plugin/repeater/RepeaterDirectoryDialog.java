package com.uvpro.plugin.repeater;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Repeater directory: search RepeaterBook (online, with a saved copy for off-grid use) or a
 * CSV file, filter by band/mode/distance, and hand the chosen repeater to the existing
 * "Load Selected Repeater" flow, which writes it to a channel the user taps.
 */
public final class RepeaterDirectoryDialog {

    public interface Callbacks {
        /** User picked a repeater. Called on the main thread. */
        void onRepeaterChosen(RepeaterRecord record);

        /** Current position to sort by (self, else map centre), or null. {lat, lon}. */
        double[] currentPosition();

        /** Folder to look in for CSV files, for example /sdcard/atak/tools/import. */
        File importFolder();
    }

    private static final String[] SOURCES = {
            "RepeaterBook (online, saves a copy)",
            "Saved RepeaterBook list (off-grid)",
            "CSV file in tools/import"
    };
    private static final String[] BANDS = {"UV-PRO bands", "2 m only", "70 cm only", "All"};
    private static final RepeaterQuery.Band[] BAND_VALUES = {RepeaterQuery.Band.UVPRO,
            RepeaterQuery.Band.VHF_2M, RepeaterQuery.Band.UHF_70CM, RepeaterQuery.Band.ALL};
    private static final String[] RADII = {"Any distance", "25 km", "50 km", "100 km",
            "200 km"};
    private static final double[] RADIUS_VALUES = {0, 25, 50, 100, 200};

    private final Context ctx;
    private final Callbacks callbacks;
    private final RepeaterBookClient client;
    private final Handler main = new Handler(Looper.getMainLooper());

    private List<RepeaterRecord> loaded = new ArrayList<>();
    private List<RepeaterQuery.Hit> shown = new ArrayList<>();

    private Spinner source;
    private Spinner region;
    private EditText country;
    private EditText search;
    private Spinner band;
    private Spinner radius;
    private CheckBox analogOnly;
    private CheckBox onAirOnly;
    private CheckBox openOnly;
    private TextView status;
    private ArrayAdapter<String> listAdapter;
    private AlertDialog dialog;

    public RepeaterDirectoryDialog(Context ctx, Callbacks callbacks) {
        this.ctx = ctx;
        this.callbacks = callbacks;
        this.client = new RepeaterBookClient(ctx);
    }

    public void show() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(10);
        root.setPadding(pad, pad, pad, 0);

        source = spinner(SOURCES, 0);
        root.addView(label("Source"));
        root.addView(source);

        String[] regionLabels = new String[RegionCatalog.NA_STATES.length + 1];
        for (int i = 0; i < RegionCatalog.NA_STATES.length; i++) {
            regionLabels[i] = RegionCatalog.NA_STATES[i][0];
        }
        regionLabels[regionLabels.length - 1] = "Other country (outside North America)";
        int lastRegion = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(RepeaterBookClient.PREF_LAST_REGION, -1);
        region = spinner(regionLabels, lastRegion >= 0 && lastRegion < regionLabels.length
                ? lastRegion : 0);
        root.addView(label("State / province"));
        root.addView(region);
        country = edit("Country, for example Germany", InputType.TYPE_CLASS_TEXT);
        country.setText(PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString(RepeaterBookClient.PREF_LAST_COUNTRY, ""));
        root.addView(country);

        search = edit("Callsign, city or frequency (optional)", InputType.TYPE_CLASS_TEXT);
        root.addView(search);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        band = spinner(BANDS, 0);
        radius = spinner(RADII, 2);
        row.addView(band, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT,
                1f));
        row.addView(radius, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        LinearLayout checks = new LinearLayout(ctx);
        checks.setOrientation(LinearLayout.HORIZONTAL);
        analogOnly = check("FM only", true);
        onAirOnly = check("On-air", true);
        openOnly = check("Open", false);
        checks.addView(analogOnly);
        checks.addView(onAirOnly);
        checks.addView(openOnly);
        root.addView(checks);

        LinearLayout buttons = new LinearLayout(ctx);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button go = new Button(ctx);
        go.setText("Search");
        go.setOnClickListener(v -> load());
        Button api = new Button(ctx);
        api.setText("API Settings");
        api.setOnClickListener(v -> showApiSettings());
        buttons.addView(go, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(api, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(buttons);

        status = label("Pick a source and region, then Search.");
        status.setTextColor(0xFF8BC34A);
        root.addView(status);

        ListView list = new ListView(ctx);
        listAdapter = new ArrayAdapter<>(ctx, android.R.layout.simple_list_item_1,
                new ArrayList<>());
        list.setAdapter(listAdapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < shown.size()) {
                confirm(shown.get(pos));
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(300)));

        TextView credit = label("Data courtesy of RepeaterBook.com");
        credit.setTextColor(0xFF4FC3F7);
        credit.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.repeaterbook.com"));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {
            }
        });
        root.addView(credit);

        AdapterView.OnItemSelectedListener refilter = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                updateCountryVisibility();
                if (parent != region && parent != source) {
                    applyFilter();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
        region.setOnItemSelectedListener(refilter);
        source.setOnItemSelectedListener(refilter);
        band.setOnItemSelectedListener(refilter);
        radius.setOnItemSelectedListener(refilter);
        View.OnClickListener recheck = v -> applyFilter();
        analogOnly.setOnClickListener(recheck);
        onAirOnly.setOnClickListener(recheck);
        openOnly.setOnClickListener(recheck);
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {
            }

            @Override
            public void onTextChanged(CharSequence c, int a, int b, int d) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                applyFilter();
            }
        });
        updateCountryVisibility();

        dialog = new AlertDialog.Builder(ctx)
                .setTitle("Repeater Directory")
                .setView(root)
                .setNegativeButton("Close", null)
                .create();
        dialog.show();
    }

    private void updateCountryVisibility() {
        boolean row = region.getSelectedItemPosition() == RegionCatalog.NA_STATES.length;
        boolean file = source.getSelectedItemPosition() == 2;
        country.setVisibility(row && !file ? View.VISIBLE : View.GONE);
        region.setEnabled(!file);
    }

    private void load() {
        final int src = source.getSelectedItemPosition();
        final int regionIdx = region.getSelectedItemPosition();
        final boolean row = regionIdx == RegionCatalog.NA_STATES.length;
        final String countryName = country.getText().toString().trim();
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putInt(RepeaterBookClient.PREF_LAST_REGION, regionIdx)
                .putString(RepeaterBookClient.PREF_LAST_COUNTRY, countryName)
                .apply();

        if (src == 2) {
            chooseCsvFile();
            return;
        }
        if (row && countryName.isEmpty()) {
            setStatus("Enter a country name.");
            return;
        }
        final String key = row ? RepeaterBookClient.rowCacheKey(countryName)
                : RepeaterBookClient.naCacheKey(RegionCatalog.NA_STATES[regionIdx][1]);
        if (src == 1) {
            RepeaterBookClient.Fetch f = client.cached(key);
            if (f == null) {
                setStatus("No saved list for this region yet. Search online once while "
                        + "you have a connection.");
                return;
            }
            showFetch(f);
            return;
        }
        if (!client.isConfigured()) {
            setStatus("Set your RepeaterBook token and User-Agent in API Settings first.");
            showApiSettings();
            return;
        }
        setStatus("Searching RepeaterBook...");
        new Thread(() -> {
            RepeaterBookClient.Fetch f = row ? client.fetchCountry(countryName)
                    : client.fetchNorthAmerica(RegionCatalog.NA_STATES[regionIdx][1]);
            main.post(() -> showFetch(f));
        }, "UVPro-RepeaterBook").start();
    }

    private void showFetch(RepeaterBookClient.Fetch f) {
        if (f.json == null) {
            loaded = new ArrayList<>();
            applyFilter();
            setStatus(f.error != null ? f.error : "No data.");
            return;
        }
        RepeaterParsers.Result r = RepeaterParsers.parseRepeaterBookJson(f.json);
        loaded = r.records;
        applyFilter();
        String when = f.fromCache ? " (saved " + DateFormat.getDateTimeInstance(
                DateFormat.SHORT, DateFormat.SHORT).format(new Date(f.cacheTimeMs)) + ")" : "";
        String note = f.error != null ? f.error + " " : "";
        if (!r.ok()) note += r.error + " ";
        if (r.reportedCount >= 3500) note += "RepeaterBook caps results at 3500. ";
        setStatus(note + shown.size() + " of " + loaded.size() + " repeaters" + when + ".");
    }

    private void chooseCsvFile() {
        File dir = callbacks.importFolder();
        File[] files = dir == null ? null : dir.listFiles((d, n) ->
                n.toLowerCase(Locale.US).endsWith(".csv"));
        if (files == null || files.length == 0) {
            setStatus("No .csv files in " + (dir == null ? "tools/import" : dir.getPath())
                    + ". Copy a RepeaterBook or CHIRP CSV export there.");
            return;
        }
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        final File[] choices = files;
        String[] names = new String[files.length];
        for (int i = 0; i < files.length; i++) names[i] = files[i].getName();
        new AlertDialog.Builder(ctx)
                .setTitle("Choose CSV")
                .setItems(names, (d, which) -> readCsv(choices[which]))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void readCsv(File f) {
        try {
            String text = RepeaterBookClient.readAll(new FileInputStream(f));
            RepeaterParsers.Result r = RepeaterParsers.parseCsv(text);
            loaded = r.records;
            applyFilter();
            setStatus(r.ok() ? f.getName() + ": " + shown.size() + " of " + loaded.size()
                    + " repeaters." : r.error);
        } catch (Exception e) {
            setStatus("Could not read " + f.getName() + ": " + e.getMessage());
        }
    }

    private void applyFilter() {
        RepeaterQuery q = new RepeaterQuery();
        q.text = search.getText().toString();
        q.band = BAND_VALUES[Math.max(0, band.getSelectedItemPosition())];
        q.analogOnly = analogOnly.isChecked();
        q.onAirOnly = onAirOnly.isChecked();
        q.openOnly = openOnly.isChecked();
        double[] pos = callbacks.currentPosition();
        if (pos != null) {
            q.centerLat = pos[0];
            q.centerLon = pos[1];
            q.radiusKm = RADIUS_VALUES[Math.max(0, radius.getSelectedItemPosition())];
        }
        shown = q.apply(loaded);
        List<String> lines = new ArrayList<>(shown.size());
        for (RepeaterQuery.Hit h : shown) {
            String dist = Double.isNaN(h.distanceKm) ? "" : String.format(Locale.US,
                    "%.0f km  ", h.distanceKm);
            lines.add(h.record.summaryLine() + "\n" + dist + h.record.placeLine());
        }
        if (listAdapter != null) {
            listAdapter.clear();
            listAdapter.addAll(lines);
            listAdapter.notifyDataSetChanged();
        }
    }

    private void confirm(RepeaterQuery.Hit hit) {
        final RepeaterRecord r = hit.record;
        StringBuilder msg = new StringBuilder();
        msg.append(String.format(Locale.US, "RX %.5f MHz\nTX %.5f MHz\n", r.outputMHz,
                r.inputMHz));
        msg.append("TX tone: ").append(r.uplinkTone.isEmpty() ? "none" : r.uplinkTone)
                .append('\n');
        msg.append("RX tone: ").append(r.downlinkTone.isEmpty() ? "none" : r.downlinkTone)
                .append('\n');
        if (!r.placeLine().isEmpty()) msg.append(r.placeLine()).append('\n');
        if (!r.notes.isEmpty()) msg.append('\n').append(r.notes).append('\n');
        msg.append("\nAfter Select, tap the channel in the grid to program it.");
        new AlertDialog.Builder(ctx)
                .setTitle(r.channelName())
                .setMessage(msg.toString())
                .setPositiveButton("Select", (d, w) -> {
                    callbacks.onRepeaterChosen(r);
                    if (dialog != null) dialog.dismiss();
                })
                .setNegativeButton("Back", null)
                .show();
    }

    private void showApiSettings() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        box.setPadding(pad, pad, pad, pad);
        TextView help = label("RepeaterBook only answers approved apps. Register this plugin "
                + "(or use your approved app) on repeaterbook.com under API Applications, "
                + "generate your personal rbuapp_ token, and enter the exact User-Agent that "
                + "was approved. Both stay on this phone.");
        box.addView(help);
        final EditText token = edit("rbuapp_...", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setText(client.token());
        box.addView(label("Token"));
        box.addView(token);
        final EditText ua = edit("UV-CORE-Plus/1.0 (+https://example.org; you@example.com)",
                InputType.TYPE_CLASS_TEXT);
        ua.setText(client.userAgent());
        box.addView(label("Approved User-Agent"));
        box.addView(ua);
        new AlertDialog.Builder(ctx)
                .setTitle("RepeaterBook API")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    client.saveCredentials(token.getText().toString(), ua.getText().toString());
                    setStatus(client.isConfigured() ? "API settings saved."
                            : "Token and User-Agent are both required.");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void setStatus(String s) {
        if (status != null) status.setText(s);
    }

    private Spinner spinner(String[] items, int sel) {
        Spinner s = new Spinner(ctx);
        ArrayAdapter<String> a = new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_item,
                new ArrayList<>(Arrays.asList(items)));
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(Math.max(0, Math.min(items.length - 1, sel)));
        return s;
    }

    private EditText edit(String hint, int type) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(0xFFFFFFFF);
        return e;
    }

    private CheckBox check(String text, boolean on) {
        CheckBox c = new CheckBox(ctx);
        c.setText(text);
        c.setTextColor(0xFFFFFFFF);
        c.setChecked(on);
        return c;
    }

    private TextView label(String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextColor(0xFFBBBBBB);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setPadding(0, dp(4), 0, dp(2));
        return t;
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
