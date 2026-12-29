import com.uvpro.plugin.audio.RadioAudioFramer;
import com.uvpro.plugin.audio.SbcMonoEncoder;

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
        System.out.println(p + " passed, " + f + " failed");
        System.exit(f == 0 ? 0 : 1);
    }
}
