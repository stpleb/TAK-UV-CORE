package com.uvpro.plugin.relay;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Multi-hop relay ("store and forward flood") for UV-CORE traffic on a single UV-PRO channel.
 *
 * <h3>How it works</h3>
 * <ul>
 *   <li>A station with relay on originates its {@code OPENRL} frames with one AX.25
 *       digipeater entry {@code RLY-n}, where n is the hop budget (the SSID field, 1..7).</li>
 *   <li>A relaying station that hears a frame it has not seen, with {@code RLY-n} and n &gt; 0,
 *       waits a random delay and re-transmits it with its own callsign added (H bit set) and
 *       the budget decreased: {@code ...,MYCALL*,RLY-(n-1)}.</li>
 *   <li>If, while waiting, it hears another station relay the same frame, it cancels its own
 *       copy (suppression). Nearby stations therefore do not all repeat the same packet.</li>
 *   <li>Every station drops relayed copies of frames it has already processed, and drops
 *       copies of its own frames that come back.</li>
 * </ul>
 *
 * <p>There are no routing tables to break: every frame floods within its hop budget, so when
 * a relay node drops out the next frame simply takes whatever relays are still on the air.
 * The node table records, per originator, how many hops away it was last heard and which
 * relay carried it, for display.</p>
 *
 * <h3>Compatibility</h3>
 * <p>Info, control and PID bytes are never changed, so encrypted payloads relay untouched and
 * a relay does not need the shared secret. Stock UV-CORE decoders skip digipeater fields, so
 * stations without this feature still decode relayed frames (they may see a duplicate).</p>
 *
 * <p>Pure Java so it can be unit tested off-device; Android wiring lives in {@link RelayMesh}.</p>
 */
public final class RelayMeshCore {

    public static final String PROTOCOL_DEST = "OPENRL";
    public static final String RELAY_ALIAS = "RLY";
    public static final int MAX_HOPS_LIMIT = 7;

    /** What the receive path should do with a frame after the mesh has seen it. */
    public enum Verdict {
        /** Hand the frame to PacketRouter as usual. */
        PASS,
        /** Duplicate or our own echo: do not route it again. */
        DROP
    }

    public interface Sender {
        /** Transmit an already-built AX.25 frame without further path processing. */
        boolean sendRelayFrame(byte[] ax25Frame);
    }

    public interface Scheduler {
        Cancellable schedule(Runnable task, long delayMs);
    }

    public interface Cancellable {
        void cancel();
    }

    public interface Clock {
        long nowMs();
    }

    public interface Logger {
        void log(String message);
    }

    /** One originator in the node table. */
    public static final class NodeInfo {
        public final String callsign;
        public final int hops;
        public final String via;
        public final long lastHeardMs;
        public final int framesHeard;

        NodeInfo(String callsign, int hops, String via, long lastHeardMs, int framesHeard) {
            this.callsign = callsign;
            this.hops = hops;
            this.via = via;
            this.lastHeardMs = lastHeardMs;
            this.framesHeard = framesHeard;
        }
    }

    /** Counters for the status display. */
    public static final class Stats {
        public int originatedTagged;
        public int relayed;
        public int suppressed;
        public int duplicatesDropped;
        public int ownEchoesDropped;
        public int relayFailed;
    }

    private static final class Pending {
        final String key;
        int heardRelays;
        Cancellable handle;

        Pending(String key) {
            this.key = key;
        }
    }

    private static final class MutableNode {
        String callsign;
        int hops;
        String via;
        long lastHeardMs;
        int framesHeard;
    }

    // --- configuration (changed from the UI thread, read on the BT read thread) ---
    private volatile boolean enabled;
    private volatile int maxHops = 2;
    private volatile boolean relayUntagged;
    private volatile long minDelayMs = 400;
    private volatile long maxDelayMs = 2500;
    private volatile int suppressThreshold = 1;
    private volatile long dedupeWindowMs = 120_000L;

    private final Sender sender;
    private final Scheduler scheduler;
    private final Clock clock;
    private final Logger logger;
    private final Random random;

    private final Map<String, Long> seen = new HashMap<>();
    private final Map<String, Pending> pending = new HashMap<>();
    private final Map<String, MutableNode> nodes = new HashMap<>();
    private final Stats stats = new Stats();
    private String ownCallsign; // label form, e.g. "N0CALL" or "N0CALL-7"
    private Ax25Path.Address ownAddress;

    public RelayMeshCore(Sender sender, Scheduler scheduler, Clock clock, Logger logger,
                         Random random) {
        this.sender = sender;
        this.scheduler = scheduler;
        this.clock = clock;
        this.logger = logger;
        this.random = random != null ? random : new Random();
    }

    // ------------------------------------------------------------------ configuration

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            cancelAllPending();
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setMaxHops(int hops) {
        this.maxHops = Math.max(1, Math.min(MAX_HOPS_LIMIT, hops));
    }

    public int getMaxHops() {
        return maxHops;
    }

