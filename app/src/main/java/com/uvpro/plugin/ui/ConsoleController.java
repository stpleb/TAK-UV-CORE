package com.uvpro.plugin.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.chat.ChatManagerMapComponent;
import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.PointMapItem;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.uvpro.plugin.relay.RelayMesh;
import com.uvpro.plugin.relay.RelayMeshCore;
import com.uvpro.plugin.relay.RelayMeshDialog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Console layout for the UV-CORE panel: header actions, one page at a time with a BACK bar,
 * a net-list home page (channel card and radios heard over RF), and the broadcast footer.
 *
 * <p>The receiver still binds every original view by id. This class reads those views and
 * clicks the original buttons and switches, so the radio logic stays where it was. Sections
 * hidden by {@link RadioProfile} stay hidden; a page with nothing visible is skipped.
 */
public final class ConsoleController {

    /** Resolves a plugin view id by resource name. */
    public interface IdLookup {
        int id(String name);
    }

    public interface LogSink {
        void log(String message);
    }

    /** Radio state and actions the console needs from the panel receiver. */
    public interface RadioHost {
        /** {@code {"CH 03", rxMHz, txMHz, name}} for VFO A or B, or {@code null}. */
        String[] vfo(boolean b);

        /** True when VFO B is the active (transmit) side. */
        boolean activeIsB();

        /** True when Radio Silence blocks every transmission. */
        boolean isRadioSilent();

        void setRadioSilent(boolean silent);

        /** Step the active VFO up (+1) or down (-1); the receiver guards armed modes. */
        void stepChannel(int delta);

        /** The repeater directory page; {@code onDone} runs after a repeater is chosen. */
        View createRepeaterView(Runnable onDone);
    }

    private static final String HOME = "radio";
    private static final String[] PAGES = {
            "radio", "control", "channel", "repeaters", "aprs", "mesh", "settings", "beacon",
            "log"
    };
    private static final String[] TITLES = {
            "", "RADIO CONTROL", "CHANNEL", "REPEATERS", "APRS", "MESHCORE", "SETTINGS",
            "BEACON", "LOG"
    };
    private static final long REFRESH_MS = 1000L;
    private static final long PTT_MESSAGE_MS = 6000L;
    private static final long ACTIVE_MS = 5 * 60_000L;
    private static final long STALE_MS = 30 * 60_000L;
    private static final int MAX_STATIONS = 12;
    private static final int RX_SEGMENTS = 12;
    private static final int LIME = 0xFFD4E62A;

    private static final int GREEN = 0xFF66D17A;
    private static final int AMBER = 0xFFE0C45C;
    private static final int RED = 0xFFE57373;
    private static final int GREY = 0xFF7D8980;
    private static final int TEXT = 0xFFE6ECE7;
    private static final int SEG_OFF = 0xFF4A4F55;
    private static final int SEG_ON = LIME;

    /** Survives panel close/reopen so the operator returns to the same page. */
    private static String lastPage = HOME;

    private final LogSink logSink;
    private final RadioHost radioHost;
    private final View[] pages = new View[PAGES.length];
    private View root;
    private IdLookup idLookup;
    private int current = -1;

    // Original views (read, or clicked on the operator's behalf)
    private TextView srcVfoB, srcRssi, srcBattery, srcDevice;
    private TextView srcUvStatus, srcMeshStatus, srcPtt, srcConsoleTx;
    private View srcUvSection, srcMeshSection;
    private View srcScan, srcDisconnect, srcMeshScan, srcMeshDisconnect;
    private CompoundButton srcEncryption;

    // Console views
    private View subheader;
    private View header, headerDivider, footer, footerDivider;
    private TextView subheaderTitle;
    private TextView subheaderAction;
    private TextView vfoA, vfoB, freqs, device, chipEnc, chipMode;
    private TextView linkState, ready, connect, toggleTx;
    private TextView stationEmpty;
    private LinearLayout stationList;
    private EditText broadcastText;
    private TextView controlChannel, controlFreq, controlName, controlLink;
    private LinearLayout rxBar;
    private ViewGroup repeatersHost;
    private TextView pttStatus;
    private final Runnable hidePttStatus = () -> {
        if (pttStatus != null) {
            pttStatus.setVisibility(View.GONE);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (root == null || !root.isAttachedToWindow()) {
                return;
            }
            refresh();
            root.postDelayed(this, REFRESH_MS);
        }
    };

