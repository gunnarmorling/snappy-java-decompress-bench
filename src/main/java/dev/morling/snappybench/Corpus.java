package dev.morling.snappybench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// A directory of raw Snappy blocks plus a `manifest.txt` with one line per block:
/// `file kind encoding compressedBytes uncompressedBytes` (the format `fixtures/extract_pages.py` writes).
public record Corpus(String name, byte[][] blocks, int[] uncompressedSizes, long uncompressedBytes) {

    public static Corpus load(Path dir) throws IOException {
        Path manifest = dir.resolve("manifest.txt");
        if (!Files.isRegularFile(manifest)) {
            throw new IOException(manifest + " not found; create the corpora with fixtures/make_corpora.sh");
        }
        List<byte[]> blocks = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        long total = 0;
        for (String line : Files.readAllLines(manifest)) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 5) {
                continue;
            }
            byte[] block = Files.readAllBytes(dir.resolve(f[0]));
            if (block.length != Integer.parseInt(f[3])) {
                throw new IOException(f[0] + ": " + block.length + " bytes, manifest says " + f[3]);
            }
            int size = Integer.parseInt(f[4]);
            blocks.add(block);
            sizes.add(size);
            total += size;
        }
        if (blocks.isEmpty()) {
            throw new IOException(manifest + " lists no blocks");
        }
        return new Corpus(dir.getFileName().toString(), blocks.toArray(new byte[0][]),
                sizes.stream().mapToInt(Integer::intValue).toArray(), total);
    }
}
