import com.uvpro.plugin.ax25.Ax25Frame;
import com.uvpro.plugin.relay.*;
import java.util.*;

public class RelayMeshTest {
    static int fails = 0, passes = 0;
    static void check(boolean c, String m) { if (c) passes++; else { fails++; System.out.println("FAIL: " + m); } }

    // ---- virtual time
    static long now = 0;
    static PriorityQueue<long[]> q = new PriorityQueue<>((a,b)->Long.compare(a[0],b[0]));
    static Map<Long,Runnable> tasks = new HashMap<>(); static long seq = 0;
    static RelayMeshCore.Scheduler sched = (r, d) -> { long id = seq++; tasks.put(id, r); q.add(new long[]{now + d, id}); return () -> tasks.remove(id); };
    static void run(long until) { while (!q.isEmpty() && q.peek()[0] <= until) { long[] e = q.poll(); now = e[0]; Runnable r = tasks.remove(e[1]); if (r != null) r.run(); } now = until; }

    static class Node {
        String call; RelayMeshCore core; List<Node> nbrs = new ArrayList<>(); List<byte[]> routed = new ArrayList<>(); byte[] lastRx; int txCount = 0;
        Node(String call, boolean enabled, long seed) {
            this.call = call;
            core = new RelayMeshCore(f -> { txCount++; broadcast(this, f); return true; }, sched, () -> now, m -> {}, new Random(seed));
            core.setEnabled(enabled); core.setMaxHops(2);
        }
        void originate(byte[] payload) {
            byte[] f = Ax25Frame.createUVProFrame(call, 0, payload).encode();
            f = core.prepareOutgoing(f); txCount++; broadcast(this, f);
        }
        void receive(byte[] f) { lastRx = f; if (core.onInbound(f) == RelayMeshCore.Verdict.PASS) routed.add(f); }
    }
    static void broadcast(Node from, byte[] f) { for (Node n : from.nbrs) n.receive(f.clone()); }
    static void link(Node a, Node b) { a.nbrs.add(b); b.nbrs.add(a); }
    static void reset() { now = 0; q.clear(); tasks.clear(); }