    public ConsoleController(LogSink logSink, RadioHost radioHost) {
        this.logSink = logSink;
        this.radioHost = radioHost;
    }

    /** Find and wire the console views in a freshly inflated panel. */
    public void bind(View rootView, IdLookup ids) {
        root = rootView;
        idLookup = ids;
        for (int i = 0; i < PAGES.length; i++) {
            pages[i] = root.findViewById(ids.id("console_page_" + PAGES[i]));
        }
        subheader = root.findViewById(ids.id("console_subheader"));
        header = root.findViewById(ids.id("console_header"));
        headerDivider = root.findViewById(ids.id("console_header_divider"));
        footer = root.findViewById(ids.id("console_footer"));
        footerDivider = root.findViewById(ids.id("console_footer_divider"));
        subheaderTitle = root.findViewById(ids.id("console_subheader_title"));
        subheaderAction = root.findViewById(ids.id("console_subheader_action"));
        if (subheaderAction != null) {
            subheaderAction.setOnClickListener(v -> toggleRepeaterForm());
        }
        repeatersHost = root.findViewById(ids.id("console_repeaters_host"));

        srcVfoB = root.findViewById(ids.id("btn_vfo_b"));
        srcRssi = root.findViewById(ids.id("text_receive_rssi"));
        srcBattery = root.findViewById(ids.id("uvpro_battery_pct"));
        srcDevice = root.findViewById(ids.id("device_name"));
        srcUvStatus = root.findViewById(ids.id("status_text"));
        srcMeshStatus = root.findViewById(ids.id("mesh_status_text"));
        srcPtt = root.findViewById(ids.id("btn_remote_ptt"));
        srcConsoleTx = root.findViewById(ids.id("btn_console_tx"));
        srcUvSection = root.findViewById(ids.id("section_uvpro_connection"));
        srcMeshSection = root.findViewById(ids.id("section_mesh_connection"));
        srcScan = root.findViewById(ids.id("btn_scan"));
        srcDisconnect = root.findViewById(ids.id("btn_disconnect"));
        srcMeshScan = root.findViewById(ids.id("btn_mesh_scan"));
        srcMeshDisconnect = root.findViewById(ids.id("btn_mesh_disconnect"));
        srcEncryption = compound(root.findViewById(ids.id("switch_encryption")));

        vfoA = root.findViewById(ids.id("console_vfo_a"));
        vfoB = root.findViewById(ids.id("console_vfo_b"));
        freqs = root.findViewById(ids.id("console_freqs"));
        device = root.findViewById(ids.id("console_device"));
        chipEnc = root.findViewById(ids.id("console_chip_enc"));
        chipMode = root.findViewById(ids.id("console_chip_mode"));
        linkState = root.findViewById(ids.id("console_link_state"));
        ready = root.findViewById(ids.id("console_ready"));
        connect = root.findViewById(ids.id("console_btn_connect"));
        toggleTx = root.findViewById(ids.id("console_toggle_tx"));
        stationEmpty = root.findViewById(ids.id("console_station_empty"));
        stationList = root.findViewById(ids.id("console_station_list"));
        broadcastText = root.findViewById(ids.id("console_broadcast_text"));
        pttStatus = root.findViewById(ids.id("text_remote_ptt_status"));

        // Header actions
        click(ids, "console_btn_ch", () -> show("channel"));
        click(ids, "btn_repeater_directory", () -> show("repeaters")); // replaces the dialog
        click(ids, "console_btn_aprs", () -> show("aprs"));
        click(ids, "console_btn_mesh", () -> show("mesh"));
        click(ids, "console_btn_control", () -> show("control"));
        click(ids, "console_btn_settings", this::openSettings);
        click(ids, "console_btn_back", () -> show(home()));
        click(ids, "console_btn_connect", this::toggleConnection);

        // Net list
        click(ids, "section_console_channel", () -> show("channel"));
        click(ids, "console_chip_channels", () -> show("control"));
        click(ids, "console_radios_menu",
                () -> RelayMeshDialog.show(MapView.getMapView().getContext()));
        click(ids, "console_toggle_tx", () -> {
            // TX OFF is Radio Silence: no beacons, chat, relaying or PTT.
            if (radioHost != null) {
                radioHost.setRadioSilent(!radioHost.isRadioSilent());
                refreshNetList();
            }
        });

        // Radio control page
        bindControl(ids);
        click(ids, "console_btn_go_stations", () -> show(HOME));
        click(ids, "console_btn_go_rpt", () -> show("repeaters"));
        click(ids, "console_btn_go_channel", () -> show("channel"));
        click(ids, "console_btn_go_aprs", () -> show("aprs"));
        click(ids, "console_control_settings", this::openSettings);

        // Settings page: more pages
        click(ids, "console_btn_go_beacon", () -> show("beacon"));
        click(ids, "console_btn_go_mesh", () -> show("mesh"));
        click(ids, "console_btn_go_log", () -> show("log"));

        // Footer
        click(ids, "console_btn_msg", this::sendBroadcast);
        if (broadcastText != null) {
            broadcastText.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendBroadcast();
                    return true;
                }
                return false;
            });
        }
        if (pttStatus != null) {
            pttStatus.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    pttStatus.removeCallbacks(hidePttStatus);
                    boolean has = s != null && s.length() > 0;
                    pttStatus.setVisibility(has ? View.VISIBLE : View.GONE);
                    if (has) {
                        pttStatus.postDelayed(hidePttStatus, PTT_MESSAGE_MS);
                    }
                }
            });
        }

        // RadioProfile hides sections after bind; leave a page that has nothing left.
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (current >= 0 && pages[current] != null && !"repeaters".equals(PAGES[current])
                    && !pageHasContent(pages[current])) {
                show(home());
            }
        });
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                v.removeCallbacks(tick);
                v.post(tick);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeCallbacks(tick);
            }
        });

        show(lastPage);
        refresh();
        if (root.isAttachedToWindow()) {
            root.post(tick);
        }
    }

    // ---------------------------------------------------------------- navigation

    /** Home is the net list; MeshCore-only setups land on the MeshCore page instead. */
    private String home() {
        View radio = pages[indexOf(HOME)];
        return radio != null && pageHasContent(radio) ? HOME : "mesh";
    }

    public void show(String name) {
        int index = indexOf(name);
        boolean repeaters = "repeaters".equals(PAGES[index]);
        if (pages[index] == null || (!repeaters && !pageHasContent(pages[index]))) {
            index = indexOf(home());
            repeaters = false;
        }
        if (repeaters) {
            ensureRepeaters();
        }
        current = index;
        lastPage = PAGES[index];
        for (int i = 0; i < PAGES.length; i++) {
            if (pages[i] != null) {
                pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
        }
        boolean atHome = PAGES[index].equals(home());
        // Radio control is a full-panel card: no header, BACK bar or broadcast footer.
        boolean compact = "control".equals(PAGES[index]);
        int chrome = compact ? View.GONE : View.VISIBLE;
        for (View v : new View[]{header, headerDivider, footer, footerDivider}) {
            if (v != null) {
                v.setVisibility(chrome);
            }
        }
        if (subheader != null) {
            subheader.setVisibility(atHome || compact ? View.GONE : View.VISIBLE);
        }
        if (subheaderTitle != null) {
            subheaderTitle.setText(TITLES[index]);
        }
        refreshSubheaderAction();
    }

    /** Repeaters page: "SEARCH" folds the search form so the results get the room. */
    private View repeaterForm() {
        return repeatersHost != null ? repeatersHost.findViewWithTag(
                com.uvpro.plugin.repeater.RepeaterDirectoryDialog.FORM_TAG) : null;
    }

    private void toggleRepeaterForm() {
        View form = repeaterForm();
        if (form != null) {
            form.setVisibility(form.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        }
        refreshSubheaderAction();
    }

    private void refreshSubheaderAction() {
        if (subheaderAction == null) {
            return;
        }
        boolean onRepeaters = current >= 0 && "repeaters".equals(PAGES[current]);
        View form = onRepeaters ? repeaterForm() : null;
        subheaderAction.setVisibility(form != null ? View.VISIBLE : View.GONE);
        if (form != null) {
            subheaderAction.setText(form.getVisibility() == View.VISIBLE
                    ? "\u25B2 SEARCH" : "\u25BC SEARCH");
        }
    }

    /**
     * Shows the page that holds {@code target} and returns that page's scroller, so the
     * receiver's existing scroll-to-section code keeps working. {@code null} if not in a page.
     */
    public ScrollView reveal(View target) {
        return scrollerFor(target, true);
    }

    /** The page scroller that holds {@code target}; switches to that page when {@code show}. */
    public ScrollView scrollerFor(View target, boolean show) {
        View cursor = target;
        while (cursor != null) {
            for (int i = 0; i < pages.length; i++) {
                if (pages[i] != null && cursor == pages[i]) {
                    if (show) {
                        show(PAGES[i]);
                    }
                    return pages[i] instanceof ScrollView ? (ScrollView) pages[i] : null;
                }
            }
            ViewParent p = cursor.getParent();
            cursor = p instanceof View ? (View) p : null;
        }
        return null;
    }

    private void ensureRepeaters() {
        if (repeatersHost == null || repeatersHost.getChildCount() > 0 || radioHost == null) {
            return;
        }
        try {
            View v = radioHost.createRepeaterView(null);
            if (v != null) {
                repeatersHost.addView(v, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        } catch (RuntimeException e) {
            log("Repeater page: " + e.getMessage());
        }
    }

    private static int indexOf(String page) {
        for (int i = 0; i < PAGES.length; i++) {
            if (PAGES[i].equals(page)) {
                return i;
            }
        }
        return 0;
    }

    private static boolean pageHasContent(View page) {
        View inner = page;
        if (page instanceof ScrollView) {
            if (((ScrollView) page).getChildCount() == 0) {
                return false;
            }
            inner = ((ScrollView) page).getChildAt(0);
        }
        if (!(inner instanceof ViewGroup)) {
            return true;
        }
        ViewGroup content = (ViewGroup) inner;
        for (int i = 0; i < content.getChildCount(); i++) {
            if (content.getChildAt(i).getVisibility() == View.VISIBLE) {
                return true;
            }
        }
        return false;
    }

    private void click(IdLookup ids, String name, Runnable action) {
        View v = root.findViewById(ids.id(name));
        if (v != null) {
            v.setOnClickListener(x -> action.run());
        }
    }

    /** Settings pop-up over the map; its page buttons open console pages behind it. */
    private void openSettings() {
        try {
            new SettingsPopup(MapView.getMapView().getContext(), root, idLookup, this::show)
                    .show();
        } catch (RuntimeException e) {
            log("Settings pop-up: " + e.getMessage());
            show("settings");
        }
    }

    /** Header CONNECT / DISCONNECT drives the original connection buttons. */
    private void toggleConnection() {
        if (isShown(srcUvSection)) {
            View target = isConnectedText(srcUvStatus) ? srcDisconnect : srcScan;
            if (target != null) {
                target.performClick();
            }
            return;
        }
        if (isShown(srcMeshSection)) {
            View target = isConnectedText(srcMeshStatus) ? srcMeshDisconnect : srcMeshScan;
            if (target != null) {
                target.performClick();
            }
        }
    }

    // ---------------------------------------------------------------- radio control page

    private void bindControl(IdLookup ids) {
        controlChannel = root.findViewById(ids.id("console_control_channel"));
        controlFreq = root.findViewById(ids.id("console_control_freq"));
        controlName = root.findViewById(ids.id("console_control_name"));
        controlLink = root.findViewById(ids.id("console_control_link"));
        rxBar = root.findViewById(ids.id("console_rx_bar"));
        if (rxBar != null && rxBar.getChildCount() == 0) {
            Context ctx = rxBar.getContext();
            for (int i = 0; i < RX_SEGMENTS; i++) {
                View seg = new View(ctx);
                seg.setBackgroundColor(SEG_OFF);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMarginEnd(i == RX_SEGMENTS - 1 ? 0 : dp(ctx, 4));
                rxBar.addView(seg, lp);
            }
        }
        click(ids, "console_btn_ch_up", () -> step(+1));
        click(ids, "console_btn_ch_down", () -> step(-1));
    }

    private void step(int delta) {
        if (radioHost != null) {
            radioHost.stepChannel(delta);
        }
    }

    // ---------------------------------------------------------------- mirrors

    private void refresh() {
        try {
            refreshLink();
            refreshSubheaderAction();
            refreshNetList();
            refreshControl();
            refreshStations();
        } catch (RuntimeException e) {
            // Display only; never let a mirror break the panel.
            log("Console refresh: " + e.getMessage());
        }
    }

    private boolean uvConnected() {
        return isShown(srcUvSection) && isConnectedText(srcUvStatus);
    }

    private boolean meshConnected() {
        return isShown(srcMeshSection) && isConnectedText(srcMeshStatus);
    }

    private void refreshLink() {
        boolean uv = uvConnected();
        boolean mesh = meshConnected();
        boolean any = uv || mesh;
        setText(linkState, "●", any ? GREEN : RED);
        setText(ready, any ? "● READY" : "● NO RADIO", any ? GREEN : RED);
        boolean primaryConnected = isShown(srcUvSection) ? uv : mesh;
        setText(connect, primaryConnected ? "DISCONNECT" : "CONNECT",
                primaryConnected ? TEXT : GREEN);
    }

    private void refreshNetList() {
        boolean uv = uvConnected();
        String[] a = uv && radioHost != null ? radioHost.vfo(false) : null;
        String[] b = uv && radioHost != null ? radioHost.vfo(true) : null;
        boolean activeB = radioHost != null && radioHost.activeIsB();
        boolean dual = srcVfoB != null && srcVfoB.getVisibility() == View.VISIBLE;
        if (vfoA != null) {
            vfoA.setText((activeB ? "A: " : "A▶ ") + (a != null ? a[0] : "CH --"));
        }
        if (vfoB != null) {
            vfoB.setVisibility(dual ? View.VISIBLE : View.GONE);
            String name = b != null && !b[3].isEmpty() ? " • " + b[3] : "";
            vfoB.setText((activeB ? "B▶ " : "B: ") + (b != null ? b[0] : "CH --") + name);
        }
        if (freqs != null) {
            StringBuilder sb = new StringBuilder();
            sb.append("RX A▶").append(mhz(a, 1));
            if (dual) sb.append("  B:").append(mhz(b, 1));
            sb.append("  TX A▶").append(mhz(a, 2));
            if (dual) sb.append("  B:").append(mhz(b, 2));
            sb.append("  BAT ").append(textOf(srcBattery, "--"));
            freqs.setText(sb.toString());
        }
        if (device != null) {
            device.setText(uv ? textOf(srcDevice, "UV-PRO") : "NO RADIO");
        }
        if (chipEnc != null) {
            boolean on = srcEncryption != null && srcEncryption.isChecked();
            setText(chipEnc, on ? "ENC ON" : "ENC OFF", on ? GREEN : 0xFFC9D3CC);
        }
        if (chipMode != null) {
            String mode;
            int color;
            if (transmitting()) {
                mode = "MODE TX";
                color = RED;
            } else if (rxSegments(textOf(srcRssi, "")) > 0) {
                mode = "MODE RX";
                color = GREEN;
            } else {
                mode = "MODE IDLE";
                color = 0xFFC9D3CC;
            }
            setText(chipMode, mode, color);
        }
        if (toggleTx != null) {
            boolean on = radioHost == null || !radioHost.isRadioSilent();
            setText(toggleTx, on ? "TX  ■ ON" : "TX  □ OFF", on ? GREEN : GREY);
        }
    }

    private boolean transmitting() {
        String footer = srcPtt != null ? srcPtt.getText().toString() : "";
        String big = srcConsoleTx != null ? srcConsoleTx.getText().toString() : "";
        return "TX".equals(footer.trim()) || big.contains("ON AIR");
    }

    private void refreshControl() {
        if (controlChannel == null) {
            return;
        }
        boolean uv = uvConnected();
        boolean activeB = radioHost != null && radioHost.activeIsB();
        String[] ch = uv && radioHost != null ? radioHost.vfo(activeB) : null;
        controlChannel.setText(ch != null ? ch[0] : "CH --");
        if (controlFreq != null) {
            String f = ch != null && !ch[1].isEmpty() ? ch[1] : "---.----";
            android.text.SpannableString sp = new android.text.SpannableString(f + " MHz");
            sp.setSpan(new android.text.style.RelativeSizeSpan(0.6f), f.length(), sp.length(), 0);
            sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFB4B9BE), f.length(),
                    sp.length(), 0);
            controlFreq.setText(sp);
        }
        if (controlName != null) {
            controlName.setText(ch == null ? "" : (activeB ? "VFO-B" : "VFO-A")
                    + (ch[3].isEmpty() ? "" : " · " + ch[3]));
        }
        if (controlLink != null) {
            int radios = RelayMesh.get().core().getNodes().size() + (uv ? 1 : 0);
            String lead = radios + (radios == 1 ? " RADIO  " : " RADIOS  ");
            String state = uv ? "● LINKED" : "● OFFLINE";
            android.text.SpannableString sp = new android.text.SpannableString(lead + state);
            sp.setSpan(new android.text.style.ForegroundColorSpan(uv ? LIME : RED),
                    lead.length(), sp.length(), 0);
            controlLink.setText(sp);
        }
        if (rxBar != null) {
            int lit = rxSegments(textOf(srcRssi, ""));
            for (int i = 0; i < rxBar.getChildCount(); i++) {
                rxBar.getChildAt(i).setBackgroundColor(i < lit ? SEG_ON : SEG_OFF);
            }
        }
    }

    /** "7 / 15" from the receive S-meter, scaled to the segment count. */
    private static int rxSegments(String rssi) {
        int slash = rssi.indexOf('/');
        if (slash <= 0) {
            return 0;
        }
        try {
            int level = Integer.parseInt(rssi.substring(0, slash).trim());
            int max = Integer.parseInt(rssi.substring(slash + 1).trim());
            if (max <= 0) {
                return 0;
            }
            return Math.max(0, Math.min(RX_SEGMENTS,
                    Math.round(level * (float) RX_SEGMENTS / max)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- radios list

    private void refreshStations() {
        if (stationList == null) {
            return;
        }
        List<RelayMeshCore.NodeInfo> nodes = new ArrayList<>(RelayMesh.get().core().getNodes());
        Collections.sort(nodes, (a, b) -> Long.compare(b.lastHeardMs, a.lastHeardMs));
        if (stationEmpty != null) {
            stationEmpty.setVisibility(nodes.isEmpty() ? View.VISIBLE : View.GONE);
        }
        Context ctx = stationList.getContext();
        long now = System.currentTimeMillis();
        String freq = currentRxFreq();
        GeoPoint self = selfPoint();
        int rows = Math.min(nodes.size(), MAX_STATIONS);
        while (stationList.getChildCount() > rows) {
            stationList.removeViewAt(stationList.getChildCount() - 1);
        }
        for (int i = 0; i < rows; i++) {
            View row = i < stationList.getChildCount() ? stationList.getChildAt(i) : null;
            if (row == null) {
                row = buildStationRow(ctx);
                stationList.addView(row);
            }
            fillStationRow(row, nodes.get(i), now, freq, self);
        }
    }

    private String currentRxFreq() {
        if (radioHost == null || !uvConnected()) {
            return "N/A";
        }
        String[] a = radioHost.vfo(radioHost.activeIsB());
        return a != null && !a[1].isEmpty() ? a[1] : "N/A";
    }

    private View buildStationRow(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(ctx, 8);
        row.setPadding(dp(ctx, 4), pad, dp(ctx, 4), pad);

        TextView dot = new TextView(ctx);
        dot.setText("●");
        dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        dot.setPadding(0, 0, dp(ctx, 10), 0);
        row.addView(dot);

        LinearLayout text = new LinearLayout(ctx);
        text.setOrientation(LinearLayout.VERTICAL);
        row.addView(text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView call = new TextView(ctx);
        call.setTextColor(TEXT);
        call.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        call.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        call.setSingleLine(true);
        text.addView(call);

        TextView detail = new TextView(ctx);
        detail.setTextColor(GREY);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        detail.setSingleLine(true);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(detail);

        TextView status = new TextView(ctx);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        status.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        status.setPadding(dp(ctx, 8), 0, 0, 0);
        row.addView(status);

        View divider = new View(ctx);
        divider.setBackgroundColor(0xFF1F2621);
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(row);
        wrap.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1)));
        return wrap;
    }

    private void fillStationRow(View wrapView, RelayMeshCore.NodeInfo n, long now,
                                String freq, GeoPoint self) {
        LinearLayout row = (LinearLayout) ((LinearLayout) wrapView).getChildAt(0);
        TextView dot = (TextView) row.getChildAt(0);
        LinearLayout text = (LinearLayout) row.getChildAt(1);
        TextView call = (TextView) text.getChildAt(0);
        TextView detail = (TextView) text.getChildAt(1);
        TextView status = (TextView) row.getChildAt(2);

        long age = Math.max(0, now - n.lastHeardMs);
        boolean active = age < ACTIVE_MS;
        dot.setTextColor(active ? 0xFF7FD3E0 : age < STALE_MS ? AMBER : GREY);
        call.setText(n.callsign);
        StringBuilder sb = new StringBuilder();
        sb.append("Last seen: ").append(ago(age))
                .append(" | Dist: ").append(distanceTo(n.callsign, self))
                .append(" | Freq: ").append(freq);
        if (n.hops > 0) {
            sb.append(" | ").append(n.hops).append(n.hops == 1 ? " hop" : " hops");
            if (n.via != null && !n.via.isEmpty()) {
                sb.append(" via ").append(n.via);
            }
        }
        detail.setText(sb.toString());
        if (active) {
            setText(status, n.hops > 0 ? "ACTIVE (RELAY)" : "ACTIVE (RF)", GREEN);
        } else {
            setText(status, "Disconnected", RED);
        }
    }

    private static GeoPoint selfPoint() {
        try {
            MapView mv = MapView.getMapView();
            if (mv != null && mv.getSelfMarker() != null) {
                GeoPoint gp = mv.getSelfMarker().getPoint();
                if (gp != null && gp.isValid()
                        && !(gp.getLatitude() == 0 && gp.getLongitude() == 0)) {
                    return gp;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    /** Distance to the station's map marker, found by callsign; "N/A" when unknown. */
    private static String distanceTo(String callsign, GeoPoint self) {
        if (self == null || callsign == null) {
            return "N/A";
        }
        try {
            MapView mv = MapView.getMapView();
            MapItem item = mv.getRootGroup().deepFindItem("callsign", callsign);
            if (!(item instanceof PointMapItem)) {
                return "N/A";
            }
            GeoPoint gp = ((PointMapItem) item).getPoint();
            if (gp == null || !gp.isValid()) {
                return "N/A";
            }
            double m = self.distanceTo(gp);
            return m >= 1000 ? String.format(Locale.US, "%.1fkm", m / 1000.0)
                    : String.format(Locale.US, "%.0fm", m);
        } catch (RuntimeException e) {
            return "N/A";
        }
    }

    // ---------------------------------------------------------------- broadcast

    /** Posts to All Chat Rooms through ATAK chat, so ChatBridge routes it like any GeoChat. */
    private void sendBroadcast() {
        if (broadcastText == null) {
            return;
        }
        String message = broadcastText.getText().toString().trim();
        Context ctx = broadcastText.getContext();
        if (message.isEmpty()) {
            Toast.makeText(ctx, "Type a message first.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            IndividualContact all = ChatManagerMapComponent.getChatBroadcastContact();
            ChatManagerMapComponent chat = ChatManagerMapComponent.getInstance();
            if (all == null || chat == null) {
                Toast.makeText(ctx, "ATAK chat is not ready.", Toast.LENGTH_SHORT).show();
                return;
            }
            List<Contact> dests = new ArrayList<>();
            dests.add(all);
            chat.sendMessage(message, dests);
            broadcastText.setText("");
            log("Broadcast to All Chat Rooms: " + message);
        } catch (RuntimeException e) {
            Toast.makeText(ctx, "Broadcast failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            log("Broadcast failed: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static CompoundButton compound(View v) {
        return v instanceof CompoundButton ? (CompoundButton) v : null;
    }

    private static String mhz(String[] vfo, int index) {
        return vfo != null && !vfo[index].isEmpty() ? vfo[index] : "---.----";
    }

    private static boolean isShown(View section) {
        return section != null && section.getVisibility() == View.VISIBLE;
    }

    private static boolean isConnectedText(TextView status) {
        return status != null && status.getText() != null
                && status.getText().toString().trim().startsWith("Connected");
    }

    private static String textOf(TextView v, String fallback) {
        if (v == null || v.getText() == null) {
            return fallback;
        }
        String s = v.getText().toString().replace('\n', ' ').trim();
        return s.isEmpty() || "—".equals(s) ? fallback : s;
    }

    private static void setText(TextView v, String text, int color) {
        if (v == null) {
            return;
        }
        v.setText(text);
        v.setTextColor(color);
    }

    private static String ago(long ms) {
        long s = ms / 1000;
        if (s < 60) {
            return s + " seconds ago";
        }
        long m = s / 60;
        if (m < 60) {
            return m + (m == 1 ? " minute ago" : " minutes ago");
        }
        long h = m / 60;
        return h + (h == 1 ? " hour ago" : " hours ago");
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    private void log(String m) {
        if (logSink != null) {
            try {
                logSink.log(m);
            } catch (Exception ignored) {
            }
        }
    }
}
