package dev.morling.snappybench;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.xerial.snappy.Snappy;

import jdk.incubator.vector.ByteVector;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.fail;

/// Differential and corruption fuzz of the pure-Java decompressors against snappy-java: every valid
/// block must decode exactly, every corrupted or truncated one must either decode or raise
/// [IOException], and nothing may be written past `outLen` unless the destination was sized to the
/// decompressor's preferred capacity.
class FuzzTest {

    private static final byte MARK = 0x77;

    record Contender(String name, Decompressor d, boolean roomy) {
    }

    private static List<Contender> contenders() {
        List<Contender> c = new ArrayList<>();
        c.add(new Contender("java-plain", new PlainJavaDecompressor(), false));
        c.add(new Contender("java-vector/16", new VectorJavaDecompressor(16), false));
        c.add(new Contender("java-vector-roomy/16", new VectorJavaDecompressor(16), true));
        if (ByteVector.SPECIES_PREFERRED.vectorByteSize() >= 32) {
            c.add(new Contender("java-vector/32", new VectorJavaDecompressor(32), false));
            c.add(new Contender("java-vector-roomy/32", new VectorJavaDecompressor(32), true));
        }
        return c;
    }

    @Test
    void validAndCorruptBlocks() throws IOException {
        Random r = new Random(20261216L);
        List<Contender> contenders = contenders();
        for (int c = 0; c < 1500; c++) {
            byte[] data = sample(r, c);
            byte[] comp = Snappy.compress(data);
            int off = r.nextInt(5);
            byte[] in = new byte[comp.length + off + r.nextInt(5)];
            System.arraycopy(comp, 0, in, off, comp.length);
            for (Contender ct : contenders) {
                byte[] out = destination(ct, comp.length, data.length);
                ct.d().decompress(in, off, comp.length, out, data.length);
                assertArrayEquals(data, Arrays.copyOf(out, data.length), ct.name() + ", case " + c);
                checkTail(ct, out, data.length, "valid case " + c);
            }
            for (int t = 0; t < 20; t++) {
                byte[] bad = in.clone();
                int n = 1 + r.nextInt(3);
                for (int k = 0; k < n; k++) {
                    bad[off + r.nextInt(comp.length)] = (byte) r.nextInt(256);
                }
                int len = r.nextInt(8) == 0 ? r.nextInt(comp.length + 1) : comp.length;
                for (Contender ct : contenders) {
                    byte[] out = destination(ct, len, data.length);
                    try {
                        ct.d().decompress(bad, off, len, out, data.length);
                    }
                    catch (IOException expected) {
                        // the documented outcome for a corrupt block
                    }
                    catch (RuntimeException e) {
                        fail(ct.name() + " escaped bounds on corrupt case " + c + ": " + e, e);
                    }
                    checkTail(ct, out, data.length, "corrupt case " + c);
                }
            }
        }
    }

    private static byte[] destination(Contender ct, int inLen, int outLen) {
        byte[] out = new byte[ct.roomy() ? ct.d().preferredCapacity(inLen, outLen) : outLen + 32];
        Arrays.fill(out, MARK);
        return out;
    }

    private static void checkTail(Contender ct, byte[] out, int len, String what) {
        if (ct.roomy()) {
            return;
        }
        for (int i = len; i < out.length; i++) {
            if (out[i] != MARK) {
                fail(ct.name() + " wrote past outLen at " + i + " (" + what + ")");
            }
        }
    }

    private static byte[] sample(Random r, int c) {
        int len = switch (c % 5) {
            case 0 -> r.nextInt(64);
            case 1 -> r.nextInt(1024);
            default -> r.nextInt(200_000);
        };
        byte[] b = new byte[len];
        switch (c % 5) {
            case 0 -> r.nextBytes(b);
            case 1 -> { // int64 sizes, like the midjourney column
                for (int i = 0; i + 8 <= len; i += 8) {
                    long v = r.nextInt(1 << (8 + r.nextInt(20)));
                    for (int k = 0; k < 8; k++) {
                        b[i + k] = (byte) (v >>> (8 * k));
                    }
                }
            }
            case 4 -> { // long literals and long copies, offsets 1..2000, many overlapping
                int i = 0;
                while (i < len) {
                    int seg = 1 + r.nextInt(70);
                    if (i < 16 || r.nextInt(3) == 0) {
                        for (int k = 0; k < seg && i < len; k++) {
                            b[i++] = (byte) r.nextInt(256);
                        }
                    }
                    else {
                        int off = 1 + r.nextInt(Math.min(i, r.nextBoolean() ? 16 : 2000));
                        for (int k = 0; k < seg && i < len; k++, i++) {
                            b[i] = b[i - off];
                        }
                    }
                }
            }
            case 2 -> { // runs and short repeats
                int i = 0;
                while (i < len) {
                    int run = 1 + r.nextInt(80);
                    byte v = (byte) r.nextInt(r.nextBoolean() ? 3 : 256);
                    for (int k = 0; k < run && i < len; k++) {
                        b[i++] = (byte) (r.nextInt(10) == 0 ? r.nextInt(256) : v);
                    }
                }
            }
            default -> { // text-like with a small alphabet and repeated words
                String[] words = {"parquet ", "snappy ", "decode ", "a ", "column ", "page "};
                int i = 0;
                while (i < len) {
                    byte[] w = words[r.nextInt(words.length)].getBytes();
                    for (int k = 0; k < w.length && i < len; k++) {
                        b[i++] = w[k];
                    }
                }
            }
        }
        return b;
    }
}
