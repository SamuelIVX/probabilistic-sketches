package dev.samhb.sketches.cms;

import dev.samhb.sketches.core.FrequencySketch;
import dev.samhb.sketches.hashing.Hasher;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Cormode &amp; Muthukrishnan (2005) Count-Min Sketch with selectable flat 1D {@code LONG}
 * ({@code long[]}) and compact {@code INT} ({@code int[]}) counter backends. Not thread-safe;
 * confine each instance to a single thread.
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
    protected final long[] hashOut = new long[2];
    private final long[] longTable;
    private final int[] intTable;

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
        int totalCells = Math.multiplyExact(d, w);
        if (backend == Backend.LONG) {
            this.longTable = new long[totalCells];
            this.intTable = null;
        } else {
            this.longTable = null;
            this.intTable = new int[totalCells];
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
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;

        if (backend == Backend.INT) {
            // Fail closed before mutating any row if any target cell would overflow Integer.MAX_VALUE.
            for (int i = 0, base = 0; i < d; i++, base += w) {
                int col = (int) (h1 + (long) i * h2) & mask;
                if (intTable[base + col] == Integer.MAX_VALUE) {
                    throw new ArithmeticException("INT counter overflow at row " + i);
                }
            }
            long minAfter = Long.MAX_VALUE;
            for (int i = 0, base = 0; i < d; i++, base += w) {
                int idx = base + ((int) (h1 + (long) i * h2) & mask);
                int updated = ++intTable[idx];
                if (updated < minAfter) {
                    minAfter = updated;
                }
            }
            top.offer(key, minAfter);
            return;
        }

        // Fail closed before mutating any row if any target cell would overflow Long.MAX_VALUE.
        for (int i = 0, base = 0; i < d; i++, base += w) {
            int col = (int) (h1 + (long) i * h2) & mask;
            if (longTable[base + col] == Long.MAX_VALUE) {
                throw new ArithmeticException("LONG counter overflow at row " + i);
            }
        }
        long minAfter = Long.MAX_VALUE;
        for (int i = 0, base = 0; i < d; i++, base += w) {
            int idx = base + ((int) (h1 + (long) i * h2) & mask);
            long updated = ++longTable[idx];
            if (updated < minAfter) {
                minAfter = updated;
            }
        }
        top.offer(key, minAfter);
    }

    @Override
    public long estimateCount(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;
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
        return (long) d * (long) w * bytesPerCell
                + (long) hashOut.length * Long.BYTES
                + top.sizeInBytes();
    }

    /**
     * Merges {@code other}'s counter table into this sketch via element-wise summation. Fails
     * closed before mutating any cell if dimensions differ, hashers are incompatible, or any sum
     * would overflow the target backend. Supports merging across {@code LONG} and {@code INT}
     * backends. Clears the optional candidate {@link #heavyHitters()} cache so stale pre-merge
     * counts are never returned. Self-merge doubles counts.
     *
     * @param other non-null sketch with identical dimensions {@code (w, d)} and compatible hasher
     * @throws NullPointerException if {@code other} is null
     * @throws IllegalArgumentException if dimensions or hash identities differ
     * @throws ArithmeticException if any cell sum would overflow {@code this} backend
     */
    public void merge(CountMinSketch other) {
        Objects.requireNonNull(other, "other must not be null");
        if (other.w != this.w || other.d != this.d) {
            throw new IllegalArgumentException(
                    "dimension mismatch: this=("
                            + this.w
                            + "x"
                            + this.d
                            + "), other=("
                            + other.w
                            + "x"
                            + other.d
                            + ")");
        }
        Hasher.requireCompatible(this.hasher, other.hasher);
        int total = w * d;
        if (this.backend == Backend.INT) {
            for (int idx = 0; idx < total; idx++) {
                long rhs = (other.backend == Backend.LONG) ? other.longTable[idx] : other.intTable[idx];
                long sum = (long) this.intTable[idx] + rhs;
                if (sum > Integer.MAX_VALUE || sum < Integer.MIN_VALUE) {
                    throw new ArithmeticException("INT counter overflow on merge at cell " + idx);
                }
            }
            for (int idx = 0; idx < total; idx++) {
                long rhs = (other.backend == Backend.LONG) ? other.longTable[idx] : other.intTable[idx];
                this.intTable[idx] += (int) rhs;
            }
            top.clear();
            return;
        }
        for (int idx = 0; idx < total; idx++) {
            long rhs = (other.backend == Backend.LONG) ? other.longTable[idx] : other.intTable[idx];
            Math.addExact(this.longTable[idx], rhs);
        }
        for (int idx = 0; idx < total; idx++) {
            long rhs = (other.backend == Backend.LONG) ? other.longTable[idx] : other.intTable[idx];
            this.longTable[idx] += rhs;
        }
        top.clear();
    }

    /** Returns the table width {@code w} (power of two). */
    public final int width() {
        return w;
    }

    /** Returns the table depth {@code d}. */
    public final int depth() {
        return d;
    }

    /** Returns the counter storage backend ({@code LONG} or {@code INT}). */
    public final Backend backend() {
        return backend;
    }

    /** Returns the configured {@link Hasher} instance. */
    public final Hasher hasher() {
        return hasher;
    }

    /** Returns the counter value at {@code (row, col)}. */
    public final long cellAt(int row, int col) {
        Objects.checkIndex(row, d);
        Objects.checkIndex(col, w);
        return getCell(row, col);
    }

    /**
     * Reconstructs a {@link CountMinSketch} from a flat row-major counter snapshot of length
     * {@code width * depth}.
     */
    public static CountMinSketch fromCells(
            CmsDimensions dim, Backend backend, Hasher hasher, int topK, long[] flatCells) {
        Objects.requireNonNull(flatCells, "flatCells must not be null");
        CountMinSketch cms = new CountMinSketch(dim, hasher, topK, backend);
        int total = Math.multiplyExact(cms.d, cms.w);
        if (flatCells.length != total) {
            throw new IllegalArgumentException(
                    "cell array length mismatch: expected " + total + ", got " + flatCells.length);
        }
        if (backend == Backend.INT) {
            for (int i = 0; i < total; i++) {
                long v = flatCells[i];
                if (v < 0L || v > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("INT cell out of range at " + i + ": " + v);
                }
                cms.intTable[i] = (int) v;
            }
        } else {
            for (int i = 0; i < total; i++) {
                long v = flatCells[i];
                if (v < 0L) {
                    throw new IllegalArgumentException("LONG cell must be non-negative at " + i + ": " + v);
                }
                cms.longTable[i] = v;
            }
        }
        return cms;
    }

    protected final long getCell(int row, int col) {
        int idx = row * w + col;
        return (backend == Backend.LONG) ? longTable[idx] : intTable[idx];
    }

    final void setIntCellForTest(int row, int col, int value) {
        intTable[row * w + col] = value;
    }

    final void setLongCellForTest(int row, int col, long value) {
        longTable[row * w + col] = value;
    }

    protected final long incrementCell(int row, int col) {
        int idx = row * w + col;
        if (backend == Backend.LONG) {
            long next = Math.addExact(longTable[idx], 1L);
            longTable[idx] = next;
            return next;
        }
        int next = Math.addExact(intTable[idx], 1);
        intTable[idx] = next;
        return next;
    }
}
