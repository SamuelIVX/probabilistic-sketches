package dev.samhb.sketches.hll;

import dev.samhb.sketches.core.CardinalitySketch;
import dev.samhb.sketches.hashing.Hasher;
import java.util.Locale;
import java.util.Objects;

/**
 * Flajolet et al. (2007) HyperLogLog cardinality estimator with selectable {@code BYTE} ({@code
 * byte[m]}) and 6-bit {@code PACKED} ({@code long[]}) register backends.
 */
public class HyperLogLog implements CardinalitySketch {
    public static final int MIN_P = 4;
    public static final int MAX_P = 18;

    /** Register storage backend. */
    public enum Backend {
        BYTE,
        PACKED
    }

    protected final int p;
    protected final int m;
    protected final Hasher hasher;
    private final Backend backend;
    private byte[] byteRegisters;
    private long[] packedRegisters;

    /**
     * Creates a HyperLogLog sketch using the default {@code BYTE} backend.
     *
     * @param p precision in {@code [4, 18]} ({@code m = 2^p} registers)
     * @param hasher non-null 64-bit hasher
     */
    public HyperLogLog(int p, Hasher hasher) {
        this(p, Backend.BYTE, hasher);
    }

    protected HyperLogLog(int p, Backend backend, Hasher hasher) {
        this(p, backend, hasher, true);
    }

    protected HyperLogLog(int p, Backend backend, Hasher hasher, boolean allocateDense) {
        if (p < MIN_P || p > MAX_P) {
            throw new IllegalArgumentException("p must be in [4, 18]: " + p);
        }
        this.backend = Objects.requireNonNull(backend, "backend must not be null");
        this.hasher = Objects.requireNonNull(hasher, "hasher must not be null");
        this.p = p;
        this.m = 1 << p;
        if (allocateDense) {
            allocateDenseRegisters();
        }
    }

    protected final void allocateDenseRegisters() {
        if (backend == Backend.BYTE) {
            if (byteRegisters == null) {
                byteRegisters = new byte[m];
            }
        } else if (packedRegisters == null) {
            int numLongs = (int) (((long) m * 6L + 63L) / 64L);
            packedRegisters = new long[numLongs];
        }
    }

    protected final long denseRegisterBytes() {
        return (backend == Backend.BYTE)
                ? (long) m
                : ((long) m * 6L + 63L) / 64L * Long.BYTES;
    }

    /**
     * Factory selecting either {@code "BYTE"} or {@code "PACKED"} register storage.
     *
     * @param p precision in {@code [4, 18]}
     * @param backend {@code "BYTE"} or {@code "PACKED"}
     * @param hasher non-null 64-bit hasher
     * @return configured {@link HyperLogLog} instance
     */
    public static HyperLogLog of(int p, String backend, Hasher hasher) {
        return new HyperLogLog(p, parseBackend(backend), hasher);
    }

    protected static Backend parseBackend(String backend) {
        Objects.requireNonNull(backend, "backend must not be null");
        return switch (backend.toUpperCase(Locale.ROOT)) {
            case "BYTE" -> Backend.BYTE;
            case "PACKED" -> Backend.PACKED;
            default -> throw new IllegalArgumentException("unknown backend: " + backend);
        };
    }

    @Override
    public void add(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        long h = hasher.hash64(key, 0, key.length);
        int idx = (int) (h >>> (64 - p));
        long w = (h << p) | (1L << (p - 1));
        int rho = Long.numberOfLeadingZeros(w) + 1;
        if (rho > getRegister(idx)) {
            setRegister(idx, rho);
        }
    }

    @Override
    public double estimateCardinality() {
        double sum = 0.0;
        int zeros = 0;
        for (int j = 0; j < m; j++) {
            int r = getRegister(j);
            sum += 1.0 / (1L << r);
            if (r == 0) {
                zeros++;
            }
        }
        double e = Alpha.forM(m) * m * m / sum;
        if (e <= 2.5 * m && zeros != 0) {
            return LinearCounting.estimate(m, zeros);
        }
        return e;
    }

    @Override
    public long sizeInBytes() {
        return (backend == Backend.BYTE)
                ? (long) byteRegisters.length
                : (long) packedRegisters.length * Long.BYTES;
    }

