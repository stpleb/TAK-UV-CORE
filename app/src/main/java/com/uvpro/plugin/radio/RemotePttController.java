package com.uvpro.plugin.radio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.uvpro.plugin.audio.RadioAudioFramer;
import com.uvpro.plugin.audio.SbcMonoEncoder;
import com.uvpro.plugin.audio.VoiceLevel;
import com.uvpro.plugin.bluetooth.BtConnectionManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hold to talk: sends the phone's microphone to the UV-PRO, which transmits while audio
 * arrives.
 *
 * <p>The radio has no working "key up" command (DO_PROG_FUNC with Main PTT is refused or does
 * nothing). It keys when SBC audio arrives on its second Bluetooth channel, so this opens that
 * channel on press and closes it on release. The microphone is open only while held.</p>
 *
 * <p>Transmission stops on release, at the maximum key time, when Radio Silence is turned on,
 * when the radio disconnects, on any error, and when the panel closes. If a stop does not
 * finish in time, a watchdog closes the audio channel, which ends the audio.</p>
 */
public final class RemotePttController {

    private static final String TAG = "UVPro.RemotePtt";
    /** The radio's audio service ("BS AOC"). */
    private static final UUID AUDIO_UUID =
            UUID.fromString("39144315-32FA-40DB-85ED-FBFEBA2D86E6");
    /** How long the radio gets to start transmitting once audio is flowing. */
    private static final long CONFIRM_TX_MS = 3000;
    private static final long CONFIRM_STOP_MS = 2500;
    private static final long POLL_MS = 150;
    private static final long STOP_WATCHDOG_MS = 1500;
    /** Silence sent first (96 ms), so small Bluetooth delays do not break the audio. */
    private static final int LEAD_PACKETS = 4;

    public static final String PREF_MAX_KEY_SECONDS = "uvpro_remote_ptt_max_key_seconds";
    public static final int DEFAULT_MAX_KEY_SECONDS = 30;

    public enum State { IDLE, KEYING, KEYED, UNKEYING }

    public interface Listener {
        /** Called on the main thread. */
        void onPttState(State state, String message);
    }

    /** One press of the button. */
    private static final class Session {
        volatile String stopReason;
        volatile BluetoothSocket socket;
        volatile boolean finished;

        /** First reason wins. */
        synchronized void stop(String reason) {
            if (stopReason == null) {
                stopReason = reason;
            }
        }

        boolean stopping() {
            return stopReason != null;
        }

        void closeSocket() {
            BluetoothSocket s = socket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private final Context context;
    private final BtConnectionManager btManager;
    private final UVProRadioControlManager control;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "UVPro-RemotePtt");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile Listener listener;
    private volatile State state = State.IDLE;
    private volatile Session session;
    private volatile int maxKeySeconds = DEFAULT_MAX_KEY_SECONDS;

