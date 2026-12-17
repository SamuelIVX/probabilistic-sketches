package dev.samhb.sketches.cms;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;

/** Bounded top-k min-heap tracking heavy hitters observed during Count-Min ingestion. */
public final class HeavyHitters {
    private final int k;
    private final PriorityQueue<EntryNode> minHeap;
    private final Map<KeyBytes, EntryNode> byKey;

    /**
     * Creates a heavy-hitters tracker bounded to {@code topK} distinct keys.
     *
     * @param topK maximum number of entries to track (&gt;= 0)
     * @throws IllegalArgumentException if {@code topK < 0}
     */
    public HeavyHitters(int topK) {
        if (topK < 0) {
            throw new IllegalArgumentException("topK must be non-negative: " + topK);
        }
        this.k = topK;
        this.minHeap = new PriorityQueue<>(Math.max(1, topK), Comparator.comparingLong(n -> n.count));
        this.byKey = new HashMap<>();
    }

    /**
     * Offers {@code key} with its current estimated count {@code est}.
     *
     * @param key non-null key bytes
     * @param est estimated frequency
     */
    public void offer(byte[] key, long est) {
        Objects.requireNonNull(key, "key must not be null");
        if (k == 0) {
            return;
        }
        KeyBytes lookup = new KeyBytes(key, false);
        EntryNode existing = byKey.get(lookup);
        if (existing != null) {
            if (est > existing.count) {
                minHeap.remove(existing);
                existing.count = est;
                minHeap.add(existing);
            }
            return;
        }
        if (minHeap.size() < k) {
            KeyBytes owned = new KeyBytes(key, true);
            EntryNode node = new EntryNode(owned, est);
            byKey.put(owned, node);
            minHeap.add(node);
            return;
        }
        EntryNode smallest = minHeap.peek();
        if (smallest != null && est > smallest.count) {
            minHeap.poll();
            byKey.remove(smallest.key);
            KeyBytes owned = new KeyBytes(key, true);
            EntryNode node = new EntryNode(owned, est);
            byKey.put(owned, node);
            minHeap.add(node);
        }
    }

    /**
     * Returns the tracked top-k entries sorted in descending order of estimated count.
     *
     * @return list of {@code (keyCopy, estimatedCount)} entries
     */
    public List<Map.Entry<byte[], Long>> top() {
        if (k == 0 || minHeap.isEmpty()) {
            return List.of();
        }
        List<EntryNode> sorted = new ArrayList<>(minHeap);
        sorted.sort((a, b) -> Long.compare(b.count, a.count));
        List<Map.Entry<byte[], Long>> result = new ArrayList<>(sorted.size());
        for (EntryNode node : sorted) {
            result.add(new AbstractMap.SimpleImmutableEntry<>(
                    Arrays.copyOf(node.key.bytes, node.key.bytes.length), node.count));
        }
        return result;
    }

    private static final class EntryNode {
        private final KeyBytes key;
        private long count;

        private EntryNode(KeyBytes key, long count) {
            this.key = key;
            this.count = count;
        }
    }

    private static final class KeyBytes {
        private final byte[] bytes;
        private final int hash;

        private KeyBytes(byte[] source, boolean copy) {
            this.bytes = copy ? Arrays.copyOf(source, source.length) : source;
            this.hash = Arrays.hashCode(this.bytes);
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof KeyBytes other) && Arrays.equals(this.bytes, other.bytes);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
