---
title: "How Java garbage collection works: generations, G1 and ZGC"
description: "How Java garbage collection works: reachability, generations, G1 regions and pauses, and generational ZGC in Java 21, with -Xlog:gc output explained."
---

# How Java garbage collection works: generations, G1 and ZGC

> [!TIP]
> **In one minute**
>
> - The garbage collector (GC) frees memory held by objects your program can no longer reach, even objects that only point at each other.
> - Most objects die young, so the heap is split into a young part that is cleaned often and cheaply, and an old part for survivors.
> - G1 (usually the default) pauses threads briefly to copy live objects; ZGC does most of its work while your code runs, but needs spare CPU and memory.
> - So if GC pauses hurt, read the `-Xlog:gc` output first. With ZGC, leave enough spare heap, or threads stall waiting for memory.

A garbage collector finds the objects a program can no longer reach and reuses their memory. The questions that matter in practice are how it decides what is reachable, how much of that work stops the application (a pause), and how much CPU and spare memory it needs to keep up.

This chapter is conceptual. Real collectors have many more phases and heuristics than shown here; diagrams are labelled as simplified where they leave out important detail.

## Reachability, not reference counting

HotSpot's collectors are tracing collectors. They start from **GC roots** (local variables in thread stacks, static fields, JNI references and a few JVM-internal ones) and follow references. Everything reached is live; everything else is garbage, including cycles of objects that only point at each other.

```mermaid
flowchart LR
    roots(["GC roots:<br/>stack locals, statics"]) --> a["Order"]
    a --> b["Customer"]
    a --> c["List"]
    c --> d["Item"]
    x["Item (old)"] --> y["Price"]
    y --> x
    style x stroke-dasharray: 5 5
    style y stroke-dasharray: 5 5
```

The dashed cycle is unreachable and will be collected even though each object is still referenced.

## Generations

Most objects die young: a request's temporary strings, iterators and DTOs are garbage milliseconds after they are created. This observation (the weak generational hypothesis) is why collectors split the heap into a **young** generation, collected often and cheaply, and an **old** generation for objects that survived several young collections.

```mermaid
flowchart LR
    new["new Object()"] --> eden["Eden"]
    eden -->|"survives a young GC"| surv["Survivor"]
    surv -->|"survives again (age++)"| surv
    surv -->|"old enough"| old["Old generation"]
    eden -->|"dies"| gone(["reclaimed"])
    surv -->|"dies"| gone
```

A young collection only has to trace live young objects and copy them out. If 95% of eden is garbage, the collector never touches that 95%: copying collection costs time in proportion to what survives, not to what died. To avoid scanning the whole old generation for references into the young one, collectors track old-to-young pointers with write barriers and remembered sets or card tables.

Allocation itself is cheap: each thread gets a thread-local allocation buffer (TLAB) in eden and allocates by bumping a pointer.

## G1: the default collector

G1 has been the default since JDK 9 (JEP 248). HotSpot picks Serial instead on machines it does not consider server-class. The GC tuning guide defines server-class as two or more processors and at least 1792 MB of physical memory, as the JVM detects them. Containers with one CPU therefore often run Serial without anyone choosing it.

G1 divides the heap into equal-sized **regions** (a power of two between 1 MB and 32 MB in typical configurations, chosen from the heap size). Each region is eden, survivor, old, or free at any moment; generations are sets of regions rather than contiguous areas. Objects of half a region or larger are "humongous" and get contiguous regions of their own.

```mermaid
flowchart LR
    subgraph heap["G1 heap (simplified: real heaps have hundreds or thousands of regions)"]
        direction LR
        r1["E"] --- r2["E"] --- r3["S"] --- r4["O"] --- r5["O"] --- r6["free"]
        r7["O"] --- r8["H"] --- r9["H"] --- r10["E"] --- r11["free"] --- r12["O"]
    end
```

E = eden, S = survivor, O = old, H = humongous.

