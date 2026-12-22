package dev.samhb.sketches.cms;

import dev.samhb.sketches.hashing.Hasher;
import java.util.Objects;

/**
 * Conservative-update Count-Min Sketch: increments only the minimum-valued counters among the
 * {@code d} hashed cells for a key, reducing over-count without extra memory.
 *
 * <p>Note: conservative updates are nonlinear, so {@link #merge(CountMinSketch)} performs
 * element-wise counter summation that preserves the no-undercount upper bound against exact
 * counts, but need not equal a single-pass conservative sketch. Not thread-safe.
 */
public final class ConservativeCountMin extends CountMinSketch {
    private final int[] scratchCols;

    /**
     * Creates a conservative-update Count-Min Sketch using the default {@code LONG} backend.
     *
     * @param dim non-null dimensions
     * @param hasher non-null 128-bit hasher
     * @param topK bounded heavy-hitters capacity (&gt;= 0)
     */
    public ConservativeCountMin(CmsDimensions dim, Hasher hasher, int topK) {
        this(dim, hasher, topK, Backend.LONG);
    }

    private ConservativeCountMin(CmsDimensions dim, Hasher hasher, int topK, Backend backend) {
        super(dim, hasher, topK, backend);
        this.scratchCols = new int[d];
    }

    /**
     * Factory selecting either {@code "LONG"} or {@code "INT"} counter storage.
     *
     * @param dim non-null dimensions
     * @param hasher non-null 128-bit hasher
     * @param topK bounded heavy-hitters capacity (&gt;= 0)
     * @param backend {@code "LONG"} or {@code "INT"}
     * @return configured {@link ConservativeCountMin} instance
     */
    public static ConservativeCountMin of(
            CmsDimensions dim, Hasher hasher, int topK, String backend) {
        return new ConservativeCountMin(dim, hasher, topK, parseBackend(backend));
    }

    @Override
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        hasher.hash128(key, 0, key.length, hashOut);
        long h1 = hashOut[0];
        long h2 = hashOut[1] | 1L;

        int[] cols = scratchCols;
        long min = Long.MAX_VALUE;
        for (int i = 0; i < d; i++) {
            int col = (int) (h1 + (long) i * h2) & mask;
            cols[i] = col;
            long val = getCell(i, col);
            if (val < min) {
                min = val;
            }
        }

        if (backend == Backend.INT && min == Integer.MAX_VALUE) {
            throw new ArithmeticException("INT counter overflow on conservative update");
        }
        if (backend == Backend.LONG && min == Long.MAX_VALUE) {
            throw new ArithmeticException("LONG counter overflow on conservative update");
        }

        for (int i = 0; i < d; i++) {
            if (getCell(i, cols[i]) == min) {
                incrementCell(i, cols[i]);
            }
        }
        top.offer(key, min + 1L);
    }

    @Override
    public long sizeInBytes() {
        return super.sizeInBytes() + (long) scratchCols.length * Integer.BYTES;
    }
}
