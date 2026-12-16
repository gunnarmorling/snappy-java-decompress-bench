package dev.morling.snappybench;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/// Pure Java with the Vector API (`--add-modules jdk.incubator.vector`). Two passes over each block:
///
/// 1. **SIMD pass:** for every input byte, the distance to the next element *if* an element started
///    there (a literal's length plus its tag, or a copy's 2, 3 or 5 bytes). Each byte is independent, so
///    this runs at the vector width.
/// 2. **Decode pass:** the serial chain from one element to the next is now `r += adv[r]`, one load and
///    one add. The element itself is decoded without a branch on its kind, in the style of Snappy's own
///    `DecompressBranchless`: one 64-bit table entry per tag gives `length − (offsetHigh << 8)`
///    (literals get a spurious offset of 256, anything the fast path can't take is built to fail) and the
///    trailer mask with a copy flag; one subtraction yields `length − offset`, one sign test covers every
///    check, and the source index (input for a literal, earlier output for a copy) is selected with masks.
///    Each element moves a fixed 16 or 32 bytes with one vector load and store.
///
/// Literals and copies must read from the same array for that select to work, so the block is decoded
/// in one array laid out as `[output | 64 | input | 64]`. When `out` has that capacity
/// ([#preferredCapacity]) it is used directly; otherwise the block is decoded in an internal buffer and
/// the output copied to `out`. Elements the fast path can't take (long literals, long or overlapping
/// copies, 4-byte offsets, the last bytes of either buffer) go through a fully checked general path.
///
/// Not thread-safe: an instance reuses its buffers.
public final class VectorJavaDecompressor implements Decompressor {

    private static final VarHandle INT_LE = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VectorSpecies<Byte> PASS = ByteVector.SPECIES_PREFERRED;
    private static final byte[] ADV = advanceTable();
    private static final int SLACK = 64;

    private static final VectorSpecies<Byte> MOVE_16 = ByteVector.SPECIES_128;
    private static final VectorSpecies<Byte> MOVE_32 = ByteVector.SPECIES_256;

    private static final long[] TABLE_16 = tagTable(16);
    private static final long[] TABLE_32 = tagTable(32);

    private final int width;
    private byte[] work = new byte[0];
    private byte[] adv = new byte[0];

    /// @param width bytes moved per element, 16 or 32; 32 needs vectors of at least 256 bits
    public VectorJavaDecompressor(int width) {
        if (width != 16 && width != 32) {
            throw new IllegalArgumentException("width must be 16 or 32, was " + width);
        }
        if (PASS.vectorByteSize() < width) {
            throw new IllegalArgumentException("width " + width + " needs " + (width * 8)
                    + "-bit vectors; this CPU's preferred vectors have " + PASS.vectorBitSize() + " bits");
        }
        this.width = width;
    }

    @Override
    public int preferredCapacity(int inLen, int outLen) {
        return outLen + SLACK + inLen + SLACK;
    }

    @Override
    public void decompress(byte[] in, int inOff, int inLen, byte[] out, int outLen) throws IOException {
        int need = preferredCapacity(inLen, outLen);
        if (out.length >= need) {
            decodeInPlace(in, inOff, inLen, out, outLen);
            return;
        }
        if (work.length < need) {
            work = new byte[need];
        }
        decodeInPlace(in, inOff, inLen, work, outLen);
        System.arraycopy(work, 0, out, 0, outLen);
    }

