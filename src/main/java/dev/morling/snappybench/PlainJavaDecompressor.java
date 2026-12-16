package dev.morling.snappybench;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/// Pure Java, no flags needed: one element at a time, with a fast loop for the common short literals
/// and copies (fixed 8- or 16-byte moves instead of `System.arraycopy`, the input position advanced
/// by arithmetic rather than a table lookup) and a fully checked general path for everything else.
public final class PlainJavaDecompressor implements Decompressor {

    @Override
    public void decompress(byte[] in, int inOff, int inLen, byte[] out, int outLen) throws IOException {
        decode(in, inOff, inLen, out, outLen);
    }

    static final int TAG_LITERAL = 0, TAG_COPY_1 = 1, TAG_COPY_2 = 2, LITERAL_INLINE_MAX = 60;
    private static final VarHandle INT_LE =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    private static final VarHandle LONG_LE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    /// Bytes the fixed-width fast path moves per element, and the slack it therefore needs in
    /// both buffers before it may run. See [#copyFixedWidth].
    private static final int FAST_COPY_WIDTH = 16;

    /// Decodes each of the 256 possible tag bytes, packed as
    /// `trailerBytes << 11 | offsetHigh | length`:
    ///
    /// - **bits 0-7** — the element's length. For a copy, the full copy length. For a literal
    ///   short enough to carry its length in the tag, the literal length. For a longer literal,
    ///   zero, marking that the length occupies the trailer instead.
    /// - **bits 8-10** — the high bits of a one-byte copy's offset, already shifted into place
    ///   so the trailer only has to be added.
    /// - **bits 11-13** — how many trailer bytes follow the tag: the copy's offset width, or a
    ///   long literal's length width, or zero.
    private static final int[] TAG_TABLE = buildTagTable();


    private static int[] buildTagTable() {
        int[] table = new int[256];
        for (int tag = 0; tag < table.length; tag++) {
            int length;
            int trailerBytes;
            int offsetHigh = 0;

            switch (tag & 0x03) {
                case TAG_LITERAL -> {
                    int encoded = tag >>> 2;
                    if (encoded < LITERAL_INLINE_MAX) {
                        length = encoded + 1;
                        trailerBytes = 0;
                    }
                    else {
                        length = 0;
                        trailerBytes = encoded - (LITERAL_INLINE_MAX - 1);
                    }
                }
                case TAG_COPY_1 -> {
                    length = 4 + ((tag >>> 2) & 0x07);
                    trailerBytes = 1;
                    offsetHigh = (tag & 0xe0) << 3;
                }
                case TAG_COPY_2 -> {
                    length = 1 + (tag >>> 2);
                    trailerBytes = 2;
                }
                default -> {
                    length = 1 + (tag >>> 2);
                    trailerBytes = 4;
                }
            }
            table[tag] = (trailerBytes << 11) | offsetHigh | length;
        }
        return table;
    }

