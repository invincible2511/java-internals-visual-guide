---
title: "Thread dumps and deadlock diagnosis in Java: Thread.State, jcmd Thread.print, jstack, ThreadMXBean.findDeadlockedThreads and virtual threads"
description: "How to read a Java thread dump: what each Thread.State looks like, how jcmd Thread.print and jstack take a dump at a safepoint, the locked and waiting to lock lines, how ThreadMXBean finds deadlocks, and how jcmd Thread.dump_to_file shows virtual threads."
---

# Thread dumps and deadlock diagnosis in Java: Thread.State, jcmd Thread.print, jstack, ThreadMXBean.findDeadlockedThreads and virtual threads

> [!TIP]
> **In one minute**
>
> - A thread dump is a snapshot of what every thread is doing and which locks it holds or wants. Take one with `jcmd <pid> Thread.print`.
> - `RUNNABLE` does not mean busy: a thread waiting on a socket is `RUNNABLE` too. Only waiting for `synchronized` shows as `BLOCKED`.
> - A deadlock is a cycle of threads, each waiting for a lock another one holds. The process does not crash or log anything; it just hangs.
> - So when a service hangs, take three dumps a few seconds apart. In JDK 21, use `jcmd <pid> Thread.dump_to_file` to see virtual threads too.

A thread dump is a snapshot of what every thread in a JVM is doing and which locks it holds or wants. It is the first tool to reach for when a service hangs, stops responding or burns CPU. This chapter covers the thread states and how each looks in a dump, how a dump is taken, how to read the lock lines, how the JVM finds a deadlock, and how virtual threads appear. The program builds a deadlock and reads it through `ThreadMXBean`. The output shown is from that program.

## Thread states

`Thread.getState()` returns one of six values of `Thread.State`. They describe the JVM's view of the thread, not the operating system's.

| State | Meaning | What it looks like in a dump |
|---|---|---|
| `NEW` | Created, `start()` not called | Not in a dump, there is no native thread yet |
| `RUNNABLE` | Running, or ready to run, or blocked in native code such as a socket read | `java.lang.Thread.State: RUNNABLE`, often with a native frame at the top |
| `BLOCKED` | Waiting to enter a `synchronized` block or method | `waiting to lock <0x...>` and `State: BLOCKED (on object monitor)` |
| `WAITING` | Waiting with no timeout: `Object.wait()`, `Thread.join()`, `LockSupport.park()` | `State: WAITING (on object monitor)` or `WAITING (parking)` |
| `TIMED_WAITING` | The same with a timeout: `sleep`, `wait(ms)`, `parkNanos` | `State: TIMED_WAITING (sleeping)` or `(parking)` |
| `TERMINATED` | `run()` has finished | Not in a dump |

Two details cause most misreadings. A thread reading from a socket is `RUNNABLE`, because the JVM does not know the call is waiting for the network, so a dump full of `RUNNABLE` threads is not necessarily a busy server. And a thread waiting for a `ReentrantLock` is `WAITING (parking)`, not `BLOCKED`, because only monitors (`synchronized`) produce `BLOCKED`.

## How a dump is taken

```mermaid
flowchart TB
    A["jcmd PID Thread.print or jstack PID"] --> B["Attach to the JVM, send the command"]
    B --> C["VM operation requested at a safepoint"]
    C --> D["All Java threads stop at a safepoint"]
    D --> E["JVM walks every thread stack and lock"]
    E --> F["Threads resume, text is returned"]
```

`jcmd <pid> Thread.print` and `jstack <pid>` both ask the target JVM to run a VM operation that needs a safepoint (see chapter 15). The JVM stops all Java threads at a safepoint, walks their stacks and the monitors they own, then lets them run again. Two consequences follow:

- The dump is consistent: every thread is shown at the same moment. It also costs a pause, short for a small thread count and longer for thousands of threads with deep stacks.
- A thread that takes a long time to reach a safepoint delays the dump. The same causes as in chapter 15 apply.

