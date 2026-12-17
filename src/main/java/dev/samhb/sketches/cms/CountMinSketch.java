package dev.samhb.sketches.cms;

import dev.samhb.sketches.core.FrequencySketch;
import dev.samhb.sketches.hashing.Hasher;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Cormode &amp; Muthukrishnan (2005) Count-Min Sketch with selectable {@code LONG} ({@code long[][]})
 * and compact {@code INT} ({@code int[][]}) counter backends.
 */
public class CountMinSketch implements FrequencySketch {
    /** Counter storage backend. */
    public enum Backend {
        LONG,
        INT
    }

    protected final int w;
    protected final int d;
    protected final int mask;
    protected final Backend backend;
    protected final Hasher hasher;
    protected final HeavyHitters top;
    private final long[][] longTable;
    private final int[][] intTable;

    /**
     * Creates a Count-Min Sketch using the default {@code LONG} counter backend.
     *
     * @param dim non-null dimensions (width must be a positive power of two)
     * @param hasher non-null 128-bit hasher
     * @param topK bounded heavy-hitters capacity (&gt;= 0)
     */
    public CountMinSketch(CmsDimensions dim, Hasher hasher, int topK) {
        this(dim, hasher, topK, Backend.LONG);
    }

    protected CountMinSketch(CmsDimensions dim, Hasher hasher, int topK, Backend backend) {
        Objects.requireNonNull(dim, "dim must not be null");
        this.hasher = Objects.requireNonNull(hasher, "hasher must not be null");
        this.backend = Objects.requireNonNull(backend, "backend must not be null");
        if (dim.width() <= 0 || (dim.width() & (dim.width() - 1)) != 0 || dim.depth() <= 0) {
            throw new IllegalArgumentException(
                    "width must be a positive power of two and depth > 0: " + dim);
        }
        this.w = dim.width();
        this.d = dim.depth();
        this.mask = w - 1;
        this.top = new HeavyHitters(topK);
        if (backend == Backend.LONG) {
            this.longTable = new long[d][w];
            this.intTable = null;
        } else {
            this.longTable = null;
            this.intTable = new int[d][w];
        }
    }

    /**
     * Factory selecting either {@code "LONG"} or {@code "INT"} counter storage.
     *
     * @param dim non-null dimensions
     * @param hasher non-null 128-bit hasher
     * @param topK bounded heavy-hitters capacity (&gt;= 0)
     * @param backend {@code "LONG"} or {@code "INT"}
     * @return configured {@link CountMinSketch} instance
     */
    public static CountMinSketch of(CmsDimensions dim, Hasher hasher, int topK, String backend) {
        return new CountMinSketch(dim, hasher, topK, parseBackend(backend));
    }

    protected static Backend parseBackend(String backend) {
        Objects.requireNonNull(backend, "backend must not be null");
        return switch (backend.toUpperCase(Locale.ROOT)) {
            case "LONG" -> Backend.LONG;
            case "INT" -> Backend.INT;
            default -> throw new IllegalArgumentException("unknown backend: " + backend);
        };
    }

    @Override
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        long[] h = hasher.hash128(key, 0, key.length);
        long h1 = h[0];
        long h2 = h[1] | 1L;

        if (backend == Backend.INT) {
            // Fail closed before mutating any row if any target cell would overflow Integer.MAX_VALUE.
            for (int i = 0; i < d; i++) {
                int col = (int) (h1 + (long) i * h2) & mask;
                if (intTable[i][col] == Integer.MAX_VALUE) {
                    throw new ArithmeticException("INT counter overflow at row " + i);
                }
            }
        }

        long minAfter = Long.MAX_VALUE;
        for (int i = 0; i < d; i++) {
            int col = (int) (h1 + (long) i * h2) & mask;
            long updated = incrementCell(i, col);
            if (updated < minAfter) {
                minAfter = updated;
            }
        }
        top.offer(key, minAfter);
    }

    @Override
    public long estimateCount(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        long[] h = hasher.hash128(key, 0, key.length);
        long h1 = h[0];
        long h2 = h[1] | 1L;
        long min = Long.MAX_VALUE;
        for (int i = 0; i < d; i++) {
            int col = (int) (h1 + (long) i * h2) & mask;
            long val = getCell(i, col);
            if (val < min) {
                min = val;
            }
        }
        return min;
    }

    @Override
    public List<Map.Entry<byte[], Long>> heavyHitters() {
        return top.top();
    }

    @Override
    public long sizeInBytes() {
        long bytesPerCell = (backend == Backend.LONG) ? Long.BYTES : Integer.BYTES;
        return (long) d * (long) w * bytesPerCell;
    }

    protected final long getCell(int row, int col) {
        return (backend == Backend.LONG) ? longTable[row][col] : intTable[row][col];
    }

    final void setIntCellForTest(int row, int col, int value) {
        intTable[row][col] = value;
    }

    protected final long incrementCell(int row, int col) {
        if (backend == Backend.LONG) {
            return ++longTable[row][col];
        }
        int next = Math.addExact(intTable[row][col], 1);
        intTable[row][col] = next;
        return next;
    }
}