    /// Decodes one raw Snappy block into `output`, writing exactly `outputLength` bytes.
    ///
    /// Every length and offset the block encodes is checked against the bytes actually
    /// available before it is used, so a corrupt or truncated block raises [IOException]
    /// rather than reading or writing outside either array.
    ///
    /// @param input the array holding the block
    /// @param inputOffset the block's first byte in `input`
    /// @param inputLength the block's length in bytes
    /// @param output the array to decode into, at index 0
    /// @param outputLength the number of bytes the block must decode to
    /// @throws IOException if the block is malformed, truncated, or decodes to a different size
    static void decode(byte[] input, int inputOffset, int inputLength, byte[] output, int outputLength)
            throws IOException {

        final int inputEnd = inputOffset + inputLength;
        int ip = inputOffset;

        int declared = 0;
        int shift = 0;
        while (true) {
            if (ip >= inputEnd) {
                throw corrupt("truncated length preamble");
            }
            int b = input[ip++] & 0xff;
            declared |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
            if (shift > 28) {
                throw corrupt("length preamble exceeds 32 bits");
            }
        }
        if (declared != outputLength) {
            throw sizeMismatch("block declares", declared, outputLength);
        }

        // The limits each guard needs are derived from `inputEnd` and `outputLength` rather
        // than hoisted into locals of their own. Hoisting turns each guard into a bare
        // comparison, but it also holds three more values live across the whole loop, and
        // this loop already has more live state than the register file holds — the additions
        // are cheaper than the spills that paying for them in registers would cost.
        int op = 0;
        while (ip < inputEnd) {
            // Fast loop. While ip < inputEnd - 20 the tag word, any trailer and a 16-byte literal read are
            // all inside the input, so none of them is checked per element.
            while (ip < inputEnd - 20) {
                int word = (int) INT_LE.get(input, ip);
                int tag = word & 0xff;
                int tagType = tag & 0x03;
                if (tagType == TAG_LITERAL) {
                    int length = (tag >>> 2) + 1;
                    if (length <= FAST_COPY_WIDTH && op + FAST_COPY_WIDTH <= outputLength) {
                        copyFixedWidth(input, ip + 1, output, op, length);
                        ip += 1 + length;
                        op += length;
                        continue;
                    }
                    break;
                }
                int trailerBytes = 1 << (tagType - 1);
                int entry = TAG_TABLE[tag];
                int length = entry & 0xff;
                int trailer = tagType == 3
                        ? (int) INT_LE.get(input, ip + 1)
                        : (word >>> 8) & (-1 >>> (Integer.SIZE - (trailerBytes << 3)));
                int offset = (entry & 0x700) + trailer;
                if (offset <= 0 || offset > op || offset < length
                        || length > FAST_COPY_WIDTH || op + FAST_COPY_WIDTH > outputLength) {
                    break;
                }
                copyFixedWidth(output, op - offset, output, op, length);
                ip += 1 + trailerBytes;
                op += length;
            }
            // The element the fast loop stopped at goes the general way, then the fast loop resumes.
            if (ip >= inputEnd) {
                break;
            }
            // One load covers both the tag and the trailer that follows it. A copy's offset is
            // one or two bytes, so tag plus trailer fits in the same 32-bit word, and reading
            // them together removes a load per element — the decoder's scarcest resource.
            boolean wide = ip + Integer.BYTES <= inputEnd;
            int word = wide ? (int) INT_LE.get(input, ip) : input[ip] & 0xff;
            int tag = word & 0xff;
            ip++;
            int tagType = tag & 0x03;

            if (tagType == TAG_LITERAL) {
                // The literal length comes from the tag by arithmetic, so the next element's
                // address does not wait for a table load.
                int length = (tag >>> 2) + 1;
                if (tag >= (LITERAL_INLINE_MAX << 2)) {
                    int widthBytes = (tag >>> 2) - (LITERAL_INLINE_MAX - 1);
                    length = extendedLiteralLength(input, ip, widthBytes, inputEnd);
                    ip += widthBytes;
                }

                if (ip + length > inputEnd) {
                    throw runsPast("literal", length, "block");
                }
                if (op + length > outputLength) {
                    throw runsPast("literal", length, "page");
                }
                if (length <= FAST_COPY_WIDTH
                        && ip + FAST_COPY_WIDTH <= inputEnd
                        && op + FAST_COPY_WIDTH <= outputLength) {
                    copyFixedWidth(input, ip, output, op, length);
                }
                else {
                    System.arraycopy(input, ip, output, op, length);
                }
                ip += length;
                op += length;
                continue;
            }

            // Trailer width 1, 2 or 4 from the tag type by arithmetic; the table now only
            // feeds the copy's length and offset, off the chain that advances ip.
            int trailerBytes = 1 << (tagType - 1);
            int entry = TAG_TABLE[tag];
            int length = entry & 0xff;
            if (ip + trailerBytes > inputEnd) {
                throw corrupt("truncated copy offset");
            }
            // A one- or two-byte offset already sits in the word read with the tag; only the
            // four-byte form, which no encoder bounded to a 64 KiB window ever emits, needs
            // a load of its own.
            int trailer = wide && trailerBytes <= 3
                    ? (word >>> 8) & (-1 >>> (Integer.SIZE - (trailerBytes << 3)))
                    : readTrailer(input, ip, trailerBytes, inputEnd);
            int offset = (entry & 0x700) + trailer;
            ip += trailerBytes;

            if (offset <= 0 || offset > op) {
                throw badOffset(offset, op);
            }
            if (op + length > outputLength) {
                throw runsPast("copy", length, "page");
            }

            if (offset < length) {
                copyOverlapping(output, op, length, offset);
            }
            else if (length <= FAST_COPY_WIDTH && op + FAST_COPY_WIDTH <= outputLength) {
                // `op - offset` is behind `op`, so the wide read stays inside the array
                // whenever the wide write does.
                copyFixedWidth(output, op - offset, output, op, length);
            }
            else {
                System.arraycopy(output, op - offset, output, op, length);
            }
            op += length;
        }

        if (op != outputLength) {
            throw sizeMismatch("block decoded to", op, outputLength);
        }
    }

