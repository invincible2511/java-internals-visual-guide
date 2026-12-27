# Java internals explained: JVM, memory model, garbage collection and virtual threads (Java 21)

A visual guide to how Java and the JVM work under the hood: how Java code is compiled to bytecode and JIT-compiled, the JVM memory areas and object layout, how garbage collection works in G1 and ZGC, the Java memory model (happens-before and `volatile`), how `synchronized` and locks work, Java 21 virtual threads and pinning, `ExecutorService` and `CompletableFuture`, how `HashMap` works internally, how strings are stored, pooled, deduplicated and concatenated, how exceptions and stack traces work and what they cost, and how lambdas and method references are linked through `invokedynamic`, and how records, sealed types and pattern-matching `switch` compile. Every chapter has Mermaid diagrams and a small runnable Java 21 program that shows the behaviour on your own machine.

Read it as a website: **https://invincible2511.github.io/java-internals-visual-guide/**

## Who it is for

Backend engineers who write Java every day and want an accurate mental model of what happens underneath: why the first requests are slow, why a flag is never seen by another thread, what a GC log line means, when virtual threads help. It assumes you know the language. It is not an interview-question list, and it does not ask you to read HotSpot source code.

## Chapters

New here? Start with [How to read this guide](docs/how-to-read.md).

| # | Chapter | In one line |
|---|---------|-------------|
| 1 | [How Java code runs: javac, bytecode, class loading and the JIT](docs/chapters/01-how-java-code-runs.md) | From source to bytecode to C1 and C2 machine code, watched through `javap` and `-XX:+PrintCompilation`. |
| 2 | [JVM memory areas explained: heap, stack, metaspace and object layout](docs/chapters/02-jvm-memory-areas.md) | Which memory belongs to what, and how many bytes an object really takes. |
| 3 | [How Java garbage collection works: generations, G1 and ZGC](docs/chapters/03-garbage-collection.md) | Reachability, generations, G1 regions and generational ZGC, read from real `-Xlog:gc` output. |
| 4 | [Java memory model explained: happens-before, volatile and safe publication](docs/chapters/04-java-memory-model.md) | Why a thread can miss a write forever, and the rules that prevent it. |
| 5 | [How synchronized and locks work in Java: monitors, ReentrantLock and contention](docs/chapters/05-synchronized-and-locks.md) | Monitors, `ReentrantLock`, atomics and `LongAdder`, lost updates and deadlock detection. |
| 6 | [Java virtual threads explained: carrier threads, mounting and pinning](docs/chapters/06-virtual-threads.md) | How virtual threads share carriers, and how `synchronized` pins them in JDK 21. |
| 7 | [How ExecutorService and CompletableFuture work: threads, stages and errors](docs/chapters/07-executorservice-completablefuture.md) | Which thread runs each stage, and where exceptions disappear to. |
| 8 | [How HashMap works internally in Java: buckets, resize, treeification and ConcurrentHashMap](docs/chapters/08-hashmap-internals.md) | A live trace of resizing and treeification, and what `ConcurrentHashMap` does differently. |
| 9 | [How Java strings work internally: compact strings, the string pool, deduplication and concatenation](docs/chapters/09-string-internals.md) | Latin-1 or UTF-16 per string, what `intern()` and the GC share, and what `+=` in a loop costs. |
| 10 | [How Java exceptions work internally: exception tables, stack traces and their cost](docs/chapters/10-exceptions-and-stack-traces.md) | Exception tables and `finally` in bytecode, what capturing a stack trace costs, `StackWalker`, and why traces vanish from production logs. |
| 11 | [How Java lambdas work internally: invokedynamic, LambdaMetafactory and hidden classes](docs/chapters/11-lambdas-and-method-references.md) | The `lambda$` methods `javac` writes, the hidden class generated on first use, which lambdas allocate, and when a method reference evaluates its receiver. |
| 12 | [How Java records, sealed types and pattern switch work internally: ObjectMethods, PermittedSubclasses and typeSwitch](docs/chapters/12-records-sealed-and-pattern-switch.md) | Why record methods are one `invokedynamic`, the `PermittedSubclasses` check at load time, and how a pattern `switch` becomes `typeSwitch` plus `tableswitch`. |
| 13 | [How the HotSpot JIT inlines, deoptimizes and removes allocations: PrintInlining, made not entrant and escape analysis](docs/chapters/13-jit-inlining-and-escape-analysis.md) | How C2 inlines hot methods, why compiled code is made not entrant when an assumption breaks, and how escape analysis removes allocations, with `PrintInlining` and allocated-bytes output. |
| 14 | [How reflection, MethodHandles and VarHandles work: Method.invoke after JEP 416, invokeExact and VarHandle access modes](docs/chapters/14-reflection-methodhandles-varhandles.md) | How `Method.invoke` runs on method handles since JEP 416, how `invokeExact` is linked, and what `VarHandle` access modes guarantee, with stack and result output. |
| 15 | [How safepoints and handshakes work: polls in compiled code, time to safepoint, counted loops and JEP 312](docs/chapters/15-safepoints-and-handshakes.md) | How HotSpot brings threads to a safepoint, why a counted loop can delay it, and how handshakes and `-Xlog:safepoint` show it, with log output. |
| 16 | [How Class Data Sharing speeds up JVM startup: the default CDS archive, AppCDS, what is archived and Project Leyden](docs/chapters/16-class-data-sharing-and-startup.md) | How the default and application CDS archives cut class loading at startup, with a program that builds one and `-Xlog:class+load` output. |
| 17 | [How Java Flight Recorder works: thread-local buffers, chunks, custom events, RecordingFile and event streaming](docs/chapters/17-java-flight-recorder.md) | How JFR records events with low overhead, and a program that records a custom event, reads it back and streams it. |
| 18 | [Off-heap memory in the JVM: direct buffers, Cleaner, memory-mapped files, Native Memory Tracking and why RSS exceeds -Xmx](docs/chapters/18-off-heap-memory.md) | How direct buffers are limited and freed, mapped files, NMT, and a program that shows each. |
| 19 | [Thread dumps and deadlock diagnosis in Java: Thread.State, jcmd Thread.print, ThreadMXBean.findDeadlockedThreads and virtual threads](docs/chapters/19-thread-dumps-and-deadlocks.md) | How to read a thread dump, what each thread state looks like, how a deadlock is found, and a program that builds and detects one. |
| 20 | [Non-blocking I/O in Java: NIO selectors, SelectionKey, epoll, kqueue and virtual threads](docs/chapters/20-nio-selectors.md) | Channels in non-blocking mode, selector key sets, the epoll, kqueue and Windows backends, wakeup, and how virtual threads park instead. |