    /** Relay frames from stations that did not tag a hop budget (stock UV-CORE nodes). */
    public void setRelayUntagged(boolean relayUntagged) {
        this.relayUntagged = relayUntagged;
    }

    public boolean isRelayUntagged() {
        return relayUntagged;
    }

    public void setDelayRangeMs(long min, long max) {
        long lo = Math.max(0, min);
        long hi = Math.max(lo, max);
        this.minDelayMs = lo;
        this.maxDelayMs = hi;
    }

    public void setSuppressThreshold(int n) {
        this.suppressThreshold = Math.max(1, n);
    }

    public void setDedupeWindowMs(long ms) {
        this.dedupeWindowMs = Math.max(5_000L, ms);
    }

    public synchronized void setOwnCallsign(String callsign, int ssid) {
        if (callsign == null || callsign.trim().isEmpty()) {
            return;
        }
        ownAddress = new Ax25Path.Address(callsign, ssid, true);
        this.ownCallsign = ownAddress.label();
    }

    public synchronized String getOwnCallsign() {
        return ownCallsign;
    }

    // ------------------------------------------------------------------ transmit path

    /**
     * Called for every frame this station originates on UV-PRO. Learns our callsign, records
     * the frame so its echoes are dropped, and (when relay is on) adds the {@code RLY-n} hop
     * budget. Frames that already carry a path, and non-UV-CORE frames, are returned unchanged.
     */
    public synchronized byte[] prepareOutgoing(byte[] frame) {
        Ax25Path p = Ax25Path.parse(frame);
        if (p == null || !PROTOCOL_DEST.equals(p.dest.callsign)) {
            return frame;
        }
        ownAddress = new Ax25Path.Address(p.src.callsign, p.src.ssid, true);
        ownCallsign = ownAddress.label();
        String key = contentKey(p);
        if (key != null) {
            seen.put(key, clock.nowMs());
        }
        if (!enabled || !p.digis.isEmpty()) {
            return frame;
        }
        List<Ax25Path.Address> path = new ArrayList<>(1);
        path.add(new Ax25Path.Address(RELAY_ALIAS, maxHops, false));
        byte[] tagged = p.withDigis(path);
        if (tagged == null) {
            return frame;
        }
        stats.originatedTagged++;
        return tagged;
    }

    // ------------------------------------------------------------------ receive path

    /** Called for every AX.25 frame received from the UV-PRO, before PacketRouter. */
    public synchronized Verdict onInbound(byte[] frame) {
        Ax25Path p = Ax25Path.parse(frame);
        if (p == null || !PROTOCOL_DEST.equals(p.dest.callsign)) {
            return Verdict.PASS;
        }
        long now = clock.nowMs();
        prune(now);

        String key = contentKey(p);
        if (key == null) {
            return Verdict.PASS;
        }
        boolean relayedCopy = p.repeatedCount() > 0;
        boolean fromSelf = ownCallsign != null && ownCallsign.equals(p.src.label());

        // Someone else relayed a frame we are waiting to relay: count it toward suppression.
        Pending waiting = pending.get(key);
        if (waiting != null && relayedCopy) {
            waiting.heardRelays++;
            if (waiting.heardRelays >= suppressThreshold) {
                if (waiting.handle != null) {
                    waiting.handle.cancel();
                }
                pending.remove(key);
                stats.suppressed++;
                log("relay suppressed for " + p.src.label() + " (heard " + p.lastTransmitter()
                        + " relay it)");
            }
        }

        if (fromSelf) {
            if (relayedCopy) {
                stats.ownEchoesDropped++;
                return Verdict.DROP;
            }
            return Verdict.PASS;
        }

        updateNode(p, now);

        Long firstSeen = seen.get(key);
        if (firstSeen != null && now - firstSeen <= dedupeWindowMs) {
            if (relayedCopy) {
                stats.duplicatesDropped++;
                return Verdict.DROP;
            }
            // An untagged original arriving again (for example UV-CORE's intentional
            // +3 s double send). Keep stock behaviour and let PacketRouter decide.
            return Verdict.PASS;
        }
        seen.put(key, now);

        if (enabled) {
            maybeScheduleRelay(p, key);
        }
        return Verdict.PASS;
    }

