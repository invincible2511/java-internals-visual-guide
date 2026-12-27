---
title: "Java internals explained visually: JVM, memory model, GC, virtual threads"
description: "How Java and the JVM work, explained with diagrams and runnable Java 21 examples: bytecode and JIT, JVM memory, GC, memory model, locks and virtual threads."
---

# Java internals explained visually

How Java and the JVM actually work, from `javac` to the JIT, from object headers to garbage collection, from `volatile` to virtual threads. Each chapter is a short explanation with diagrams, a small Java 21 program that shows the behaviour on your own machine, the misconceptions it clears up, and links to the specifications and JEPs behind it.

New here? Start with [How to read this guide](how-to-read.md).

It is written for backend engineers who use Java every day and want an accurate mental model of what happens underneath, without reading HotSpot source code. It is not a list of interview questions.

## Chapters

| # | Chapter | What you will see |
|---|---------|-------------------|
| 1 | [How Java code runs: javac, bytecode, class loading and the JIT](chapters/01-how-java-code-runs.md) | Bytecode from `javap`, class loaders, C1/C2 tiers in a live compilation log |
| 2 | [JVM memory areas explained: heap, stack, metaspace and object layout](chapters/02-jvm-memory-areas.md) | Memory pools of a running JVM and measured object sizes |
| 3 | [How Java garbage collection works: generations, G1 and ZGC](chapters/03-garbage-collection.md) | Annotated `-Xlog:gc` output from G1 and generational ZGC |
| 4 | [Java memory model explained: happens-before, volatile and safe publication](chapters/04-java-memory-model.md) | A loop that never sees a write, and a reordering caught in the act |
| 5 | [How synchronized and locks work in Java](chapters/05-synchronized-and-locks.md) | Lost updates fixed five ways, and the JVM finding a deadlock |
| 6 | [Java virtual threads explained: carrier threads, mounting and pinning](chapters/06-virtual-threads.md) | Virtual threads changing carriers, and pinning slowing them down |
| 7 | [How ExecutorService and CompletableFuture work](chapters/07-executorservice-completablefuture.md) | Which thread runs each stage, and where exceptions go |
| 8 | [How HashMap works internally: buckets, resize, treeification](chapters/08-hashmap-internals.md) | A live trace of resizes and treeification, and `ConcurrentHashMap` |
| 9 | [How Java strings work internally: compact strings, the string pool, deduplication](chapters/09-string-internals.md) | Each string's encoding and size, pooled identities, arrays shared by the GC |
| 10 | [How Java exceptions work internally: exception tables, stack traces and their cost](chapters/10-exceptions-and-stack-traces.md) | The exception table `javac` writes, exception cost by stack depth, and stack traces disappearing in hot code |
| 11 | [How Java lambdas work internally: invokedynamic, LambdaMetafactory and hidden classes](chapters/11-lambdas-and-method-references.md) | The generated class behind each lambda, what linking costs, which lambdas allocate, and lambdas in stack traces |
| 12 | [How Java records, sealed types and pattern switch work internally: ObjectMethods, PermittedSubclasses and typeSwitch](chapters/12-records-sealed-and-pattern-switch.md) | Record methods as `invokedynamic`, sealed types in the class file, and how a pattern `switch` compiles |
| 13 | [How the HotSpot JIT inlines, deoptimizes and removes allocations: PrintInlining, made not entrant and escape analysis](chapters/13-jit-inlining-and-escape-analysis.md) | Inlining verdicts, deoptimization and `made not entrant`, and escape analysis with scalar replacement |
| 14 | [How reflection, MethodHandles and VarHandles work: Method.invoke after JEP 416, invokeExact and VarHandle access modes](chapters/14-reflection-methodhandles-varhandles.md) | `Method.invoke` on method handles, `invokeExact` linkage and `VarHandle` access modes |
| 15 | [How safepoints and handshakes work: polls in compiled code, time to safepoint, counted loops and JEP 312](chapters/15-safepoints-and-handshakes.md) | Safepoint polls, time to safepoint, counted loops and thread-local handshakes |
| 16 | [How Class Data Sharing speeds up JVM startup: the default CDS archive, AppCDS, what is archived and Project Leyden](chapters/16-class-data-sharing-and-startup.md) | Default CDS archive, AppCDS, `-Xlog:class+load` and Project Leyden |
| 17 | [How Java Flight Recorder works: thread-local buffers, chunks, custom events, RecordingFile and event streaming](chapters/17-java-flight-recorder.md) | JFR buffers and chunks, custom events, `RecordingFile` and `RecordingStream` |
| 18 | [Off-heap memory in the JVM: direct buffers, Cleaner, memory-mapped files, Native Memory Tracking and why RSS exceeds -Xmx](chapters/18-off-heap-memory.md) | Direct buffers, `MaxDirectMemorySize`, `Cleaner`, `FileChannel.map`, NMT |
| 19 | [Thread dumps and deadlock diagnosis in Java: Thread.State, jcmd Thread.print, ThreadMXBean.findDeadlockedThreads and virtual threads](chapters/19-thread-dumps-and-deadlocks.md) | `Thread.State`, `jcmd Thread.print`, lock lines, `ThreadMXBean`, `Thread.dump_to_file` |
| 20 | [Non-blocking I/O in Java: NIO selectors, SelectionKey, epoll, kqueue and virtual threads](chapters/20-nio-selectors.md) | Selector, SelectionKey, interest and ready sets, epoll, kqueue, wakeup, virtual threads |

## Conventions

- Everything targets **Java 21**, a long-term-support release, on **HotSpot**, the JVM in OpenJDK builds. Where later releases change the picture, the chapter says so.
- Output shown in a chapter was produced by the example on one machine (OpenJDK 21.0.2, Windows, 12 logical CPUs). Your numbers will differ; the shape should not.
- Where a diagram or explanation leaves out important detail, it says it is simplified.

The examples live in the [`examples/` directory on GitHub](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples). See [Running the examples](running-examples.md).