    private void decodeInPlace(byte[] in, int inOff, int inLen, byte[] buf, int outLen) throws IOException {
        int base = outLen + SLACK;
        System.arraycopy(in, inOff, buf, base, inLen);
        int inEnd = base + inLen;
        int ip = base;
        int declared = 0;
        int shift = 0;
        while (true) {
            if (ip >= inEnd) {
                throw corrupt("truncated length preamble");
            }
            int b = buf[ip++] & 0xff;
            declared |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
            if (shift > 28) {
                throw corrupt("length preamble exceeds 32 bits");
            }
        }
        if (declared != outLen) {
            throw new IOException("Snappy block declares " + declared + " bytes, expected " + outLen);
        }
        if (adv.length < inLen) {
            adv = new byte[inLen + SLACK];
        }
        advancePass(buf, base, inLen, adv);

        int op = 0;
        while (ip < inEnd) {
            // Elements the fast loop runs are bounded so none can read or write past either buffer.
            int n = width == 32 ? Math.min((inEnd - ip) >>> 6, (outLen - op) >>> 5)
                    : Math.min((inEnd - ip) >>> 5, (outLen - op) >>> 4);
            if (n > 0) {
                long r = width == 32 ? fastLoop32(buf, base, adv, ip - base, op, n)
                        : fastLoop16(buf, base, adv, ip - base, op, n);
                ip = base + (int) (r >>> 32);
                op = (int) r;
                if (ip >= inEnd) {
                    break;
                }
            }
            // General path: one element of any kind, everything checked. Inline on purpose: as a call it
            // would make the loop spill its state around every long element.
            int tag = buf[ip++] & 0xff;
            int type = tag & 3;
            if (type == 0) {
                int length = (tag >>> 2) + 1;
                if (length > 60) {
                    int w = length - 60;
                    if (w > inEnd - ip) {
                        throw corrupt("truncated literal length");
                    }
                    int enc = 0;
                    for (int k = 0; k < w; k++) {
                        enc |= (buf[ip + k] & 0xff) << (8 * k);
                    }
                    ip += w;
                    length = enc + 1;
                    if (enc < 0 || length <= 0) {
                        throw corrupt("literal length overflows an int");
                    }
                }
                if (length > inEnd - ip || length > outLen - op) {
                    throw runsPast("literal", length);
                }
                System.arraycopy(buf, ip, buf, op, length);
                ip += length;
                op += length;
                continue;
            }
            int trailer = type == 3 ? 4 : type;
            if (trailer > inEnd - ip) {
                throw corrupt("truncated copy offset");
            }
            int length;
            int offset;
            if (type == 1) {
                length = 4 + ((tag >>> 2) & 7);
                offset = ((tag & 0xe0) << 3) | (buf[ip] & 0xff);
            }
            else {
                length = 1 + (tag >>> 2);
                offset = (buf[ip] & 0xff) | ((buf[ip + 1] & 0xff) << 8);
                if (type == 3) {
                    offset |= ((buf[ip + 2] & 0xff) << 16) | ((buf[ip + 3] & 0xff) << 24);
                }
            }
            ip += trailer;
            if (offset <= 0 || offset > op) {
                throw badOffset(offset, op);
            }
            if (length > outLen - op) {
                throw runsPast("copy", length);
            }
            if (offset >= length) {
                System.arraycopy(buf, op - offset, buf, op, length);
            }
            else {
                // Overlapping: each pass doubles the run already written.
                int from = op - offset;
                int written = 0;
                while (written < length) {
                    int chunk = Math.min(offset + written, length - written);
                    System.arraycopy(buf, from, buf, op + written, chunk);
                    written += chunk;
                }
            }
            op += length;
        }
        if (op != outLen) {
            throw new IOException("Snappy block decoded to " + op + " bytes, expected " + outLen);
        }
    }

    /// At most `n` elements; `r` is relative to `base`. Returns `r << 32 | op`.
    private static long fastLoop16(byte[] buf, int base, byte[] adv, int r, int op, int n) {
        long[] t = TABLE_16;
        for (int i = 0; i < n; i++) {
            int a = adv[r];
            int ip = base + r;
            int word = (int) INT_LE.get(buf, ip);
            long e = t[word & 0xff];
            int lmo = (int) e;
            int hi = (int) (e >>> 32);
            int x = lmo - ((word >>> 8) & hi); // length - offset
            int len = lmo & 0xff;
            int cm = hi >> 31; // all ones for a copy
            int from = op - (len - x);
            if ((-x | (cm & from)) < 0) {
                break;
            }
            ByteVector.fromArray(MOVE_16, buf, ((ip + 1) & ~cm) | (from & cm)).intoArray(buf, op);
            op += len;
            r += a;
        }
        return ((long) r << 32) | (op & 0xffffffffL);
    }

