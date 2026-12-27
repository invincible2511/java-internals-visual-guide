---
title: "How HashMap works internally in Java: buckets, resize, treeification and ConcurrentHashMap"
description: "How HashMap works internally in Java 21: hashing and buckets, load factor and resize, treeified bins, and how ConcurrentHashMap differs, traced live."
---

# How HashMap works internally in Java: buckets, resize, treeification and ConcurrentHashMap

> [!TIP]
> **In one minute**
>
> - A `HashMap` is an array of buckets: the key's `hashCode()` picks the bucket, and `equals` finds the entry inside it.
> - With default settings, when the entries pass 75% of the bucket count, the array doubles and every entry is copied. `HashMap.newHashMap(n)` sizes it up front.
> - If many keys land in one bucket, that bucket turns into a small tree so lookups stay fast; a good `hashCode` keeps that rare.
> - So never let several threads write to a plain `HashMap`: entries go missing or threads loop forever. Use `ConcurrentHashMap` and its `merge` or `computeIfAbsent`.

`HashMap` is an array of buckets. A key's hash code picks a bucket, and the bucket holds the entries whose hashes landed there. Everything else (resizing, the switch to trees, the advice about `hashCode` and `equals`) follows from keeping those buckets short. This chapter describes the OpenJDK 21 implementation; the field names and thresholds are implementation details, not part of the API contract.

## Finding a bucket

```mermaid
flowchart LR
    k["key"] -->|"key.hashCode()"| h["h"]
    h -->|"h ^ (h >>> 16)"| s["spread hash"]
    s -->|"& (table.length - 1)"| i["bucket index"]
    i --> tab
    subgraph tab["table (length is a power of two)"]
        direction TB
        b0["[0] null"]
        b1["[1] Node → Node"]
        b2["[2] null"]
        b3["[3] TreeNode (red-black tree)"]
    end
```

1. `HashMap` takes `key.hashCode()` and XORs the high 16 bits into the low 16. The table length is always a power of two, so the index is just the low bits of the hash (`hash & (length - 1)`), and spreading the high bits in stops hash codes that differ only in their upper bits from colliding.
2. The bucket is scanned for an entry whose hash matches and whose key is `equals` to the one requested.
3. A `null` key is allowed; its hash is 0.

The table is not allocated in the constructor; the first `put` creates it.

## Resize

The default capacity is 16 and the default load factor 0.75, so the threshold is 12 entries. When the size goes above the threshold the table doubles. [`HashMapTrace.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/08-hashmap) reads the private `table` field (read-only reflection, enabled with `--add-opens java.base/java.util=ALL-UNNAMED`) while inserting 100 integers:

```text
   before first put: table = null (allocated lazily on first put)
   after put #1   table length  16 (resizes when size > 12)
   after put #13  table length  32 (resizes when size > 24)
   after put #25  table length  64 (resizes when size > 48)
   after put #49  table length 128 (resizes when size > 96)
   after put #97  table length 256 (resizes when size > 192)
```

Because the length doubles, each entry either keeps its index or moves up by exactly the old length, depending on one extra bit of its hash. No hash needs recomputing, and each old bucket splits into a "low" and a "high" list that keep their relative order:

```text
   key  5: index  5 in 16 buckets -> index  5 in 32 (hash & 16 =  0)
   key 21: index  5 in 16 buckets -> index 21 in 32 (hash & 16 = 16)
   key 37: index  5 in 16 buckets -> index  5 in 32 (hash & 16 =  0)
   key 53: index  5 in 16 buckets -> index 21 in 32 (hash & 16 = 16)
```

```mermaid
flowchart LR
    subgraph old["16 buckets"]
        o5["[5]: 5 → 21 → 37 → 53"]
    end
    subgraph new["32 buckets"]
        n5["[5]: 5 → 37"]
        n21["[21]: 21 → 53"]
    end
    o5 -->|"hash & 16 == 0"| n5
    o5 -->|"hash & 16 != 0"| n21
```

Resizing copies every entry, so if you know the size up front, presize the map. `new HashMap<>(n)` treats `n` as a capacity, not an expected size; `HashMap.newHashMap(n)` (JDK 19) sizes the table so `n` entries fit without a resize.

## Treeification

If many keys share a bucket, lookups in that bucket become a linear scan. Since JDK 8 a long bucket is converted to a red-black tree of `TreeNode`s, so the worst case is logarithmic instead of linear. The rules, from the constants in `HashMap.java`:

- A bucket is treeified when adding an entry makes its list longer than 8 entries (`TREEIFY_THRESHOLD = 8`).
- But if the table has fewer than 64 buckets (`MIN_TREEIFY_CAPACITY`), the map resizes instead, on the theory that the table is just too small.
- A tree bucket that shrinks to 6 or fewer entries during a resize split turns back into a list (`UNTREEIFY_THRESHOLD = 6`).

The trace inserts keys whose `hashCode()` always returns 42:

```text
   size  8  table length  16  bucket node type Node
   size  9  table length  32  bucket node type Node
   size 10  table length  64  bucket node type Node
   size 11  table length  64  bucket node type TreeNode
   size 12  table length  64  bucket node type TreeNode
```

The 9th and 10th colliding keys triggered resizes (table smaller than 64), which could not help since every key has the same hash. The 11th found a 64-bucket table and treeified the bucket.

Tree ordering uses the hash first and, for equal hashes, `compareTo` if the keys are mutually `Comparable`; otherwise a tie-break that still works but helps less. Keys that collide often should implement `Comparable`.

## Not thread-safe, in practice

[`ConcurrentPuts.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/08-hashmap) has four threads insert 50,000 distinct keys each (200,000 in total) into a shared map. Two separate invocations:

```text
expected size 200,000
run 1  HashMap: size 182,919
run 2  HashMap: size 181,436
run 3  HashMap: size 135,588
       ConcurrentHashMap: size 200,000

expected size 200,000
run 1  HashMap: 3 writer thread(s) stuck after 5000 ms (an infinite loop in a corrupted bucket)
       ConcurrentHashMap: size 200,000
```

Entries went missing in some runs. In others, threads spun forever: a thread dump of an earlier version showed them looping inside `HashMap$TreeNode.split` during a resize, after concurrent writes corrupted a bucket. The well-known infinite loop of pre-JDK 8 resizes was a different bug, but JDK 8 and later did not make `HashMap` safe for concurrent writes; they only changed which corruption you get.

## ConcurrentHashMap at a high level

`ConcurrentHashMap` keeps the same basic shape (an array of bins, lists that become trees) and adds the following. This is a summary of the OpenJDK 8+ design, simplified.

```mermaid
flowchart TD
    put(["put(k, v)"]) --> e{"bin empty?"}
    e -->|yes| cas["CAS the new node into the bin<br/>(no lock)"]
    e -->|no| fwd{"bin being moved<br/>by a resize?"}
    fwd -->|yes| help["help transfer bins,<br/>then retry"]
    fwd -->|no| lock["synchronized on the bin's<br/>first node, update list or tree"]
    get(["get(k)"]) --> read["volatile read of the bin,<br/>walk without locking"]
```

- **Reads do not lock.** Table slots are read with acquire semantics (like a volatile read), so `get` sees completed updates.
- **Writes lock one bin at a time.** An empty bin is filled with a compare-and-swap; a non-empty bin is locked by synchronising on its first node. Writers to different bins do not block each other.
- **Resizing is cooperative.** Moved bins are marked with a forwarding node, and threads that run into one help move the remaining bins.
- **Size is a striped counter**, similar to `LongAdder`, so `size()` under concurrent updates is an estimate of a moving value.
- **No null keys or values.** `get` returning `null` has to mean "absent", because there is no way to call `containsKey` and `get` atomically.
- `compute`, `computeIfAbsent` and `merge` are atomic per key. The demo's `counts.merge(key, 1, Integer::sum)` from four threads produced exactly `{even=100000, odd=100000}`. Keep those functions short: they run while the bin is locked.
- Iterators are weakly consistent: they never throw `ConcurrentModificationException` and may or may not reflect updates made during iteration.

## Common misconceptions

- **"HashMap lookups are always O(1)."** Average case, with a good hash function. Many colliding keys degrade a bucket to a list (linear) or, with treeification, a tree (logarithmic).
- **"`new HashMap<>(100)` holds 100 entries without resizing."** The argument is the initial capacity, rounded up to 128, and the threshold is 96. Use `HashMap.newHashMap(100)`.
- **"Since Java 8, concurrent HashMap use can only lose entries."** The demo shows threads stuck in infinite loops on JDK 21.
- **"It is fine to mutate a key after putting it in a map."** If its hash code changes, the entry sits in the wrong bucket and `get` will not find it.
- **"`ConcurrentHashMap` makes check-then-act code safe."** `if (!map.containsKey(k)) map.put(k, v)` is still a race between two atomic calls. Use `putIfAbsent` or `computeIfAbsent`.

## Check yourself

**1. Why is the table length always a power of two?**

<details markdown="1">
<summary>Answer</summary>

So the bucket index can be computed with a mask (`hash & (length - 1)`) instead of a modulo, and so that a resize moves each entry either nowhere or by exactly the old length, decided by a single hash bit.

</details>

**2. A map with 16 buckets gets 9 keys with identical hash codes. Does the bucket become a tree?**

<details markdown="1">
<summary>Answer</summary>

No. The bucket is long enough to treeify, but the table has fewer than 64 buckets, so `HashMap` resizes instead. In the trace the bucket became a tree only at the 11th key, after two resizes brought the table to 64.

</details>

**3. Why does `ConcurrentHashMap` reject `null` values?**

<details markdown="1">
<summary>Answer</summary>

So that `get(k) == null` unambiguously means the key is absent. In a concurrent map you cannot follow it with `containsKey(k)` and trust the answer, because another thread may have changed the map in between.

</details>

**4. Two threads call `merge("a", 1, Integer::sum)` on a `ConcurrentHashMap` at the same time. Can an increment be lost?**

<details markdown="1">
<summary>Answer</summary>

No. `merge` is atomic per key: the bin is locked (or CAS-updated) while the function runs, so the second call sees the first call's result.

</details>

## References

- [`HashMap` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html)
- [`HashMap.java` source, OpenJDK 21 (implementation notes and constants)](https://github.com/openjdk/jdk21u/blob/master/src/java.base/share/classes/java/util/HashMap.java)
- [`ConcurrentHashMap` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html)
- [`ConcurrentHashMap.java` source, OpenJDK 21 (overview comment)](https://github.com/openjdk/jdk21u/blob/master/src/java.base/share/classes/java/util/concurrent/ConcurrentHashMap.java)
- [JEP 180: Handle Frequent HashMap Collisions with Balanced Trees](https://openjdk.org/jeps/180)
