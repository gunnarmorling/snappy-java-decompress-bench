package dev.morling.snappybench;

/// The contenders, by the names the benchmark's `decompressor` parameter takes.
public final class Decompressors {

    private Decompressors() {
    }

    /// @param vectorWidth bytes moved per element by the Vector API decompressor, 16 or 32
    public static Decompressor create(String name, int vectorWidth) {
        return switch (name) {
            case "snappy-java", "snappy-java-gcc", "snappy-java-clang" -> new SnappyJavaDecompressor();
            case "native-clang" -> new NativeDecompressor("clang");
            case "java-plain" -> new PlainJavaDecompressor();
            case "aircompressor" -> new AircompressorDecompressor();
            case "java-vector", "java-vector-roomy" -> new VectorJavaDecompressor(vectorWidth);
            default -> throw new IllegalArgumentException("unknown decompressor " + name);
        };
    }

    /// The build of snappy-java's library a contender runs on: `gcc` or `clang` for a rebuilt one, `null`
    /// for the library snappy-java bundles (and for contenders that don't use snappy-java).
    public static String snappyJavaBuild(String name) {
        return switch (name) {
            case "snappy-java-gcc" -> "gcc";
            case "snappy-java-clang" -> "clang";
            default -> null;
        };
    }

    /// The `-roomy` variants decode into destination arrays sized to [Decompressor#preferredCapacity];
    /// the others into arrays of exactly the uncompressed size.
    public static boolean roomy(String name) {
        return name.endsWith("-roomy");
    }
}
