---
title: "Java memory model explained: happens-before, volatile and safe publication"
description: "Java memory model explained: happens-before, volatile, final fields and safe publication, with runnable visibility and reordering demos on Java 21."
---

# Java memory model explained: happens-before, volatile and safe publication

> [!TIP]
> **In one minute**
>
> - When one thread changes a field, another thread may never see the change unless something orders the two. The demo loop here spins forever.
> - The Java memory model calls that ordering "happens-before". `volatile`, locks, `Thread.start` and `join`, and concurrent collections all create it.
> - `volatile` makes a write visible but does not make `count++` safe; use `AtomicLong`, `LongAdder` or a lock for that.
> - So to share an object between threads, make it immutable with final fields (and do not let `this` escape the constructor), or hand it over through a volatile field, a lock or a concurrent collection.

When one thread writes a field and another reads it, what is the reader guaranteed to see? Not "the latest value". Compilers reorder and cache, CPUs buffer stores, and the Java Memory Model (JMM, chapter 17 of the JLS) permits all of it unless the program establishes an ordering. The JMM is the contract that tells you which orderings you can rely on, and the tool it gives you is **happens-before**.

## Happens-before

If action A happens-before action B, then A's effects are visible to B and A appears ordered before B. If two accesses to the same variable, at least one of them a write, are not ordered by happens-before, the program has a **data race** and the read may see an older value, or values in a surprising order.

The edges you will use most (JLS 17.4.5):

| Edge | Meaning |
|------|---------|
| Program order | Within one thread, each action happens-before the next. |
| Monitor | Unlocking a monitor happens-before every later lock of the same monitor. |
| Volatile | A write to a volatile field happens-before every later read of that field. |
| Thread start | `t.start()` happens-before every action in `t`. |
| Thread join | Every action in `t` happens-before another thread returns from `t.join()`. |
| Transitivity | A before B and B before C gives A before C. |

`java.util.concurrent` adds its own documented edges: putting an object into a concurrent collection happens-before taking it out, submitting a task happens-before it runs, and a `Future`'s computation happens-before `get()` returns.

Transitivity is what makes the common hand-off pattern work: plain writes before a volatile write become visible to a thread that reads the volatile and sees that value.

```mermaid
sequenceDiagram
    participant W as Writer thread
    participant M as Memory
    participant R as Reader thread
    W->>M: config = load()   (plain write)
    W->>M: ready = true      (volatile write)
    Note over W,R: volatile write happens-before the read that sees it
    R->>M: if (ready)        (volatile read sees true)
    R->>M: use(config)       (plain read, guaranteed to see the loaded config)
```

The JLS also promises that a program with no data races behaves as if it were sequentially consistent: you can reason about it as some interleaving of the threads' actions. Races are what take that guarantee away.

## Visibility: the loop that never ends

[`VisibilityBug.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/04-memory-model) runs two workers that spin until a flag is cleared. One flag is plain, the other volatile. Main clears both after a second:

```text
main: clearing both flags
  volatile worker saw the write after 1280401965 spins
volatile worker still running after 2 s: false
plain worker still running after 2 s:    true
```

The plain worker never stopped in any of several runs. Nothing orders main's write before the worker's reads, so after compiling the loop the JIT may read `plainRunning` once and spin on the cached value, which is a legal optimisation of racy code. With `-Xint` both workers stopped, because the interpreter happens to re-read the field. Neither behaviour is guaranteed for the plain field; only the volatile one is.

## Reordering: both threads see zero

[`StoreBuffering.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/04-memory-model) runs the classic litmus test many times:

```text
thread A: x = 1; r1 = y;        thread B: y = 1; r2 = x;
```

In any single interleaving at least one thread runs its write before the other's read, so `r1 == 0 && r2 == 0` looks impossible. It is not:

```text
plain fields:    both reads saw 0 in 36405 of 200000 rounds
volatile fields: both reads saw 0 in 0 of 200000 rounds
```

On x86 each core's store waits in a store buffer while its next load reads the old value from cache. The compiler may also reorder the two plain statements. With volatile fields the JMM forbids the outcome, and HotSpot emits the fences needed to enforce that. For serious testing of this kind, use [jcstress](https://github.com/openjdk/jcstress).

## What volatile does and does not do

