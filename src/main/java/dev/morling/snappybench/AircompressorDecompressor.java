package dev.morling.snappybench;

import java.io.IOException;

import io.airlift.compress.v3.snappy.SnappyJavaDecompressor;

/// aircompressor's pure-Java Snappy decoder (`SnappyJavaDecompressor` from `io.airlift:aircompressor-v3`),
/// which reads and writes through `sun.misc.Unsafe`. Taken directly rather than through
/// `SnappyDecompressor.create()`, which would pick aircompressor's native library where one loads.
public final class AircompressorDecompressor implements Decompressor {

    private final SnappyJavaDecompressor decompressor = new SnappyJavaDecompressor();

    @Override
    public void decompress(byte[] in, int inOff, int inLen, byte[] out, int outLen) throws IOException {
        int n = decompressor.decompress(in, inOff, inLen, out, 0, outLen);
        if (n != outLen) {
            throw new IOException("aircompressor decoded " + n + " bytes, expected " + outLen);
        }
    }
}
