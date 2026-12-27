---
title: "Off-heap memory in the JVM: direct ByteBuffers, MaxDirectMemorySize, Cleaner, memory-mapped files, Native Memory Tracking and why RSS exceeds Xmx"
description: "How direct ByteBuffers allocate native memory, how the MaxDirectMemorySize limit is enforced, how the Cleaner frees direct buffers after garbage collection, how FileChannel.map maps files, how to read Native Memory Tracking with jcmd, and why a JVM process uses more resident memory than -Xmx."
---

# Off-heap memory in the JVM: direct ByteBuffers, MaxDirectMemorySize, Cleaner, memory-mapped files, Native Memory Tracking and why RSS exceeds Xmx

> [!TIP]
> **In one minute**
>
> - `-Xmx` limits only the heap. Thread stacks, metaspace, compiled code, GC data, direct buffers and mapped files all live outside it.
> - A direct buffer's native memory is freed only after a GC finds the buffer object unreachable, so it can run out while the heap is mostly empty.
> - Direct buffers are capped by `-XX:MaxDirectMemorySize` (by default the maximum heap size). Memory-mapped files do not count against that cap.
> - So in a container, set `-Xmx` below the limit with room for the rest, reuse big direct buffers, and use Native Memory Tracking to see what grew.

`-Xmx` limits the Java heap and nothing else. A running JVM also holds memory for thread stacks, metaspace, the JIT code cache, GC data structures, and memory that Java code asks for directly, such as direct buffers and mapped files. This chapter covers the part that application code controls (direct buffers and mapped files), how it is limited and freed, and how to see all of the JVM's native memory with Native Memory Tracking (NMT). The program prints the output shown.

## Where the memory goes

```mermaid
flowchart TB
    P["JVM process memory (what the OS reports as RSS)"] --> H["Java heap (-Xmx)"]
    P --> M["Metaspace and class data"]
    P --> C["Code cache (JIT output)"]
    P --> T["Thread stacks"]
    P --> G["GC and VM internal structures"]
    P --> D["Direct buffers (-XX:MaxDirectMemorySize)"]
    P --> F["Memory-mapped files"]
    P --> L["Native libraries (malloc)"]
```

Everything except the first box is outside the heap. The garbage collector does not move or scan it, and `-Xmx` does not count it.

## Direct ByteBuffers

`ByteBuffer.allocate(n)` creates a buffer backed by a `byte[]` on the heap. `ByteBuffer.allocateDirect(n)` reserves `n` bytes of native memory outside the heap and returns a small heap object that points at it. A direct buffer has no accessible array (`hasArray()` is false). Its main use is I/O: the OS can read into or write from it without the JVM first copying between a heap array and a native buffer, because heap arrays can move during GC. Direct buffers are more expensive to allocate and free than heap buffers, so they suit large, long-lived buffers that are reused.

The memory is zeroed on allocation and comes from the platform allocator. The heap object that owns it is tiny, so a program can have a small heap and many gigabytes of direct buffers.

## Limiting it: MaxDirectMemorySize

`-XX:MaxDirectMemorySize=<size>` caps the total capacity of live direct buffers. If it is not set, the limit defaults to the maximum heap size. `java.nio.Bits.reserveMemory` checks the limit on every allocation. If the new buffer would exceed it, the JDK first calls `System.gc()` (unless `-XX:+DisableExplicitGC` is set) and retries for a short time, in case unreachable buffers can be freed. If it still does not fit, it throws `OutOfMemoryError: Cannot reserve N bytes of direct buffer memory`. This error is about the direct memory limit, not the heap, so raising `-Xmx` does not fix it.

The JVM exposes the usage through `BufferPoolMXBean`, with pools named `direct` and `mapped`. Each gives a count, a total capacity and a memory-used estimate.

## How direct buffers are freed: Cleaner

There is no `free()` on `ByteBuffer`. The native memory is released when the buffer object becomes unreachable and the garbage collector notices.

```mermaid
flowchart TB
    A["allocateDirect: native memory reserved, Cleaner action registered"] --> B["Buffer object becomes unreachable"]
    B --> C["GC finds it (phantom reachable)"]
    C --> D["Reference handler runs the Cleaner action"]
    D --> E["Native memory freed, counters decreased"]
```

