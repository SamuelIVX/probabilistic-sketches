package dev.samhb.sketches.hll;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.samhb.sketches.hashing.Murmur3_128;
import dev.samhb.sketches.streams.UniformStream;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

/** Spec 07 R5 equivalence guard ensuring 6-bit PACKED registers match BYTE registers exactly. */
class PackedRegisterEquivalenceTest {
    @Test
    void packedRegistersEqualByteRegisters_sameStream() {
        for (int p : new int[] {4, 12, 14}) {
            Murmur3_128 hasher = new Murmur3_128(314L);
            HyperLogLog byteHll = HyperLogLog.of(p, "BYTE", hasher);
            HyperLogLog packedHll = HyperLogLog.of(p, "PACKED", hasher);
            Iterator<byte[]> it = new UniformStream(77L, 1L << 22).keys(20_000);
            while (it.hasNext()) {
                byte[] k = it.next();
                byteHll.add(k);
                packedHll.add(k);
            }
            int m = 1 << p;
            for (int idx = 0; idx < m; idx++) {
                assertEquals(byteHll.getRegister(idx), packedHll.getRegister(idx), "idx=" + idx);
            }
            assertEquals(byteHll.estimateCardinality(), packedHll.estimateCardinality(), 1e-12);
        }
    }

    @Test
    void packedRegisterCrossWordBoundariesExact() {
        HyperLogLog packed = HyperLogLog.of(8, "PACKED", new Murmur3_128(0L));
        int m = 1 << 8;
        for (int idx = 0; idx < m; idx++) {
            int val = (idx % 50) + 1;
            packed.setRegister(idx, val);
        }
        for (int idx = 0; idx < m; idx++) {
            int expected = (idx % 50) + 1;
            assertEquals(expected, packed.getRegister(idx), "cross-word mismatch at idx=" + idx);
        }
    }
}
