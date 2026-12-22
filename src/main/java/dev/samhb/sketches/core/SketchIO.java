package dev.samhb.sketches.core;

import dev.samhb.sketches.cms.CmsDimensions;
import dev.samhb.sketches.cms.CountMinSketch;
import dev.samhb.sketches.cuckoo.BloomFilter;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.tdigest.Centroid;
import dev.samhb.sketches.tdigest.MergingDigest;
import dev.samhb.sketches.tdigest.ScaleFunction;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

/**
 * Versioned binary serialization for core sketches ({@link HyperLogLog}, {@link CountMinSketch},
 * {@link MergingDigest}, and {@link BloomFilter}) with magic bytes, format version, sketch type
 * tag, and {@link Hasher.HashIdentity} header validation.
 *
 * <p>All readers fail closed on bad magic bytes, unsupported versions, type mismatches, incompatible
 * hash identities, truncated streams, or invalid dimensions.
 */
public final class SketchIO {
    private static final byte[] MAGIC = {'P', 'S', 'K', '1'};
    private static final int FORMAT_VERSION = 1;

    private static final byte TAG_HLL = 1;
    private static final byte TAG_CMS = 2;
    private static final byte TAG_TDIGEST = 3;
    private static final byte TAG_BLOOM = 4;

    private static final int MAX_WORDS = Integer.MAX_VALUE;
    private static final int MAX_CENTROIDS = 1_000_000;
    /** Default maximum deserialized payload backing size (64 MiB) to fail closed against CWE-789. */
    public static final long MAX_SNAPSHOT_BYTES = 64L * 1024L * 1024L;

    private SketchIO() {}

    /** Serializes a base {@link HyperLogLog} sketch to {@code out}. */
    public static void writeHll(HyperLogLog hll, OutputStream out) throws IOException {
        Objects.requireNonNull(hll, "hll must not be null");
        Objects.requireNonNull(out, "out must not be null");
        if (hll.getClass() != HyperLogLog.class) {
            throw new IllegalArgumentException(
                    "unsupported HyperLogLog subclass for SketchIO: " + hll.getClass().getName());
        }
        DataOutputStream dos = new DataOutputStream(out);
        writeHeader(dos, TAG_HLL, hll.hasher().identity());
        dos.writeInt(hll.precision());
        dos.writeByte(hll.backend().ordinal());
        int m = 1 << hll.precision();
        for (int j = 0; j < m; j++) {
            dos.writeByte(hll.getRegister(j));
        }
        dos.flush();
    }

    /** Deserializes a {@link HyperLogLog} sketch, failing closed on incompatible hasher. */
    public static HyperLogLog readHll(InputStream in, Hasher hasher) throws IOException {
        Objects.requireNonNull(in, "in must not be null");
        Objects.requireNonNull(hasher, "hasher must not be null");
        DataInputStream dis = new DataInputStream(in);
        readAndValidateHeader(dis, TAG_HLL, hasher);
        int p = dis.readInt();
        if (p < HyperLogLog.MIN_P || p > HyperLogLog.MAX_P) {
            throw new IllegalArgumentException("invalid HLL precision: " + p);
        }
        int backendOrdinal = dis.readUnsignedByte();
        HyperLogLog.Backend[] backends = HyperLogLog.Backend.values();
        if (backendOrdinal >= backends.length) {
            throw new IllegalArgumentException("invalid HLL backend ordinal: " + backendOrdinal);
        }
        int m = 1 << p;
        int maxRank = 65 - p;
        int[] regs = new int[m];
        for (int j = 0; j < m; j++) {
            int r = dis.readUnsignedByte();
            if (r > maxRank) {
                throw new IllegalArgumentException(
                        "HLL register rank out of [0, " + maxRank + "] at " + j + ": " + r);
            }
            regs[j] = r;
        }
        return HyperLogLog.fromRegisters(p, backends[backendOrdinal], hasher, regs);
    }

    /**
     * Serializes a plain {@link CountMinSketch} counter table to {@code out} (excludes top-K cache).
     * Rejects subclasses such as {@code ConservativeCountMin} so conservative-update behavior is
     * never silently dropped on restore.
     */
    public static void writeCms(CountMinSketch cms, OutputStream out) throws IOException {
        Objects.requireNonNull(cms, "cms must not be null");
        Objects.requireNonNull(out, "out must not be null");
        if (cms.getClass() != CountMinSketch.class) {
            throw new IllegalArgumentException(
                    "unsupported CountMinSketch subclass for SketchIO: " + cms.getClass().getName());
        }
        DataOutputStream dos = new DataOutputStream(out);
        writeHeader(dos, TAG_CMS, cms.hasher().identity());
        dos.writeInt(cms.width());
        dos.writeInt(cms.depth());
        dos.writeByte(cms.backend().ordinal());
        for (int row = 0; row < cms.depth(); row++) {
            for (int col = 0; col < cms.width(); col++) {
                if (cms.backend() == CountMinSketch.Backend.INT) {
                    dos.writeInt((int) cms.cellAt(row, col));
                } else {
                    dos.writeLong(cms.cellAt(row, col));
                }
            }
        }
        dos.flush();
    }

