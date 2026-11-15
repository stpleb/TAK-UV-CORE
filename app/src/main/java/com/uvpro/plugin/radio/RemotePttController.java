package com.uvpro.plugin.radio;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.uvpro.plugin.bluetooth.BtConnectionManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hold-to-talk key-up of the UV-PRO from ATAK.
 *
 * <p>Uses the radio's "main PTT" programmable function over the Bluetooth control link. The
 * radio transmits with its own microphone (or a paired Bluetooth mic); this does not stream
 * phone audio. Every key and unkey is confirmed by reading the radio's transmit flag, and a
 * safety timer always unkeys after a maximum time, so a lost touch event or a dropped
 * Bluetooth packet cannot leave the radio transmitting.</p>
 *
 * <p>Firmware behaviour of the remote PTT effect is not documented. The controller handles
 * both toggle behaviour (press keys, press again unkeys) and momentary behaviour (radio drops
 * TX by itself) and reports which one it saw.</p>
 */
public final class RemotePttController {

    private static final String TAG = "UVPro.RemotePtt";
    private static final long CONFIRM_TIMEOUT_MS = 1500;
    private static final long POLL_MS = 150;

    public static final String PREF_MAX_KEY_SECONDS = "uvpro_remote_ptt_max_key_seconds";
    public static final int DEFAULT_MAX_KEY_SECONDS = 30;

    public enum State { IDLE, KEYING, KEYED, UNKEYING }

    public interface Listener {
        /** Called on the main thread. */
        void onPttState(State state, String message);
    }

    private final BtConnectionManager btManager;
    private final UVProRadioControlManager control;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "UVPro-RemotePtt");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable safetyUnkey = this::onSafetyTimeout;

    private volatile Listener listener;
    private volatile State state = State.IDLE;
    private volatile boolean releaseRequested;
    private volatile int maxKeySeconds = DEFAULT_MAX_KEY_SECONDS;

    public RemotePttController(BtConnectionManager btManager, UVProRadioControlManager control) {
        this.btManager = btManager;
        this.control = control;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setMaxKeySeconds(int seconds) {
        this.maxKeySeconds = Math.max(5, Math.min(180, seconds));
    }

    public State getState() {
        return state;
    }

    /** Finger down on the PTT button. */
    public void press() {
        releaseRequested = false;
        if (state != State.IDLE) {
            return;
        }
        if (btManager == null || control == null || !btManager.isConnected()) {
            notifyState(State.IDLE, "Connect the UV-PRO first.");
            return;
        }
        if (btManager.isRadioSilenceEnabled()) {
            notifyState(State.IDLE, "Radio Silence is on. Key-up blocked.");
            return;
        }
        state = State.KEYING;
        notifyState(State.KEYING, "Keying...");
        worker.execute(this::doKey);
    }

    /** Finger up (or the touch was cancelled). */
    public void release() {
        releaseRequested = true;
        if (state == State.KEYED) {
            state = State.UNKEYING;
            notifyState(State.UNKEYING, "Unkeying...");
            worker.execute(() -> doUnkey("released"));
        }
        // When still KEYING, doKey() sees releaseRequested and unkeys right after.
    }

    /** Unkey immediately, for example when the panel closes or the radio disconnects. */
    public void forceRelease() {
        releaseRequested = true;
        if (state == State.KEYED || state == State.KEYING) {
            worker.execute(() -> doUnkey("stopped"));
        }
    }

    private void doKey() {
        Boolean before = control.readIsTransmitting();
        if (Boolean.TRUE.equals(before)) {
            state = State.IDLE;
            notifyState(State.IDLE, "Radio is already transmitting. Not keying.");
            return;
        }
        int status = control.triggerMainPttEffect();
        if (status != 0) {
            state = State.IDLE;
            notifyState(State.IDLE, status < 0
                    ? "No reply from radio to key-up command."
                    : String.format(java.util.Locale.US,
                    "Radio refused key-up (status 0x%02X). Firmware may not support it.", status));
            return;
        }
        boolean keyed = waitForTx(true);
        if (!keyed) {
            state = State.IDLE;
            notifyState(State.IDLE, "Radio accepted the command but did not transmit. "
                    + "Check the channel allows TX.");
            return;
        }
        state = State.KEYED;
        main.postDelayed(safetyUnkey, maxKeySeconds * 1000L);
        notifyState(State.KEYED, "TRANSMITTING - talk into the radio");
        if (releaseRequested) {
            state = State.UNKEYING;
            doUnkey("released");
        }
    }

    private void doUnkey(String reason) {
        main.removeCallbacks(safetyUnkey);
        if (state == State.IDLE) {
            return; // already unkeyed (for example key-up failed, or doKey released it)
        }
        Boolean tx = control.readIsTransmitting();
        if (Boolean.FALSE.equals(tx)) {
            state = State.IDLE;
            notifyState(State.IDLE, "Radio had already stopped transmitting "
                    + "(momentary key-up on this firmware).");
            return;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            control.triggerMainPttEffect();
            if (waitForTx(false)) {
                state = State.IDLE;
                notifyState(State.IDLE, "Unkeyed (" + reason + ").");
                return;
            }
        }
        state = State.IDLE;
        Log.e(TAG, "Radio may still be transmitting after unkey attempts");
        notifyState(State.IDLE, "WARNING: radio may still be transmitting. "
                + "Press PTT on the radio to stop.");
    }

    private void onSafetyTimeout() {
        if (state == State.KEYED) {
            state = State.UNKEYING;
            notifyState(State.UNKEYING, "Max key time reached. Unkeying...");
            worker.execute(() -> doUnkey("timeout after " + maxKeySeconds + " s"));
        }
    }

    /** Poll the transmit flag until it equals {@code wanted} or the confirm timeout passes. */
    private boolean waitForTx(boolean wanted) {
        long deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Boolean tx = control.readIsTransmitting();
            if (tx != null && tx == wanted) {
                return true;
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private void notifyState(final State s, final String message) {
        Log.i(TAG, s + ": " + message);
        final Listener l = listener;
        if (l != null) {
            main.post(() -> l.onPttState(s, message));
        }
    }

    public void shutdown() {
        forceRelease();
        worker.shutdown();
    }
}
