package com.uvpro.plugin.repeater;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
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
 *
 * <p>{@link #buildView(Runnable)} builds the console page shown inside the UV-CORE panel
 * (label column, field, action button per row). {@link #show()} still wraps the same view in a
 * dialog.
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
            "RepeaterBook",
            "Saved RepeaterBook list (off-grid)",
            "HearHam (free, no key)",
            "CSV file in tools/import"
    };
    private static final int SRC_RB = 0;
    private static final int SRC_RB_SAVED = 1;
    private static final int SRC_HEARHAM = 2;
    private static final int SRC_CSV = 3;
    private static final String[] COUNTRIES = {"United States", "Canada", "Mexico",
            "Other country"};
    private static final String[] MODES = {"All Modes", "FM only"};
    private static final String[] BANDS = {"UV-PRO bands", "2 m only", "70 cm only", "All bands"};
    private static final RepeaterQuery.Band[] BAND_VALUES = {RepeaterQuery.Band.UVPRO,
            RepeaterQuery.Band.VHF_2M, RepeaterQuery.Band.UHF_70CM, RepeaterQuery.Band.ALL};
    private static final String[] RADII = {"Any distance", "25 km", "50 km", "100 km",
            "200 km"};
    private static final double[] RADIUS_VALUES = {0, 25, 50, 100, 200};
    private static final String SELECT_STATE = "– Select State –";

    /** Tag on the search form, so the panel's "SEARCH" fold can find it. */
    public static final String FORM_TAG = "uvpro_repeater_form";

    // Console palette.
    private static final int C_LABEL = 0xFFC8CCD0;
    private static final int C_TEXT = 0xFFF2F4F5;
    private static final int C_FIELD = 0xFF24282C;
    private static final int C_FIELD_STROKE = 0xFF4A4F55;
    private static final int C_GREEN = 0xFF5BD34A;
    private static final int C_STRIP = 0xFF14171A;
    private static final int C_RULE = 0xFF2C3136;

    private final Context ctx;
    private final Callbacks callbacks;
    private final RepeaterBookClient client;
    private final HearHamClient hearHam;
    private TextView credit;
    private final Handler main = new Handler(Looper.getMainLooper());

    private List<RepeaterRecord> loaded = new ArrayList<>();
    private List<RepeaterQuery.Hit> shown = new ArrayList<>();

    private Spinner source;
    private Spinner countrySpinner;
    private Spinner state;
    private LinearLayout stateRow;
    private LinearLayout countryNameRow;
    private EditText country;
    private EditText search;
    private Spinner mode;
    private Spinner band;
    private Spinner radius;
    private CheckBox onAirOnly;
    private CheckBox openOnly;
    private TextView status;
    private LinearLayout results;
    private static final int MAX_ROWS = 200;
    private AlertDialog dialog;
    private Runnable onClose;
    /** Built for the panel (no dialog). */
    private boolean inPanel;
    private boolean buildingDialog;
    private LinearLayout form;
    private LinearLayout filters;
    /** NA_STATES index for each state spinner row (row 0 is the "select" prompt). */
    private final List<Integer> stateIndex = new ArrayList<>();

    public RepeaterDirectoryDialog(Context ctx, Callbacks callbacks) {
        this.ctx = ctx;
        this.callbacks = callbacks;
        this.client = new RepeaterBookClient(ctx);
        this.hearHam = new HearHamClient(ctx);
    }

    /** Standalone dialog around {@link #buildView(Runnable)}. */
    public void show() {
        buildingDialog = true;
        View root = buildView(null);
        buildingDialog = false;
        dialog = new AlertDialog.Builder(ctx)
                .setTitle("Repeater Directory")
                .setView(root)
                .setNegativeButton("Close", null)
                .create();
        dialog.show();
    }

    /**
     * Builds the directory page. {@code onClose} runs after a repeater is selected (the panel
     * then moves to Channel Control); it may be null.
     */
    public View buildView(Runnable onClose) {
        inPanel = !buildingDialog;
        this.onClose = onClose;
        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFF1A1D20);
        // Everything but the credit scrolls together, so the form fits a half-height panel.
        android.widget.ScrollView scroll = new android.widget.ScrollView(ctx);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        boolean panel = onClose != null || inPanel;
        page.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                panel ? 0 : dp(420), panel ? 1f : 0f));

        // ---- Search form: SOURCE / COUNTRY / STATE / MODE (folds away with "SEARCH").
        form = new LinearLayout(ctx);
        form.setTag(FORM_TAG);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(10), dp(8), dp(10), dp(8));
        form.setBackgroundColor(0xFF24282C);

        source = spinner(SOURCES, 0);
        Button key = actionButton("KEY", false);
        key.setOnClickListener(v -> showApiSettings());
        form.addView(row("SOURCE", source, key));

        SharedPrefsRegion last = lastRegion();
        countrySpinner = spinner(COUNTRIES, last.country);
        Button go = actionButton("SEARCH", true);
        go.setOnClickListener(v -> load());
        form.addView(row("COUNTRY", countrySpinner, go));

        country = edit("Country name, for example Germany", InputType.TYPE_CLASS_TEXT);
        country.setText(PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString(RepeaterBookClient.PREF_LAST_COUNTRY, ""));
        countryNameRow = row("NAME", country, null);
        form.addView(countryNameRow);

        state = spinner(new String[]{SELECT_STATE}, 0);
        stateRow = row("STATE", state, null);
        form.addView(stateRow);
        fillStates(last.country, last.naIndex);

        mode = spinner(MODES, 0);
        form.addView(row("MODE", mode, null));
        root.addView(form);

        // ---- Status strip
        root.addView(rule());
        status = new TextView(ctx);
        status.setText("Select a country (and state) and tap Search");
        status.setTextColor(C_LABEL);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        status.setTypeface(Typeface.MONOSPACE);
        status.setBackgroundColor(C_STRIP);
        status.setPadding(dp(10), dp(7), dp(10), dp(7));
        root.addView(status);
        root.addView(rule());

        // ---- UV-CORE result filters: shown once there are results.
        filters = new LinearLayout(ctx);
        filters.setOrientation(LinearLayout.VERTICAL);
        filters.setPadding(dp(10), dp(4), dp(10), dp(2));
        LinearLayout pick = new LinearLayout(ctx);
        pick.setOrientation(LinearLayout.HORIZONTAL);
        band = spinner(BANDS, 0);
        radius = spinner(RADII, 2);
        pick.addView(band, new LinearLayout.LayoutParams(0, dp(36), 1f));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        rp.setMarginStart(dp(6));
        pick.addView(radius, rp);
        filters.addView(row("FILTER", pick, null));
        search = edit("Callsign, city or frequency", InputType.TYPE_CLASS_TEXT);
        filters.addView(row("FIND", search, null));
        LinearLayout checks = new LinearLayout(ctx);
        checks.setOrientation(LinearLayout.HORIZONTAL);
        checks.setPadding(dp(64), 0, 0, 0);
        onAirOnly = check("On-air", true);
        openOnly = check("Open", false);
        checks.addView(onAirOnly);
        checks.addView(openOnly);
        filters.addView(checks);
        filters.setVisibility(View.GONE);
        root.addView(filters);

        // ---- Results (plain rows inside the page scroll)
        results = new LinearLayout(ctx);
        results.setOrientation(LinearLayout.VERTICAL);
        root.addView(results);

        // ---- Credit
        page.addView(rule());
        credit = new TextView(ctx);
        credit.setTextColor(0xFF8C9196);
        credit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        credit.setTypeface(Typeface.MONOSPACE);
        credit.setLetterSpacing(0.14f);
        credit.setGravity(Gravity.CENTER);
        credit.setBackgroundColor(C_STRIP);
        credit.setPadding(0, dp(10), 0, dp(10));
        credit.setOnClickListener(v -> {
            try {
                String url = source.getSelectedItemPosition() == SRC_HEARHAM
                        ? HearHamClient.SITE : "https://www.repeaterbook.com";
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {
            }
        });
        updateCredit();
        page.addView(credit);

        AdapterView.OnItemSelectedListener refilter = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (parent == countrySpinner) {
                    fillStates(pos, -1);
                }
                updateCountryVisibility();
                if (parent != countrySpinner && parent != state && parent != source) {
                    applyFilter();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
        countrySpinner.setOnItemSelectedListener(refilter);
        state.setOnItemSelectedListener(refilter);
        source.setOnItemSelectedListener(refilter);
        mode.setOnItemSelectedListener(refilter);
        band.setOnItemSelectedListener(refilter);
        radius.setOnItemSelectedListener(refilter);
        View.OnClickListener recheck = v -> applyFilter();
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
        return page;
    }

    /** Results arrived: show the filters and fold the search form away. */
    private void onResults() {
        boolean any = !loaded.isEmpty();
        if (filters != null) {
            filters.setVisibility(any ? View.VISIBLE : View.GONE);
        }
        if (any && form != null && (onClose != null || inPanel)) {
            form.setVisibility(View.GONE);
        }
    }

    private View rule() {
        View v = new View(ctx);
        v.setBackgroundColor(C_RULE);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)));
        return v;
    }

    // ------------------------------------------------------------------ regions

    private static final class SharedPrefsRegion {
        int country;
        int naIndex = -1;
    }

    private static int countryOf(int naIndex) {
        String label = RegionCatalog.NA_STATES[naIndex][0];
        if (label.endsWith(", Canada")) return 1;
        if (label.endsWith(", Mexico")) return 2;
        return 0;
    }

    private static String stateLabel(int naIndex) {
        return RegionCatalog.NA_STATES[naIndex][0]
                .replace(", Canada", "").replace(", Mexico", "");
    }

    /** Last region: an NA_STATES index, or NA_STATES.length for "other country". */
    private SharedPrefsRegion lastRegion() {
        SharedPrefsRegion r = new SharedPrefsRegion();
        int last = PreferenceManager.getDefaultSharedPreferences(ctx)
                .getInt(RepeaterBookClient.PREF_LAST_REGION, -1);
        if (last == RegionCatalog.NA_STATES.length) {
            r.country = 3;
        } else if (last >= 0 && last < RegionCatalog.NA_STATES.length) {
            r.country = countryOf(last);
            r.naIndex = last;
        }
        return r;
    }

    private void fillStates(int countryIdx, int selectNa) {
        stateIndex.clear();
        List<String> labels = new ArrayList<>();
        labels.add(SELECT_STATE);
        stateIndex.add(-1);
        int sel = 0;
        if (countryIdx >= 0 && countryIdx <= 2) {
            for (int i = 0; i < RegionCatalog.NA_STATES.length; i++) {
                if (countryOf(i) == countryIdx) {
                    if (i == selectNa) sel = labels.size();
                    labels.add(stateLabel(i));
                    stateIndex.add(i);
                }
            }
        }
        state.setAdapter(adapter(labels.toArray(new String[0])));
        state.setSelection(sel);
    }

    private boolean otherCountry() {
        return countrySpinner.getSelectedItemPosition() == 3;
    }

    /** Selected NA_STATES index, or -1. */
    private int selectedNa() {
        int pos = state.getSelectedItemPosition();
        return pos >= 0 && pos < stateIndex.size() ? stateIndex.get(pos) : -1;
    }

    /** "—— DATA FROM REPEATERBOOK.COM ——" or HearHam, for the selected source. */
    private void updateCredit() {
        if (credit == null) return;
        int src = source.getSelectedItemPosition();
        String who = src == SRC_HEARHAM ? "HEARHAM.COM"
                : src == SRC_CSV ? "YOUR CSV FILE" : "REPEATERBOOK.COM";
        String dash = "\u2014\u2014";
        String text = dash + "  DATA FROM " + who + "  " + dash;
        android.text.SpannableString sp = new android.text.SpannableString(text);
        sp.setSpan(new android.text.style.ForegroundColorSpan(C_GREEN), 0, dash.length(), 0);
        sp.setSpan(new android.text.style.ForegroundColorSpan(C_GREEN),
                text.length() - dash.length(), text.length(), 0);
        credit.setText(sp);
    }

    private void updateCountryVisibility() {
        updateCredit();
        int src = source.getSelectedItemPosition();
        // HearHam is one worldwide list sorted by distance; CSV is a file. No region for either.
        boolean file = src == SRC_CSV || src == SRC_HEARHAM;
        boolean row = otherCountry();
        countryNameRow.setVisibility(row && !file ? View.VISIBLE : View.GONE);
        stateRow.setVisibility(!row && !file ? View.VISIBLE : View.GONE);
        countrySpinner.setEnabled(!file);
    }

    // ------------------------------------------------------------------ search

    private void load() {
        final int src = source.getSelectedItemPosition();
        final boolean row = otherCountry();
        final int naIdx = selectedNa();
        final String countryName = country.getText().toString().trim();
        if (src == SRC_CSV) {
            chooseCsvFile();
            return;
        }
        if (src == SRC_HEARHAM) {
            loadHearHam();
            return;
        }
        if (row && countryName.isEmpty()) {
            setStatus("Enter a country name.");
            return;
        }
        if (!row && naIdx < 0) {
            setStatus("Select a state or province, then tap Search.");
            return;
        }
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putInt(RepeaterBookClient.PREF_LAST_REGION,
                        row ? RegionCatalog.NA_STATES.length : naIdx)
                .putString(RepeaterBookClient.PREF_LAST_COUNTRY, countryName)
                .apply();
        final String key = row ? RepeaterBookClient.rowCacheKey(countryName)
                : RepeaterBookClient.naCacheKey(RegionCatalog.NA_STATES[naIdx][1]);
        if (src == SRC_RB_SAVED) {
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
            setStatus("Set your RepeaterBook token and User-Agent under KEY first.");
            showApiSettings();
            return;
        }
        setStatus("Searching RepeaterBook...");
        new Thread(() -> {
            RepeaterBookClient.Fetch f = row ? client.fetchCountry(countryName)
                    : client.fetchNorthAmerica(RegionCatalog.NA_STATES[naIdx][1]);
            main.post(() -> showFetch(f));
        }, "UVPro-RepeaterBook").start();
    }

    private void loadHearHam() {
        setStatus("Loading the HearHam repeater list...");
        new Thread(() -> {
            RepeaterBookClient.Fetch f = hearHam.load(false);
            RepeaterParsers.Result r = f.json == null ? null
                    : RepeaterParsers.parseHearHamJson(f.json);
            main.post(() -> {
                if (r == null) {
                    loaded = new ArrayList<>();
                    applyFilter();
                    onResults();
                    setStatus(f.error != null ? f.error : "No data.");
                    return;
                }
                loaded = r.records;
                applyFilter();
                onResults();
                String when = f.fromCache ? " (saved " + DateFormat.getDateTimeInstance(
                        DateFormat.SHORT, DateFormat.SHORT).format(new Date(f.cacheTimeMs)) + ")"
                        : "";
                String note = f.error != null ? f.error + " " : "";
                if (!r.ok()) note += r.error + " ";
                String where = callbacks.currentPosition() == null
                        ? " No position yet, so not sorted by distance." : "";
                setStatus(note + shown.size() + " of " + loaded.size() + " HearHam repeaters"
                        + when + "." + where);
            });
        }, "UVPro-HearHam").start();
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
        onResults();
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
            onResults();
            setStatus(r.ok() ? f.getName() + ": " + shown.size() + " of " + loaded.size()
                    + " repeaters." : r.error);
        } catch (Exception e) {
            setStatus("Could not read " + f.getName() + ": " + e.getMessage());
        }
    }

    private void applyFilter() {
        if (search == null) {
            return;
        }
        RepeaterQuery q = new RepeaterQuery();
        q.text = search.getText().toString();
        q.band = BAND_VALUES[Math.max(0, band.getSelectedItemPosition())];
        q.analogOnly = mode.getSelectedItemPosition() == 1;
        q.onAirOnly = onAirOnly.isChecked();
        q.openOnly = openOnly.isChecked();
        double[] pos = callbacks.currentPosition();
        if (pos != null) {
            q.centerLat = pos[0];
            q.centerLon = pos[1];
            q.radiusKm = RADIUS_VALUES[Math.max(0, radius.getSelectedItemPosition())];
        }
        shown = q.apply(loaded);
        if (results == null) {
            return;
        }
        results.removeAllViews();
        int n = Math.min(shown.size(), MAX_ROWS);
        for (int i = 0; i < n; i++) {
            final RepeaterQuery.Hit h = shown.get(i);
            String dist = Double.isNaN(h.distanceKm) ? "" : String.format(Locale.US,
                    "%.0f km  ", h.distanceKm);
            TextView t = new TextView(ctx);
            t.setText(h.record.summaryLine() + "\n" + dist + h.record.placeLine());
            t.setTextColor(C_TEXT);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            t.setTypeface(Typeface.MONOSPACE);
            t.setPadding(dp(10), dp(8), dp(10), dp(8));
            t.setOnClickListener(v -> confirm(h));
            results.addView(t);
            results.addView(rule());
        }
        if (shown.size() > MAX_ROWS) {
            TextView more = new TextView(ctx);
            more.setText("Showing the first " + MAX_ROWS + " of " + shown.size()
                    + ". Narrow it with FIND or FILTER.");
            more.setTextColor(C_LABEL);
            more.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            more.setPadding(dp(10), dp(8), dp(10), dp(8));
            results.addView(more);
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
                    if (onClose != null) onClose.run();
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

    // ------------------------------------------------------------------ console widgets

    /** LABEL | field (weight 1) | optional action button. */
    private LinearLayout row(String labelText, View field, View action) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView l = new TextView(ctx);
        l.setText(labelText);
        l.setTextColor(C_LABEL);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        l.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        l.setLetterSpacing(0.14f);
        row.addView(l, new LinearLayout.LayoutParams(dp(64),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(field, new LinearLayout.LayoutParams(0, dp(40), 1f));
        if (action != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            lp.setMarginStart(dp(6));
            row.addView(action, lp);
        }
        return row;
    }

    private GradientDrawable box(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(1), stroke);
        d.setCornerRadius(dp(3));
        return d;
    }

    private Button actionButton(String text, boolean primary) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(true);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setLetterSpacing(0.08f);
        b.setMinWidth(dp(64));
        b.setMinimumWidth(dp(64));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setStateListAnimator(null);
        b.setTextColor(primary ? 0xFF1F4A17 : C_TEXT);
        b.setBackground(primary ? box(C_GREEN, C_GREEN) : box(C_FIELD, C_FIELD_STROKE));
        return b;
    }

    private ArrayAdapter<String> adapter(String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<String>(ctx,
                android.R.layout.simple_spinner_item, new ArrayList<>(Arrays.asList(items))) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                return style((TextView) super.getView(position, convertView, parent), false);
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                return style((TextView) super.getDropDownView(position, convertView, parent),
                        true);
            }
        };
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    private TextView style(TextView t, boolean dropDown) {
        t.setTextColor(C_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setSingleLine(true);
        if (dropDown) {
            t.setBackgroundColor(0xFF121614);
            t.setPadding(dp(10), dp(10), dp(10), dp(10));
        } else {
            t.setPadding(dp(2), 0, dp(2), 0);
        }
        return t;
    }

    private Spinner spinner(String[] items, int sel) {
        Spinner s = new Spinner(ctx);
        s.setAdapter(adapter(items));
        s.setSelection(Math.max(0, Math.min(items.length - 1, sel)));
        s.setBackground(box(C_FIELD, C_FIELD_STROKE));
        s.setPadding(dp(8), 0, dp(8), 0);
        return s;
    }

    private EditText edit(String hint, int type) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(C_TEXT);
        e.setHintTextColor(0xFF5F6A62);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setBackground(box(C_FIELD, C_FIELD_STROKE));
        e.setPadding(dp(10), 0, dp(10), 0);
        return e;
    }

    private CheckBox check(String text, boolean on) {
        CheckBox c = new CheckBox(ctx);
        c.setText(text);
        c.setTextColor(C_TEXT);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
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
