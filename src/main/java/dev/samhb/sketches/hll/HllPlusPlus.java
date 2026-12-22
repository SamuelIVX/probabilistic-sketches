package dev.samhb.sketches.hll;

import dev.samhb.sketches.hashing.Hasher;
import java.util.Locale;
import java.util.Objects;

/**
 * Heule et al. (2013) HyperLogLog++ cardinality estimator: 64-bit hashing (no {@code 2^32}
 * large-range correction), empirical small-to-mid-range bias subtraction, Heule linear-counting
 * switchover thresholds, and optional {@code SPARSE}-to-dense ({@code PACKED}) storage using the
 * same {@code p}-bit register index (a sparse storage optimization, not the paper's higher-precision
 * 25-bit sparse encoding). Not thread-safe; confine each instance to a single thread.
 */
public final class HllPlusPlus extends HyperLogLog {
    private static final int INITIAL_SPARSE_CAPACITY = 16;
    private static final int RHO_BITS = 7;
    private static final int RHO_MASK = (1 << RHO_BITS) - 1;

    private boolean sparse;
    private int[] sparseTable;
    private int sparseCount;

    /**
     * Creates an HLL++ sketch using the default {@code BYTE} register backend.
     *
     * @param p precision in {@code [4, 18]}
     * @param hasher non-null 64-bit hasher
     */
    public HllPlusPlus(int p, Hasher hasher) {
        super(p, Backend.BYTE, hasher);
        this.sparse = false;
    }

    private HllPlusPlus(int p, Backend backend, Hasher hasher, boolean sparse) {
        super(p, backend, hasher, !sparse);
        this.sparse = sparse;
        if (sparse) {
            int initCap = Math.min(INITIAL_SPARSE_CAPACITY, nextPow2(Math.max(2, (int) (denseRegisterBytes() / Integer.BYTES))));
            if ((long) initCap * Integer.BYTES >= denseRegisterBytes()) {
                this.sparse = false;
                allocateDenseRegisters();
            } else {
                this.sparseTable = new int[initCap];
            }
        }
    }

    /**
     * Factory selecting {@code "BYTE"}, {@code "PACKED"}, or {@code "SPARSE"} (promotes to
     * {@code PACKED} once sparse storage would reach dense packed size).
     *
     * @param p precision in {@code [4, 18]}
     * @param backend {@code "BYTE"}, {@code "PACKED"}, or {@code "SPARSE"}
     * @param hasher non-null 64-bit hasher
     * @return configured {@link HllPlusPlus} instance
     */
    public static HllPlusPlus of(int p, String backend, Hasher hasher) {
        Objects.requireNonNull(backend, "backend must not be null");
        if ("SPARSE".equals(backend.toUpperCase(Locale.ROOT))) {
            return new HllPlusPlus(p, Backend.PACKED, hasher, true);
        }
        return new HllPlusPlus(p, parseBackend(backend), hasher, false);
    }

    /** Returns whether this sketch is currently stored in sparse mode. */
    public boolean isSparse() {
        return sparse;
    }

    @Override
    public void add(byte[] key) {
        if (!sparse) {
            super.add(key);
            return;
        }
        Objects.requireNonNull(key, "key must not be null");
        long h = hasher.hash64(key, 0, key.length);
        int idx = (int) (h >>> (64 - p));
        long w = (h << p) | (1L << (p - 1));
        int rho = Long.numberOfLeadingZeros(w) + 1;
        putSparse(idx, rho);
    }

    @Override
    public int getRegister(int idx) {
        if (!sparse) {
            return super.getRegister(idx);
        }
        Objects.checkIndex(idx, m);
        int[] table = sparseTable;
        int mask = table.length - 1;
        int slot = mixIdx(idx) & mask;
        while (true) {
            int entry = table[slot];
            if (entry == 0) {
                return 0;
            }
            if ((entry >>> RHO_BITS) == idx) {
                return entry & RHO_MASK;
            }
            slot = (slot + 1) & mask;
        }
    }