    /**
     * Merges {@code other} into this sketch using element-wise register maximum. Both sketches must
     * have the same precision {@code p} and use the same hash function/seed for accurate estimates.
     * Supports merging across {@code BYTE} and {@code PACKED} backends.
     *
     * @param other non-null sketch with identical precision {@code p}
     * @throws NullPointerException if {@code other} is null
     * @throws IllegalArgumentException if {@code other} has a different precision
     */
    public void merge(HyperLogLog other) {
        Objects.requireNonNull(other, "other must not be null");
        if (other.p != this.p) {
            throw new IllegalArgumentException(
                    "precision mismatch: this p=" + this.p + ", other p=" + other.p);
        }
        Hasher.requireCompatible(this.hasher, other.hasher);
        if (this.backend == Backend.BYTE && other.backend == Backend.BYTE) {
            for (int j = 0; j < m; j++) {
                int a = this.byteRegisters[j] & 0xFF;
                int b = other.byteRegisters[j] & 0xFF;
                if (b > a) {
                    this.byteRegisters[j] = (byte) b;
                }
            }
            return;
        }
        for (int j = 0; j < m; j++) {
            int a = this.getRegister(j);
            int b = other.getRegister(j);
            if (b > a) {
                this.setRegister(j, b);
            }
        }
    }

    /**
     * Returns the register value at {@code idx} in {@code [0, m)}. Exposed for packed-vs-byte
     * equivalence verification.
     *
     * @param idx register index in {@code [0, m)}
     * @return stored register value
     */
    public int getRegister(int idx) {
        Objects.checkIndex(idx, m);
        if (backend == Backend.BYTE) {
            return byteRegisters[idx] & 0xFF;
        }
        int bitOffset = idx * 6;
        int wordIdx = bitOffset >>> 6;
        int bitInWord = bitOffset & 63;
        if (bitInWord <= 58) {
            return (int) ((packedRegisters[wordIdx] >>> bitInWord) & 0x3FL);
        }
        int loBits = 64 - bitInWord;
        long lo = packedRegisters[wordIdx] >>> bitInWord;
        long hi = packedRegisters[wordIdx + 1] << loBits;
        return (int) ((lo | hi) & 0x3FL);
    }

    protected void setRegister(int idx, int rho) {
        if (backend == Backend.BYTE) {
            byteRegisters[idx] = (byte) rho;
            return;
        }
        int bitOffset = idx * 6;
        int wordIdx = bitOffset >>> 6;
        int bitInWord = bitOffset & 63;
        long val = rho & 0x3FL;
        if (bitInWord <= 58) {
            long mask = 0x3FL << bitInWord;
            packedRegisters[wordIdx] = (packedRegisters[wordIdx] & ~mask) | (val << bitInWord);
            return;
        }
        int loBits = 64 - bitInWord;
        int hiBits = 6 - loBits;
        long loMask = 0x3FL << bitInWord;
        packedRegisters[wordIdx] = (packedRegisters[wordIdx] & ~loMask) | (val << bitInWord);
        long hiMask = (1L << hiBits) - 1L;
        packedRegisters[wordIdx + 1] =
                (packedRegisters[wordIdx + 1] & ~hiMask) | (val >>> loBits);
    }

    protected final int registerCount() {
        return m;
    }

    /** Returns the configured precision {@code p} in {@code [4, 18]}. */
    public final int precision() {
        return p;
    }

    /** Returns the register storage backend ({@code BYTE} or {@code PACKED}). */
    public final Backend backend() {
        return backend;
    }

    /** Returns the configured {@link Hasher} instance. */
    public final Hasher hasher() {
        return hasher;
    }

    /**
     * Reconstructs a dense {@link HyperLogLog} from a validated register snapshot.
     *
     * @param p precision in {@code [4, 18]}
     * @param backend target register storage backend
     * @param hasher non-null hasher matching the snapshot's hash identity
     * @param registers register values of length {@code 2^p}, each in {@code [0, 65 - p]} ({@code 0}
     *     is valid for empty registers)
     * @return reconstructed {@link HyperLogLog}
     */
    public static HyperLogLog fromRegisters(
            int p, Backend backend, Hasher hasher, int[] registers) {
        Objects.requireNonNull(registers, "registers must not be null");
        HyperLogLog hll = new HyperLogLog(p, backend, hasher);
        if (registers.length != hll.m) {
            throw new IllegalArgumentException(
                    "register length mismatch: expected " + hll.m + ", got " + registers.length);
        }
        int maxRank = 65 - p;
        for (int j = 0; j < hll.m; j++) {
            int r = registers[j];
            if (r < 0 || r > maxRank) {
                throw new IllegalArgumentException(
                        "register value out of [0, " + maxRank + "] at " + j + ": " + r);
            }
            if (r != 0) {
                hll.setRegister(j, r);
            }
        }
        return hll;
    }
}
