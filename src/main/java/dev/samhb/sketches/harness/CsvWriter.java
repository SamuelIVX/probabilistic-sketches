package dev.samhb.sketches.harness;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Minimal RFC-4180-safe CSV writer used by all experimental sweeps. */
public final class CsvWriter implements AutoCloseable {
    private final BufferedWriter writer;

    /**
     * Opens a UTF-8 CSV writer at {@code path}, creating parent directories if needed.
     *
     * @param path non-null destination file path
     * @throws NullPointerException if {@code path} is null
     * @throws UncheckedIOException if the file cannot be created or opened
     */
    public CsvWriter(Path path) {
        Objects.requireNonNull(path, "path must not be null");
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            this.writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to open CSV writer: " + path, e);
        }
    }

    /**
     * Writes the CSV header row.
     *
     * @param cols column names
     */
    public void header(String... cols) {
        row((Object[]) cols);
    }

    /**
     * Writes a single CSV data row.
     *
     * @param values row values in header order
     */
    public void row(Object... values) {
        Objects.requireNonNull(values, "values must not be null");
        try {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < values.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                String s = String.valueOf(values[i]);
                if (s.indexOf(',') >= 0
                        || s.indexOf('"') >= 0
                        || s.indexOf('\n') >= 0
                        || s.indexOf('\r') >= 0) {
                    sb.append('"').append(s.replace("\"", "\"\"")).append('"');
                } else {
                    sb.append(s);
                }
            }
            sb.append('\n');
            writer.write(sb.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("failed to write CSV row", e);
        }
    }

    /** Writes a {@link TrialResult} row in canonical {@link TrialResult#CSV_COLUMNS} order. */
    public void writeResult(TrialResult result) {
        Objects.requireNonNull(result, "result must not be null");
        row(result.toCsvRow());
    }

    /** Flushes buffered CSV output. */
    public void flush() {
        try {
            writer.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to flush CSV writer", e);
        }
    }

    @Override
    public void close() {
        IOException primary = null;
        try {
            writer.flush();
        } catch (IOException e) {
            primary = e;
        } finally {
            try {
                writer.close();
            } catch (IOException e) {
                if (primary != null) {
                    primary.addSuppressed(e);
                } else {
                    primary = e;
                }
            }
        }
        if (primary != null) {
            throw new UncheckedIOException("failed to close CSV writer", primary);
        }
    }
}