The cycle, simplified:

1. **Young collections** (stop-the-world): copy live objects from eden and survivor regions into new survivor or old regions, then free the evacuated regions. G1 sizes the young generation to try to meet a pause-time goal (`-XX:MaxGCPauseMillis`, 200 ms by default). The goal is a target, not a guarantee.
2. When the old generation reaches a threshold, G1 starts **concurrent marking** alongside the application to find out how much of each old region is live. Short pauses (remark, cleanup) bracket it.
3. **Mixed collections** then evacuate young regions plus the old regions with the most garbage. Collecting the emptiest regions first is the "garbage first" in the name.
4. If none of this keeps up, G1 falls back to a **full GC** of the whole heap, which is stop-the-world and much slower.

## ZGC: concurrent relocation

ZGC moves objects while the application keeps running. It uses load barriers (a small check whenever a reference is loaded from the heap) and metadata bits stored in references ("coloured pointers") so that any thread finding a reference to a moved object fixes it on the spot. Its stop-the-world pauses do bounded work that does not grow with heap or live-set size; the design goal is sub-millisecond pauses.

Versions matter here:

- ZGC became production-ready in JDK 15 (JEP 377).
- JDK 21 added **generational ZGC** (JEP 439), enabled with `-XX:+UseZGC -XX:+ZGenerational`. Plain `-XX:+UseZGC` in JDK 21 is still the non-generational mode.
- JDK 23 made generational the default (JEP 474), and later releases removed the non-generational mode.

The trade-off is that a concurrent collector needs CPU time and spare heap ("headroom") to work alongside the application. If the application allocates faster than ZGC can reclaim, threads stall in allocation until memory is freed.

## Reading `-Xlog:gc`

