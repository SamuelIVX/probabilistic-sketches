package dev.samhb.sketches.cms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Metwally et al. (2005) Space-Saving heavy-hitters summary backed by an indexed min-heap with
 * {@code O(log k)} updates.
 *
 * <p>Guarantees that after {@code N} insertions with capacity {@code k}:
 *
 * <ul>
 *   <li>Every key with true frequency strictly greater than {@code N / k} is present in {@link
 *       #top()}.
 *   <li>Every returned entry satisfies {@code count - error <= trueCount <= count}.
 * </ul>
 *
 * <p>Single-threaded; confine each instance to one thread.
 */
public final class SpaceSaving {
    /**
     * Tracked candidate entry with defensive {@code key} copy and guaranteed count interval {@code
     * [count - error, count]}.
     */
    public record Entry(byte[] key, long count, long error) {
        /** Copies {@code key} defensively to prevent external mutation. */
        public Entry {
            Objects.requireNonNull(key, "key must not be null");
            key = key.clone();
        }

        @Override
        public byte[] key() {
            return key.clone();
        }
    }

    private final int k;
    private final EntryNode[] heap;
    private final Map<KeyBytes, EntryNode> byKey;
    private int size;
    private long totalCount;
    private long keyBytes;

    /**
     * Creates a Space-Saving summary tracking at most {@code capacity} keys.
     *
     * @param capacity maximum number of tracked counters (&gt;= 1)
     * @throws IllegalArgumentException if {@code capacity <= 0}
     */
    public SpaceSaving(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        this.k = capacity;
        this.heap = new EntryNode[capacity];
        this.byKey = new HashMap<>();
    }

    /**
     * Observes one occurrence of {@code key}.
     *
     * @param key non-null key bytes (defensively copied when stored)
     * @throws NullPointerException if {@code key} is null
     * @throws ArithmeticException if total or counter value would overflow {@code long}
     */
    public void offer(byte[] key) {
        Objects.requireNonNull(key, "key must not be null");
        long nextTotal = Math.addExact(totalCount, 1L);

        KeyBytes lookup = new KeyBytes(key, false);
        EntryNode existing = byKey.get(lookup);
        if (existing != null) {
            existing.count = Math.addExact(existing.count, 1L);
            siftDown(existing.index);
            totalCount = nextTotal;
            return;
        }
        if (size < k) {
            KeyBytes owned = new KeyBytes(key, true);
            EntryNode node = new EntryNode(owned, 1L, 0L, size);
            byKey.put(owned, node);
            heap[size] = node;
            keyBytes += owned.bytes.length;
            siftUp(size++);
            totalCount = nextTotal;
            return;
        }
        EntryNode smallest = heap[0];
        long newCount = Math.addExact(smallest.count, 1L);
        long newError = smallest.count;
        byKey.remove(smallest.key);
        keyBytes -= smallest.key.bytes.length;
        KeyBytes owned = new KeyBytes(key, true);
        EntryNode replacement = new EntryNode(owned, newCount, newError, 0);
        byKey.put(owned, replacement);
        heap[0] = replacement;
        keyBytes += owned.bytes.length;
        siftDown(0);
        totalCount = nextTotal;
    }

    /**
     * Returns all tracked entries sorted descending by estimated {@code count} (ties broken by
     * smaller {@code error}).
     */
    public List<Entry> top() {
        if (size == 0) {
            return List.of();
        }
        List<EntryNode> sorted = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            sorted.add(heap[i]);
        }
        sorted.sort(
                (a, b) -> {
                    int cmp = Long.compare(b.count, a.count);
                    return (cmp != 0) ? cmp : Long.compare(a.error, b.error);
                });
        List<Entry> result = new ArrayList<>(size);
        for (EntryNode node : sorted) {
            result.add(new Entry(node.key.bytes, node.count, node.error));
        }
        return result;
    }

    /** Clears all tracked entries and resets {@link #totalCount()}. */
    public void clear() {
        byKey.clear();
        Arrays.fill(heap, 0, size, null);
        size = 0;
        totalCount = 0L;
        keyBytes = 0L;
    }

    /** Returns the configured counter capacity {@code k}. */
    public int capacity() {
        return k;
    }

    /** Returns the number of keys currently tracked ({@code <= capacity()}). */
    public int size() {
        return size;
    }

    /** Returns the total number of offered items {@code N}. */
    public long totalCount() {
        return totalCount;
    }

    /**
     * Returns approximate backing bytes retained for the heap array and copied key byte arrays.
     * Excludes JVM object headers and {@link HashMap} node/bucket overhead.
     */
    public long sizeInBytes() {
        return (long) heap.length * Integer.BYTES + keyBytes;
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
        private final long error;
        private int index;

        private EntryNode(KeyBytes key, long count, long error, int index) {
            this.key = key;
            this.count = count;
            this.error = error;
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