    @Override
    public long sizeInBytes() {
        if (!sparse) {
            return super.sizeInBytes();
        }
        return (long) sparseTable.length * Integer.BYTES;
    }

    @Override
    public void merge(HyperLogLog other) {
        Objects.requireNonNull(other, "other must not be null");
        if (other.p != this.p) {
            throw new IllegalArgumentException(
                    "precision mismatch: this p=" + this.p + ", other p=" + other.p);
        }
        Hasher.requireCompatible(this.hasher, other.hasher);
        if (other == this) {
            return;
        }
        if (other instanceof HllPlusPlus otherPp && otherPp.sparse) {
            int[] otherTable = otherPp.sparseTable;
            for (int entry : otherTable) {
                if (entry != 0) {
                    int idx = entry >>> RHO_BITS;
                    int rho = entry & RHO_MASK;
                    if (this.sparse) {
                        putSparse(idx, rho);
                    } else if (rho > super.getRegister(idx)) {
                        super.setRegister(idx, rho);
                    }
                }
            }
            return;
        }
        if (this.sparse) {
            promoteToDense();
        }
        super.merge(other);
    }

    @Override
    public double estimateCardinality() {
        double sum;
        int zeros;
        if (!sparse) {
            sum = 0.0;
            zeros = 0;
            for (int j = 0; j < m; j++) {
                int r = super.getRegister(j);
                sum += 1.0 / (1L << r);
                if (r == 0) {
                    zeros++;
                }
            }
        } else {
            zeros = m - sparseCount;
            sum = zeros;
            for (int entry : sparseTable) {
                if (entry != 0) {
                    int r = entry & RHO_MASK;
                    sum += 1.0 / (1L << r);
                }
            }
        }
        double raw = Alpha.forM(m) * m * m / sum;
        double corrected = (raw <= 5.0 * m) ? Math.max(0.0, raw - BiasCorrection.bias(p, raw)) : raw;
        double h = (zeros != 0) ? LinearCounting.estimate(m, zeros) : corrected;
        return (h <= BiasCorrection.threshold(p)) ? h : corrected;
    }

    private void putSparse(int idx, int rho) {
        int[] table = sparseTable;
        int mask = table.length - 1;
        int slot = mixIdx(idx) & mask;
        while (true) {
            int entry = table[slot];
            if (entry == 0) {
                table[slot] = (idx << RHO_BITS) | rho;
                sparseCount++;
                if (sparseCount * 4 >= table.length * 3) {
                    growOrPromote();
                }
                return;
            }
            if ((entry >>> RHO_BITS) == idx) {
                if (rho > (entry & RHO_MASK)) {
                    table[slot] = (idx << RHO_BITS) | rho;
                }
                return;
            }
            slot = (slot + 1) & mask;
        }
    }

    private void growOrPromote() {
        long nextBytes = (long) sparseTable.length * 2L * Integer.BYTES;
        if (nextBytes >= denseRegisterBytes()) {
            promoteToDense();
            return;
        }
        int[] old = sparseTable;
        int[] grown = new int[old.length << 1];
        int mask = grown.length - 1;
        for (int entry : old) {
            if (entry != 0) {
                int idx = entry >>> RHO_BITS;
                int slot = mixIdx(idx) & mask;
                while (grown[slot] != 0) {
                    slot = (slot + 1) & mask;
                }
                grown[slot] = entry;
            }
        }
        sparseTable = grown;
    }

    private void promoteToDense() {
        allocateDenseRegisters();
        for (int entry : sparseTable) {
            if (entry != 0) {
                int idx = entry >>> RHO_BITS;
                int rho = entry & RHO_MASK;
                if (rho > super.getRegister(idx)) {
                    super.setRegister(idx, rho);
                }
            }
        }
        sparseTable = null;
        sparse = false;
    }

    private static int mixIdx(int idx) {
        int h = idx;
        h ^= h >>> 16;
        h *= 0x7feb352d;
        h ^= h >>> 15;
        return h;
    }

    private static int nextPow2(int v) {
        return v <= 1 ? 1 : (Integer.highestOneBit(v - 1) << 1);
    }
}