    /** Deserializes a {@link CountMinSketch}, failing closed on incompatible hasher or dims. */
    public static CountMinSketch readCms(InputStream in, Hasher hasher) throws IOException {
        Objects.requireNonNull(in, "in must not be null");
        Objects.requireNonNull(hasher, "hasher must not be null");
        DataInputStream dis = new DataInputStream(in);
        readAndValidateHeader(dis, TAG_CMS, hasher);
        int w = dis.readInt();
        int d = dis.readInt();
        CmsDimensions dim = new CmsDimensions(w, d);
        int backendOrdinal = dis.readUnsignedByte();
        CountMinSketch.Backend[] backends = CountMinSketch.Backend.values();
        if (backendOrdinal >= backends.length) {
            throw new IllegalArgumentException("invalid CMS backend ordinal: " + backendOrdinal);
        }
        CountMinSketch.Backend backend = backends[backendOrdinal];
        int total = Math.multiplyExact(w, d);
        long bytesPerCell = (backend == CountMinSketch.Backend.INT) ? Integer.BYTES : Long.BYTES;
        long payloadBytes = (long) total * bytesPerCell;
        if (payloadBytes > MAX_SNAPSHOT_BYTES) {
            throw new IllegalArgumentException(
                    "CMS snapshot exceeds MAX_SNAPSHOT_BYTES (" + MAX_SNAPSHOT_BYTES + "): " + payloadBytes);
        }
        long[] cells = new long[total];
        for (int i = 0; i < total; i++) {
            cells[i] = (backend == CountMinSketch.Backend.INT) ? dis.readInt() : dis.readLong();
        }
        return CountMinSketch.fromCells(dim, backend, hasher, 0, cells);
    }

    /** Serializes a flushed {@link MergingDigest} snapshot to {@code out}. */
    public static void writeTDigest(MergingDigest digest, OutputStream out) throws IOException {
        Objects.requireNonNull(digest, "digest must not be null");
        Objects.requireNonNull(out, "out must not be null");
        Centroid[] centroids = digest.centroids();
        DataOutputStream dos = new DataOutputStream(out);
        writeHeader(dos, TAG_TDIGEST, null);
        dos.writeDouble(digest.compression());
        dos.writeUTF(scaleName(digest.scale()));
        dos.writeDouble(digest.min());
        dos.writeDouble(digest.max());
        dos.writeDouble(digest.totalWeight());
        dos.writeBoolean(digest.isUniformCollapsed());
        dos.writeInt(centroids.length);
        for (Centroid c : centroids) {
            dos.writeDouble(c.mean());
            dos.writeDouble(c.weight());
        }
        dos.flush();
    }

    /** Deserializes a {@link MergingDigest}, failing closed on malformed metadata or centroids. */
    public static MergingDigest readTDigest(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in must not be null");
        DataInputStream dis = new DataInputStream(in);
        readAndValidateHeader(dis, TAG_TDIGEST, null);
        double compression = dis.readDouble();
        String scaleName = dis.readUTF();
        ScaleFunction scale = parseScale(scaleName);
        double min = dis.readDouble();
        double max = dis.readDouble();
        double totalWeight = dis.readDouble();
        boolean uniformCollapsed = dis.readBoolean();
        int count = dis.readInt();
        if (count < 0 || count > MAX_CENTROIDS) {
            throw new IllegalArgumentException("invalid centroid count: " + count);
        }
        double[] means = new double[count];
        double[] weights = new double[count];
        for (int i = 0; i < count; i++) {
            means[i] = dis.readDouble();
            weights[i] = dis.readDouble();
            if (!Double.isFinite(means[i]) || !Double.isFinite(weights[i]) || weights[i] < 0.0) {
                throw new IllegalArgumentException("invalid centroid at index " + i);
            }
        }
        return MergingDigest.fromCentroids(
                compression, scale, min, max, totalWeight, uniformCollapsed, means, weights);
    }

    /** Serializes a {@link BloomFilter} bitset to {@code out}. */
    public static void writeBloom(BloomFilter bloom, OutputStream out) throws IOException {
        Objects.requireNonNull(bloom, "bloom must not be null");
        Objects.requireNonNull(out, "out must not be null");
        DataOutputStream dos = new DataOutputStream(out);
        writeHeader(dos, TAG_BLOOM, bloom.hasher().identity());
        dos.writeLong(bloom.bitCount());
        dos.writeInt(bloom.hashCount());
        long[] words = bloom.copyWords();
        dos.writeInt(words.length);
        for (long word : words) {
            dos.writeLong(word);
        }
        dos.flush();
    }