- **Does:** every read sees the most recent write in the synchronisation order; writes before a volatile write are visible after a volatile read that sees it; volatile `long` and `double` reads and writes are atomic.
- **Does not:** make compound actions atomic. `count++` on a volatile is still read, add, write, and two threads can interleave between those steps. Chapter 5 shows the lost updates.

## Final fields and safe publication

Final fields get a special guarantee (JLS 17.5): if an object is constructed without letting `this` escape from its constructor, any thread that obtains a reference to it sees the final fields' constructed values, and objects reached through them as they were at the end of the constructor, even if the reference itself was passed through a data race. This is what makes properly constructed immutable objects safe to share.

An object with non-final fields needs **safe publication**: the write of the reference must happen-before the read that obtains it. Ways to get that:

- initialise it in a static initialiser (class initialisation is synchronised by the JVM);
- store the reference in a volatile field or an `AtomicReference`;
- store it in a field guarded by a lock that readers also take;
- pass it through a concurrent collection, executor or `Future`.

```mermaid
flowchart TD
    q{"Is the object shared<br/>between threads?"} -->|no| ok1["No extra care needed"]
    q -->|yes| imm{"All fields final and<br/>no 'this' escape?"}
    imm -->|yes| ok2["Safe even if the reference<br/>is published racily"]
    imm -->|no| pub["Publish safely:<br/>volatile / AtomicReference,<br/>lock, static init,<br/>concurrent collection or executor"]
```

Double-checked locking is the classic case. Without `volatile` on the instance field, another thread can see a non-null reference to an object whose fields it does not yet see initialised. With `volatile` (JDK 5 and later) the pattern is correct; a holder class with a static field is usually simpler.

## Common misconceptions

- **"Threads eventually see writes."** The JMM has no "eventually" for racy reads. The visibility demo spins forever.
- **"volatile makes `count++` thread-safe."** It makes it visible, not atomic. Use `AtomicLong`, `LongAdder` or a lock.
- **"`synchronized` only matters for writers."** A reader that does not take the same lock has no happens-before edge to the writer and may see stale or partially updated state.
- **"x86 is strongly ordered, so I can skip this."** x86 still reorders a store with a later load (the demo above), and the JIT reorders independently of the CPU. Code that is correct by the JMM is correct on every platform.
- **"Reading a 64-bit `long` is always atomic."** For non-volatile `long` and `double` the JLS (17.7) allows a read to see half of one write and half of another. 64-bit HotSpot does not split them in practice, but the language does not promise it.

## Check yourself

**1. Thread A writes `data = 42` and then a volatile `ready = true`. Thread B reads `ready == true` and then `data`. What must B see, and why?**

<details markdown="1">
<summary>Answer</summary>

42. Program order puts the write of `data` before the volatile write in A; the volatile write happens-before B's read that sees `true`; program order puts that read before B's read of `data`. Transitivity orders the write of 42 before B's read.

</details>

**2. Why is the `VisibilityBug` result with `-Xint` not evidence that the plain version is correct?**

<details markdown="1">
<summary>Answer</summary>

The program has a data race, so the JMM permits both outcomes. The interpreter happens to re-read the field; a different JIT decision, platform or JDK version can produce the infinite loop. Correctness has to come from happens-before, not from observed behaviour.

</details>

**3. An immutable `Money` class has only final fields and does not leak `this` from its constructor. Is it safe to publish through a plain non-volatile field?**

<details markdown="1">
<summary>Answer</summary>

The `Money` object itself is safe: final field semantics guarantee readers see its fields as constructed. A reader may still see the old reference (or null) in the plain field, so whether the reader sees the newest `Money` is a separate visibility question.

</details>

**4. Name three ways to publish a mutable object safely.**

<details markdown="1">
<summary>Answer</summary>

Any three of: a static initialiser; a volatile field or `AtomicReference`; a field read and written under the same lock; handing it over through a concurrent collection, `BlockingQueue`, executor submission or `CompletableFuture`.

</details>

## References

- [The Java Language Specification, Java SE 21, chapter 17: Threads and Locks](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html) (17.4 memory model, 17.5 final fields, 17.7 non-atomic `long` and `double`)
- [`java.util.concurrent` package summary: Memory Consistency Properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/package-summary.html)
- [JSR-133 (Java Memory Model) FAQ, Jeremy Manson and Brian Goetz](https://www.cs.umd.edu/~pugh/java/memoryModel/jsr-133-faq.html)
- [jcstress: the Java Concurrency Stress tests (OpenJDK)](https://github.com/openjdk/jcstress)
