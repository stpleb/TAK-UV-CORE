package com.uvpro.plugin.relay;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.util.Log;

import com.uvpro.plugin.bluetooth.BtConnectionManager;

import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Android wiring for {@link RelayMeshCore}: preferences, a scheduler thread, and the UV-PRO
 * {@link BtConnectionManager} used to transmit relayed frames.
 *
 * <p>Only the UV-PRO Bluetooth Classic link uses this. MeshCore already has its own mesh.</p>
 */
public final class RelayMesh {

    private static final String TAG = "UVPro.RelayMesh";

    public static final String PREF_ENABLED = "uvpro_relay_mesh_enabled";
    public static final String PREF_MAX_HOPS = "uvpro_relay_mesh_max_hops";
    public static final String PREF_RELAY_UNTAGGED = "uvpro_relay_mesh_relay_untagged";
    public static final String PREF_MIN_DELAY_MS = "uvpro_relay_mesh_min_delay_ms";
    public static final String PREF_MAX_DELAY_MS = "uvpro_relay_mesh_max_delay_ms";

    public static final int DEFAULT_MAX_HOPS = 2;
    public static final long DEFAULT_MIN_DELAY_MS = 400;
    public static final long DEFAULT_MAX_DELAY_MS = 2500;

    public interface EventListener {
        void onRelayEvent(String message);
    }

    private static volatile RelayMesh instance;

    private final ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "UVPro-RelayMesh");
                t.setDaemon(true);
                return t;
            });
    private final CopyOnWriteArrayList<EventListener> listeners = new CopyOnWriteArrayList<>();
    private final RelayMeshCore core;
    private volatile BtConnectionManager transport;

    private RelayMesh() {
        core = new RelayMeshCore(
                this::transmit,
                (task, delayMs) -> {
                    final ScheduledFuture<?> f =
                            executor.schedule(task, delayMs, TimeUnit.MILLISECONDS);
                    return () -> f.cancel(false);
                },
                System::currentTimeMillis,
                this::onCoreLog,
                new Random());
    }

    public static RelayMesh get() {
        RelayMesh local = instance;
        if (local == null) {
            synchronized (RelayMesh.class) {
                local = instance;
                if (local == null) {
                    local = new RelayMesh();
                    instance = local;
                }
            }
        }
        return local;
    }

    public RelayMeshCore core() {
        return core;
    }

    /** Called by the UV-PRO {@link BtConnectionManager} when it is created. */
    public void attachTransport(BtConnectionManager manager) {
        this.transport = manager;
    }

    public void detachTransport(BtConnectionManager manager) {
        if (this.transport == manager) {
            this.transport = null;
        }
    }

    /** Load settings from ATAK's default shared preferences. */
    public void loadPreferences(Context context) {
        if (context == null) {
            return;
        }
        try {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            core.setMaxHops(prefs.getInt(PREF_MAX_HOPS, DEFAULT_MAX_HOPS));
            core.setRelayUntagged(prefs.getBoolean(PREF_RELAY_UNTAGGED, false));
            core.setDelayRangeMs(prefs.getLong(PREF_MIN_DELAY_MS, DEFAULT_MIN_DELAY_MS),
                    prefs.getLong(PREF_MAX_DELAY_MS, DEFAULT_MAX_DELAY_MS));
            core.setEnabled(prefs.getBoolean(PREF_ENABLED, false));
            if (core.getOwnCallsign() == null) {
                bootstrapOwnCallsign();
            }
        } catch (Exception e) {
            Log.w(TAG, "loadPreferences failed: " + e.getMessage());
        }
    }

    /**
     * Until this station transmits, take its callsign the way UV-CORE frames carry it (the
     * ATAK callsign, upper case, first six characters) so relaying works from the start.
     */
    private void bootstrapOwnCallsign() {
        try {
            com.atakmap.android.maps.MapView mv = com.atakmap.android.maps.MapView.getMapView();
            if (mv == null || mv.getSelfMarker() == null) {
                return;
            }
            String cs = mv.getSelfMarker().getMetaString("callsign", null);
            if (cs == null || cs.trim().isEmpty() || "UNKNOWN".equalsIgnoreCase(cs.trim())) {
                return;
            }
            String wire = (cs.toUpperCase(java.util.Locale.US) + "      ").substring(0, 6)
                    .replace(" ", "");
            if (!wire.isEmpty()) {
                core.setOwnCallsign(wire, 0);
            }
        } catch (Exception e) {
            Log.w(TAG, "bootstrapOwnCallsign failed: " + e.getMessage());
        }
    }

    /** Persist and apply settings. */
    public void savePreferences(Context context, boolean enabled, int maxHops,
                                boolean relayUntagged, long minDelayMs, long maxDelayMs) {
        core.setMaxHops(maxHops);
        core.setRelayUntagged(relayUntagged);
        core.setDelayRangeMs(minDelayMs, maxDelayMs);
        core.setEnabled(enabled);
        if (context == null) {
            return;
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean(PREF_ENABLED, enabled)
                .putInt(PREF_MAX_HOPS, core.getMaxHops())
                .putBoolean(PREF_RELAY_UNTAGGED, relayUntagged)
                .putLong(PREF_MIN_DELAY_MS, minDelayMs)
                .putLong(PREF_MAX_DELAY_MS, maxDelayMs)
                .apply();
        notifyListeners("Relay mesh " + (enabled ? "ON, " + core.getMaxHops() + " hops" : "OFF"));
    }

    public byte[] prepareOutgoing(byte[] ax25Frame) {
        try {
            return core.prepareOutgoing(ax25Frame);
        } catch (RuntimeException e) {
            Log.w(TAG, "prepareOutgoing failed: " + e.getMessage());
            return ax25Frame;
        }
    }

    /** @return true when PacketRouter should handle the frame. */
    public boolean acceptInbound(byte[] ax25Frame) {
        try {
            return core.onInbound(ax25Frame) == RelayMeshCore.Verdict.PASS;
        } catch (RuntimeException e) {
            Log.w(TAG, "onInbound failed: " + e.getMessage());
            return true;
        }
    }

    public void addListener(EventListener l) {
        if (l != null) listeners.addIfAbsent(l);
    }

    public void removeListener(EventListener l) {
        listeners.remove(l);
    }

    private boolean transmit(byte[] frame) {
        BtConnectionManager t = transport;
        if (t == null || !t.isConnected()) {
            return false;
        }
        return t.sendRelayFrame(frame);
    }

    private void onCoreLog(String message) {
        Log.i(TAG, message);
        notifyListeners(message);
    }

    private void notifyListeners(String message) {
        for (EventListener l : listeners) {
            try {
                l.onRelayEvent(message);
            } catch (Exception ignored) {
            }
        }
    }
}