`jcmd <pid> Thread.print -l` adds lists of owned `java.util.concurrent` synchronizers. On Unix, `kill -3 <pid>` (SIGQUIT) prints a dump to the JVM's standard output without attaching. `jstack` sends the same command, and the JDK documentation recommends `jcmd`. A dump ends with a "Found one Java-level deadlock" section when the JVM finds one.

## Reading the lock lines

A blocked thread in a dump looks like this (abbreviated, addresses vary):

```text
"worker-a" #21 daemon prio=5 os_prio=0 tid=0x... nid=0x... waiting for monitor entry
   java.lang.Thread.State: BLOCKED (on object monitor)
        at DeadlockDiagnosis.lambda$start$0(DeadlockDiagnosis.java:64)
        - waiting to lock <0x000000071234a0b0> (a java.lang.Object)
        - locked <0x000000071234a090> (a java.lang.Object)
```

The lines under each frame describe monitors in that frame:

- `locked <addr> (a Class)` means this thread owns that monitor, acquired in this frame.
- `waiting to lock <addr>` means the thread wants a monitor and has not got it. Search the dump for the same address with `locked` to find the owner.
- `waiting on <addr>` (not `to lock`) means the thread called `Object.wait()` and released that monitor. It is `WAITING`, not `BLOCKED`.
- `parking to wait for <addr> (a java.util.concurrent...)` is `LockSupport.park` on a lock, latch or queue. With `Thread.print -l` the owner of a `ReentrantLock` appears under "Locked ownable synchronizers".

A deadlock is a cycle: thread A waits for a lock that B owns, and B waits for one that A owns. Follow `waiting to lock` to the owner, then to what the owner waits for, until you return to the start.

## Finding the cycle programmatically

```mermaid
flowchart TB
    A["worker-a owns LEFT"] -->|"waits for RIGHT"| B["worker-b owns RIGHT"]
    B -->|"waits for LEFT"| A
```

`ThreadMXBean.findDeadlockedThreads()` returns the ids of threads deadlocked on monitors or ownable synchronizers, or `null` if there are none. `findMonitorDeadlockedThreads()` covers monitors only. The JVM follows each blocked thread to the owner of the lock it wants and reports threads that form a cycle. `getThreadInfo(ids, true, true)` then returns a `ThreadInfo` for each, with these fields:

| `ThreadInfo` method | What it gives |
|---|---|
| `getThreadState()` | The `Thread.State` |
| `getLockName()` | The object the thread waits for, as `class@hash` |
| `getLockOwnerName()` / `getLockOwnerId()` | The thread that owns that object |
| `getLockedMonitors()` | Monitors held, each with the stack depth where it was taken |
| `getLockedSynchronizers()` | Held ownable synchronizers such as `ReentrantLock` |
| `getStackTrace()` | The stack, limited by the max depth you ask for |

`ThreadMXBean` can be called from inside the application, for example from a watchdog thread that logs a dump on a deadlock, or remotely over JMX. It detects only lock cycles. A lost wakeup, or a thread stuck in a database call, is not a deadlock in this sense, and only the dump shows it.

## Virtual threads in dumps

`jcmd <pid> Thread.print` and `jstack` list platform threads only. A server can have a million virtual threads, so they are not included. The JDK 21 way to see them is:

```bash
jcmd <pid> Thread.dump_to_file /tmp/threads.txt
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

The output is plain text by default, or JSON with `-format=json`. It lists platform threads and virtual threads, grouped by thread container (for example an executor created with `Executors.newVirtualThreadPerTaskExecutor()`), so a hung request can be traced to its virtual thread. A virtual thread blocked in a `synchronized` block or native call pins its carrier in JDK 21 (chapter 6), which shows in the dump and with `-Djdk.tracePinnedThreads`. `Thread.State` for virtual threads uses the same values.

The deadlock detection of `ThreadMXBean` covers platform threads only in JDK 21. For virtual threads, use a dump.

## The example

[`DeadlockDiagnosis.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/19-thread-dumps) starts two daemon threads. Each locks one monitor, waits on a `CountDownLatch` until the other holds its own, and then asks for the second. The latch makes the deadlock certain instead of a race. Daemon threads let the JVM exit while they are stuck. The main thread polls `findDeadlockedThreads()` and prints the result. It runs with no flags:

```text
deadlocked threads: 2
worker-a state=BLOCKED
  waiting to lock java.lang.Object
  owned by worker-b
  holds java.lang.Object (frame depth 0)
worker-b state=BLOCKED
  waiting to lock java.lang.Object
  owned by worker-a
  holds java.lang.Object (frame depth 0)
cycle: worker-a -> worker-b -> worker-a
states match dump: true
main thread state: RUNNABLE
```

It finishes in about a second. The hash after the class name is removed because it changes every run. To see the dump form, add a long sleep at the end of `main`, run it, and call `jcmd <pid> Thread.print` from another terminal: the two `BLOCKED` stacks and the "Found one Java-level deadlock" section match the lines above.

## What varies by machine

- Thread ids, addresses, `tid` and `nid` values and the names of JVM internal threads differ on every run and between JDK builds.
- The set of internal threads (GC workers, compiler threads, Signal Dispatcher) depends on the JDK, GC and CPU count.
- `jcmd` and `jstack` need to attach to the process, which requires the same OS user and may be restricted in containers.

## Common misconceptions

- **"A deadlocked JVM crashes or logs an error."** It does nothing. The threads wait forever and the process stays up.
- **"`RUNNABLE` means using CPU."** Threads blocked in socket or file reads are `RUNNABLE`.
- **"Waiting for a `ReentrantLock` shows as `BLOCKED`."** It shows as `WAITING (parking)`. Only monitor entry is `BLOCKED`.
- **"A thread dump is free."** It stops all Java threads at a safepoint.
- **"One dump is enough."** A single dump shows one moment. Take three a few seconds apart to tell stuck threads from busy ones.
- **"`jstack` lists virtual threads."** In JDK 21 use `jcmd <pid> Thread.dump_to_file`.

## Check yourself

**1. Which `Thread.State` does a thread have while waiting to enter a `synchronized` block?**

<details markdown="1">
<summary>Answer</summary>

`BLOCKED`. The dump shows `waiting to lock <address>` and `BLOCKED (on object monitor)`.

</details>

**2. Why does `jcmd Thread.print` pause the application?**

<details markdown="1">
<summary>Answer</summary>

It runs a VM operation at a safepoint, so all Java threads are stopped while the JVM walks their stacks and locks.

</details>

**3. How do you find who owns the lock a thread is waiting for in a dump?**

<details markdown="1">
<summary>Answer</summary>

Take the address from `waiting to lock <address>` and search for the same address in a `locked <address>` line. That thread is the owner.

</details>

**4. What does `findDeadlockedThreads()` return when no thread is deadlocked, and what does it miss?**

<details markdown="1">
<summary>Answer</summary>

It returns `null`. It only finds cycles of monitor or ownable synchronizer waits. Threads stuck on other things, such as an `Object.wait()` that is never notified or a hung network call, are not reported.

</details>

**5. How do you get virtual threads into a dump in JDK 21?**

<details markdown="1">
<summary>Answer</summary>

Use `jcmd <pid> Thread.dump_to_file <file>`, optionally with `-format=json`. `Thread.print` and `jstack` list platform threads only.

</details>

## References

- [`Thread.State` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.State.html)
- [`ThreadMXBean` API, JDK 21 (`findDeadlockedThreads`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadMXBean.html)
- [`ThreadInfo` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/ThreadInfo.html)
- [`java.lang.management` package, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.management/java/lang/management/package-summary.html)
- [`jcmd` command, JDK 21 (`Thread.print`, `Thread.dump_to_file`)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jcmd.html)
- [`jstack` command, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jstack.html)
- [JEP 444: Virtual Threads (observability)](https://openjdk.org/jeps/444)
- [`ThreadImpl.java` (`ThreadMXBean` implementation) source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.management/share/classes/sun/management/ThreadImpl.java)
- [`HotSpotDiagnosticMXBean.java` (`dumpThreads`) source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/jdk.management/share/classes/com/sun/management/HotSpotDiagnosticMXBean.java)

Next: [chapter 20](20-nio-selectors.md) covers non-blocking I/O with NIO selectors and how virtual threads park on blocking socket calls.
