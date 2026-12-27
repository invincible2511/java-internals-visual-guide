---
title: "How synchronized and locks work in Java: monitors, ReentrantLock and contention"
description: "How synchronized works in Java: monitors, monitorenter bytecode, ReentrantLock, atomics and LongAdder, contention and deadlock detection, with runnable demos."
---

# How synchronized and locks work in Java: monitors, ReentrantLock and contention

> [!TIP]
> **In one minute**
>
> - `synchronized` and locks let one thread at a time run a piece of code, and show its changes to the next thread that takes the lock.
> - A lock that no other thread wants at that moment is cheap. Locks get slow when many threads want the same one and have to queue.
> - `ReentrantLock` adds timeouts and interruptible waits. `AtomicLong` and `LongAdder` update a counter safely without any lock.
> - So keep locked code short and free of I/O, and when a thread needs two locks, take them in the same order everywhere to avoid deadlock.

Chapter 4 showed that threads need happens-before edges to see each other's writes. Locks provide those edges and also **mutual exclusion**: only one thread at a time runs the guarded code, so a read-modify-write sequence cannot be interleaved. This chapter covers the built-in monitor behind `synchronized`, the `java.util.concurrent.locks` alternatives, and what contention looks like.

## Monitors and `synchronized`

Every Java object has an associated monitor (JLS 17.1). `synchronized (obj) { ... }` acquires `obj`'s monitor, runs the block, and releases it, including when an exception escapes. A `synchronized` instance method locks `this`; a static one locks the `Class` object.

In bytecode, a `synchronized` block becomes `monitorenter` and `monitorexit` instructions, plus an exception-table entry that runs `monitorexit` if the block throws. A `synchronized` method has no such instructions; the `ACC_SYNCHRONIZED` flag on the method tells the JVM to lock on entry and unlock on exit.

Monitors are **reentrant**: a thread that already holds a monitor can enter it again, and the JVM counts the entries. Monitors also provide `wait()`, `notify()` and `notifyAll()`, which may only be called while holding that monitor.

```mermaid
stateDiagram-v2
    [*] --> RUNNABLE
    RUNNABLE --> BLOCKED: synchronized(obj), monitor held by another thread
    BLOCKED --> RUNNABLE: monitor acquired
    RUNNABLE --> WAITING: obj.wait() releases the monitor
    WAITING --> BLOCKED: notify() or notifyAll(), must re-acquire
    RUNNABLE --> WAITING: lock.lock() on a held ReentrantLock (parks)
    WAITING --> RUNNABLE: unparked and lock acquired
```

The thread states are what `jstack` and thread dumps report. A thread waiting for a `synchronized` monitor is `BLOCKED`; a thread waiting for a `ReentrantLock` is parked and shows as `WAITING` (or `TIMED_WAITING`).

### How HotSpot implements it (simplified)

HotSpot does not create an operating-system mutex per object. Uncontended locking takes a fast path that records the lock in the object's mark word (chapter 2) using atomic compare-and-swap instructions. When threads actually contend, or a thread calls `wait()`, the lock is **inflated** to a full monitor structure that has queues of blocked and waiting threads and can park them in the OS. Biased locking, an older optimisation for locks only ever used by one thread, was disabled by default and deprecated in JDK 15 (JEP 374) and has since been removed. The fast-path details have changed in recent releases; the uncontended-is-cheap, contended-is-expensive shape has not.

## The lost update, fixed five ways

[`Counters.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/05-locks) has four threads each increment a shared counter a million times:

```text
4 threads x 1,000,000 increments, expected 4,000,000

Plain           3,800,883  lost     199,117     47 ms
VolatileOnly    2,396,129  lost   1,603,871    215 ms
Synchronized    4,000,000  lost           0    431 ms
Locked          4,000,000  lost           0    250 ms
Atomic          4,000,000  lost           0    188 ms
Adder           4,000,000  lost           0     45 ms
```

- **Plain** and **VolatileOnly** lose updates because `count++` is three steps. `volatile` makes each step visible but does not make the sequence atomic.
- **Synchronized** and **Locked** (`ReentrantLock`) serialise the increments.
- **Atomic** (`AtomicLong.incrementAndGet`) uses a hardware compare-and-swap loop instead of a lock.
- **Adder** (`LongAdder`) spreads contended updates across several cells and sums them on read, which is why it scales best for counters that are written far more often than read.

The timings are illustrative, from one run on one machine, and not a benchmark; the ranking between `synchronized` and `ReentrantLock` in particular varies with JDK version and hardware.

## `ReentrantLock` and friends

`ReentrantLock` gives the same mutual exclusion and memory effects as a monitor (documented on the `Lock` interface) and adds:

- `tryLock()` and `tryLock(timeout)` to give up instead of waiting forever;
- `lockInterruptibly()` so a waiting thread can be interrupted;
- an optional fairness policy (`new ReentrantLock(true)`), which reduces throughput;
- several `Condition` objects per lock, instead of one wait set per monitor.

The price is that unlocking is your job. Always:

```java
lock.lock();
try {
    // guarded code
} finally {
    lock.unlock();
}
```

`ReadWriteLock` allows many readers or one writer. `StampedLock` adds optimistic reads that do not block writers. Both help only when reads dominate and the critical sections are not tiny.

## Contention and deadlock

A lock that is rarely contended costs little. A hot lock turns parallel threads into a queue, and every handover involves parking and waking threads. The fixes are usually structural: hold the lock for less time (no I/O inside it), split one lock into several, or avoid shared mutable state with atomics, `LongAdder`, or thread confinement.

Deadlock happens when threads hold locks while waiting for each other's. [`DeadlockDetection.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/05-locks) takes two monitors in opposite order and asks the JVM to find the cycle:

