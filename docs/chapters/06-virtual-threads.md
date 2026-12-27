---
title: "Java virtual threads explained: carrier threads, mounting and pinning"
description: "Java 21 virtual threads explained: platform vs virtual threads, carrier threads, mounting and unmounting, pinning with synchronized, and when they help."
---

# Java virtual threads explained: carrier threads, mounting and pinning

> [!TIP]
> **In one minute**
>
> - Virtual threads (final in Java 21) are ordinary `Thread` objects that the JDK schedules, so thousands of blocking tasks need no big thread pool.
> - When a virtual thread sleeps or waits for I/O, the JDK saves its stack to the heap, and its carrier (a real OS thread) runs another one.
> - In JDK 21, blocking inside `synchronized` pins the virtual thread to its carrier, so the carrier waits too. JDK 24 removes the `synchronized` case.
> - So use one virtual thread per task, cap database access with a connection pool or a `Semaphore`, and expect no speedup for CPU-heavy work.

Virtual threads became a final feature in Java 21 (JEP 444). They are ordinary `java.lang.Thread` objects that the JDK, not the operating system, schedules. Blocking a virtual thread is cheap, so code can stay in the simple thread-per-request style and still handle many thousands of concurrent blocking operations. They do not make CPU-bound code faster.

## Platform threads and virtual threads

A **platform thread** is a thin wrapper around an OS thread for its whole life. OS threads are relatively expensive (each reserves a stack, typically around a megabyte of address space, and switching between them goes through the kernel), so applications pool them, and a blocked platform thread holds its OS thread while it waits.

A **virtual thread** runs Java code on a platform thread called its **carrier**. When it blocks on something the JDK knows how to suspend (socket I/O, `Thread.sleep`, `BlockingQueue.take`, `ReentrantLock.lock`, ...), the JDK saves its stack frames to the heap and **unmounts** it, freeing the carrier to run another virtual thread. When the operation can proceed, the virtual thread is scheduled again and **mounted** on some carrier, not necessarily the same one.

```mermaid
flowchart TB
    subgraph vts["Virtual threads (cheap, can be millions)"]
        v1["V1 running"]
        v2["V2 running"]
        v3["V3 blocked on I/O<br/>(stack saved on heap)"]
        v4["V4 ready, queued"]
    end
    subgraph pool["Scheduler: ForkJoinPool (default parallelism = CPU count)"]
        c1["Carrier 1"]
        c2["Carrier 2"]
    end
    subgraph os["Operating system"]
        t1["OS thread"]
        t2["OS thread"]
    end
    v1 -->|mounted| c1
    v2 -->|mounted| c2
    v4 -.->|waits for a free carrier| pool
    c1 --- t1
    c2 --- t2
```

The default scheduler is a FIFO `ForkJoinPool` whose parallelism defaults to the number of available processors (`-Djdk.virtualThreadScheduler.parallelism` overrides it).

```mermaid
sequenceDiagram
    participant V as Virtual thread
    participant C1 as Carrier 1
    participant C2 as Carrier 2
    V->>C1: mount, run Java code
    V->>V: Thread.sleep / socket read
    V-->>C1: unmount (frames copied to heap)
    Note over C1: free to run other virtual threads
    Note over V: operation completes, V is scheduled
    V->>C2: mount (possibly a different carrier)
    V->>C2: continue after the blocking call
```

