package dev.morling.snappybench;

import java.io.IOException;

/// Decodes one raw Snappy block (the format Parquet pages and `Snappy.compress` produce) into an array.
public interface Decompressor {

    /// Decodes `inLen` bytes of `in` starting at `inOff`, writing exactly `outLen` bytes to
    /// `out[0, outLen)`.
    ///
    /// @throws IOException if the block is malformed or does not decode to `outLen` bytes
    void decompress(byte[] in, int inOff, int inLen, byte[] out, int outLen) throws IOException;

    /// The capacity `out` should have for this decompressor to run at its best. Decompressors that
    /// don't care return `outLen`.
    default int preferredCapacity(int inLen, int outLen) {
        return outLen;
    }
}
