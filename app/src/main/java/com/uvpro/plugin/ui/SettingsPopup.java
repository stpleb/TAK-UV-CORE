package com.uvpro.plugin.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.preference.PreferenceManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.uvpro.plugin.relay.RelayMesh;
import com.uvpro.plugin.relay.RelayMeshCore;
import com.uvpro.plugin.relay.RelayMeshDialog;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings pop-up over the map: section cards with OFF|ON switches and value boxes.
 *
 * <p>Every switch drives the panel's original control (the same switch, button or
 * preference), so the settings logic is unchanged. Rows for a radio that RadioProfile hides
 * are left out.
 */
public final class SettingsPopup {

    /** Opens a console page (beacon, mesh, log, settings) behind the pop-up. */
    public interface Navigator {
        void show(String page);
    }

    private static final String GUIDE_URL = "https://github.com/atakmaps/TAK-UV-CORE";

    private static final int BG = 0xFF1C2631;
    private static final int BORDER = 0xFF34404C;
    private static final int CARD = 0xFF222E3A;
    private static final int CARD_BORDER = 0xFF2F3D4B;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int DESC = 0xFFAAB4BE;
    private static final int LINK = 0xFF29B6F6;
    private static final int ON = 0xFF1E9FD9;
    private static final int OFF_TEXT = 0xFF9AA4AE;
    private static final int BOX = 0xFF121A22;
    private static final int WARN = 0xFFE0A030;

    private final Context ctx;
    private final View panel;
    private final ConsoleController.IdLookup ids;
    private final Navigator nav;
    private final List<Runnable> refreshers = new ArrayList<>();
    private Dialog dialog;

    public SettingsPopup(Context ctx, View panel, ConsoleController.IdLookup ids, Navigator nav) {
        this.ctx = ctx;
        this.panel = panel;
        this.ids = ids;
        this.nav = nav;
    }

    public void show() {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(14));

        // Title row: "Settings" and close.
        LinearLayout title = new LinearLayout(ctx);
        title.setOrientation(LinearLayout.HORIZONTAL);
        title.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text("Settings", 18, TEXT, true);
        title.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = text("✕", 13, TEXT, true);
        close.setGravity(Gravity.CENTER);
        close.setBackground(round(0xFF2A3644, 0xFF3C4A58, 4));
        close.setOnClickListener(v -> dismiss());
        title.addView(close, new LinearLayout.LayoutParams(dp(28), dp(28)));
        body.addView(title);