    /** Deserializes a {@link BloomFilter}, failing closed on incompatible hasher or bit counts. */
    public static BloomFilter readBloom(InputStream in, Hasher hasher) throws IOException {
        Objects.requireNonNull(in, "in must not be null");
        Objects.requireNonNull(hasher, "hasher must not be null");
        DataInputStream dis = new DataInputStream(in);
        readAndValidateHeader(dis, TAG_BLOOM, hasher);
        long bitCount = dis.readLong();
        int hashCount = dis.readInt();
        int numWords = dis.readInt();
        if (numWords <= 0 || numWords > MAX_WORDS) {
            throw new IllegalArgumentException("invalid Bloom word count: " + numWords);
        }
        long payloadBytes = (long) numWords * Long.BYTES;
        if (payloadBytes > MAX_SNAPSHOT_BYTES) {
            throw new IllegalArgumentException(
                    "Bloom snapshot exceeds MAX_SNAPSHOT_BYTES (" + MAX_SNAPSHOT_BYTES + "): " + payloadBytes);
        }
        if (bitCount != (long) numWords * Long.SIZE) {
            throw new IllegalArgumentException(
                    "Bloom bitCount mismatch: expected "
                            + ((long) numWords * Long.SIZE)
                            + ", got "
                            + bitCount);
        }
        int maxHashes = BloomFilter.maxHashCount(bitCount);
        if (hashCount < 1 || hashCount > maxHashes) {
            throw new IllegalArgumentException(
                    "invalid Bloom hashCount (expected [1, " + maxHashes + "]): " + hashCount);
        }
        long[] words = new long[numWords];
        for (int i = 0; i < numWords; i++) {
            words[i] = dis.readLong();
        }
        return BloomFilter.fromWords(bitCount, hashCount, hasher, words);
    }

    private static String scaleName(ScaleFunction scale) {
        if (scale == ScaleFunction.K0) {
            return "K0";
        }
        if (scale == ScaleFunction.K1) {
            return "K1";
        }
        if (scale == ScaleFunction.K2) {
            return "K2";
        }
        throw new IllegalArgumentException("unsupported ScaleFunction for SketchIO: " + scale);
    }

    private static ScaleFunction parseScale(String name) {
        return switch (name) {
            case "K0" -> ScaleFunction.K0;
            case "K1" -> ScaleFunction.K1;
            case "K2" -> ScaleFunction.K2;
            default -> throw new IllegalArgumentException("unknown ScaleFunction: " + name);
        };
    }

    private static void writeHeader(DataOutputStream dos, byte tag, Hasher.HashIdentity id)
            throws IOException {
        dos.write(MAGIC);
        dos.writeInt(FORMAT_VERSION);
        dos.writeByte(tag);
        if (tag != TAG_TDIGEST && id == null) {
            throw new IllegalArgumentException(
                    "hasher must declare a non-null HashIdentity for SketchIO");
        }
        dos.writeBoolean(id != null);
        if (id != null) {
            dos.writeUTF(id.algorithm());
            dos.writeInt(id.version());
            dos.writeLong(id.seed());
            dos.writeUTF(id.keyEncoding());
        }
    }

    private static void readAndValidateHeader(
            DataInputStream dis, byte expectedTag, Hasher expectedHasher) throws IOException {
        byte[] magic = new byte[MAGIC.length];
        dis.readFully(magic);
        for (int i = 0; i < MAGIC.length; i++) {
            if (magic[i] != MAGIC[i]) {
                throw new IllegalArgumentException("invalid SketchIO magic bytes");
            }
        }
        int version = dis.readInt();
        if (version != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported SketchIO format version: " + version);
        }
        byte tag = dis.readByte();
        if (tag != expectedTag) {
            throw new IllegalArgumentException(
                    "sketch type tag mismatch: expected " + expectedTag + ", got " + tag);
        }
        boolean hasIdentity = dis.readBoolean();
        if (expectedHasher == null) {
            if (hasIdentity) {
                throw new IllegalArgumentException("unexpected hash identity in header");
            }
            return;
        }
        if (!hasIdentity) {
            throw new IllegalArgumentException("missing hash identity in header");
        }
        String algorithm = dis.readUTF();
        int hashVersion = dis.readInt();
        long seed = dis.readLong();
        String keyEncoding = dis.readUTF();
        Hasher.HashIdentity stored =
                new Hasher.HashIdentity(algorithm, hashVersion, seed, keyEncoding);
        Hasher.HashIdentity actual = expectedHasher.identity();
        if (actual == null || !stored.equals(actual)) {
            throw new IllegalArgumentException(
                    "incompatible hash identity: stored=" + stored + ", expected=" + actual);
        }
    }
}
