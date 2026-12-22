package dev.samhb.sketches.cms;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded top-k indexed min-heap tracking heuristic candidate heavy hitters observed during
 * Count-Min ingestion with {@code O(log k)} key updates. Estimates are updated only when a key is
 * offered; collision-driven increases to other keys are not reflected retroactively, and this
 * structure does not guarantee exact global top-K.
 */
public final class HeavyHitters {
    private final int k;
    private final EntryNode[] heap;
    private final Map<KeyBytes, EntryNode> byKey;
    private int size;
    private long keyBytes;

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
        this.heap = new EntryNode[topK];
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
                existing.count = est;
                siftDown(existing.index);
            }
            return;
        }
        if (size < k) {
            KeyBytes owned = new KeyBytes(key, true);
            EntryNode node = new EntryNode(owned, est, size);
            byKey.put(owned, node);
            heap[size] = node;
            keyBytes += owned.bytes.length;
            siftUp(size++);
            return;
        }
        EntryNode smallest = heap[0];
        if (est > smallest.count) {
            byKey.remove(smallest.key);
            keyBytes -= smallest.key.bytes.length;
            KeyBytes owned = new KeyBytes(key, true);
            EntryNode replacement = new EntryNode(owned, est, 0);
            byKey.put(owned, replacement);
            heap[0] = replacement;
            keyBytes += owned.bytes.length;
            siftDown(0);
        }
    }

    /** Clears all tracked candidate heavy hitters. */
    public void clear() {
        byKey.clear();
        Arrays.fill(heap, 0, size, null);
        size = 0;
        keyBytes = 0L;
    }

    /**
     * Returns approximate backing bytes retained for the heap array and copied key byte arrays.
     * Excludes JVM object headers and {@link HashMap} node/bucket overhead.
     */
    public long sizeInBytes() {
        return (long) heap.length * Integer.BYTES + keyBytes;
    }

    /**
     * Returns the tracked top-k entries sorted in descending order of estimated count.
     *
     * @return list of {@code (keyCopy, estimatedCount)} entries
     */
    public List<Map.Entry<byte[], Long>> top() {
        if (k == 0 || size == 0) {
            return List.of();
        }
        List<EntryNode> sorted = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            sorted.add(heap[i]);
        }
        sorted.sort((a, b) -> Long.compare(b.count, a.count));
        List<Map.Entry<byte[], Long>> result = new ArrayList<>(size);
        for (EntryNode node : sorted) {
            result.add(new AbstractMap.SimpleImmutableEntry<>(
                    Arrays.copyOf(node.key.bytes, node.key.bytes.length), node.count));
        }
        return result;
    }

    private void siftUp(int idx) {
        EntryNode target = heap[idx];
        while (idx > 0) {
            int parent = (idx - 1) >>> 1;
            EntryNode pNode = heap[parent];
            if (target.count >= pNode.count) {
                break;
            }
            heap[idx] = pNode;
            pNode.index = idx;
            idx = parent;
        }
        heap[idx] = target;
        target.index = idx;
    }

    private void siftDown(int idx) {
        EntryNode target = heap[idx];
        int half = size >>> 1;
        while (idx < half) {
            int left = (idx << 1) + 1;
            int right = left + 1;
            int smallest = (right < size && heap[right].count < heap[left].count) ? right : left;
            EntryNode child = heap[smallest];
            if (target.count <= child.count) {
                break;
            }
            heap[idx] = child;
            child.index = idx;
            idx = smallest;
        }
        heap[idx] = target;
        target.index = idx;
    }

    private static final class EntryNode {
        private final KeyBytes key;
        private long count;
        private int index;

        private EntryNode(KeyBytes key, long count, int index) {
            this.key = key;
            this.count = count;
            this.index = index;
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