Each chapter ends with common misconceptions, a few self-check questions with answers, and references to the JLS, the JVM specification, JEPs and Oracle's guides.

## Scope and accuracy

- Java 21 on HotSpot (the JVM in OpenJDK builds). Where a later JDK changes the picture, such as JEP 491 removing `synchronized` pinning in JDK 24, the chapter says so.
- Output shown in the chapters was produced by the examples on one machine (OpenJDK 21.0.2). Timings and counts on yours will differ.
- Simplifications are labelled as such. If you find a statement that is wrong, please open an issue.

## Running the examples

You need JDK 21 or later. Each example is one source file with no dependencies:

```bash
java examples/04-memory-model/VisibilityBug.java
java -Djdk.virtualThreadScheduler.parallelism=1 examples/06-virtual-threads/Pinning.java
```

To compile and run all of them with the flags their chapters use (Git Bash on Windows):

```bash
./scripts/run-examples.sh
```

The [Running the examples](docs/running-examples.md) page lists the flags for each program. GitHub Actions runs the same script on every push.

## Building the site locally

The site is built with [Astro Starlight](https://starlight.astro.build/) from the `docs/` directory, which is also what GitHub shows, so there is one copy of every chapter. It needs Node.js 22.23 or later.

```bash
cd website
npm ci
npx playwright install chromium   # draws the diagrams at build time
npm run dev                       # http://localhost:4321/java-internals-visual-guide/
npm run build                     # what CI runs; also checks every link
```

## Contributing

Corrections, clearer explanations and better examples are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

- Text and diagrams: [CC BY 4.0](LICENSE-TEXT)
- Code in `examples/` and `scripts/`: [MIT](LICENSE-CODE)
- Duke on the website: from the [OpenJDK Duke project](https://github.com/openjdk/duke), BSD license, with a light outline added

Copyright (c) 2026 Ajinkya Ashokrao Pawar.