        TextView guide = text("📖 User Guide", 13, LINK, true);
        guide.setPadding(0, dp(6), 0, dp(4));
        guide.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(GUIDE_URL));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception ignored) {
            }
        });
        body.addView(guide);

        // ---- Encryption
        LinearLayout enc = section(body, "🔐 Encryption");
        toggleRow(enc, "AES-256 Encryption:", "switch_encryption",
                "Encrypts PLI, CoT, and messages over radio.");
        boolean hasSecret = !PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString(SettingsFragment.PREF_ENCRYPTION_PASSPHRASE, "").isEmpty();
        TextView passLabel = text("Passphrase:", 13, TEXT, true);
        passLabel.setPadding(0, dp(8), 0, dp(4));
        enc.addView(passLabel);
        TextView pass = text(hasSecret ? "••••••••  (set)"
                : "Enter shared passphrase", 13, hasSecret ? TEXT : OFF_TEXT, false);
        pass.setTypeface(Typeface.MONOSPACE);
        pass.setBackground(round(BOX, CARD_BORDER, 3));
        pass.setPadding(dp(8), dp(7), dp(8), dp(7));
        pass.setOnClickListener(v -> clickSource("btn_settings"));
        enc.addView(pass);
        TextView warn = text("All radios must use the same passphrase to decode messages. "
                + "Tap to change it in Plugin Settings.", 10, WARN, false);
        warn.setPadding(0, dp(4), 0, 0);
        enc.addView(warn);

        // ---- ATAK PLI (beacon)
        LinearLayout pli = section(body, "📡 ATAK PLI Beacon");
        toggleRow(pli, "Smart Beacon:", "switch_smart_beacon",
                "Adapts the beacon rate to speed and heading changes.");
        valueRow(pli, "GPS Beacon Interval:", sourceText("text_beacon_interval"),
                () -> clickSource("btn_manage_plugin_beacon_settings"));
        buttonRow(pli, "Send Beacon Now", () -> clickSource("btn_send_beacon"));

        // ---- Radio settings
        LinearLayout radio = section(body, "Radio Settings");
        toggleRow(radio, "Use UV-PRO:", "switch_uvpro_transmit",
                "Chooses the UV-PRO for ATAK traffic. This does not stop transmitting; "
                        + "use TX on the main screen for that.");
        toggleRow(radio, "Use MeshCore:", "switch_mesh_transmit",
                "Chooses the MeshCore radio for ATAK traffic.");
        toggleRow(radio, "Wi-Fi Transmit:", "switch_wifi_transmit",
                "Relays radio traffic to the TAK network over Wi-Fi.");
        toggleRow(radio, "Augment GPS from Radio:", "switch_augment_gps_from_radio",
                "Uses the UV-PRO's GPS. 2 minute updates; off saves battery.");
        toggleRow(radio, "Augment GPS from MeshCore:", "switch_augment_gps_from_meshcore",
                "Uses the MeshCore node's GPS for your position.");
        toggleRow(radio, "Dual Watch:", "switch_dual_watch",
                "Listens on VFO A and VFO B.");

        // ---- Relay mesh (UV-CORE)
        if (sourceAvailable("btn_relay_mesh")) {
            LinearLayout relay = section(body, "🔁 Relay Mesh");
            relayRows(relay);
        }

        // ---- Station
        LinearLayout station = section(body, "Station");
        valueRow(station, "Callsign:", sourceText("text_callsign"), null);
        if (sourceAvailable("btn_radio_silence")) {
            buttonRow(station, "Radio Silence (long press)", null);
            View b = station.getChildAt(station.getChildCount() - 1);
            b.setOnLongClickListener(v -> {
                View src = find("btn_radio_silence");
                if (src != null) {
                    src.performLongClick();
                }
                return true;
            });
        }

        // ---- Tools
        LinearLayout tools = section(body, "Tools");
        buttonRow(tools, "Plugin Settings", () -> clickSource("btn_settings"));
        if (sourceAvailable("btn_mesh_node_settings")) {
            buttonRow(tools, "MeshCore Node Settings", () -> clickSource("btn_mesh_node_settings"));
        }
        if (sourceAvailable("btn_packet_terminal")) {
            buttonRow(tools, "AX.25 Terminal", () -> {
                dismiss();
                clickSource("btn_packet_terminal");
            });
        }
        if (sourceAvailable("btn_initial_channel_group_setup")) {
            buttonRow(tools, "Initial Channel Setup (long press)", null);
            View b = tools.getChildAt(tools.getChildCount() - 1);
            b.setOnLongClickListener(v -> {
                View src = find("btn_initial_channel_group_setup");
                if (src != null) {
                    src.performLongClick();
                }
                return true;
            });
        }
        LinearLayout pages = new LinearLayout(ctx);
        pages.setOrientation(LinearLayout.HORIZONTAL);
        pages.setPadding(0, dp(4), 0, 0);
        addPageButton(pages, "Beacon", "beacon");
        if (sourceAvailable("section_meshcore")) {
            addPageButton(pages, "MeshCore", "mesh");
        }
        addPageButton(pages, "Log", "log");
        addPageButton(pages, "All", "settings");
        tools.addView(pages);

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(body);

        dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(scroll);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(round(BG, BORDER, 8));
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            w.setLayout(Math.min(dp(440), (int) (screenW * 0.92f)), (int) (screenH * 0.86f));
            w.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.35f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.setOnDismissListener(d -> refreshers.clear());
        dialog.show();
        refreshAll();
    }

    public void dismiss() {
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    // ------------------------------------------------------------------ rows

    private LinearLayout section(LinearLayout body, String title) {
        TextView h = text(title, 14, TEXT, true);
        h.setPadding(0, dp(12), 0, dp(6));
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, CARD_BORDER, 6));
        card.setPadding(dp(10), dp(6), dp(10), dp(10));
        body.addView(h);
        body.addView(card);
        // Hide a section whose rows were all left out.
        card.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            int vis = card.getChildCount() > 0 ? View.VISIBLE : View.GONE;
            if (card.getVisibility() != vis) {
                card.setVisibility(vis);
                h.setVisibility(vis);
            }
        });
        return card;
    }

    /** Label + OFF|ON switch mirroring the panel's original switch. */
    private void toggleRow(LinearLayout card, String label, String sourceId, String desc) {
        View v = find(sourceId);
        if (!(v instanceof CompoundButton) || !sourceAvailable(sourceId)) {
            return;
        }
        final CompoundButton src = (CompoundButton) v;
        final TextView[] seg = new TextView[2];
        LinearLayout sw = segmented(seg);
        sw.setOnClickListener(x -> {
            if (!src.isEnabled()) {
                return;
            }
            src.performClick();
            paint(seg, src.isChecked());
            sw.postDelayed(() -> paint(seg, src.isChecked()), 600);
        });
        refreshers.add(() -> paint(seg, src.isChecked()));
        card.addView(labelRow(label, sw));
        if (desc != null) {
            card.addView(description(desc));
        }
    }

    private void relayRows(LinearLayout card) {
        final RelayMeshCore core = RelayMesh.get().core();
        final TextView[] seg = new TextView[2];
        LinearLayout sw = segmented(seg);
        sw.setOnClickListener(x -> {
            saveRelay(!core.isEnabled(), core.getMaxHops());
            paint(seg, core.isEnabled());
        });
        refreshers.add(() -> paint(seg, core.isEnabled()));
        card.addView(labelRow("Relay Mesh:", sw));
        card.addView(description("Re-sends UV-CORE traffic heard on this channel so stations "
                + "out of direct range still reach each other."));
        final TextView hops = box("");
        hops.setOnClickListener(x -> {
            int next = core.getMaxHops() >= 4 ? 1 : core.getMaxHops() + 1;
            saveRelay(core.isEnabled(), next);
            hops.setText(String.valueOf(core.getMaxHops()));
        });
        refreshers.add(() -> hops.setText(String.valueOf(core.getMaxHops())));
        card.addView(labelRow("Maximum Hops:", hops));
        buttonRow(card, "Relay Stations and Settings",
                () -> RelayMeshDialog.show(ctx));
    }

    private void saveRelay(boolean enabled, int hops) {
        RelayMeshCore core = RelayMesh.get().core();
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
        RelayMesh.get().savePreferences(ctx, enabled, hops, core.isRelayUntagged(),
                p.getLong(RelayMesh.PREF_MIN_DELAY_MS, RelayMesh.DEFAULT_MIN_DELAY_MS),
                p.getLong(RelayMesh.PREF_MAX_DELAY_MS, RelayMesh.DEFAULT_MAX_DELAY_MS));
    }

    /** Label + read-only value box (tap runs {@code onTap} when given). */
    private void valueRow(LinearLayout card, String label, String value, Runnable onTap) {
        if (value == null) {
            return;
        }
        TextView b = box(value);
        if (onTap != null) {
            b.setOnClickListener(x -> onTap.run());
        }
        card.addView(labelRow(label, b));
    }

    private void buttonRow(LinearLayout card, String label, Runnable onClick) {
        TextView b = text(label, 13, TEXT, true);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF2C3A48, 0xFF1A242E});
        g.setCornerRadius(dp(4));
        g.setStroke(dp(1), 0xFF3C4A58);
        b.setBackground(g);
        b.setPadding(dp(8), dp(9), dp(8), dp(9));
        if (onClick != null) {
            b.setOnClickListener(x -> onClick.run());
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        card.addView(b, lp);
    }

    private void addPageButton(LinearLayout row, String label, String page) {
        TextView b = text(label, 12, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(0xFF1A242E, 0xFF3C4A58, 4));
        b.setPadding(dp(4), dp(8), dp(4), dp(8));
        b.setOnClickListener(x -> {
            dismiss();
            if (nav != null) {
                nav.show(page);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (row.getChildCount() > 0) {
            lp.setMarginStart(dp(6));
        }
        row.addView(b, lp);
    }

    private LinearLayout labelRow(String label, View control) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(2));
        row.addView(text(label, 13, TEXT, true), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(control);
        return row;
    }

    private TextView description(String s) {
        TextView d = text(s, 11, DESC, false);
        d.setPadding(dp(4), 0, dp(4), dp(4));
        return d;
    }

    private TextView box(String value) {
        TextView b = text(value, 13, TEXT, true);
        b.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        b.setBackground(round(BOX, CARD_BORDER, 3));
        b.setMinWidth(dp(56));
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        b.setSingleLine(true);
        return b;
    }

    /** OFF | ON pill. */
    private LinearLayout segmented(TextView[] seg) {
        LinearLayout sw = new LinearLayout(ctx);
        sw.setOrientation(LinearLayout.HORIZONTAL);
        sw.setBackground(round(0xFF2A3644, 0xFF3C4A58, 4));
        sw.setPadding(dp(2), dp(2), dp(2), dp(2));
        for (int i = 0; i < 2; i++) {
            TextView s = text(i == 0 ? "OFF" : "ON", 10, OFF_TEXT, true);
            s.setGravity(Gravity.CENTER);
            sw.addView(s, new LinearLayout.LayoutParams(dp(32), dp(20)));
            seg[i] = s;
        }
        return sw;
    }

    private void paint(TextView[] seg, boolean on) {
        TextView active = seg[on ? 1 : 0];
        TextView idle = seg[on ? 0 : 1];
        active.setBackground(round(on ? ON : 0xFF4A5662, on ? ON : 0xFF4A5662, 3));
        active.setTextColor(TEXT);
        idle.setBackground(new ColorDrawable(Color.TRANSPARENT));
        idle.setTextColor(OFF_TEXT);
    }

    private void refreshAll() {
        for (Runnable r : new ArrayList<>(refreshers)) {
            try {
                r.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ panel sources

    private View find(String name) {
        int id = ids.id(name);
        return id == 0 ? null : panel.findViewById(id);
    }

    private void clickSource(String name) {
        View v = find(name);
        if (v != null) {
            v.performClick();
        }
    }

    private String sourceText(String name) {
        View v = find(name);
        if (!(v instanceof TextView) || !sourceAvailable(name)) {
            return null;
        }
        String s = ((TextView) v).getText().toString().trim();
        return s.isEmpty() ? "--" : s;
    }

    /** False when the view is missing or RadioProfile hid its radio's section. */
    private boolean sourceAvailable(String name) {
        View v = find(name);
        if (v == null) {
            return false;
        }
        View cursor = v;
        while (cursor != null && cursor != panel) {
            Object tag = cursor.getTag();
            if (tag instanceof String && ((String) tag).startsWith("radio:")
                    && cursor.getVisibility() == View.GONE) {
                return false;
            }
            ViewParent p = cursor.getParent();
            cursor = p instanceof View ? (View) p : null;
        }
        return v.getVisibility() != View.GONE || v instanceof CompoundButton;
    }

    // ------------------------------------------------------------------ widgets

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return t;
    }

    private GradientDrawable round(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setStroke(dp(1), stroke);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
