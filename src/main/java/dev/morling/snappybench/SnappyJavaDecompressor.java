package dev.morling.snappybench;

import java.io.IOException;

import org.xerial.snappy.Snappy;

/// snappy-java (xerial) through JNI: the native library it bundles for this platform, or a rebuilt one
/// ([SnappyJavaLibrary]).
public final class SnappyJavaDecompressor implements Decompressor {

    @Override
    public void decompress(byte[] in, int inOff, int inLen, byte[] out, int outLen) throws IOException {
        int n = Snappy.uncompress(in, inOff, inLen, out, 0);
        if (n != outLen) {
            throw new IOException("snappy-java decoded " + n + " bytes, expected " + outLen);
        }
    }
}
