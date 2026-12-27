---
title: How to read this guide
description: Who this Java internals guide is for, how each chapter is laid out, and reading paths for the big picture, performance, concurrency or one hour.
---

# How to read this guide

This guide is for developers who write Java and want to know what really happens underneath: why the first requests are slow, why one thread misses another thread's write, what a GC log line means. You should be comfortable with the Java language itself. You do not need to know anything about JVM internals or read HotSpot source code. To run the examples you need a JDK 21; [Running the examples](running-examples.md) shows how.

## How each chapter works

Every chapter follows the same shape, so after one or two you will know where to look:

- **In one minute.** A short box at the top with the core idea and why it matters to you. If you read nothing else, read this.
- **A short introduction**, then sections that explain the topic step by step, with diagrams for the flows and structures that are easier to see than to read.
- **A runnable example.** Each chapter links to a small Java 21 program on GitHub and shows the output it printed. Your numbers will differ; the shape should not.
- **Honest simplifications.** When a diagram or explanation leaves out important detail, the chapter says so. Later chapters also have a "What varies by machine" section.
- **Common misconceptions.** The beliefs the chapter corrects, each with a short explanation.
- **Check yourself.** A few questions, with each answer hidden until you open it.
- **References** to the Java Language Specification, the JVM specification, JEPs and the OpenJDK source, for when you want the primary source.

Most chapters take about 6 to 11 minutes to read. The three longest (strings, exceptions and lambdas) take about 14 to 17. Running the example and answering the questions adds a few minutes more.

## Reading paths

Reading chapters 1 to 20 in order always works: later chapters point back to earlier ones when they build on them. If you have a specific goal, one of these paths gets you there sooner.

### New to JVM internals: the big picture

1. [How Java code runs](chapters/01-how-java-code-runs.md): the pipeline from source to machine code that every other chapter builds on.
2. [JVM memory areas](chapters/02-jvm-memory-areas.md): where objects, stacks, class data and compiled code live.
3. [Garbage collection](chapters/03-garbage-collection.md): how the heap from chapter 2 is cleaned up, and what a pause is.
4. [Java memory model](chapters/04-java-memory-model.md): what one thread is guaranteed to see of another thread's writes.
5. [synchronized and locks](chapters/05-synchronized-and-locks.md): picks up directly where chapter 4 stops.
6. [Virtual threads](chapters/06-virtual-threads.md): Java 21's cheap threads, and how they interact with the locks from chapter 5.

### Tuning performance or memory

1. [How Java code runs](chapters/01-how-java-code-runs.md): interpreter, JIT tiers and warm-up.
2. [JIT inlining and escape analysis](chapters/13-jit-inlining-and-escape-analysis.md): what the JIT does with hot code, building on chapter 1.
3. [JVM memory areas](chapters/02-jvm-memory-areas.md): which memory belongs to what, and object sizes.
4. [Garbage collection](chapters/03-garbage-collection.md): G1, ZGC and how to read `-Xlog:gc`.
5. [Off-heap memory](chapters/18-off-heap-memory.md): why a process uses more memory than `-Xmx`.
6. [Safepoints and handshakes](chapters/15-safepoints-and-handshakes.md): pauses that the GC log does not explain, using ideas from chapters 3 and 13.
7. [Java Flight Recorder](chapters/17-java-flight-recorder.md): measuring all of the above in production at low cost.
8. [Class Data Sharing and startup](chapters/16-class-data-sharing-and-startup.md): when startup time is the problem.

### Concurrency and virtual threads

1. [Java memory model](chapters/04-java-memory-model.md): the visibility rules everything else relies on.
2. [synchronized and locks](chapters/05-synchronized-and-locks.md): mutual exclusion, atomics and deadlock.
3. [Virtual threads](chapters/06-virtual-threads.md): carriers, mounting and pinning with `synchronized`.
4. [ExecutorService and CompletableFuture](chapters/07-executorservice-completablefuture.md): which thread runs your code, and where exceptions go.
5. [HashMap internals](chapters/08-hashmap-internals.md): read it for what goes wrong with concurrent writes and what `ConcurrentHashMap` does instead.
6. [Thread dumps and deadlocks](chapters/19-thread-dumps-and-deadlocks.md): how to see what every thread is doing when a service hangs.
7. [NIO selectors](chapters/20-nio-selectors.md): non-blocking I/O, and how virtual threads park on sockets instead.

### Only have an hour

1. [How Java code runs](chapters/01-how-java-code-runs.md): the foundation, about 8 minutes.
2. [JVM memory areas](chapters/02-jvm-memory-areas.md): explains most memory surprises in production, about 8 minutes.
3. [Garbage collection](chapters/03-garbage-collection.md): what the collector does and how to read its log, about 8 minutes.

With the time left, run one of the three examples, then read just the In one minute box of the other chapters. That takes about ten minutes and gives you a map of the rest.

## Tips for a good session

- One chapter per sitting is plenty. Each one is written to be read in one go, and stopping at the end of a chapter makes it easy to pick up again.
- Start with the In one minute box. It tells you what to watch for, and if it already sounds familiar, you can skim.
- Run the example. Seeing the output on your own machine sticks much better than reading someone else's.
- Try the Check yourself questions before you open the answers. The one you get wrong is usually the one you learn the most from.
- On the website, the chapters you finish get a check mark in the list, so you can see how far you have come.
