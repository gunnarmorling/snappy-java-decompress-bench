package dev.morling.snappybench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Points snappy-java at a rebuilt `libsnappyjava.so` (from `native/build.sh`) instead of the
/// library it bundles. snappy-java reads the override once, when it first loads its library, so [#use] must
/// run before the first call into snappy-java in this JVM.
final class SnappyJavaLibrary {

    private static final String NAME = "libsnappyjava.so";

    private SnappyJavaLibrary() {
    }

    /// @param build `gcc` or `clang`: loads `native/out/snappy-java-<build>/libsnappyjava.so`, or the
    ///     same under the directory given by the `snappybench.native.dir` system property
    /// @return the library snappy-java will load
    static Path use(String build) {
        Path dir = Path.of(System.getProperty("snappybench.native.dir", "native/out"))
                .resolve("snappy-java-" + build).toAbsolutePath();
        Path lib = dir.resolve(NAME);
        if (!Files.isRegularFile(lib)) {
            throw new IllegalStateException(lib + " not found; build it with native/build.sh");
        }
        System.setProperty("org.xerial.snappy.lib.path", dir.toString());
        System.setProperty("org.xerial.snappy.lib.name", NAME);
        return lib;
    }

    /// Fails unless `lib` is mapped into this process. snappy-java falls back to its bundled library when
    /// the override can't be used, which would silently measure the wrong library.
    static void checkLoaded(Path lib) throws IOException {
        String maps = Files.readString(Path.of("/proc/self/maps"));
        if (!maps.contains(lib.toRealPath().toString())) {
            throw new IllegalStateException("snappy-java did not load " + lib);
        }
    }
}
