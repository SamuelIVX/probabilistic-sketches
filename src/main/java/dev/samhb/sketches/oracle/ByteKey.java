package dev.samhb.sketches.oracle;

import java.util.Arrays;

/** Content-based byte-array key wrapper for exact hash-based oracles. */
final class ByteKey {
    private final byte[] bytes;
    private final int hash;

    ByteKey(byte[] source, boolean copy) {
        this.bytes = copy ? Arrays.copyOf(source, source.length) : source;
        this.hash = Arrays.hashCode(this.bytes);
    }

    @Override
    public boolean equals(Object o) {
        return (o instanceof ByteKey other) && Arrays.equals(this.bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return hash;
    }
}