    private static long fastLoop32(byte[] buf, int base, byte[] adv, int r, int op, int n) {
        long[] t = TABLE_32;
        for (int i = 0; i < n; i++) {
            int a = adv[r];
            int ip = base + r;
            int word = (int) INT_LE.get(buf, ip);
            long e = t[word & 0xff];
            int lmo = (int) e;
            int hi = (int) (e >>> 32);
            int x = lmo - ((word >>> 8) & hi); // length - offset
            int len = lmo & 0xff;
            int cm = hi >> 31; // all ones for a copy
            int from = op - (len - x);
            if ((-x | (cm & from)) < 0) {
                break;
            }
            ByteVector.fromArray(MOVE_32, buf, ((ip + 1) & ~cm) | (from & cm)).intoArray(buf, op);
            op += len;
            r += a;
        }
        return ((long) r << 32) | (op & 0xffffffffL);
    }

    private static void advancePass(byte[] buf, int base, int len, byte[] adv) {
        int j = 0;
        for (; j <= len - PASS.length(); j += PASS.length()) {
            ByteVector b = ByteVector.fromArray(PASS, buf, base + j);
            ByteVector type = b.and((byte) 3);
            ByteVector literal = b.lanewise(VectorOperators.LSHR, 2).add((byte) 2);
            ByteVector copy = type.add((byte) 1).blend((byte) 5, type.compare(VectorOperators.EQ, (byte) 3));
            copy.blend(literal, type.compare(VectorOperators.EQ, (byte) 0)).intoArray(adv, j);
        }
        for (; j < len; j++) {
            adv[j] = ADV[buf[base + j] & 0xff];
        }
    }

    private static byte[] advanceTable() {
        byte[] t = new byte[256];
        for (int b = 0; b < 256; b++) {
            int type = b & 3;
            t[b] = (byte) (type == 0 ? (b >>> 2) + 2 : type == 3 ? 5 : type + 1);
        }
        return t;
    }

    /// Low 32 bits: `length - (offsetHigh << 8)`, with a spurious offset of 256 for literals and 255
    /// (mask 0) for anything the fast path can't take. High 32 bits: the trailer mask, copy flag in bit 31.
    private static long[] tagTable(int width) {
        long[] t = new long[256];
        for (int tag = 0; tag < 256; tag++) {
            int lmo = 255;
            long hi = 0;
            switch (tag & 3) {
                case 0 -> {
                    int len = (tag >>> 2) + 1;
                    if (len <= width) {
                        lmo = len - 256;
                    }
                }
                case 1 -> {
                    lmo = 4 + ((tag >>> 2) & 7) - ((tag & 0xe0) << 3);
                    hi = 0x80000000L | 0xff;
                }
                case 2 -> {
                    int len = 1 + (tag >>> 2);
                    if (len <= width) {
                        lmo = len;
                        hi = 0x80000000L | 0xffff;
                    }
                }
                default -> {
                }
            }
            t[tag] = (hi << 32) | (lmo & 0xffffffffL);
        }
        return t;
    }

    // Messages are built behind calls so no string concatenation sits in the decode loop, where it would
    // hold registers the hot path needs.

    private static IOException runsPast(String element, int length) {
        return corrupt(element + " of " + length + " bytes runs past the end");
    }

    private static IOException badOffset(int offset, int decoded) {
        return corrupt("copy offset " + offset + " outside the " + decoded + " bytes decoded so far");
    }

    private static IOException corrupt(String detail) {
        return new IOException("Corrupt Snappy block: " + detail);
    }
}