```mermaid
flowchart LR
    A["worker-a"] -- holds --> L["LEFT monitor"]
    B["worker-b"] -- holds --> R["RIGHT monitor"]
    A -. waits for .-> R
    B -. waits for .-> L
```

```text
worker-a is BLOCKED, waiting for java.lang.Object@6e2c634b held by worker-b
worker-b is BLOCKED, waiting for java.lang.Object@4783da3f held by worker-a
```

`ThreadMXBean.findDeadlockedThreads()` covers both monitors and `java.util.concurrent` locks; `jstack` prints the same cycle. The standard prevention is a global lock order: every thread that needs both locks takes them in the same order.

## Common misconceptions

- **"`synchronized` is slow."** Uncontended monitor acquisition is cheap. Contention is slow, whichever lock you use.
- **"`ReentrantLock` is always faster than `synchronized`."** It offers more features, not guaranteed speed. Choose it for `tryLock`, interruptibility, timeouts or multiple conditions.
- **"`synchronized` on a method protects the data."** It protects the data only if every access to that data synchronises on the same object. A second unsynchronised getter or a different lock object breaks it.
- **"`wait()` should be called in an `if`."** Use a `while` loop that re-checks the condition: waits can wake spuriously, and another thread may have changed the state before this one re-acquires the monitor.
- **"Atomics replace locks."** An atomic makes one variable's update atomic. An invariant that spans two variables still needs a lock (or a single atomic over an immutable object holding both).

## Check yourself

**1. `VolatileOnly` declares its counter `volatile`. Why does it still lose updates?**

<details markdown="1">
<summary>Answer</summary>

`count++` is a read, an add and a write. `volatile` makes each read and write visible to other threads, but nothing stops two threads from both reading the same value before either writes, so one increment overwrites the other. Atomicity needs a lock or an atomic read-modify-write such as `AtomicLong.incrementAndGet`.

</details>

**2. What does a `synchronized` block compile to?**

<details markdown="1">
<summary>Answer</summary>

`monitorenter` before the block, `monitorexit` on the normal exit path, and an exception-table entry that also runs `monitorexit` and rethrows if the block throws. A `synchronized` method instead carries the `ACC_SYNCHRONIZED` flag.

</details>

**3. A thread dump shows many threads `WAITING (parking)` in `ReentrantLock.lock`. What does that tell you?**

<details markdown="1">
<summary>Answer</summary>

They are queued for a `ReentrantLock` held by another thread. Find the owner (thread dumps list "Locked ownable synchronizers") and see what it is doing while holding it.

</details>

**4. When is `LongAdder` a better choice than `AtomicLong`?**

<details markdown="1">
<summary>Answer</summary>

When many threads update the value often and it is read rarely, such as statistics counters. `LongAdder` reduces contention by striping updates; reading requires summing the cells and is not an atomic snapshot. For sequence numbers or compare-and-set logic, use `AtomicLong`.

</details>

## References

- [The Java Language Specification, Java SE 21, section 17.1: Synchronization](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.1)
- [JVM Specification, Java SE 21, section 3.14: Synchronization](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-3.html#jvms-3.14)
- [`java.util.concurrent.locks.Lock` API documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/Lock.html)
- [`java.util.concurrent.atomic.LongAdder` API documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/LongAdder.html)
- [JEP 374: Deprecate and Disable Biased Locking](https://openjdk.org/jeps/374)
- [`java.lang.management.ThreadMXBean.findDeadlockedThreads`](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadMXBean.html#findDeadlockedThreads())
