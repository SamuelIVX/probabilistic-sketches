/** Bounded top-k min-heap tracking candidate heavy hitters observed during Count-Min ingestion. */
export class HeavyHitters {
  private readonly k: number;
  private readonly heap: (EntryNode | null)[];
  private readonly byKey: Map<string, EntryNode>;
  private size: number = 0;
  private keyBytes: bigint = BigInt(0);

  constructor(topK: number) {
    if (topK < 0) {
      throw new Error(`topK must be non-negative: ${topK}`);
    }
    this.k = topK;
    this.heap = new Array(topK).fill(null);
    this.byKey = new Map();
  }

  offer(key: Uint8Array, est: bigint): void {
    if (this.k === 0) {
      return;
    }
    const keyStr = bytesToHex(key);
    const existing = this.byKey.get(keyStr);
    if (existing != null) {
      if (est > existing.count) {
        existing.count = est;
        this.siftDown(existing.index);
      }
      return;
    }
    if (this.size < this.k) {
      const owned = new Uint8Array(key);
      const node = new EntryNode(owned, est, this.size);
      this.byKey.set(keyStr, node);
      this.heap[this.size] = node;
      this.keyBytes += BigInt(owned.length);
      this.siftUp(this.size++);
      return;
    }
    const smallest = this.heap[0]!;
    if (est > smallest.count) {
      this.byKey.delete(bytesToHex(smallest.key));
      this.keyBytes -= BigInt(smallest.key.length);
      const owned = new Uint8Array(key);
      const replacement = new EntryNode(owned, est, 0);
      this.byKey.set(bytesToHex(owned), replacement);
      this.heap[0] = replacement;
      this.keyBytes += BigInt(owned.length);
      this.siftDown(0);
    }
  }

  clear(): void {
    this.byKey.clear();
    for (let i = 0; i < this.size; i++) {
      this.heap[i] = null;
    }
    this.size = 0;
    this.keyBytes = BigInt(0);
  }

  top(): Array<[Uint8Array, bigint]> {
    if (this.k === 0 || this.size === 0) {
      return [];
    }
    const sorted = this.heap
      .slice(0, this.size)
      .filter((n): n is EntryNode => n != null)
      .sort((a, b) => (b.count > a.count ? 1 : b.count < a.count ? -1 : 0));
    return sorted.map((node) => [new Uint8Array(node.key), node.count]);
  }

  sizeInBytes(): bigint {
    return BigInt(this.heap.length * 4) + this.keyBytes;
  }

  private siftUp(idx: number): void {
    const target = this.heap[idx]!;
    while (idx > 0) {
      const parent = (idx - 1) >>> 1;
      const pNode = this.heap[parent]!;
      if (target.count >= pNode.count) {
        break;
      }
      this.heap[idx] = pNode;
      pNode.index = idx;
      idx = parent;
    }
    this.heap[idx] = target;
    target.index = idx;
  }

  private siftDown(idx: number): void {
    const target = this.heap[idx]!;
    const half = this.size >>> 1;
    while (idx < half) {
      const left = (idx << 1) + 1;
      const right = left + 1;
      const smallest =
        right < this.size &&
        this.heap[right]!.count < this.heap[left]!.count
          ? right
          : left;
      const child = this.heap[smallest]!;
      if (target.count <= child.count) {
        break;
      }
      this.heap[idx] = child;
      child.index = idx;
      idx = smallest;
    }
    this.heap[idx] = target;
    target.index = idx;
  }
}

class EntryNode {
  key: Uint8Array;
  count: bigint;
  index: number;

  constructor(key: Uint8Array, count: bigint, index: number) {
    this.key = key;
    this.count = count;
    this.index = index;
  }
}

function bytesToHex(bytes: Uint8Array): string {
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}
