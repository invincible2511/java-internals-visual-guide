---
title: "How ExecutorService and CompletableFuture work: threads, stages and errors"
description: "How ExecutorService and CompletableFuture work in Java: ThreadPoolExecutor task flow, which thread runs each stage, async vs non-async, and lost exceptions."
---

# How ExecutorService and CompletableFuture work: threads, stages and errors

> [!TIP]
> **In one minute**
>
> - An `ExecutorService` decides which thread runs a task; a `CompletableFuture` chains steps that run when earlier work finishes.
> - `newFixedThreadPool` queues work without limit, so under overload it grows memory and latency instead of refusing tasks.
> - A task passed to `submit()` keeps its exception inside the `Future`. If nobody calls `get()`, the failure vanishes without a log line.
> - `thenApply` runs on the thread that finished the previous step, or on yours, so pass an executor to an `...Async` method when the thread matters.

An `ExecutorService` decides which thread runs a task and when. A `CompletableFuture` chains work that runs after other work finishes. Most bugs with them come from one of two questions having a surprising answer: which thread runs this code, and where did the exception go?

## ThreadPoolExecutor: how a task is placed

`Executors.newFixedThreadPool` and friends are factory methods over `ThreadPoolExecutor`. Its documented rules for a new task are:

```mermaid
flowchart TD
    t(["execute(task)"]) --> a{"fewer than corePoolSize<br/>threads running?"}
    a -->|yes| new1["start a new thread<br/>with this task"]
    a -->|no| b{"queue accepts it?"}
    b -->|yes| q["task waits in the queue"]
    b -->|no| c{"fewer than<br/>maximumPoolSize threads?"}
    c -->|yes| new2["start a new thread"]
    c -->|no| rej["reject: RejectedExecutionHandler<br/>(default throws)"]
```

Consequences worth knowing:

- `newFixedThreadPool(n)` uses an unbounded `LinkedBlockingQueue`. The queue always accepts, so the pool never grows past `n` and a backlog grows in memory without limit.
- `newCachedThreadPool()` uses a `SynchronousQueue` that holds nothing, so every task that finds no idle thread creates a new one, without limit.
- A pool you create should be shut down. `shutdown()` stops accepting tasks and lets queued ones finish; `shutdownNow()` interrupts running tasks and returns the queued ones. Since JDK 19 `ExecutorService` is `AutoCloseable`, and `close()` waits for submitted tasks to finish, so try-with-resources works.

## Where exceptions go

[`LostExceptions.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/07-executors) throws from a task submitted two ways:

```text
Exception in thread "pool-1-thread-1" java.lang.IllegalStateException: from execute()
	at LostExceptions.lambda$main$0(LostExceptions.java:22)
	...
--- above: execute() printed the exception via the uncaught handler
--- submit(): nothing printed yet, future.isDone() = true
--- only get() reveals it: java.lang.IllegalStateException: from submit()
```

`execute()` lets the exception kill the worker thread (the pool replaces it), and the default uncaught exception handler prints it. `submit()` wraps the task in a `FutureTask`, which catches the exception and stores it in the `Future`. If nobody calls `get()`, the failure is silent. This is the most common reason a scheduled job "just stopped" with nothing in the logs.

## CompletableFuture: which thread runs a stage

A `CompletableFuture` is a value that will be completed later, plus a list of dependent stages to run when it is. The rules for the thread that runs a dependent stage come from the `CompletionStage` and `CompletableFuture` documentation:

- `supplyAsync(fn, executor)` runs `fn` on `executor`. Without an executor it uses `ForkJoinPool.commonPool()` (or a new thread per task if the common pool's parallelism is below two).
- A **non-async** stage (`thenApply`, `thenAccept`, `thenCombine`, ...) runs on the thread that completes the previous stage. If the previous stage is already complete when you add it, it runs immediately on the calling thread.
- An **async** stage (`thenApplyAsync`, ...) is submitted to the given executor, or the default async executor if none is given.

```mermaid
sequenceDiagram
    participant Main as main
    participant IO as io-1 (pool thread)
    participant CP as commonPool worker
    Main->>IO: supplyAsync(load, io)
    Main->>Main: .thenApply(parse)   (registers stage, returns)
    IO->>IO: load() completes the future
    IO->>IO: parse() runs here: non-async stage, completing thread
    IO->>CP: .thenApplyAsync(enrich) submitted to commonPool
    CP->>CP: enrich()
```

[`WhoRunsWhat.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/07-executors) prints the thread for each stage:

```text
1. Stage added before the source completes
  supplyAsync                    on io-1
  thenApply                      on io-1

2. Stage added after the source completed
  supplyAsync                    on io-2
  thenApply                      on main

3. Async stages
  supplyAsync                    on io-1
  thenApplyAsync (no executor)   on ForkJoinPool.commonPool-worker-1
  thenApplyAsync (io)            on io-2

4. Failure skips thenApply and reaches the handler
  recovered from java.util.concurrent.CompletionException: java.lang.IllegalStateException: boom
```

Case 2 is why a non-async stage that does blocking work can end up running on a request thread, and case 1 is why it can end up running on an I/O pool thread that was meant to do something else. If you care which pool runs a stage, use the `...Async(fn, executor)` form.

Case 4 shows failure propagation: a failed stage skips the normal-path stages after it and completes them exceptionally, until a handler (`exceptionally`, `handle`, `whenComplete`) sees it. The handler receives the original exception wrapped in a `CompletionException`. `join()` throws that unchecked `CompletionException`; `get()` throws a checked `ExecutionException`.

Other behaviour that surprises people:

- `cancel(true)` completes the future with a `CancellationException` but does not interrupt the code computing it. The `CompletableFuture` documentation says the flag has no effect because interrupts are not used to control processing.
- `orTimeout` and `completeOnTimeout` (JDK 9) bound how long a stage waits, but the underlying work keeps running.
- With virtual threads (chapter 6), simple blocking code on `newVirtualThreadPerTaskExecutor()` is often clearer than a long `CompletableFuture` chain. Structured concurrency, which targets the fan-out case, is a preview API in JDK 21 (JEP 453).

## Common misconceptions

- **"`thenApply` runs asynchronously."** It runs on the completing thread or the caller. Only the `...Async` variants hand the work to an executor.
- **"Exceptions in pool tasks are always logged."** Only for `execute()`. Tasks passed to `submit()` keep their exception in the `Future`.
- **"A fixed thread pool protects me from overload."** Its queue is unbounded, so overload becomes memory growth and latency. Use a bounded queue and a rejection policy when back-pressure matters.
- **"`cancel(true)` stops the work."** For `CompletableFuture` it does not interrupt anything.
- **"The common pool is a good default for blocking calls."** It is sized for CPU-bound work and shared by the whole JVM, including parallel streams. Blocking it starves everyone else; pass your own executor.

## Check yourself

**1. A `ThreadPoolExecutor` has core size 4, maximum size 16 and an unbounded queue. How many threads will it ever run?**

<details markdown="1">
<summary>Answer</summary>

Four. New threads beyond the core size are created only when the queue rejects a task, and an unbounded queue never does.

</details>

**2. `future.thenApply(this::render)` is called on a `CompletableFuture` that is already complete. Which thread runs `render`?**

<details markdown="1">
<summary>Answer</summary>

The calling thread, immediately, before `thenApply` returns.

</details>

**3. A periodic task submitted with `submit()` throws once and is never seen again in the logs. Why?**

<details markdown="1">
<summary>Answer</summary>

The exception was captured in the returned `Future`, which nobody inspected. (For `ScheduledExecutorService`, an exception also suppresses all later runs of a periodic task.) Catch and log inside the task, or check the future.

</details>

**4. What type does an `exceptionally` handler receive when a `supplyAsync` task throws `IllegalStateException`?**

<details markdown="1">
<summary>Answer</summary>

Usually a `CompletionException` whose cause is the `IllegalStateException`, as in the demo. Handlers should unwrap the cause rather than test the outer type.

</details>

## References

- [`ThreadPoolExecutor` API documentation (queuing, core and maximum sizes)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html)
- [`ExecutorService` API documentation, including `close()`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html)
- [`CompletableFuture` API documentation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html)
- [`CompletionStage` API documentation (execution of dependent stages)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletionStage.html)
- [`ScheduledExecutorService.scheduleAtFixedRate`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ScheduledExecutorService.html)
- [JEP 453: Structured Concurrency (Preview)](https://openjdk.org/jeps/453)
