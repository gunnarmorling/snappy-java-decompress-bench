package dev.morling.snappybench;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.xerial.snappy.Snappy;

/// Single-threaded decompression of a whole corpus per operation, heap array to heap array. Every
/// decompressor's output is checked against snappy-java's before timing starts. `scripts/table.py`
/// turns operations per second into GB/s of uncompressed output.
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = { "--add-modules=jdk.incubator.vector", "--enable-native-access=ALL-UNNAMED" })
public class DecompressBenchmark {

    @Param({ "midjourney", "taxi", "urls", "html", "geo" })
    public String corpus;

    @Param({ "snappy-java", "native-gcc", "native-clang", "java-plain", "java-vector", "java-vector-roomy" })
    public String decompressor;

    @Param("16")
    public int vectorWidth;

    private Corpus data;
    private Decompressor d;
    private byte[][] out;

    @Setup
    public void setup() throws IOException {
        data = Corpus.load(Path.of(System.getProperty("snappybench.corpora", "corpora")).resolve(corpus));
        d = Decompressors.create(decompressor, vectorWidth);
        boolean roomy = Decompressors.roomy(decompressor);
        out = new byte[data.blocks().length][];
        for (int i = 0; i < out.length; i++) {
            int size = data.uncompressedSizes()[i];
            byte[] block = data.blocks()[i];
            out[i] = new byte[roomy ? d.preferredCapacity(block.length, size) : size];
            byte[] expected = new byte[size];
            Snappy.uncompress(block, 0, block.length, expected, 0);
            d.decompress(block, 0, block.length, out[i], size);
            if (!Arrays.equals(expected, 0, size, out[i], 0, size)) {
                throw new IllegalStateException(decompressor + " decodes block " + i + " of " + corpus + " wrongly");
            }
        }
    }

    @Benchmark
    public int decompressCorpus() throws IOException {
        byte[][] blocks = data.blocks();
        int[] sizes = data.uncompressedSizes();
        int sum = 0;
        for (int i = 0; i < blocks.length; i++) {
            d.decompress(blocks[i], 0, blocks[i].length, out[i], sizes[i]);
            if (sizes[i] > 0) {
                sum += out[i][0];
            }
        }
        return sum;
    }
}