    public RemotePttController(Context context, BtConnectionManager btManager,
                               UVProRadioControlManager control) {
        this.context = context;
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

    /** Finger down on the PTT button. Main thread. */
    public void press() {
        if (session != null) {
            return;
        }
        BluetoothDevice device = btManager == null || control == null
                ? null : btManager.getConnectedDevice();
        if (device == null) {
            setState(State.IDLE, "Connect the UV-PRO first.");
            return;
        }
        if (btManager.isRadioSilenceEnabled()) {
            setState(State.IDLE, "Radio Silence is on. Key-up blocked.");
            return;
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            setState(State.IDLE, "Allow the microphone for ATAK in Android settings.");
            return;
        }
        final Session s = new Session();
        session = s;
        setState(State.KEYING, "Opening audio to the radio...");
        // Backstop for the time limit in the audio loop, should that thread be stuck.
        main.postDelayed(() -> stop(s, "time limit " + maxKeySeconds + " s"),
                maxKeySeconds * 1000L + 1000L);
        worker.execute(() -> run(s, device));
    }

    /** Finger up (or the touch was cancelled). */
    public void release() {
        stop(session, "released");
    }

    /** Stop now, for example when the panel closes or the radio disconnects. */
    public void forceRelease() {
        stop(session, "stopped");
    }

    private void stop(final Session s, String reason) {
        if (s == null || s.finished) {
            return;
        }
        s.stop(reason);
        main.postDelayed(() -> {
            if (!s.finished) {
                Log.w(TAG, "Stop is taking too long; closing the audio channel");
                s.closeSocket();
            }
        }, STOP_WATCHDOG_MS);
    }

    // ------------------------------------------------------------------ worker thread

    private void run(Session s, BluetoothDevice device) {
        AudioRecord mic = null;
        boolean sentAudio = false;
        String result;
        try {
            if (Boolean.TRUE.equals(control.readIsTransmitting())) {
                throw new IOException("Radio is already transmitting. Not keying.");
            }
            if (!s.stopping()) {
                connect(s, device);
            }
            if (!s.stopping()) {
                mic = openMic();
            }
            if (!s.stopping()) {
                sentAudio = true;
                talk(s, mic);
            }
            result = sentAudio ? "Stopped (" + s.stopReason + ")."
                    : "Released before the radio was ready. Hold until it says ON AIR.";
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Hold to talk failed", e);
            // Closing the socket is how the watchdog stops a stuck write; that is not a fault.
            result = s.stopping() && sentAudio ? "Stopped (" + s.stopReason + ")."
                    : e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
            s.stop("ended");
            closeMic(mic);
        }
        if (sentAudio) {
            setState(State.UNKEYING, "Stopping...");
            // Ask the radio to stop, then close the channel whatever happened.
            sendQuietly(s, RadioAudioFramer.endPacket());
            Boolean tx = waitForTx(false);
            s.closeSocket();
            if (Boolean.TRUE.equals(tx)) {
                tx = waitForTx(false);
            }
            if (Boolean.TRUE.equals(tx)) {
                Log.e(TAG, "Radio still reports transmit after the audio channel closed");
                result = "WARNING: radio may still be transmitting. Turn the radio off to stop.";
            } else if (tx == null && btManager.isConnected()) {
                result += " Could not confirm the radio stopped; check it.";
            }
        } else {
            s.closeSocket();
        }
        s.finished = true;
        session = null;
        setState(State.IDLE, result);
    }

    /** Opens the audio channel. Only the radio's audio service is tried, never other channels. */
    @SuppressLint("MissingPermission")
    private void connect(Session s, BluetoothDevice device) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 2 && !s.stopping(); attempt++) {
            BluetoothSocket socket = attempt == 0
                    ? device.createInsecureRfcommSocketToServiceRecord(AUDIO_UUID)
                    : device.createRfcommSocketToServiceRecord(AUDIO_UUID);
            s.socket = socket;
            try {
                socket.connect();
                Log.i(TAG, "Audio channel open (" + (attempt == 0 ? "insecure" : "secure") + ")");
                drain(socket);
                return;
            } catch (IOException e) {
                last = e;
                s.closeSocket();
            }
        }
        if (last != null && !s.stopping()) {
            throw new IOException("Could not open audio to the radio. Close other radio apps "
                    + "and try again.", last);
        }
    }

