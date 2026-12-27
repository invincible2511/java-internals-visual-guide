---
title: "JVM memory areas explained: heap, stack, metaspace and object layout"
description: "JVM memory areas explained: heap, thread stacks, metaspace, code cache and how HotSpot lays out a Java object in memory, with measured object sizes."
---

# JVM memory areas explained: heap, stack, metaspace and object layout

> [!TIP]
> **In one minute**
>
> - A JVM uses several memory areas: a heap for objects shared by all threads, a stack per thread, and native memory for classes and compiled code.
> - `-Xmx` limits only the heap, so the whole process routinely uses more memory than that number.
> - Each object has a 12-byte header by default and is padded to a multiple of 8, so an `Integer` takes 16 bytes, not 4.
> - So when you read an `OutOfMemoryError` or size a container, first work out which memory area is actually full.

"Java memory" is not one thing. A running JVM uses several areas with different lifetimes and owners: one heap shared by all threads, one stack per thread, native memory for class metadata and compiled code, and more. Knowing which area a problem lives in is the first step in reading an `OutOfMemoryError`, sizing a container, or understanding why a process uses more memory than `-Xmx`.

The JVM specification defines the areas abstractly. This chapter maps them to what HotSpot in JDK 21 actually does.

## The areas

```mermaid
flowchart TB
    subgraph process["JVM process"]
        direction TB
        subgraph shared["Shared by all threads"]
            heap["Java heap<br/>objects and arrays,<br/>static fields (in Class objects),<br/>interned strings"]
            meta["Metaspace (native)<br/>class metadata, method bytecode,<br/>constant pools"]
            code["Code cache (native)<br/>JIT-compiled methods"]
        end
        subgraph t1["Per thread"]
            stack1["JVM stack<br/>one frame per active call"]
            pc1["PC register"]
            native1["Native stack"]
        end
        other["Other native memory<br/>GC data structures, thread stacks,<br/>direct ByteBuffers, JIT compiler arenas"]
    end
```

| Area | Specification name | Shared? | Sized by | Typical error when full |
|------|--------------------|---------|----------|-------------------------|
| Heap | Heap | Yes | `-Xms`, `-Xmx` | `OutOfMemoryError: Java heap space` |
| Metaspace | Method area (and run-time constant pools) | Yes | `-XX:MaxMetaspaceSize` (unlimited by default) | `OutOfMemoryError: Metaspace` |
| Code cache | Not in the spec (implementation detail) | Yes | `-XX:ReservedCodeCacheSize` | JIT stops compiling, warning printed |
| Thread stack | JVM stack | No | `-Xss` or the `Thread` constructor | `StackOverflowError` |

Notes on the less obvious rows:

- **Metaspace** replaced the old permanent generation in JDK 8 (JEP 122). It is native memory, not heap, and grows on demand. A class-loader leak (for example, redeploying an application in a server that keeps references to old loaders) shows up here.
- **Compressed class space** is part of metaspace. With compressed class pointers (the default on 64-bit), class metadata that objects point to must live in this fixed-size region, 1 GB by default.
- **Static fields** live in the heap. HotSpot stores them in the `java.lang.Class` object for the class, not in metaspace.
- **The string pool** has been in the heap since JDK 7.