    /// Reads a `width`-byte little-endian trailer at `index`.
    ///
    /// Away from the end of the block this is a single 32-bit load masked to width, which is
    /// the whole point: assembling one, two or four separate byte loads is what made the
    /// decode loop issue nearly twice the data-cache loads of a native implementation. Within
    /// four bytes of the end a wide load would read past the block, so the bytes are taken
    /// individually — the caller has already established that `width` of them exist.
    /// Decodes the length of a literal too long to carry it in the tag byte.
    ///
    /// Kept out of the decode loop deliberately: it runs for a minority of elements, and
    /// inlining it would hold its working values live across every iteration that never
    /// reaches it.
    ///
    /// @throws IOException if the length is truncated or does not fit a positive `int`
    private static int extendedLiteralLength(byte[] input, int index, int widthBytes, int inputEnd)
            throws IOException {
        if (index + widthBytes > inputEnd) {
            throw corrupt("truncated literal length");
        }
        int encoded = readTrailer(input, index, widthBytes, inputEnd);
        int length = encoded + 1;
        if (encoded < 0 || length <= 0) {
            // A four-byte length can encode values no `int` can hold, and a negative length
            // would slip past the bounds checks in the caller straight into a copy.
            throw corrupt("literal length overflows a signed int");
        }
        return length;
    }

    /// Expands a back-reference whose length exceeds its offset, so the run it points at
    /// repeats.
    ///
    /// Each pass doubles the run already written, so an offset-one run of n bytes costs
    /// log(n) copies rather than n single-byte writes. Kept out of the decode loop for the
    /// same reason as [#extendedLiteralLength]: its two working values would otherwise be
    /// live across every iteration.
    private static void copyOverlapping(byte[] output, int op, int length, int offset) {
        int from = op - offset;
        int written = 0;
        while (written < length) {
            int chunk = Math.min(offset + written, length - written);
            System.arraycopy(output, from, output, op + written, chunk);
            written += chunk;
        }
    }

    private static int readTrailer(byte[] input, int index, int width, int inputEnd) {
        if (index + Integer.BYTES <= inputEnd) {
            // Mask by shifting rather than by indexing a table: a second array load, with its
            // own bounds check, costs more than the shift it would save. `width` is 1..4 here,
            // so the shift distance stays in range.
            return (int) INT_LE.get(input, index) & (-1 >>> (Integer.SIZE - (width << 3)));
        }
        int value = 0;
        for (int i = 0; i < width; i++) {
            value |= (input[index + i] & 0xff) << (8 * i);
        }
        return value;
    }

    /// Moves an element of up to [#FAST_COPY_WIDTH] bytes as one or two eight-byte transfers.
    ///
    /// Most elements in a block are short — a few bytes of literal, or a back-reference of four
    /// to eleven — and at those lengths `System.arraycopy` costs far more in dispatch than in
    /// data movement, none of which folds away because the length is only known at run time.
    /// A fixed-width move compiles to a load and a store with no length dispatch at all.
    ///
    /// Whole eight-byte units are moved rather than exactly `length` bytes, so the transfer
    /// width is a constant; the extra bytes written past the element's end are overwritten by
    /// whatever the block emits next and never reach the caller. Elements of eight bytes or
    /// fewer — the majority — skip the second transfer, since issuing it unconditionally spends
    /// a load and a store per element on bytes nothing reads.
    ///
    /// The caller is responsible for establishing that both buffers have the full
    /// [#FAST_COPY_WIDTH] in slack before calling — near the end of a page they do not, and the
    /// exact copy runs instead.
    ///
    /// When source and target are the same array the two transfers are still correct: the
    /// second is reached only when `length` exceeds eight, which for a non-overlapping copy
    /// means the offset does too, so its source bytes lie before anything the first transfer
    /// wrote.
    private static void copyFixedWidth(byte[] source, int sourceIndex, byte[] target, int targetIndex,
                                       int length) {
        LONG_LE.set(target, targetIndex, (long) LONG_LE.get(source, sourceIndex));
        if (length > Long.BYTES) {
            LONG_LE.set(target, targetIndex + Long.BYTES,
                    (long) LONG_LE.get(source, sourceIndex + Long.BYTES));
        }
    }

    // The failure paths build their messages behind a call so that no string concatenation
    // sits inside the decode loop, where it would occupy registers the hot path needs.

    private static IOException corrupt(String detail) {
        return new IOException("Corrupt Snappy block: " + detail);
    }

    private static IOException runsPast(String element, int length, String boundary) {
        return corrupt(element + " of " + length + " bytes runs past the end of the " + boundary);
    }

    private static IOException badOffset(int offset, int decoded) {
        return corrupt("copy offset " + offset + " reaches outside the " + decoded + " bytes decoded so far");
    }

    private static IOException sizeMismatch(String what, int actual, int expected) {
        return new IOException("Snappy decompression size mismatch: " + what + " " + actual
                + ", page header expects " + expected);
    }


}
