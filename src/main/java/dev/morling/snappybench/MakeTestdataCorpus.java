package dev.morling.snappybench;

import java.nio.file.Files;
import java.nio.file.Path;

import org.xerial.snappy.Snappy;

/// Compresses one file with snappy-java into a one-block corpus: `<outDir>/<name>.snappy` plus
/// `manifest.txt`. Usage: `MakeTestdataCorpus <file> <outDir>`.
public final class MakeTestdataCorpus {

    private MakeTestdataCorpus() {
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        Path dir = Files.createDirectories(Path.of(args[1]));
        byte[] in = Files.readAllBytes(file);
        byte[] compressed = Snappy.compress(in);
        String name = file.getFileName() + ".snappy";
        Files.write(dir.resolve(name), compressed);
        Files.writeString(dir.resolve("manifest.txt"),
                name + " data PLAIN " + compressed.length + " " + in.length + "\n");
    }
}