[`MemoryAreas.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/02-memory-areas) lists the pools through `MemoryPoolMXBean`. With the default G1 collector it printed:

```text
Heap memory
  G1 Eden Space                      used   0.0 MB  committed  32.0 MB  max    undef
  G1 Old Gen                         used   0.0 MB  committed 608.0 MB  max 10160.0 MB
  G1 Survivor Space                  used   0.0 MB  committed   0.0 MB  max    undef

Non-heap memory
  CodeHeap 'non-nmethods'            used   1.2 MB  committed   2.4 MB  max   5.6 MB
  Metaspace                          used   0.8 MB  committed   0.9 MB  max    undef
  CodeHeap 'profiled nmethods'       used   0.4 MB  committed   2.4 MB  max 117.2 MB
  Compressed Class Space             used   0.1 MB  committed   0.1 MB  max 1024.0 MB
  CodeHeap 'non-profiled nmethods'   used   0.1 MB  committed   2.4 MB  max 117.2 MB
```

With `-XX:+UseZGC` the three heap pools become a single `ZHeap`, because the heap's internal structure belongs to the collector. "Used" is near zero because the program barely allocates; "committed" is what the OS has actually handed over.

The table is not the whole process. Thread stacks, GC bookkeeping, direct buffers and the JIT's own memory all sit outside these pools, which is why resident memory is routinely larger than `-Xmx`. `-XX:NativeMemoryTracking=summary` with `jcmd <pid> VM.native_memory summary` gives the full breakdown.

## Stack frames

Each thread has its own stack. Every method call pushes a frame holding that method's local variables (primitives and references, never objects themselves) and an operand stack for the bytecode to work on; the frame is popped when the method returns or throws.

```mermaid
flowchart LR
    subgraph stack["Thread stack (grows with each call)"]
        direction TB
        f3["frame: helper()<br/>locals: i=3, ref"]
        f2["frame: process()<br/>locals: order ref"]
        f1["frame: main()<br/>locals: args ref"]
        f3 --- f2 --- f1
    end
    subgraph heap["Heap"]
        order["Order object"]
        arr["String[] args"]
    end
    f2 -->|reference| order
    f3 -->|reference| order
    f1 -->|reference| arr
```

[`StackDepth.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/02-memory-areas) recurses until `StackOverflowError` on threads created with different stack sizes:

```text
main thread:            depth ~12,678
thread with   262,144 B: depth ~2,900
thread with 1,048,576 B: depth ~13,828
thread with 4,194,304 B: depth ~57,530
```

Depth grows roughly in proportion to stack size. The exact numbers move between runs because interpreted and compiled frames differ in size and the JIT can compile the method part-way through.

## Object layout in HotSpot

The spec says nothing about how objects are laid out. In HotSpot on a 64-bit JVM (JDK 21), every object starts with a header:

- a **mark word** (8 bytes): identity hash code, GC age bits, and lock state;
- a **class pointer**: 4 bytes with compressed class pointers (the default), otherwise 8;
- for arrays, a 4-byte **length**.

Fields follow, and the total is rounded up to a multiple of 8 bytes (`-XX:ObjectAlignmentInBytes`). Within an object HotSpot reorders fields to fill gaps; declaration order is not memory order. References are 4 bytes when **compressed oops** are on, which HotSpot enables by default when the maximum heap is below roughly 32 GB.

```mermaid
flowchart LR
    subgraph obj["class Point { int x; int y; } - 24 bytes"]
        direction LR
        mw["mark word<br/>8 B"] --- kp["class ptr<br/>4 B"] --- x["x<br/>4 B"] --- y["y<br/>4 B"] --- pad["padding<br/>4 B"]
    end
```

