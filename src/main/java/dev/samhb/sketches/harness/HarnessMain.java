package dev.samhb.sketches.harness;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** CLI entry point running all four experimental sweeps and writing {@code results/<sketch>.csv}. */
public final class HarnessMain {
    private HarnessMain() {}

    /**
     * Runs all configured sweeps into {@code outputDir}.
     *
     * @param outputDir destination directory for CSVs
     * @param baseSeed deterministic base seed
     */
    public static void runAll(Path outputDir, long baseSeed) {
        Objects.requireNonNull(outputDir, "outputDir must not be null");
        List<Sweep> sweeps =
                List.of(
                        new HllSweep(baseSeed),
                        new CmsSweep(baseSeed),
                        new CuckooSweep(baseSeed),
                        new TDigestSweep(baseSeed));
        for (Sweep sweep : sweeps) {
            Path outPath = outputDir.resolve(sweep.name() + ".csv");
            try (CsvWriter writer = new CsvWriter(outPath)) {
                writer.header(TrialResult.CSV_COLUMNS);
                sweep.run(writer);
            }
        }
    }

    /**
     * Entry point: {@code HarnessMain [outputDir] [baseSeed]}.
     *
     * @param args optional output directory (default {@code results}) and base seed (default {@code 42})
     */
    public static void main(String[] args) {
        Path outputDir = (args.length >= 1) ? Path.of(args[0]) : Path.of("results");
        long baseSeed = (args.length >= 2) ? Long.parseLong(args[1]) : 42L;
        runAll(outputDir, baseSeed);
    }
}