    /** The radio also sends received audio here. Discard it so the link cannot fill up. */
    private static void drain(BluetoothSocket socket) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[2048];
            try {
                InputStream in = socket.getInputStream();
                while (in.read(buf) >= 0) {
                    // discard
                }
            } catch (IOException ignored) {
                // closed
            }
        }, "UVPro-AudioDrain");
        t.setDaemon(true);
        t.start();
    }

    @SuppressLint("MissingPermission")
    private static AudioRecord openMic() throws IOException {
        int min = AudioRecord.getMinBufferSize(SbcMonoEncoder.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            throw new IOException("This phone cannot record at 32 kHz.");
        }
        // VOICE_RECOGNITION has no automatic boost, so close speech does not clip in the phone.
        // VoiceLevel sets the level instead.
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SbcMonoEncoder.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                Math.max(min, RadioAudioFramer.SAMPLES_PER_PACKET * 2 * 8));
        if (mic.getState() == AudioRecord.STATE_INITIALIZED) {
            mic.startRecording();
            if (mic.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                return mic;
            }
        }
        mic.release();
        throw new IOException("Microphone is not available. Another app may be using it.");
    }

    private static void closeMic(AudioRecord mic) {
        if (mic == null) {
            return;
        }
        try {
            mic.stop();
        } catch (IllegalStateException ignored) {
        }
        mic.release();
    }

    private void talk(Session s, AudioRecord mic) throws IOException {
        SbcMonoEncoder encoder = new SbcMonoEncoder();
        short[] pcm = new short[RadioAudioFramer.SAMPLES_PER_PACKET];
        OutputStream out = s.socket.getOutputStream();
        long deadline = SystemClock.elapsedRealtime() + maxKeySeconds * 1000L;
        int packets = 0;
        int micPeak = 0;
        int sentPeak = 0;
        VoiceLevel level = new VoiceLevel();
        Thread confirm = new Thread(() -> confirmTx(s), "UVPro-ConfirmTx");
        confirm.setDaemon(true);
        while (!s.stopping()) {
            if (packets >= LEAD_PACKETS) {
                int have = 0;
                while (have < pcm.length && !s.stopping()) {
                    int n = mic.read(pcm, have, pcm.length - have);
                    if (n <= 0) {
                        throw new IOException("Microphone stopped (" + n + ").");
                    }
                    have += n;
                }
            }
            if (btManager.isRadioSilenceEnabled()) {
                s.stop("Radio Silence");
            } else if (!btManager.isConnected()) {
                s.stop("radio disconnected");
            } else if (SystemClock.elapsedRealtime() >= deadline) {
                s.stop("time limit " + maxKeySeconds + " s");
            }
            if (s.stopping()) {
                break;
            }
            micPeak = Math.max(micPeak, VoiceLevel.peak(pcm));
            level.process(pcm);
            sentPeak = Math.max(sentPeak, VoiceLevel.peak(pcm));
            out.write(RadioAudioFramer.audioPacket(encoder, pcm));
            if (packets++ == 0) {
                confirm.start();
            }
        }
        Log.i(TAG, "Sent " + packets * 24 + " ms of audio, mic peak " + micPeak
                + ", sent peak " + sentPeak + " of 32767");
    }

    /** Runs beside the audio loop: shows ON AIR once the radio says so, or gives up. */
    private void confirmTx(Session s) {
        long until = SystemClock.elapsedRealtime() + CONFIRM_TX_MS;
        while (!s.stopping() && SystemClock.elapsedRealtime() < until) {
            if (Boolean.TRUE.equals(control.readIsTransmitting())) {
                synchronized (s) {
                    if (!s.stopping()) {
                        setState(State.KEYED, "ON AIR - talk into the phone");
                    }
                }
                return;
            }
            SystemClock.sleep(POLL_MS);
        }
        stop(s, "the radio did not transmit; check the channel allows TX");
    }

    private void sendQuietly(Session s, byte[] packet) {
        try {
            s.socket.getOutputStream().write(packet);
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "End marker not sent: " + e.getMessage());
        }
    }

    /**
     * Polls the radio's transmit flag until it equals {@code wanted}.
     *
     * @return the last value read, or null when the radio never answered.
     */
    private Boolean waitForTx(boolean wanted) {
        long until = SystemClock.elapsedRealtime() + CONFIRM_STOP_MS;
        Boolean tx = null;
        while (SystemClock.elapsedRealtime() < until && btManager.isConnected()) {
            Boolean now = control.readIsTransmitting();
            if (now != null) {
                tx = now;
                if (now == wanted) {
                    return tx;
                }
            }
            SystemClock.sleep(POLL_MS);
        }
        return tx;
    }

    private void setState(final State st, final String message) {
        state = st;
        Log.i(TAG, st + ": " + message);
        final Listener l = listener;
        if (l != null) {
            main.post(() -> l.onPttState(st, message));
        }
    }

    public void shutdown() {
        forceRelease();
        worker.shutdown();
    }
}
