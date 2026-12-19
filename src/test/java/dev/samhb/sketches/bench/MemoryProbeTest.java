package dev.samhb.sketches.bench;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verifies the Spec 07 retained-size probe reports non-zero sizes and writes CSV output. */
class MemoryProbeTest {
    @Test
    void memoryProbeReportsNonZeroRetainedSize(@TempDir Path tempDir) throws IOException {
        List<MemoryProbe.MemoryRow> rows = MemoryProbe.measure(1024);
        assertFalse(rows.isEmpty());
        for (MemoryProbe.MemoryRow row : rows) {
            assertTrue(row.sketchSizeBytes() > 0L, () -> "sketchSizeBytes for " + row.sketch() + " " + row.config());
            assertTrue(
                    row.sketchRetainedBytes() > 0L,
                    () -> "sketchRetainedBytes for " + row.sketch() + " " + row.config());
            assertTrue(
                    row.exactRetainedBytes() > 0L, () -> "exactRetainedBytes for " + row.sketch() + " " + row.config());
            assertTrue(row.ratioVsExact() > 0.0, () -> "ratioVsExact for " + row.sketch() + " " + row.config());
        }

        Path csv = tempDir.resolve("results/memory.csv");
        MemoryProbe.writeCsv(csv, rows);
        List<String> lines = Files.readAllLines(csv);
        assertTrue(lines.size() == rows.size() + 1);
        assertTrue(lines.getFirst().contains("ratio_vs_exact"));
    }
}
