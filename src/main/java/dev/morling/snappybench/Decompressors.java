package dev.morling.snappybench;

/// The contenders, by the names the benchmark's `decompressor` parameter takes.
public final class Decompressors {

    private Decompressors() {
    }

    /// @param vectorWidth bytes moved per element by the Vector API decompressor, 16 or 32
    public static Decompressor create(String name, int vectorWidth) {
        return switch (name) {
            case "snappy-java" -> new SnappyJavaDecompressor();
            case "native-gcc" -> new NativeDecompressor("gcc");
            case "native-clang" -> new NativeDecompressor("clang");
            case "java-plain" -> new PlainJavaDecompressor();            case "java-vector", "java-vector-roomy" -> new VectorJavaDecompressor(vectorWidth);
            default -> throw new IllegalArgumentException("unknown decompressor " + name);
        };
    }

    /// The `-roomy` variants decode into destination arrays sized to [Decompressor#preferredCapacity];
    /// the others into arrays of exactly the uncompressed size.
    public static boolean roomy(String name) {
        return name.endsWith("-roomy");
    }
}
