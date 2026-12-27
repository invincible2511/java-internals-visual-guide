---
title: "How safepoints and handshakes work: polls in compiled code, time to safepoint, counted loops and JEP 312"
description: "What a HotSpot safepoint is, how safepoint polls work in interpreted and compiled code, why a counted loop can delay a safepoint, how thread-local handshakes (JEP 312) avoid stopping every thread, and how to read -Xlog:safepoint output."
---

# How safepoints and handshakes work: polls in compiled code, time to safepoint, counted loops and JEP 312

> [!TIP]
> **In one minute**
>
> - Some jobs, such as a full GC pause or a thread dump, need every Java thread stopped at a known safe spot, called a safepoint.
> - Threads notice the request at cheap checks (polls) on method returns and loops. Everyone waits for the slowest thread, like a meeting waiting for a latecomer.
> - Since JDK 10, handshakes let the JVM act on one thread at a time without stopping all the others.
> - So if a pause is longer than your GC log explains, run with `-Xlog:safepoint` and compare `Reaching safepoint` with `At safepoint`.

Many things in this guide need Java threads to be in a known, inspectable state: a stop-the-world garbage collection (chapter 3), deoptimization (chapter 13), a thread dump, a change to how a lock is represented (chapter 5). HotSpot gets that state by bringing threads to a safepoint. This chapter explains what that means, how a running thread notices the request, why one thread can make everyone wait, and how thread-local handshakes reduced how often all threads must stop. The programs print the output shown. Log lines carry timings and thread addresses, which are machine dependent and labelled where they appear.

## What a safepoint is

A safepoint is a point in a thread's code where the JVM knows exactly where every reference is (the oop maps from chapters 2 and 3) and where the thread can stop without leaving the heap or its own frames in an inconsistent state. A thread that is at a safepoint, or is in native code or blocked, is "safe". The VM thread can then do work that requires a stable view of all threads, and that work is called a VM operation. Examples are a full GC pause, a thread dump of all threads, class redefinition and some deoptimization.

The steps of a global safepoint are:

1. The VM thread arms a global polling state.
2. Each running Java thread reaches a poll, sees the state and blocks. Threads in native code or already blocked count as safe, and are kept from returning into Java until the operation ends.
3. When all threads are safe, the VM operation runs.
4. The VM thread disarms the state and the threads continue.

```mermaid
flowchart TB
    A["VM operation requested<br/>(for example System.gc)"] --> B["VM thread arms the safepoint poll"]
    B --> C["Each Java thread reaches a poll<br/>and blocks; native and blocked threads are already safe"]
    C --> D["Time to safepoint ends<br/>when the last thread is safe"]
    D --> E["VM operation runs while all threads wait"]
    E --> F["Poll disarmed, threads resume"]
```

## Safepoint polls

A poll is a cheap memory read. On a modern HotSpot, each thread has a thread-local polling word. The poll is a load from that word or a page the VM can change: arming it makes the load trap or take a slow-path branch, and the thread enters the safepoint code. The interpreter checks it at bytecodes such as returns and backward branches. Compiled code has polls where the compiler placed them: at method returns and on loop back edges that are not removed by the optimizer. The poll costs one load and a predictable branch in the common case, which is why the compiler is willing to leave it in hot loops, and also why it is tempting to remove it.

Placing polls on method returns and loop back edges bounds the time between polls for ordinary code: a thread cannot run for long without returning or looping. The exception is the case in the next section.

## Time to safepoint and counted loops

The VM operation cannot start until the slowest thread has reached a poll. That wait is called time to safepoint, and it is paid by every thread that has already stopped. One thread that is deep in a long stretch of code with no poll holds up the whole JVM.

A counted loop is a loop of the form `for (int i = 0; i < n; i++)` with an `int` counter and a body that does not call anything the compiler cannot see through. C2 treats such loops specially: it can unroll them heavily and, historically, removed the poll from the back edge, because an `int` loop was assumed to finish soon. With a large trip count it does not. Since JDK 10, C2 uses loop strip mining: the counted loop is split into an outer loop that keeps its poll and an inner loop of at most `LoopStripMiningIter` iterations (1000 by default) that does not. The poll is still there, but only once per strip, so the time to safepoint stays small. The flag `UseCountedLoopSafepoints` is on by default.