[`MountUnmount.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/06-virtual-threads) prints `Thread.currentThread()` before and after a sleep. A virtual thread's `toString()` names its current carrier:

```text
  before: VirtualThread[#25,v3]/runnable@ForkJoinPool-1-worker-4
  after:  VirtualThread[#25,v3]/runnable@ForkJoinPool-1-worker-1
```

Its second part starts 10,000 virtual threads that each sleep for one second:

```text
  10,000 tasks finished in 1,598 ms on 12 available processors
```

With a pool of 12 platform threads the same work would take over 800 seconds; with 10,000 platform threads it would work but reserve far more memory.

## Pinning (JDK 21)

In JDK 21 a virtual thread cannot unmount while it is **pinned** to its carrier. JEP 444 names two cases:

- it is running inside a `synchronized` block or method;
- it is running a native method or a foreign function.

If a pinned virtual thread blocks in an operation that would normally unmount it (sleep, socket I/O, waiting for a `java.util.concurrent` lock), its carrier blocks with it, and the scheduler does not add a carrier to make up for it. This is different from the few operations that never unmount, such as `Object.wait()` and many file system calls; those compensate by temporarily increasing the scheduler's parallelism.

[`Pinning.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/06-virtual-threads) runs four virtual threads that each sleep 200 ms while holding a lock. Each task has its own lock, so they never wait for each other; the only shared resource is the carrier. With a single carrier:

```text
$ java -Djdk.virtualThreadScheduler.parallelism=1 Pinning.java
synchronized + sleep  4 tasks x 200 ms took  831 ms
ReentrantLock + sleep 4 tasks x 200 ms took  206 ms
```

Under `synchronized` the tasks ran one after another because each held the only carrier while sleeping. Under `ReentrantLock` they unmounted and overlapped. With the default parallelism (12 carriers here) both took about 220 ms, because four pinned threads did not exhaust the carriers. Pinning becomes a problem when enough virtual threads block while pinned to occupy every carrier, for example a `synchronized` method that does a slow JDBC call under load.

To find pinning in JDK 21:

- `-Djdk.tracePinnedThreads=short` (or `full`) prints a stack trace when a virtual thread blocks while pinned; the frame holding the monitor is marked `<== monitors:1`. Tracing affects timing: with it enabled, the same `synchronized` case took between roughly 400 and 550 ms across runs instead of about 850 ms. Use it to locate pinning, not to measure it.
- The JFR event `jdk.VirtualThreadPinned` records pinned blocking that lasts longer than a threshold (20 ms by default).

JDK 24 removed the `synchronized` case (JEP 491): virtual threads can now unmount while holding a monitor. On JDK 21, the usual advice is to replace `synchronized` with `ReentrantLock` around blocking operations in hot paths, not everywhere.

## Using them well

- Create one virtual thread per task: `Executors.newVirtualThreadPerTaskExecutor()`, `Thread.ofVirtual().start(...)`, or `Thread.startVirtualThread(...)`. Do not pool them; pooling exists to share expensive threads, and virtual threads are not expensive.
- Limit access to scarce resources with a `Semaphore` or a bounded connection pool, not with a small thread pool.
- Virtual threads are always daemon threads and have a fixed priority.
- Thread-locals work, but with millions of threads, large per-thread caches in thread-locals multiply memory use.
- In Spring Boot 3.2 and later, `spring.threads.virtual.enabled=true` switches the embedded web server and several task executors to virtual threads.

## Common misconceptions

- **"Virtual threads make code faster."** They raise throughput for workloads that spend most of their time blocked. A CPU-bound task still needs a CPU, and there are only as many carriers as cores by default.
- **"Virtual threads need reactive-style code."** The point is the opposite: plain blocking code scales without callbacks.
- **"Any `synchronized` breaks virtual threads."** Only blocking while pinned matters, and only when it ties up enough carriers. Short critical sections with no blocking inside are fine. On JDK 24 and later the `synchronized` case is gone.
- **"I should pool virtual threads to limit concurrency."** Use a semaphore or the resource's own pool for limits.
- **"A virtual thread stays on one carrier."** It may resume on a different carrier after each blocking call, as the example shows.

## Check yourself

**1. What happens to a virtual thread's stack when it unmounts?**

<details markdown="1">
<summary>Answer</summary>

Its frames are stored in heap memory as part of the virtual thread's continuation, so the carrier's own stack is free for another virtual thread. They are copied back when the virtual thread mounts again.

</details>

**2. In JDK 21, what are the two situations that pin a virtual thread to its carrier?**

<details markdown="1">
<summary>Answer</summary>

Running inside a `synchronized` block or method, and running a native method or foreign function.

</details>

**3. Why did the pinning demo only show a difference with a single carrier?**

<details markdown="1">
<summary>Answer</summary>

Pinning only hurts when blocked, pinned virtual threads occupy all carriers. With 12 carriers, four pinned sleepers still left carriers free for the others.

</details>

**4. A service limits database access by running queries on a fixed pool of 20 platform threads. What is the virtual-thread equivalent?**

<details markdown="1">
<summary>Answer</summary>

Run each request on its own virtual thread and bound database concurrency with the connection pool size or a `Semaphore(20)`, rather than a pool of 20 threads.

</details>

## References

- [JEP 444: Virtual Threads](https://openjdk.org/jeps/444)
- [JEP 491: Synchronize Virtual Threads without Pinning](https://openjdk.org/jeps/491)
- [Core Libraries guide, JDK 21: Virtual Threads](https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html)
- [`java.lang.Thread` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html)
- [Spring Boot reference: virtual threads](https://docs.spring.io/spring-boot/reference/features/spring-application.html#features.spring-application.virtual-threads)
