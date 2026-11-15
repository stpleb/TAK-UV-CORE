package com.uvpro.plugin.relay;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/**
 * Settings and live status for the RF relay mesh. Built in code so it needs no new layout
 * resources and does not touch the shared Tool Preferences screen.
 */
public final class RelayMeshDialog {

    private static final int[] HOP_CHOICES = {1, 2, 3, 4};

    private RelayMeshDialog() {
    }

    public static void show(final Context ctx) {
        final RelayMesh relay = RelayMesh.get();
        final RelayMeshCore core = relay.core();
        relay.loadPreferences(ctx);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 14);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView intro = text(ctx, "Relays UV-CORE traffic station to station on your current "
                + "channel, so teammates beyond direct range still get positions, chat and "
                + "map items. Each relay adds airtime, so keep hops low. Every station in the "
                + "net should run this build.", 12, 0xFFBBBBBB);
        root.addView(intro);

        final Switch enable = new Switch(ctx);
        enable.setText("Enable relay mesh");
        enable.setTextColor(0xFFFFFFFF);
        enable.setChecked(core.isEnabled());
        root.addView(enable, matchWrap(ctx, 10));

        root.addView(text(ctx, "Maximum hops", 13, 0xFFFFFFFF), matchWrap(ctx, 10));
        final Spinner hops = new Spinner(ctx);
        String[] labels = new String[HOP_CHOICES.length];
        int sel = 1;
        for (int i = 0; i < HOP_CHOICES.length; i++) {
            labels[i] = HOP_CHOICES[i] + (HOP_CHOICES[i] == 1 ? " hop" : " hops");
            if (HOP_CHOICES[i] == core.getMaxHops()) sel = i;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(ctx,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        hops.setAdapter(adapter);
        hops.setSelection(sel);
        root.addView(hops);

        final CheckBox untagged = new CheckBox(ctx);
        untagged.setText("Also relay stations running stock UV-CORE (no hop tag)");
        untagged.setTextColor(0xFFFFFFFF);
        untagged.setChecked(core.isRelayUntagged());
        root.addView(untagged, matchWrap(ctx, 6));

        root.addView(text(ctx, "Relay delay window (ms): a random wait inside this window "
                + "spreads relays out and lets nearby relays cancel duplicates.", 12,
                0xFFBBBBBB), matchWrap(ctx, 10));
        LinearLayout delays = new LinearLayout(ctx);
        delays.setOrientation(LinearLayout.HORIZONTAL);
        final EditText minDelay = number(ctx, String.valueOf(prefLong(ctx,
                RelayMesh.PREF_MIN_DELAY_MS, RelayMesh.DEFAULT_MIN_DELAY_MS)));
        final EditText maxDelay = number(ctx, String.valueOf(prefLong(ctx,
                RelayMesh.PREF_MAX_DELAY_MS, RelayMesh.DEFAULT_MAX_DELAY_MS)));
        delays.addView(minDelay, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        delays.addView(text(ctx, "  to  ", 13, 0xFFFFFFFF));
        delays.addView(maxDelay, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(delays);

        final TextView status = text(ctx, "", 12, 0xFF8BC34A);
        status.setTypeface(Typeface.MONOSPACE);
        root.addView(status, matchWrap(ctx, 12));

        final TextView nodes = text(ctx, "", 12, 0xFFFFFFFF);
        nodes.setTypeface(Typeface.MONOSPACE);
        root.addView(nodes, matchWrap(ctx, 6));

        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable[] refresher = new Runnable[1];
        refresher[0] = () -> {
            render(core, status, nodes);
            handler.postDelayed(refresher[0], 2000);
        };

        AlertDialog dialog = new AlertDialog.Builder(ctx)
                .setTitle("RF Relay Mesh")
                .setView(scroll)
                .setPositiveButton("Save", (d, w) -> {
                    long lo = parseLong(minDelay, RelayMesh.DEFAULT_MIN_DELAY_MS);
                    long hi = parseLong(maxDelay, RelayMesh.DEFAULT_MAX_DELAY_MS);
                    lo = Math.max(0, Math.min(10_000, lo));
                    hi = Math.max(lo, Math.min(15_000, hi));
                    int h = HOP_CHOICES[Math.max(0, hops.getSelectedItemPosition())];
                    relay.savePreferences(ctx, enable.isChecked(), h,
                            untagged.isChecked(), lo, hi);
                    Toast.makeText(ctx, enable.isChecked()
                            ? "Relay mesh on (" + h + (h == 1 ? " hop)" : " hops)")
                            : "Relay mesh off", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Clear nodes", (d, w) -> core.clearNodes())
                .setNegativeButton("Close", null)
                .create();
        dialog.setOnDismissListener(d -> handler.removeCallbacks(refresher[0]));
        dialog.show();
        handler.post(refresher[0]);
    }

    private static void render(RelayMeshCore core, TextView status, TextView nodes) {
        RelayMeshCore.Stats s = core.getStatsCopy();
        String own = core.getOwnCallsign();
        status.setText(String.format(Locale.US,
                "State: %s   You: %s\nTagged %d  Relayed %d  Suppressed %d\n"
                        + "Duplicates dropped %d  Echoes dropped %d  Failed %d  Waiting %d",
                core.isEnabled() ? "ON (" + core.getMaxHops() + " hops)" : "OFF",
                own == null ? "not sent yet" : own,
                s.originatedTagged, s.relayed, s.suppressed, s.duplicatesDropped,
                s.ownEchoesDropped, s.relayFailed, core.pendingCount()));

        List<RelayMeshCore.NodeInfo> list = core.getNodes();
        if (list.isEmpty()) {
            nodes.setText("No UV-CORE stations heard yet.");
            return;
        }
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%-10s %4s  %-10s %6s\n", "STATION", "HOPS",
                "VIA", "AGO"));
        for (RelayMeshCore.NodeInfo n : list) {
            sb.append(String.format(Locale.US, "%-10s %4d  %-10s %6s\n",
                    clip(n.callsign, 10), n.hops, clip(n.via, 10), age(now - n.lastHeardMs)));
        }
        nodes.setText(sb.toString());
    }

    private static String age(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 60) return s + "s";
        if (s < 3600) return (s / 60) + "m";
        return (s / 3600) + "h";
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    private static long prefLong(Context ctx, String key, long def) {
        try {
            return android.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
                    .getLong(key, def);
        } catch (Exception e) {
            return def;
        }
    }

    private static long parseLong(EditText e, long def) {
        try {
            return Long.parseLong(e.getText().toString().trim());
        } catch (Exception ex) {
            return def;
        }
    }

    private static TextView text(Context ctx, String s, int sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private static EditText number(Context ctx, String value) {
        EditText e = new EditText(ctx);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setSingleLine(true);
        e.setText(value);
        e.setTextColor(0xFFFFFFFF);
        return e;
    }

    private static LinearLayout.LayoutParams matchWrap(Context ctx, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, topDp);
        return lp;
    }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