[`AllocationChurn.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/03-garbage-collection) allocates a stream of 64-byte arrays that die immediately and keeps a sliding window of about 20 MB of longer-lived 1 KB arrays. With `java -Xmx128m -Xlog:gc`:

```text
[0.013s][info][gc] Using G1
[0.096s][info][gc] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 23M->13M(128M) 5.804ms
[0.105s][info][gc] GC(1) Pause Young (Normal) (G1 Evacuation Pause) 27M->22M(128M) 3.883ms
...
[0.158s][info][gc] GC(6) Pause Young (Concurrent Start) (G1 Evacuation Pause) 95M->84M(128M) 4.626ms
[0.158s][info][gc] GC(7) Concurrent Mark Cycle
[0.161s][info][gc] GC(7) Pause Remark 96M->42M(128M) 0.557ms
[0.162s][info][gc] GC(7) Pause Cleanup 47M->47M(128M) 0.118ms
[0.166s][info][gc] GC(8) Pause Young (Prepare Mixed) (G1 Evacuation Pause) 49M->40M(128M) 4.062ms
[0.167s][info][gc] GC(7) Concurrent Mark Cycle 9.002ms
[0.177s][info][gc] GC(9) Pause Young (Mixed) (G1 Evacuation Pause) 78M->55M(128M) 5.487ms
```

`23M->13M(128M) 5.804ms` reads as: heap occupancy before, after, (current heap size), pause duration. The whole cycle from the previous section is visible: young pauses, a young pause that starts concurrent marking, remark and cleanup, then a mixed collection.

The same program with generational ZGC on the same small heap:

```text
[0.016s][info][gc] Using The Z Garbage Collector
[0.070s][info][gc] GC(0) Major Collection (Warmup)
[0.263s][info][gc] GC(1) Minor Collection (High Usage)
[0.270s][info][gc] Allocation Stall (main) 104.706ms
[0.282s][info][gc] GC(1) Minor Collection (High Usage) 128M(100%)->68M(53%) 0.019s
```

ZGC's durations are for whole collection cycles, mostly concurrent, not pauses. The `Allocation Stall` line is the headroom problem: a 128 MB heap with this allocation rate did not leave ZGC enough room, so the main thread waited 105 ms. A low-pause collector with too little heap can produce longer stalls than G1. With `-Xlog:gc*` both collectors also print each pause phase.

## Common misconceptions

- **"GC cost is proportional to garbage."** For copying (young) collections it is proportional to what survives. Lots of short-lived garbage is cheap; lots of medium-lived objects that survive a few collections and then die are expensive.
- **"`System.gc()` runs the GC now."** It is a request that the JVM may ignore (`-XX:+DisableExplicitGC`) or run concurrently. Do not use it to manage memory.
- **"ZGC has no pauses."** It has short ones, and it can stall allocating threads if it falls behind. Concurrent collection also costs CPU.
- **"Setting `-XX:+UseZGC` in JDK 21 gives generational ZGC."** Not by itself; JDK 21 also needs `-XX:+ZGenerational`.
- **"Objects with a cycle of references leak."** Tracing collectors reclaim unreachable cycles. Leaks in Java are reachable objects that you no longer need, typically held by a cache, a static collection or a listener list.

## Check yourself

**1. Why is a young collection usually fast even when eden is several gigabytes?**

<details markdown="1">
<summary>Answer</summary>

It only traces and copies live objects, and in most applications only a small fraction of eden is live at collection time. Dead objects are never visited; their regions are simply reused.

</details>

**2. In `GC(3) Pause Young (Normal) (G1 Evacuation Pause) 65M->49M(128M) 5.875ms`, what are the three sizes?**

<details markdown="1">
<summary>Answer</summary>

Heap occupancy before the collection (65 MB), after it (49 MB), and the current committed heap size (128 MB). The last number is the pause time.

</details>

**3. What does "garbage first" refer to in G1?**

<details markdown="1">
<summary>Answer</summary>

During mixed collections G1 chooses the old regions with the most reclaimable space (least live data) first, using liveness information from concurrent marking, to get the most memory back per unit of pause time.

</details>

**4. A service on JDK 21 switched to ZGC with the same small heap and now shows `Allocation Stall` lines. What is happening and what is the usual fix?**

<details markdown="1">
<summary>Answer</summary>

The application is allocating faster than ZGC can concurrently reclaim within the available heap, so allocating threads wait. The usual fix is more heap headroom (and enough CPU for the GC threads); on JDK 21, also try generational mode with `-XX:+ZGenerational`.

</details>

**5. Why might a JVM in a one-CPU container use Serial GC even though G1 is "the default"?**

<details markdown="1">
<summary>Answer</summary>

Ergonomics only selects G1 on machines it treats as server-class. With fewer than two processors, or less than 1792 MB of memory, it selects Serial unless a collector is chosen explicitly.

</details>

## References

- [HotSpot Virtual Machine Garbage Collection Tuning Guide, JDK 21](https://docs.oracle.com/en/java/javase/21/gctuning/introduction-garbage-collection-tuning.html)
- [GC Tuning Guide: Ergonomics (server-class machine detection)](https://docs.oracle.com/en/java/javase/21/gctuning/ergonomics1.html)
- [GC Tuning Guide: Garbage-First (G1) Garbage Collector](https://docs.oracle.com/en/java/javase/21/gctuning/garbage-first-g1-garbage-collector1.html)
- [GC Tuning Guide: The Z Garbage Collector](https://docs.oracle.com/en/java/javase/21/gctuning/z-garbage-collector2.html)
- [JEP 248: Make G1 the Default Garbage Collector](https://openjdk.org/jeps/248)
- [JEP 377: ZGC: A Scalable Low-Latency Garbage Collector (Production)](https://openjdk.org/jeps/377)
- [JEP 439: Generational ZGC](https://openjdk.org/jeps/439)
- [JEP 474: ZGC: Generational Mode by Default](https://openjdk.org/jeps/474)
- [The `java` command: `-Xlog` unified logging](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