[`TimeToSafepoint.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/15-safepoints) starts a thread that runs an `int`-counted loop of 400 million iterations per call, waits 500 ms so the loop is compiled and running, and then times `System.gc()`. With defaults:

```text
MACHINE-DEPENDENT: System.gc() took 26 ms
waited for the loop to finish (more than 300 ms): false
```

The second run removes the poll with `-XX:-UseCountedLoopSafepoints -XX:LoopStripMiningIter=0`:

```text
MACHINE-DEPENDENT: System.gc() took 1856 ms
waited for the loop to finish (more than 300 ms): true
```

The last line is the stable one: it is `false` in the first run and `true` in the second. The first line only shows the order of magnitude. In the second run the GC itself took a few milliseconds, but the wait for the loop to reach a poll took almost two seconds, and the main thread, which only asked for a GC, waited for all of it. Both runs also use `-XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=0`, which turns off the periodic cleanup safepoint so that it cannot add its own wait to the measurement.

The usual fixes in real code are to use a `long` counter (which is not a counted loop), put a call in the body, or leave the default flags alone. The flags that remove polls exist for experiments like this one, and are not tuning advice.

## Thread-local handshakes (JEP 312)

Before JDK 10, any action on another thread, such as walking its stack, needed a global safepoint. [JEP 312](https://openjdk.org/jeps/312) added thread-local handshakes: the VM can execute a callback on one thread, or on each thread in turn, without stopping the others. The polling word is per thread, so arming it for one thread affects only that thread. The target runs the callback itself at its next poll, or the requesting thread runs it if the target is blocked or in native code.

This lets operations that used to be stop-the-world become per-thread. In JDK 21 `Thread.getStackTrace` on another thread and several deoptimization and class-unloading steps use handshakes, and concurrent collectors such as ZGC use them to synchronize threads for stack scanning without a global pause.

```mermaid
flowchart TB
    A["Operation needs thread state"] --> B{"Needs all threads<br/>stopped together?"}
    B -- "yes" --> C["Global safepoint<br/>VM operation, all threads wait"]
    B -- "no, one or each thread" --> D["Handshake<br/>per-thread callback at its next poll"]
    D --> E["Other threads keep running"]
```

[`SafepointTrigger.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/15-safepoints) calls `System.gc()`, then `getStackTrace()` on a sleeping thread, then a thread dump of all threads, and runs with `-Xlog:safepoint -Xlog:handshake`. The program text is stable. Log lines are shown with their machine-dependent numbers replaced by `...`:

```text
-- global safepoint: System.gc() stops all Java threads, then runs a full GC
[...][info][safepoint] Safepoint "G1CollectFull", Time since last: ... ns, Reaching safepoint: ... ns, Cleanup: ... ns, At safepoint: ... ns, Total: ... ns
-- handshake: getStackTrace() of another thread, no global stop
[...][info][handshake] Handshake "GetStackTraceClosure", Targeted threads: 1, Executed by requesting thread: 1, Total completion time: ... ns
parked thread top frame: java.lang.Thread.sleep0
-- handshake: thread dump of all threads
[...][info][safepoint] Safepoint "ThreadDump", Time since last: ... ns, Reaching safepoint: ... ns, Cleanup: ... ns, At safepoint: ... ns, Total: ... ns
threads dumped (at least 2): true
```

The stack walk of one thread is a handshake with one targeted thread, executed by the requester because the target was sleeping. The all-thread dump from `ThreadMXBean` still used a full `ThreadDump` safepoint in this JDK 21 run. Which operations use which mechanism is an implementation detail, and the log is the way to find out on your JDK.

## Reading -Xlog:safepoint

Unified logging with `-Xlog:safepoint` prints one line per global safepoint. The fields, from the example above:

| Field | Meaning |
|---|---|
| `Safepoint "G1CollectFull"` | The VM operation that caused it |
| `Time since last` | Time from the end of the previous safepoint to the start of this one |
| `Reaching safepoint` | Time to safepoint: from arming the poll until every Java thread was safe |
| `Cleanup` | Housekeeping done at the start of the safepoint |
| `At safepoint` | Time the operation itself ran with threads stopped |
| `Total` | Reaching + Cleanup + At safepoint |