[`ObjectSizes.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/02-memory-areas) measures sizes without any agent, by counting the bytes the current thread allocates while creating 100,000 instances:

| Shape | Default | `-XX:-UseCompressedOops` | `-XX:-UseCompressedClassPointers` |
|-------|--------:|-------------------------:|----------------------------------:|
| `new Object()` | 16 | 16 | 16 |
| `class { int }` | 16 | 16 | 24 |
| `class { long }` | 24 | 24 | 24 |
| `class { int; long }` | 24 | 24 | 32 |
| `class { byte; int; long }` | 32 | 32 | 32 |
| `class { Object ref }` | 16 | 24 | 24 |
| `new int[0]` | 16 | 16 | 24 |
| `new int[3]` | 32 | 32 | 40 |
| `new byte[17]` | 40 | 40 | 48 |

Reading the default column: an empty object is a 12-byte header padded to 16. An `int` fits in the 4 bytes after the header, so it is free. A `long` needs 8-byte alignment, so it starts at offset 16 and the object becomes 24. `int[3]` is 16 bytes of header and length plus 12 bytes of data, padded to 32.

Since JDK 15 compressed class pointers no longer depend on compressed oops, which is why turning off compressed oops only changes the reference field.

For exact field offsets, use [JOL](https://github.com/openjdk/jol), the OpenJDK object layout tool. Later JDKs shrink the header further with compact object headers (JEP 450, experimental in JDK 24); nothing in this chapter assumes it.

## Common misconceptions

- **"Primitives live on the stack and objects on the heap."** Local variables of primitive type live in stack frames, but a primitive field lives inside its object on the heap. Conversely, the JIT's escape analysis can avoid allocating an object that never escapes a method, by replacing it with its fields (scalar replacement). The heap/stack split is about the program's semantics, not a guarantee of where bytes end up.
- **"`-Xmx` is the memory limit of the JVM."** It limits the heap only. Metaspace, code cache, thread stacks, GC structures and direct buffers come on top. Container limits need headroom for all of them.
- **"Metaspace is in the heap" or "PermGen still exists."** PermGen was removed in JDK 8. Metaspace is native memory.
- **"An `Integer` costs 4 bytes."** It is a 16-byte object, plus a 4-byte reference wherever it is stored. A `List<Integer>` of a million elements is several times larger than an `int[]` of the same length.
- **"Field order in the source decides the layout."** HotSpot packs fields by size to reduce padding.

## Check yourself

**1. A service has `-Xmx2g` and its container is killed at 2.5 GB. Name three things outside the heap that could account for the difference.**

<details markdown="1">
<summary>Answer</summary>

Any three of: metaspace, code cache, thread stacks (one per platform thread), GC data structures, direct `ByteBuffer`s and other native allocations, JIT compiler memory. Native Memory Tracking shows which.

</details>

**2. Where do static fields live in HotSpot?**

<details markdown="1">
<summary>Answer</summary>

In the heap, inside the `java.lang.Class` object that represents the class. Metaspace holds the class metadata, not the static field values.

</details>

**3. Why is `class { int a; }` the same size as `new Object()` with default settings?**

<details markdown="1">
<summary>Answer</summary>

The header is 12 bytes with compressed class pointers, and objects are aligned to 8 bytes, so a bare object already has 4 bytes of padding. The `int` fits in that space.

</details>

**4. What changes when the maximum heap goes above about 32 GB?**

<details markdown="1">
<summary>Answer</summary>

HotSpot can no longer use 4-byte compressed references with the default 8-byte alignment, so it turns compressed oops off and every reference becomes 8 bytes. A heap just above that boundary can hold fewer objects than one just below it.

</details>

**5. Does a `StackOverflowError` mean the heap is full?**

<details markdown="1">
<summary>Answer</summary>

No. It means one thread's stack ran out of space, usually because of unbounded recursion. The heap may be nearly empty.

</details>

## References

- [JVM Specification, Java SE 21, section 2.5: Run-Time Data Areas](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html#jvms-2.5)
- [JVM Specification, Java SE 21, section 2.6: Frames](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html#jvms-2.6)
- [JEP 122: Remove the Permanent Generation](https://openjdk.org/jeps/122)
- [Java Virtual Machine Guide, JDK 21: compressed oops and other HotSpot enhancements](https://docs.oracle.com/en/java/javase/21/vm/java-hotspot-virtual-machine-performance-enhancements.html)
- [Java Virtual Machine Guide, JDK 21: Native Memory Tracking](https://docs.oracle.com/en/java/javase/21/vm/native-memory-tracking.html)
- [JOL: Java Object Layout (OpenJDK)](https://github.com/openjdk/jol)
- [JEP 450: Compact Object Headers (Experimental)](https://openjdk.org/jeps/450)
