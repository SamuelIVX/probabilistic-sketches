package dev.samhb.sketches.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.samhb.sketches.cms.CmsDimensions;
import dev.samhb.sketches.cms.CountMinSketch;
import dev.samhb.sketches.cuckoo.BloomFilter;
import dev.samhb.sketches.hashing.Hasher;
import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.hashing.XxHash64;
import dev.samhb.sketches.hll.HyperLogLog;
import dev.samhb.sketches.tdigest.MergingDigest;
import dev.samhb.sketches.tdigest.ScaleFunction;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SketchIOTest {
    @Test
    void roundTripsAllFourSketchFamiliesWithExactEstimateParity() throws IOException {
        Hasher hasher = new Murmur3_128(42L);

        // HLL (BYTE & PACKED)
        for (String backend : new String[] {"BYTE", "PACKED"}) {
            HyperLogLog hll = HyperLogLog.of(10, backend, hasher);
            for (long i = 0; i < 500; i++) {
                hll.add(i);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            SketchIO.writeHll(hll, out);
            HyperLogLog restored =
                    SketchIO.readHll(new ByteArrayInputStream(out.toByteArray()), new Murmur3_128(42L));
            assertEquals(hll.estimateCardinality(), restored.estimateCardinality(), 0.0);
        }

        // CMS (LONG & INT)
        for (String backend : new String[] {"LONG", "INT"}) {
            CountMinSketch cms = CountMinSketch.of(new CmsDimensions(64, 4), hasher, 3, backend);
            for (long i = 0; i < 200; i++) {
                cms.add(i % 25);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            SketchIO.writeCms(cms, out);
            CountMinSketch restored =
                    SketchIO.readCms(new ByteArrayInputStream(out.toByteArray()), new Murmur3_128(42L));
            for (long k = 0; k < 25; k++) {
                byte[] key = LongCodec.toBytes(k);
                assertEquals(cms.estimateCount(key), restored.estimateCount(key));
            }
        }

        // MergingDigest
        MergingDigest digest = new MergingDigest(50.0, ScaleFunction.K1);
        Random rng = new Random(7L);
        for (int i = 0; i < 1_000; i++) {
            digest.add(rng.nextGaussian());
        }
        ByteArrayOutputStream tdOut = new ByteArrayOutputStream();
        SketchIO.writeTDigest(digest, tdOut);
        MergingDigest restoredTd =
                SketchIO.readTDigest(new ByteArrayInputStream(tdOut.toByteArray()));
        assertEquals(digest.totalWeight(), restoredTd.totalWeight(), 0.0);
        for (double q : new double[] {0.5, 0.9, 0.99}) {
            assertEquals(digest.quantile(q), restoredTd.quantile(q), 1e-12);
        }

        // BloomFilter
        BloomFilter bloom = new BloomFilter(500, 0.01, hasher);
        for (long i = 0; i < 300; i++) {
            bloom.add(i);
        }
        ByteArrayOutputStream bloomOut = new ByteArrayOutputStream();
        SketchIO.writeBloom(bloom, bloomOut);
        BloomFilter restoredBloom =
                SketchIO.readBloom(new ByteArrayInputStream(bloomOut.toByteArray()), new Murmur3_128(42L));
        for (long i = 0; i < 300; i++) {
            assertTrue(restoredBloom.mightContain(LongCodec.toBytes(i)));
        }
    }

    @Test
    void readersFailClosedOnBadMagicVersionTagHashAndTruncation() throws IOException {
        Hasher hasher = new Murmur3_128(42L);
        HyperLogLog hll = new HyperLogLog(8, hasher);
        hll.add(1L);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        SketchIO.writeHll(hll, out);
        byte[] bytes = out.toByteArray();

        // Incompatible seed and algorithm
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readHll(new ByteArrayInputStream(bytes), new Murmur3_128(99L)));
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readHll(new ByteArrayInputStream(bytes), new XxHash64(42L)));

        // Wrong sketch tag
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readCms(new ByteArrayInputStream(bytes), hasher));

        // Bad magic
        byte[] badMagic = bytes.clone();
        badMagic[0] = 'X';
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readHll(new ByteArrayInputStream(badMagic), hasher));

        // Unsupported format version
        byte[] badVersion = bytes.clone();
        badVersion[7] = 99;
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readHll(new ByteArrayInputStream(badVersion), hasher));

        // Truncated payload
        byte[] truncated = Arrays.copyOf(bytes, bytes.length - 5);
        assertThrows(
                EOFException.class,
                () -> SketchIO.readHll(new ByteArrayInputStream(truncated), hasher));

        // HLL register rank above 65 - p rejected in both factory and SketchIO
        int[] badRegs = new int[1 << 4];
        badRegs[0] = 63;
        assertThrows(
                IllegalArgumentException.class,
                () -> HyperLogLog.fromRegisters(4, HyperLogLog.Backend.BYTE, hasher, badRegs));

        // Bloom dimension mismatch rejected BEFORE allocating huge word array
        BloomFilter oneWord = new BloomFilter(64, 0.1, hasher);
        ByteArrayOutputStream bOut = new ByteArrayOutputStream();
        SketchIO.writeBloom(oneWord, bOut);
        byte[] bloomBytes = bOut.toByteArray();
        int numWordsOffset =
                bloomBytes.length - (oneWord.copyWords().length * Long.BYTES) - Integer.BYTES;
        bloomBytes[numWordsOffset] = 0x7F;
        bloomBytes[numWordsOffset + 1] = (byte) 0xFF;
        bloomBytes[numWordsOffset + 2] = (byte) 0xFF;
        bloomBytes[numWordsOffset + 3] = (byte) 0xFF;
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readBloom(new ByteArrayInputStream(bloomBytes), hasher));

        // MergingDigest inconsistent totalWeight / unsorted means / uniformCollapsed rejected
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MergingDigest.fromCentroids(
                                50.0,
                                ScaleFunction.K1,
                                0.0,
                                10.0,
                                100.0,
                                false,
                                new double[] {0.0, 10.0},
                                new double[] {1.0, 1.0}));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MergingDigest.fromCentroids(
                                50.0,
                                ScaleFunction.K1,
                                0.0,
                                10.0,
                                2.0,
                                false,
                                new double[] {10.0, 0.0},
                                new double[] {1.0, 1.0}));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MergingDigest.fromCentroids(
                                50.0,
                                ScaleFunction.K1,
                                0.0,
                                10.0,
                                2.0,
                                true,
                                new double[] {0.0, 10.0},
                                new double[] {1.0, 1.0}));

        // Zero totalWeight rejected when centroids are present
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MergingDigest.fromCentroids(
                                50.0,
                                ScaleFunction.K1,
                                0.0,
                                0.0,
                                0.0,
                                false,
                                new double[] {0.0},
                                new double[] {1e-12}));

        // HllPlusPlus subclass rejected in writeHll
        dev.samhb.sketches.hll.HllPlusPlus hllpp =
                new dev.samhb.sketches.hll.HllPlusPlus(8, hasher);
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.writeHll(hllpp, new ByteArrayOutputStream()));

        // Custom hasher with null identity rejected before writing
        Hasher noId =
                new Hasher() {
                    @Override
                    public long hash64(byte[] data, int off, int len) {
                        return 0L;
                    }

                    @Override
                    public long[] hash128(byte[] data, int off, int len) {
                        return new long[] {0L, 1L};
                    }

                    @Override
                    public Hasher reseed(long seed) {
                        return this;
                    }
                };
        HyperLogLog customHll = new HyperLogLog(8, noId);
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.writeHll(customHll, new ByteArrayOutputStream()));

        // Oversized CMS snapshot rejected before allocation (CWE-789)
        ByteArrayOutputStream hugeCms = new ByteArrayOutputStream();
        java.io.DataOutputStream dos = new java.io.DataOutputStream(hugeCms);
        dos.write(new byte[] {'P', 'S', 'K', '1'});
        dos.writeInt(1);
        dos.writeByte(2);
        dos.writeBoolean(true);
        Hasher.HashIdentity id = hasher.identity();
        dos.writeUTF(id.algorithm());
        dos.writeInt(id.version());
        dos.writeLong(id.seed());
        dos.writeUTF(id.keyEncoding());
        dos.writeInt(1 << 30);
        dos.writeInt(1);
        dos.writeByte(CountMinSketch.Backend.LONG.ordinal());
        dos.flush();
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.readCms(new ByteArrayInputStream(hugeCms.toByteArray()), hasher));

        // BloomFilter.fromWords rejects excessive hashCount
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        BloomFilter.fromWords(
                                64L, Integer.MAX_VALUE, hasher, new long[] {-1L}));

        // ConservativeCountMin subclass rejected in writeCms
        dev.samhb.sketches.cms.ConservativeCountMin conservative =
                new dev.samhb.sketches.cms.ConservativeCountMin(
                        new CmsDimensions(16, 4), hasher, 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> SketchIO.writeCms(conservative, new ByteArrayOutputStream()));
    }
}
