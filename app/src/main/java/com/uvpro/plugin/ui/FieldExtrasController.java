package com.uvpro.plugin.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.PointMapItem;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.uvpro.plugin.bluetooth.BtConnectionManager;
import com.uvpro.plugin.radio.RemotePttController;
import com.uvpro.plugin.radio.UVProRadioControlManager;
import com.uvpro.plugin.relay.RelayMesh;
import com.uvpro.plugin.relay.RelayMeshDialog;
import com.uvpro.plugin.repeater.RepeaterDirectoryDialog;
import com.uvpro.plugin.repeater.RepeaterRecord;

import java.io.File;
import java.util.Locale;

/**
 * Wires the "Relay, Repeaters and Key-up" panel section: repeater directory, RF relay mesh
 * and hold-to-talk. Kept out of {@code UVProDropDownReceiver} so the additions stay in a few
 * small files.
 */
public final class FieldExtrasController {

    /** Hands a chosen repeater to the panel's existing load-to-channel flow. */
    public interface RepeaterSink {
        void loadRepeater(UVProRadioControlManager.RepeaterSpec spec);
    }

    public interface LogSink {
        void log(String message);
    }

    /** Resolves a plugin view id by resource name. */
    public interface IdLookup {
        int id(String name);
    }

    private final MapView mapView;
    private final BtConnectionManager btManager;
    private final RepeaterSink repeaterSink;
    private final LogSink logSink;
    private final File importFolder;

    private UVProRadioControlManager control;
    private RemotePttController ptt;
    private Button btnDirectory;
    private Button btnRelay;
    private Button btnPtt;
    private TextView pttStatus;
    private final RelayMesh.EventListener relayListener;

    public FieldExtrasController(MapView mapView, BtConnectionManager btManager,
                                 File importFolder, RepeaterSink repeaterSink, LogSink logSink) {
        this.mapView = mapView;
        this.btManager = btManager;
        this.importFolder = importFolder;
        this.repeaterSink = repeaterSink;
        this.logSink = logSink;
        this.relayListener = msg -> mapView.post(() -> {
            log("Relay: " + msg);
            updateRelayButton();
        });
        RelayMesh.get().addListener(relayListener);
    }

    public void setRadioControlManager(UVProRadioControlManager control) {
        if (ptt != null) {
            ptt.shutdown();
            ptt = null;
        }
        this.control = control;
        if (control != null) {
            ptt = new RemotePttController(btManager, control);
            ptt.setMaxKeySeconds(android.preference.PreferenceManager
                    .getDefaultSharedPreferences(mapView.getContext())
                    .getInt(RemotePttController.PREF_MAX_KEY_SECONDS,
                            RemotePttController.DEFAULT_MAX_KEY_SECONDS));
            ptt.setListener(this::onPttState);
        }
    }

    /** Find and wire the section's views. {@code idLookup} resolves plugin view ids by name. */
    @SuppressLint("ClickableViewAccessibility")
    public void bind(View root, IdLookup idLookup) {
        btnDirectory = root.findViewById(idLookup.id("btn_repeater_directory"));
        btnRelay = root.findViewById(idLookup.id("btn_relay_mesh"));
        btnPtt = root.findViewById(idLookup.id("btn_remote_ptt"));
        pttStatus = root.findViewById(idLookup.id("text_remote_ptt_status"));

        if (btnDirectory != null) {
            btnDirectory.setOnClickListener(v -> openDirectory());
        }
        if (btnRelay != null) {
            btnRelay.setOnClickListener(v -> RelayMeshDialog.show(mapView.getContext()));
            updateRelayButton();
        }
        if (btnPtt != null) {
            btnPtt.setOnTouchListener((v, ev) -> {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setPressed(true);
                        if (ptt == null) {
                            toast("Connect the UV-PRO first.");
                        } else {
                            ptt.press();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        if (ptt != null) {
                            ptt.release();
                        }
                        return true;
                    default:
                        return true;
                }
            });
        }
    }

    /** Panel closed or radio disconnected: never leave the radio keyed. */
    public void releasePtt() {
        if (ptt != null) {
            ptt.forceRelease();
        }
    }

    public void dispose() {
        RelayMesh.get().removeListener(relayListener);
        if (ptt != null) {
            ptt.shutdown();
            ptt = null;
        }
    }

    public void updateRelayButton() {
        if (btnRelay == null) return;
        boolean on = RelayMesh.get().core().isEnabled();
        btnRelay.setText(on ? "Relay Mesh: ON (" + RelayMesh.get().core().getMaxHops() + ")"
                : "Relay Mesh: OFF");
        btnRelay.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                on ? 0xFF2E7D32 : 0xFF455A64));
    }

    private void openDirectory() {
        Context ctx = mapView.getContext();
        new RepeaterDirectoryDialog(ctx, new RepeaterDirectoryDialog.Callbacks() {
            @Override
            public void onRepeaterChosen(RepeaterRecord r) {
                UVProRadioControlManager.RepeaterSpec spec =
                        new UVProRadioControlManager.RepeaterSpec(
                                r.channelName(), r.outputMHz, r.inputMHz,
                                UVProRadioControlManager.parseToneForSpec(r.uplinkTone),
                                UVProRadioControlManager.parseToneForSpec(r.downlinkTone),
                                r.sourceId);
                log(String.format(Locale.US, "Directory: selected %s", spec.summary()));
                repeaterSink.loadRepeater(spec);
            }

            @Override
            public double[] currentPosition() {
                try {
                    if (mapView.getSelfMarker() instanceof PointMapItem) {
                        GeoPoint gp = ((PointMapItem) mapView.getSelfMarker()).getPoint();
                        if (gp != null && gp.isValid()
                                && !(gp.getLatitude() == 0 && gp.getLongitude() == 0)) {
                            return new double[]{gp.getLatitude(), gp.getLongitude()};
                        }
                    }
                    GeoPoint c = mapView.getCenterPoint().get();
                    if (c != null && c.isValid()) {
                        return new double[]{c.getLatitude(), c.getLongitude()};
                    }
                } catch (Exception ignored) {
                }
                return null;
            }

            @Override
            public File importFolder() {
                return importFolder;
            }
        }).show();
    }

    private void onPttState(RemotePttController.State state, String message) {
        if (btnPtt != null) {
            switch (state) {
                case KEYED:
                    btnPtt.setText("TRANSMITTING");
                    btnPtt.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                            0xFFC62828));
                    break;
                case KEYING:
                case UNKEYING:
                    btnPtt.setText("...");
                    btnPtt.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                            0xFFF9A825));
                    break;
                default:
                    btnPtt.setText("HOLD TO TALK");
                    btnPtt.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                            0xFF37474F));
            }
        }
        if (pttStatus != null) {
            pttStatus.setText(message);
        }
        if (state != RemotePttController.State.KEYED
                && state != RemotePttController.State.KEYING
                && state != RemotePttController.State.UNKEYING) {
            log("Key-up: " + message);
        }
    }

    private void log(String m) {
        if (logSink != null) {
            try {
                logSink.log(m);
            } catch (Exception ignored) {
            }
        }
    }

    private void toast(String m) {
        Toast.makeText(mapView.getContext(), m, Toast.LENGTH_SHORT).show();
    }
}