When pauses are longer than the GC log says they should be, compare `Reaching safepoint` with `At safepoint`. A large reaching time points to a thread that was slow to get to a poll, which is the counted loop case above. A large at-safepoint time points to the operation. The safepoint line from the second `TimeToSafepoint` run shows exactly this split:

```text
[...][info][safepoint] Safepoint "G1CollectFull", ..., Reaching safepoint: 1846409300 ns, ..., At safepoint: 9466100 ns, Total: 1855934300 ns
```

`-Xlog:handshake` prints one line per handshake operation, and `-Xlog:handshake*=debug` adds per-thread completion lines.

## What varies by machine

- Every time and nanosecond count, thread addresses and the log timestamp prefix change from run to run. Only the structure of the lines and the true or false results above are meant to be stable.
- How long 400 million iterations take depends on the CPU. The example leaves a margin of more than a second so the `true` and `false` answers hold, but a very fast machine could shrink it.
- Which VM operations are handshakes and which are global safepoints changes between JDK releases, as does the exact wording of `-Xlog` lines.
- Collectors differ: ZGC and Shenandoah do most of their work concurrently and use short safepoints and handshakes, while G1 and Parallel do their pauses inside one.

## Common misconceptions

- **"A safepoint means a GC."** GC is only one VM operation. Thread dumps, deoptimization, class redefinition and others use safepoints too, and the log names the operation.
- **"The pause is the time the operation took."** The pause includes the time to safepoint, which is paid while the already stopped threads wait for the slowest one.
- **"Handshakes removed safepoints."** They removed the need for one for per-thread actions. Operations that need a consistent view of all threads still use a global safepoint.
- **"A thread in native code delays a safepoint."** It does not. A thread in native code is treated as safe, and is stopped when it tries to return into Java.
- **"Loops never delay safepoints now."** Strip mining bounds the delay for counted loops, but a long call into code with no polls, such as a very large array copy, can still add time to safepoint.

## Check yourself

**1. What does the VM wait for before it runs a global VM operation?**

<details markdown="1">
<summary>Answer</summary>

For every Java thread to be safe: either stopped at a poll, or in native code or blocked. The wait for the slowest thread is the time to safepoint.

</details>

**2. Why can a counted `int` loop with no calls delay a safepoint?**

<details markdown="1">
<summary>Answer</summary>

The JIT may omit the poll on its back edge, so the thread does not look at the polling word until the loop ends. Loop strip mining keeps a poll once per strip of 1000 iterations by default to prevent this.

</details>

**3. In the second `TimeToSafepoint` run, why did `System.gc()` take almost two seconds when the GC took a few milliseconds?**

<details markdown="1">
<summary>Answer</summary>

The `Reaching safepoint` part was the wait for the worker to leave its poll-free loop. `At safepoint` was the GC itself, a few milliseconds.

</details>

**4. What did JEP 312 change?**

<details markdown="1">
<summary>Answer</summary>

It added thread-local handshakes, so the VM can run a callback on one thread or each thread in turn without stopping all threads at a global safepoint.

</details>

**5. Which field of the `-Xlog:safepoint` line would you look at first for a long pause caused by one slow thread?**

<details markdown="1">
<summary>Answer</summary>

`Reaching safepoint`. If it is large and `At safepoint` is small, a thread was slow to reach a poll.

</details>

## References

- [JEP 312: Thread-Local Handshakes](https://openjdk.org/jeps/312)
- [JEP 376: ZGC: Concurrent Thread-Stack Processing](https://openjdk.org/jeps/376)
- [JEP 158: Unified JVM Logging](https://openjdk.org/jeps/158)
- [`java` command reference, JDK 21 (`-Xlog` and unified logging)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
- [`safepoint.cpp` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/safepoint.cpp)
- [`handshake.cpp` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/handshake.cpp)
- [`loopnode.cpp` source, OpenJDK 21 (counted loops and strip mining)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/opto/loopnode.cpp)

Next: [chapter 16](16-class-data-sharing-and-startup.md) covers how Class Data Sharing cuts class loading cost at JVM startup.