Each direct buffer registers a `java.lang.ref.Cleaner` action (in `DirectByteBuffer`, a `Deallocator` holding the address, size and capacity). The action runs after the GC decides the buffer is phantom reachable, on the JDK's reference handling thread, and it frees the memory and updates the counters. Two consequences follow:

- Freeing depends on a GC happening. The heap may have plenty of free space, so no GC runs, while the native side fills up. That is why the allocator itself triggers `System.gc()` when it reaches the limit.
- Large, short-lived direct buffers are a common source of native memory growth. Pool and reuse them, or hold a few big ones, instead of allocating per request.

Do not rely on `System.gc()` in application code to free buffers. The example uses it only to make the timing predictable. There is no public API to free a direct buffer explicitly. The Foreign Function and Memory API offers explicit lifetimes, but it is a preview API in Java 21, so this guide does not use it.

## Memory-mapped files

`FileChannel.map(mode, position, size)` asks the OS to map a region of a file into the process address space and returns a `MappedByteBuffer`. Reads and writes become memory accesses. The OS pages data in on demand and writes dirty pages back, so the file contents live in the OS page cache and are shared with other processes that map the same file. Modes are `READ_ONLY`, `READ_WRITE` and `PRIVATE` (copy on write). `force()` asks the OS to write changes to storage.

Points that matter in practice:

- A mapping is not counted against `MaxDirectMemorySize`. It appears in the separate `mapped` pool and in the process address space and, as pages are touched, in RSS.
- A single mapping is limited to `Integer.MAX_VALUE` bytes (2 GiB), because `ByteBuffer` is indexed by `int`.
- A mapping stays until the `MappedByteBuffer` is garbage collected, using the same Cleaner mechanism. Closing the channel does not unmap it. On Windows an existing mapping can prevent the file from being deleted.
- Touching a mapped page that is not in memory causes a page fault, which can stall the calling thread on a disk read.

## Native Memory Tracking

NMT is the JVM's own accounting of what it allocates natively. It is off by default, because tracking has a cost. Turn it on at startup:

```text
java -XX:NativeMemoryTracking=summary -jar app.jar
jcmd <pid> VM.native_memory summary
jcmd <pid> VM.native_memory baseline
jcmd <pid> VM.native_memory summary.diff
```

`summary` reports per category (Java Heap, Class, Thread, Code, GC, Compiler, Internal, Symbol, and others), each with `reserved` and `committed` sizes. `detail` adds the call sites, with more overhead. `baseline` followed by `summary.diff` shows what grew since the baseline, which is the usual way to find a leak. Direct buffers are counted in the `Other` category in JDK 21. NMT only sees allocations made by the JVM itself. Memory allocated by native libraries with their own `malloc` calls, and mapped file pages, are not in the totals, so compare against the OS view as well.

The same report is available from inside the program through the `com.sun.management:type=DiagnosticCommand` MBean, which is what the example does to read the `Other` committed size before and after allocating buffers.

## Why RSS is larger than Xmx

Resident set size (RSS) is the physical memory the OS has mapped for the process. It is larger than `-Xmx` for several reasons:

- Metaspace, the code cache, thread stacks, GC bookkeeping (remembered sets, mark bitmaps) and symbol tables all add to it.
- Direct buffers and mapped file pages are outside the heap.
- The C library allocator may hold freed memory in arenas and not return it to the OS.
- Shared libraries, including `libjvm`, are part of RSS.
- The heap itself can reach `-Xmx` in RSS, and after a GC the JVM may keep pages it no longer uses.

There is no fixed formula, so measure with NMT and the OS tools. This also explains container out-of-memory kills in a process whose heap looks healthy: the container limit applies to the whole process, so `-Xmx` must be set below it with room for everything above. `-XX:MaxRAMPercentage` sets the heap as a share of the container limit and leaves the rest for the non-heap parts.

## The example

