package dev.samhb.sketches.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SweepTest {
    @TempDir Path tempDir;

    @Test
    void sweepReproducesIdenticalDeterministicCsvColumns_sameBaseSeed() throws IOException {
        HllSweep hll = new HllSweep(42L, new int[] {4, 6}, new long[] {50L, 500L}, 5);
        Path runA = tempDir.resolve("hll_a.csv");
        Path runB = tempDir.resolve("hll_b.csv");
        runSweepToFile(hll, runA);
        runSweepToFile(hll, runB);
        assertEquals(deterministicColumns(runA), deterministicColumns(runB));

        // Unique seeds per (config, trial) cell
        List<String> lines = Files.readAllLines(runA);
        assertEquals(String.join(",", TrialResult.CSV_COLUMNS), lines.get(0));
        Set<String> seeds = new HashSet<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] cols = lines.get(i).split(",");
            seeds.add(cols[2]);
        }
        assertEquals(lines.size() - 1, seeds.size(), "every (config, trial) cell needs a unique seed");
        assertTrue(lines.stream().anyMatch(l -> l.contains(";variant=hll,")));
        assertTrue(lines.stream().anyMatch(l -> l.contains(";variant=hllpp,")));
    }

    @Test
    void cmsSweepEmitsPerKeyRowsAndMatchesDeterministicReplay() throws IOException {
        CmsSweep cms =
                new CmsSweep(7L, new double[] {0.1}, new double[] {0.1}, new double[] {1.0}, 500L, 3);
        Path runA = tempDir.resolve("cms_a.csv");
        Path runB = tempDir.resolve("cms_b.csv");
        runSweepToFile(cms, runA);
        runSweepToFile(cms, runB);
        assertEquals(deterministicColumns(runA), deterministicColumns(runB));
        List<String> lines = Files.readAllLines(runA);
        assertEquals(1 + 3 * 6, lines.size());
    }

    @Test
    void cuckooSweepRecordsFpRateAndFailureLoadWithoutAborting() throws IOException {
        CuckooSweep cuckoo = new CuckooSweep(11L, new int[] {8}, 128L, 1_000L, 3);
        Path out = tempDir.resolve("cuckoo.csv");
        runSweepToFile(cuckoo, out);
        List<String> lines = Files.readAllLines(out);
        boolean sawFailureLoad = false;
        for (int i = 1; i < lines.size(); i++) {
            String[] cols = lines.get(i).split(",");
            if (cols[1].contains("alpha=failure")) {
                double fl = Double.parseDouble(cols[6]);
                assertTrue(fl > 0.0 && fl <= 1.0, "invalid failureLoad: " + fl);
                sawFailureLoad = true;
            }
        }
        assertTrue(sawFailureLoad, "expected failure load row from CuckooSweep");
    }

    @Test
    void tdigestSweepEmitsDigestAndHistogramCompanionSeries() throws IOException {
        TDigestSweep td =
                new TDigestSweep(19L, new int[] {50}, new String[] {"gaussian"}, 2_000L, 2);
        Path out = tempDir.resolve("tdigest.csv");
        runSweepToFile(td, out);
        List<String> lines = Files.readAllLines(out);
        boolean sawDigest = false;
        boolean sawHist = false;
        for (int i = 1; i < lines.size(); i++) {
            String[] cols = lines.get(i).split(",");
            if (cols[0].equals("tdigest")) {
                sawDigest = true;
                assertEquals("NaN", cols[4]);
            } else if (cols[0].equals("histogram")) {
                sawHist = true;
            }
        }
        assertTrue(sawDigest && sawHist);

        // E05: tie-aware rank-interval error returns 0.0 inside [cdfLower, cdf]
        dev.samhb.sketches.oracle.QuantileOracle ties = new dev.samhb.sketches.oracle.QuantileOracle();
        ties.add(1.0);
        ties.add(2.0);
        ties.add(2.0);
        ties.add(4.0);
        assertEquals(0.0, TDigestSweep.rankIntervalError(ties, 2.0, 0.5), 1e-12);
        assertEquals(0.15, TDigestSweep.rankIntervalError(ties, 2.0, 0.1), 1e-12);
        assertEquals(0.15, TDigestSweep.rankIntervalError(ties, 2.0, 0.9), 1e-12);
    }

    @Test
    void csvWriterQuotesCarriageReturns() throws IOException {
        Path out = tempDir.resolve("cr.csv");
        try (CsvWriter writer = new CsvWriter(out)) {
            writer.header("a", "b");
            writer.row("x\ry", "z");
        }
        String raw = Files.readString(out);
        assertTrue(raw.contains("\"x\ry\",z"), "expected quoted carriage return field, got: " + raw);
    }

    @Test
    void cuckooSweepEmitsAllCrossedLoadTargetsOnSmallTable() throws IOException {
        CuckooSweep small = new CuckooSweep(13L, new int[] {8}, 4L, 100L, 1);
        Path out = tempDir.resolve("cuckoo_small.csv");
        runSweepToFile(small, out);
        List<String> lines = Files.readAllLines(out);
        assertTrue(lines.stream().anyMatch(l -> l.contains("alpha=0.5")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("alpha=0.85")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("alpha=0.9")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("alpha=0.95")));
    }

    @Test
    void invalidArgsFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> new HllSweep(1L, new int[] {4}, new long[] {10}, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CmsSweep(1L, new double[] {0.1}, new double[] {0.1}, new double[] {1.0}, 10, 0));
        assertThrows(IllegalArgumentException.class, () -> new CuckooSweep(1L, new int[] {8}, 0, 10, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TDigestSweep(1L, new int[] {50}, new String[] {"gaussian"}, 10, 0));
        assertThrows(NullPointerException.class, () -> new CsvWriter(null));
        assertThrows(NullPointerException.class, () -> HarnessMain.runAll(null, 1L));
    }

    private static void runSweepToFile(Sweep sweep, Path out) {
        try (CsvWriter writer = new CsvWriter(out)) {
            writer.header(TrialResult.CSV_COLUMNS);
            sweep.run(writer);
        }
    }

    @Test
    void harnessMainParsesNamedFlagsAndPositionalArgs() {
        HarnessMain.Config def = HarnessMain.parseArgs(new String[0]);
        assertEquals(Path.of("results"), def.outputDir());
        assertEquals(42L, def.baseSeed());
        assertEquals(5, def.sweeps().size());

        HarnessMain.Config pos = HarnessMain.parseArgs(new String[] {"outDir", "99"});
        assertEquals(Path.of("outDir"), pos.outputDir());
        assertEquals(99L, pos.baseSeed());

        HarnessMain.Config flags =
                HarnessMain.parseArgs(
                        new String[] {
                            "--out", "tmp", "--seed", "7", "--trials", "10", "--max-n", "5000", "--sweeps", "hll,cms"
                        });
        assertEquals(Path.of("tmp"), flags.outputDir());
        assertEquals(7L, flags.baseSeed());
        assertEquals(10, flags.maxTrials());
        assertEquals(5000L, flags.maxN());
        assertEquals(java.util.Set.of("hll", "cms"), flags.sweeps());

        assertThrows(IllegalArgumentException.class, () -> HarnessMain.parseArgs(new String[] {"--bad", "1"}));
        assertThrows(IllegalArgumentException.class, () -> HarnessMain.parseArgs(new String[] {"--trials", "0"}));
        assertThrows(IllegalArgumentException.class, () -> HarnessMain.parseArgs(new String[] {"--max-n", "-5"}));
        assertThrows(IllegalArgumentException.class, () -> HarnessMain.parseArgs(new String[] {"--sweeps", "unknown"}));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HarnessMain.Config(Path.of("out"), 42L, null, null, java.util.Set.of("typo")));
    }

    @Test
    void bloomSweepEmitsBothBloomAndCountingBloomRows(@TempDir Path tempDir) throws IOException {
        Path csv = tempDir.resolve("bloom.csv");
        BloomSweep sweep = new BloomSweep(42L, new double[] {0.01}, 512L, 2_000L, 2);
        runSweepToFile(sweep, csv);
        List<String> lines = Files.readAllLines(csv);
        assertEquals(1 + 4, lines.size());
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("bloom,")));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("counting_bloom,")));
    }

    private static List<String> deterministicColumns(Path csv) throws IOException {
        // Exclude last 2 columns: wallclock_ns, exact_wallclock_ns
        return Files.readAllLines(csv).stream()
                .map(
                        line -> {
                            String[] parts = line.split(",");
                            StringBuilder sb = new StringBuilder();
                            for (int i = 0; i < parts.length - 2; i++) {
                                if (i > 0) sb.append(',');
                                sb.append(parts[i]);
                            }
                            return sb.toString();
                        })
                .toList();
    }
}
