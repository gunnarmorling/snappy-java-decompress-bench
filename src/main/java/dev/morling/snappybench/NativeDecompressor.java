package dev.morling.snappybench;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/// The Snappy object files of `native/build.sh`'s clang build of snappy-java, linked with a one-function
/// shim instead of snappy-java's JNI code, called through FFM straight on the heap arrays
/// (`Linker.Option.critical`): no snappy-java, no JNI and no copy.
public final class NativeDecompressor implements Decompressor {

    private final MethodHandle decompress;

    /// @param name the build to load, `clang`; loads `native/out/libsnappy-<name>.so` (`.dylib` on macOS),
    ///     or the directory given by the `snappybench.native.dir` system property
    public NativeDecompressor(String name) {
        Path dir = Path.of(System.getProperty("snappybench.native.dir", "native/out"));
        Path lib = dir.resolve(System.mapLibraryName("snappy-" + name));
        if (!Files.isRegularFile(lib)) {
            throw new IllegalStateException(lib + " not found; build it with native/build.sh");
        }
        SymbolLookup lookup = SymbolLookup.libraryLookup(lib, Arena.global());
        decompress = Linker.nativeLinker().downcallHandle(
                lookup.find("hw_snappy_decompress").orElseThrow(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG),
                Linker.Option.critical(true));
    }

    @Override
    public void decompress(byte[] in, int inOff, int inLen, byte[] out, int outLen) throws IOException {
        int status;
        try {
            status = (int) decompress.invokeExact(MemorySegment.ofArray(in).asSlice(inOff, inLen), (long) inLen,
                    MemorySegment.ofArray(out), (long) outLen);
        }
        catch (Throwable t) {
            throw new IllegalStateException(t);
        }
        if (status != 0) {
            throw new IOException("native Snappy rejected the block");
        }
    }
}