    public static void main(String[] args) throws Exception {
        // 1. path parse / rebuild compatibility with stock decoder
        byte[] info = new byte[]{1,0,3,9,8,7, (byte)0xC0, (byte)0xDB};
        byte[] f = Ax25Frame.createUVProFrame("N0CALL", 7, info).encode();
        Ax25Path p = Ax25Path.parse(f);
        check(p != null && p.src.label().equals("N0CALL-7") && p.dest.callsign.equals("OPENRL") && p.digis.isEmpty(), "parse basic");
        check(Arrays.equals(p.withDigis(Collections.emptyList()), f), "rebuild without digis is byte-identical");
        List<Ax25Path.Address> path = Arrays.asList(new Ax25Path.Address("K1ABC", 0, true), new Ax25Path.Address("RLY", 1, false));
        byte[] g = p.withDigis(path);
        Ax25Frame dec = Ax25Frame.decode(g);
        check(dec != null && dec.getSrcCallsign().equals("N0CALL") && dec.getSrcSsid() == 7 && dec.getDestCallsign().equals("OPENRL") && Arrays.equals(dec.getInfoField(), info), "stock Ax25Frame.decode reads relayed frame");
        Ax25Path p2 = Ax25Path.parse(g);
        check(p2.digis.size() == 2 && p2.digis.get(0).highBit && p2.digis.get(1).ssid == 1 && p2.repeatedCount() == 1 && p2.lastTransmitter().equals("K1ABC"), "digi roundtrip");
        check(Ax25Path.parse(Arrays.copyOf(g, 20)) == null, "truncated path rejected");

        // 2. originator tagging
        reset();
        Node A = new Node("AAA", true, 1);
        byte[] t = A.core.prepareOutgoing(Ax25Frame.createUVProFrame("AAA", 0, info).encode());
        Ax25Path tp = Ax25Path.parse(t);
        check(tp.digis.size() == 1 && tp.digis.get(0).callsign.equals("RLY") && tp.digis.get(0).ssid == 2 && !tp.digis.get(0).highBit, "originator adds RLY-2");
        byte[] aprs = Ax25Frame.createAprsFrame("AAA", 0, "!3000.00N/09700.00W-").encode();
        check(Arrays.equals(A.core.prepareOutgoing(aprs), aprs), "APRS frames untouched");

        // 3. line topology A - B - C - D - E, hops 2: B and C relay, D receives, E does not
        reset();
        Node[] line = { new Node("A",true,1), new Node("B",true,2), new Node("C",true,3), new Node("D",true,4), new Node("E",true,5) };
        for (int i = 0; i < 4; i++) link(line[i], line[i+1]);
        for (Node n : line) n.core.setOwnCallsign(n.call, 0);
        line[0].originate(new byte[]{1,0,1,42});
        run(60_000);
        check(line[1].routed.size() == 1, "B routed once");
        check(line[2].routed.size() == 1, "C routed once (via B)");
        check(line[3].routed.size() == 1, "D routed once (via C, 2 hops)");
        check(line[4].routed.size() == 0, "E out of hop budget");
        check(line[0].routed.size() == 0, "A drops own echo");
        check(line[1].txCount == 1 && line[2].txCount == 1 && line[3].txCount == 0, "B,C relay once; D does not (budget 0)");
        RelayMeshCore.NodeInfo dn = null; for (RelayMeshCore.NodeInfo ni : line[3].core.getNodes()) if (ni.callsign.equals("A")) dn = ni;
        check(dn != null && dn.hops == 2 && dn.via.equals("C"), "D sees A at 2 hops via C");

        // 4. suppression: A hears B and C; B and C hear each other. Only one should relay.
        reset();
        Node a = new Node("A",true,11), b = new Node("B",true,12), c = new Node("C",true,13), d = new Node("D",true,14);
        link(a,b); link(a,c); link(b,c); link(b,d); link(c,d);
        for (Node n : new Node[]{a,b,c,d}) n.core.setOwnCallsign(n.call, 0);
        a.originate(new byte[]{1,0,1,7});
        run(60_000);
        check(b.txCount + c.txCount == 1, "exactly one of B/C relays (suppression) got " + (b.txCount + c.txCount));
        check(d.routed.size() == 1, "D gets it once");
        check(b.routed.size() == 1 && c.routed.size() == 1, "B,C route once each");

        // 5. relay disabled: no tagging, no relaying, relayed copies still deduped
        reset();
        Node x = new Node("X",false,21), y = new Node("Y",false,22);
        link(x,y); x.core.setOwnCallsign("X",0); y.core.setOwnCallsign("Y",0);
        x.originate(new byte[]{1,0,1,5});
        run(10_000);
        check(y.txCount == 0 && y.routed.size() == 1, "disabled node does not relay");
        byte[] orig = Ax25Frame.createUVProFrame("Z", 0, new byte[]{9}).encode();
        byte[] relayed = Ax25Path.parse(orig).withDigis(Arrays.asList(new Ax25Path.Address("W",0,true), new Ax25Path.Address("RLY",1,false)));
        check(y.core.onInbound(orig) == RelayMeshCore.Verdict.PASS, "first copy passes");
        check(y.core.onInbound(relayed) == RelayMeshCore.Verdict.DROP, "relayed duplicate dropped");
        check(y.core.onInbound(orig) == RelayMeshCore.Verdict.PASS, "repeat untagged original still passes (stock double-send)");
        now += 200_000;
        check(y.core.onInbound(relayed) == RelayMeshCore.Verdict.PASS, "after dedupe window, passes again");

        // 6. untagged legacy frames: relayed only when relayUntagged set
        reset();
        Node l1 = new Node("L1",true,31), l2 = new Node("L2",true,32), l3 = new Node("L3",true,33);
        link(l1,l2); link(l2,l3); for (Node n : new Node[]{l1,l2,l3}) n.core.setOwnCallsign(n.call,0);
        byte[] legacy = Ax25Frame.createUVProFrame("OLD", 0, new byte[]{1,0,1,1}).encode();
        l2.receive(legacy); run(10_000);
        check(l2.txCount == 0, "untagged not relayed by default");
        l2.core.setRelayUntagged(true);
        byte[] legacy2 = Ax25Frame.createUVProFrame("OLD", 0, new byte[]{1,0,1,2}).encode();
        l2.receive(legacy2); run(20_000);
        check(l2.txCount == 1 && l3.routed.size() == 1, "untagged relayed when enabled");

        // 7. foreign APRS digipeater paths are never touched
        reset();
        Node r = new Node("R",true,41); r.core.setOwnCallsign("R",0); r.core.setRelayUntagged(true);
        byte[] wide = Ax25Path.parse(Ax25Frame.createUVProFrame("Q",0,new byte[]{4}).encode()).withDigis(Arrays.asList(new Ax25Path.Address("WIDE1",1,false)));
        r.receive(wide); run(10_000);
        check(r.txCount == 0, "frame with foreign path not relayed");

        // 8. hop cap: a frame claiming RLY-7 is capped to local max hops
        reset();
        Node h1 = new Node("H1",true,51), h2 = new Node("H2",true,52); link(h1,h2);
        h1.core.setOwnCallsign("H1",0); h2.core.setOwnCallsign("H2",0); h1.core.setMaxHops(1);
        byte[] greedy = Ax25Path.parse(Ax25Frame.createUVProFrame("G",0,new byte[]{6}).encode()).withDigis(Arrays.asList(new Ax25Path.Address("RLY",7,false)));
        h1.receive(greedy); run(10_000);
        check(h1.txCount == 1, "H1 relays");
        Ax25Path seenByH2 = Ax25Path.parse(h2.lastRx);
        check(seenByH2.digis.size() == 2 && seenByH2.digis.get(0).label().equals("H1")
                && seenByH2.digis.get(1).ssid == 0, "RLY-7 capped to local max (1): H1*,RLY-0");

        // 9. disabling cancels pending relays
        reset();
        Node c1 = new Node("C1",true,61), c2 = new Node("C2",true,62); link(c1,c2);
        c1.core.setOwnCallsign("C1",0); c2.core.setOwnCallsign("C2",0);
        byte[] fr = Ax25Path.parse(Ax25Frame.createUVProFrame("S",0,new byte[]{8}).encode()).withDigis(Arrays.asList(new Ax25Path.Address("RLY",2,false)));
        c1.receive(fr);
        check(c1.core.pendingCount() == 1, "pending relay queued");
        c1.core.setEnabled(false); run(10_000);
        check(c1.txCount == 0 && c1.core.pendingCount() == 0, "disable cancels pending");

        System.out.println(passes + " passed, " + fails + " failed");
        System.exit(fails == 0 ? 0 : 1);
    }
}