    private void maybeScheduleRelay(Ax25Path p, String key) {
        if (ownCallsign == null) {
            return; // we do not know our own callsign yet (nothing sent this session)
        }
        int budget;
        int aliasIndex = -1;
        for (int i = 0; i < p.digis.size(); i++) {
            Ax25Path.Address a = p.digis.get(i);
            if (RELAY_ALIAS.equals(a.callsign) && !a.highBit) {
                aliasIndex = i;
                break;
            }
        }
        if (aliasIndex >= 0) {
            budget = p.digis.get(aliasIndex).ssid;
        } else if (p.digis.isEmpty() && relayUntagged) {
            budget = maxHops;
        } else {
            return; // foreign path (APRS digis etc.) or no budget: leave it alone
        }
        budget = Math.min(budget, maxHops);
        if (budget <= 0) {
            return;
        }
        for (Ax25Path.Address a : p.digis) {
            if (ownCallsign.equals(a.label())) {
                return; // we already carried it
            }
        }

        List<Ax25Path.Address> newPath = new ArrayList<>();
        for (int i = 0; i < p.digis.size(); i++) {
            if (i == aliasIndex) {
                break;
            }
            Ax25Path.Address a = p.digis.get(i);
            if (a.highBit) {
                newPath.add(a); // keep the trace of earlier relays
            }
        }
        newPath.add(ownAddress);
        newPath.add(new Ax25Path.Address(RELAY_ALIAS, budget - 1, false));
        final byte[] out = p.withDigis(newPath);
        if (out == null) {
            return; // path full
        }

        long delay = minDelayMs;
        if (maxDelayMs > minDelayMs) {
            delay += (long) (random.nextDouble() * (maxDelayMs - minDelayMs));
        }
        final Pending job = new Pending(key);
        final String label = p.src.label();
        final int left = budget - 1;
        job.handle = scheduler.schedule(() -> fire(job, out, label, left), delay);
        pending.put(key, job);
    }

    private void fire(Pending job, byte[] frame, String origin, int hopsLeft) {
        synchronized (this) {
            if (pending.get(job.key) != job) {
                return; // cancelled or superseded
            }
            pending.remove(job.key);
        }
        boolean ok;
        try {
            ok = sender.sendRelayFrame(frame);
        } catch (RuntimeException e) {
            ok = false;
        }
        synchronized (this) {
            if (ok) {
                stats.relayed++;
                log("relayed frame from " + origin + " (" + hopsLeft + " hops left)");
            } else {
                stats.relayFailed++;
            }
        }
    }

    // ------------------------------------------------------------------ status

    public synchronized List<NodeInfo> getNodes() {
        List<NodeInfo> out = new ArrayList<>(nodes.size());
        for (MutableNode n : nodes.values()) {
            out.add(new NodeInfo(n.callsign, n.hops, n.via, n.lastHeardMs, n.framesHeard));
        }
        Collections.sort(out, (a, b) -> Long.compare(b.lastHeardMs, a.lastHeardMs));
        return out;
    }

    public synchronized Stats getStatsCopy() {
        Stats s = new Stats();
        s.originatedTagged = stats.originatedTagged;
        s.relayed = stats.relayed;
        s.suppressed = stats.suppressed;
        s.duplicatesDropped = stats.duplicatesDropped;
        s.ownEchoesDropped = stats.ownEchoesDropped;
        s.relayFailed = stats.relayFailed;
        return s;
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public synchronized void clearNodes() {
        nodes.clear();
    }

    // ------------------------------------------------------------------ internals

    private void updateNode(Ax25Path p, long now) {
        String origin = p.src.label();
        MutableNode n = nodes.get(origin);
        if (n == null) {
            n = new MutableNode();
            n.callsign = origin;
            nodes.put(origin, n);
        }
        int hops = p.repeatedCount();
        // Prefer the shortest route heard recently; a longer copy of the same burst
        // should not overwrite a direct hearing from a moment ago.
        boolean fresh = now - n.lastHeardMs > 10_000L;
        if (fresh || hops <= n.hops || n.framesHeard == 0) {
            n.hops = hops;
            n.via = hops == 0 ? "direct" : p.lastTransmitter();
        }
        n.lastHeardMs = now;
        n.framesHeard++;

        // The station we physically heard is a direct neighbour.
        if (hops > 0) {
            String neighbour = p.lastTransmitter();
            MutableNode nb = nodes.get(neighbour);
            if (nb == null) {
                nb = new MutableNode();
                nb.callsign = neighbour;
                nodes.put(neighbour, nb);
            }
            nb.hops = 0;
            nb.via = "direct";
            nb.lastHeardMs = now;
            nb.framesHeard++;
        }
    }

    private void prune(long now) {
        if (seen.size() > 256) {
            Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue() > dedupeWindowMs) {
                    it.remove();
                }
            }
        }
        if (nodes.size() > 200) {
            Iterator<Map.Entry<String, MutableNode>> it = nodes.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue().lastHeardMs > 6L * 3600_000L) {
                    it.remove();
                }
            }
        }
    }

    private synchronized void cancelAllPending() {
        for (Pending p : pending.values()) {
            if (p.handle != null) {
                p.handle.cancel();
            }
        }
        pending.clear();
    }

    private void log(String msg) {
        if (logger != null) {
            try {
                logger.log(msg);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Identity of a frame independent of its path: source, destination and payload bytes. */
    static String contentKey(Ax25Path p) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(p.src.label().getBytes("US-ASCII"));
            md.update((byte) 0);
            md.update(p.dest.label().getBytes("US-ASCII"));
            md.update((byte) 0);
            md.update(p.remainder);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(24);
            for (int i = 0; i < 12; i++) {
                sb.append(String.format(Locale.US, "%02x", d[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
