import com.uvpro.plugin.audio.RadioAudioFramer;
import com.uvpro.plugin.audio.SbcMonoEncoder;
import com.uvpro.plugin.audio.VoiceLevel;

/** Off-device checks for the phone-mic audio path: SBC encoder and radio audio packets. */
public class RadioAudioTest {
    /** Input and output from Google libsbc 6e505650 (Apache-2.0), via HTCommander's vectors. */
    private static final short[] PCM = {
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767,
        -32768, 32767, -32768, 32767, -32768, 32767, -32768, 32767
    };
    private static final String[] FRAMES = {
        "9c7112e3aababbce6aaadaaab6aaad48c41485a0c8e6aab9aaae6aab9aaae6aab9aaae6aab9aaae6aab9aaae",
        "9c7112f40000002e2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe",
        "9c7112f40000002e2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe",
        "9c7112f40000002e2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe2fff8bffe"
    };
    static int p = 0, f = 0;

    static void check(boolean c, String m) {
        if (c) p++; else { f++; System.out.println("FAIL: " + m); }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    static short[] sine(double hz, double amp, int n) {
        short[] s = new short[n];
        for (int i = 0; i < n; i++) s[i] = (short) (amp * Math.sin(2 * Math.PI * hz * i / 32000));
        return s;
    }

    static int loudestBand(byte[] frame) {
        int best = 0, at = -1;
        for (int i = 0; i < 8; i++) {
            int v = (frame[4 + i / 2] >> (i % 2 == 0 ? 4 : 0)) & 15;
            if (v > best) { best = v; at = i; }
        }
        return at;
    }

    /** Runs the level control over whole audio, one radio packet at a time. */
    static short[] level(short[] in) {
        VoiceLevel v = new VoiceLevel();
        int n = RadioAudioFramer.SAMPLES_PER_PACKET;
        short[] out = new short[in.length / n * n];
        for (int at = 0; at < out.length; at += n) {
            short[] b = java.util.Arrays.copyOfRange(in, at, at + n);
            v.process(b);
            System.arraycopy(b, 0, out, at, n);
        }
        return out;
    }

    static int peakAfter(short[] in) {
        return VoiceLevel.peak(level(in));
    }

    static int tail(short[] s) {
        return VoiceLevel.peak(java.util.Arrays.copyOfRange(s, s.length - 6400, s.length));
    }

    static boolean near(int v, int want) {
        return Math.abs(v - want) < want / 8;
    }

    public static void main(String[] a) {
        SbcMonoEncoder e = new SbcMonoEncoder();
        for (int i = 0; i < FRAMES.length; i++) {
            check(hex(e.encode(PCM, 0)).equals(FRAMES[i]), "libsbc frame " + i);
        }
        // Each subband is 2 kHz wide, so a tone must land in its own band.
        for (int band = 0; band < 8; band++) {
            SbcMonoEncoder t = new SbcMonoEncoder();
            short[] s = sine(band * 2000 + 1000, 12000, 128 * 8);
            byte[] last = null;
            for (int i = 0; i < 8; i++) last = t.encode(s, i * 128);
            check(loudestBand(last) == band, "tone in band " + band + " got " + loudestBand(last));
        }
        short[] sil = new short[RadioAudioFramer.SAMPLES_PER_PACKET];
        byte[] q = RadioAudioFramer.audioPacket(new SbcMonoEncoder(), sil);
        check(q[0] == 0x7E && q[1] == 0 && q[2] == (byte) 0x9C && q[q.length - 1] == 0x7E, "packet shape");

        // Escaping: over many noisy packets, no bare 7E inside, and unescaping gives the frames back.
        java.util.Random r = new java.util.Random(7);
        SbcMonoEncoder e1 = new SbcMonoEncoder(), e2 = new SbcMonoEncoder();
        boolean ok = true;
        int escaped = 0;
        for (int n = 0; n < 400; n++) {
            short[] s = new short[RadioAudioFramer.SAMPLES_PER_PACKET];
            for (int i = 0; i < s.length; i++) s[i] = (short) r.nextInt(65536);
            byte[] pk = RadioAudioFramer.audioPacket(e1, s);
            java.io.ByteArrayOutputStream want = new java.io.ByteArrayOutputStream();
            for (int i = 0; i < 6; i++) { byte[] b = e2.encode(s, i * 128); want.write(b, 0, b.length); }
            java.io.ByteArrayOutputStream got = new java.io.ByteArrayOutputStream();
            for (int i = 2; i < pk.length - 1; i++) {
                if (pk[i] == 0x7E) ok = false;
                if (pk[i] == 0x7D) { got.write(pk[++i] ^ 0x20); escaped++; } else got.write(pk[i]);
            }
            if (!java.util.Arrays.equals(want.toByteArray(), got.toByteArray())) ok = false;
        }
        check(ok && escaped > 0, "escape round trip (" + escaped + " escapes)");
        check(hex(RadioAudioFramer.endPacket()).equals("7e0100010000000000007e"), "end packet");
        try {
            new SbcMonoEncoder().encode(new short[100], 0);
            check(false, "short input accepted");
        } catch (IllegalArgumentException x) {
            check(true, "");
        }
 // --- level control
        check(peakAfter(sine(600, 32000, 32000)) <= VoiceLevel.CEILING, "loud speech stays under the ceiling");
        int loud = tail(level(sine(600, 32000, 64000)));
        int normal = tail(level(sine(600, 8000, 64000)));
        int quiet = tail(level(sine(600, 2200, 128000)));
        check(near(loud, 16000) && near(normal, 16000) && near(quiet, 16000), "settles near half scale: " + loud + " " + normal + " " + quiet);
        check(tail(level(sine(600, 120, 128000))) < 400, "background noise is not turned up");
        // Quiet speech, then a sudden shout: no sample may pass the ceiling.
        short[] burst = new short[128000];
        short[] q1 = sine(600, 1500, 64000), l1 = sine(900, 32700, 64000);
        System.arraycopy(q1, 0, burst, 0, 64000);
        System.arraycopy(l1, 0, burst, 64000, 64000);
        check(peakAfter(burst) <= VoiceLevel.CEILING, "sudden shout stays under the ceiling");
        // Speech, a 2 s pause with faint noise, speech: gain during the pause must not climb.
        short[] pause = new short[192000];
        System.arraycopy(sine(600, 6000, 64000), 0, pause, 0, 64000);
        System.arraycopy(sine(300, 100, 64000), 0, pause, 64000, 64000);
        System.arraycopy(sine(600, 6000, 64000), 0, pause, 128000, 64000);
        short[] po = level(pause);
        int inPause = VoiceLevel.peak(java.util.Arrays.copyOfRange(po, 100000, 127000));
        check(inPause < 100 * 3.2, "pause stays quiet: " + inPause);
        // Gain changes must be smooth: a click would be a jump far beyond the tone's own slope.
        short[] bo = level(burst);
        int jump = 0;
        for (int i = 1; i < bo.length; i++) jump = Math.max(jump, Math.abs(bo[i] - bo[i - 1]));
        check(jump < 24500 * 2 * Math.PI * 900 / 32000 * 1.15, "no clicks: biggest step " + jump);
        check(VoiceLevel.peak(level(new short[7680])) == 0, "silence stays silent");
        short[] min = new short[7680];
        java.util.Arrays.fill(min, Short.MIN_VALUE);
        check(peakAfter(min) <= VoiceLevel.CEILING, "lowest sample does not overflow");
        System.out.println(p + " passed, " + f + " failed");
        System.exit(f == 0 ? 0 : 1);
    }
}