[`OffHeap.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/18-off-heap-memory) compares a heap and a direct buffer, holds 32 MiB of direct buffers and reads the pool and NMT numbers, drops them and waits for the Cleaner, maps a 1 MiB file under `target/offheap` and deletes it, and finally allocates direct buffers until the limit is hit. The script runs it with `-XX:NativeMemoryTracking=summary -XX:MaxDirectMemorySize=64m`. The output is:

```text
1. heap buffer: isDirect=false hasArray=true
   direct buffer: isDirect=true hasArray=false
2. 32 MiB of direct buffers held: pool count >= 32: true, capacity >= 32 MiB: true
   NMT 'Other' grew by at least 32 MiB: true
3. after dropping references and System.gc(), Cleaner freed the memory: true
4. mapped 1 MiB: mapped pool count=1, file size=1048576, int read back=cafebabe
   temp file deleted: true
5. direct allocation hit the limit: Cannot reserve 1048576 bytes of direct buffer memory (allocated: 66094079, limit: 67108864) (buffers before failure: 63)
```

Line 5 is machine and run dependent: the `allocated` figure and the number of buffers before failure depend on what else the JVM has allocated, and the message text can differ between JDK builds. The other lines are stable. Without the NMT flag, line 2 prints `n/a`. Do not run the program without `-XX:MaxDirectMemorySize`, because step 5 would then allocate up to the default limit, which is the maximum heap size.

## What varies by machine

- RSS, NMT sizes, the default `MaxDirectMemorySize` and the thread stack size depend on the OS, the JDK build, the GC and the machine's memory.
- Page cache behaviour and the cost of mapped access depend on the OS and the storage.
- The timing of the Cleaner depends on when the GC runs.
- NMT category names and layout can differ between JDK versions.

## Common misconceptions

- **"`-Xmx` is the memory limit of the process."** It limits the Java heap only.
- **"Direct buffers are freed when I set the reference to null."** They are freed after a GC finds the buffer unreachable and the Cleaner runs.
- **"Closing the channel unmaps the file."** The mapping lasts until the `MappedByteBuffer` is collected.
- **"Direct memory is unlimited."** It is limited by `-XX:MaxDirectMemorySize`, which defaults to the maximum heap size.
- **"NMT shows all native memory."** It shows the JVM's own allocations, not native libraries or the page cache.

## Check yourself

**1. What does `-Xmx` not include?**

<details markdown="1">
<summary>Answer</summary>

Metaspace, the code cache, thread stacks, GC and VM internal structures, direct buffers, mapped files and native library memory.

</details>

**2. What happens when a direct allocation would exceed `MaxDirectMemorySize`?**

<details markdown="1">
<summary>Answer</summary>

The JDK triggers a GC and retries briefly to let the Cleaner free unreachable buffers. If it still does not fit, it throws `OutOfMemoryError: Cannot reserve N bytes of direct buffer memory`.

</details>

**3. Why can a program run out of direct memory while the heap is mostly empty?**

<details markdown="1">
<summary>Answer</summary>

Direct buffers are freed only after a GC collects their owner objects. Small heap objects with large native memory do not create GC pressure, so no GC may run to free them.

</details>

**4. Does a mapped file count against `MaxDirectMemorySize`?**

<details markdown="1">
<summary>Answer</summary>

No. It is tracked in the separate `mapped` buffer pool and counts toward RSS as pages are touched.

</details>

**5. How do you find which native category grew over time?**

<details markdown="1">
<summary>Answer</summary>

Start the JVM with `-XX:NativeMemoryTracking=summary`, run `jcmd <pid> VM.native_memory baseline`, then later `jcmd <pid> VM.native_memory summary.diff` to see growth per category.

</details>

## References

- [`java.nio` package API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/package-summary.html)
- [`ByteBuffer` API, JDK 21 (`allocateDirect`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/ByteBuffer.html)
- [`FileChannel` API, JDK 21 (`map`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html)
- [`MappedByteBuffer` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/MappedByteBuffer.html)
- [`BufferPoolMXBean` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/BufferPoolMXBean.html)
- [`java.lang.ref.Cleaner` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ref/Cleaner.html)
- [`java` command, JDK 21 (`-XX:MaxDirectMemorySize`, `-XX:NativeMemoryTracking`)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
- [Native Memory Tracking, JDK 21 troubleshooting guide](https://docs.oracle.com/en/java/javase/21/troubleshoot/diagnose-memory-leaks.html)
- [`jcmd` command, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jcmd.html)
- [`Direct-X-Buffer.java.template` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/nio/Direct-X-Buffer.java.template)
- [`Bits.java` (`reserveMemory`) source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/nio/Bits.java)

Next: [chapter 19, thread dumps and deadlock diagnosis](19-thread-dumps-and-deadlocks.md), on seeing what every thread is doing when a JVM hangs.
