---
title: "Java Flight Recorder internals: thread-local buffers, chunks, why overhead is low, custom events and event streaming"
description: "How JFR records events into thread-local and global buffers and flushes them to chunks, why the overhead is low, the built-in default and profile settings, how to write a custom event with jdk.jfr.Event, and how to read it back with RecordingFile or RecordingStream."
---

# Java Flight Recorder internals: thread-local buffers, chunks, why overhead is low, custom events and event streaming

> [!TIP]
> **In one minute**
>
> - Java Flight Recorder (JFR) is the JVM's built-in black box: the JVM, the JDK and your own code record small typed events into a compact binary file.
> - Each thread writes events into its own buffer with no lock and no disk I/O, and short events under a threshold are skipped, so overhead stays low.
> - You can add your own events by extending `jdk.jfr.Event` and calling `commit()`, then read them from a file or stream them while the program runs.
> - So the `default` settings, aimed at about one percent overhead, are made for production. Measure, and avoid stack traces on very frequent events.

Earlier chapters used logging flags such as `-Xlog:gc` and `-Xlog:safepoint` to look inside the JVM. Those are text logs for one subsystem. Java Flight Recorder (JFR) is the JVM's built-in event recorder: the VM, the JDK libraries and your own code emit small typed events with a timestamp, a thread and optionally a stack trace, and JFR stores them in a compact binary file. It is open source and part of OpenJDK since JDK 11 ([JEP 328](https://openjdk.org/jeps/328)). This chapter explains how events get from a running thread into a file, why that is cheap enough to leave on in production, and how to define and read your own events. The program prints the output shown.

## What an event is

An event is a record with a type, a start time, an optional duration, the emitting thread, an optional stack trace and a fixed set of typed fields. Event types are described by metadata stored in the recording itself, so a reader needs no prior knowledge of them. Examples are `jdk.GarbageCollection`, `jdk.JavaMonitorEnter`, `jdk.ThreadSleep`, `jdk.ExecutionSample` and `jdk.FileRead`. Some events are written when something happens (a GC, a lock wait), and some are periodic, sampled by JFR at an interval (CPU load, the loaded class count).

## From a thread to a file

The key design choice is that a thread that emits an event does not take a lock and does not do I/O. Each thread owns a thread-local buffer, and an event is written into that buffer by plain stores.

```mermaid
flowchart TB
    A["Thread A: event written to its thread-local buffer"] --> D["Buffer full or periodic flush"]
    B["Thread B: event written to its thread-local buffer"] --> D
    D --> E["Buffer contents moved to a global buffer"]
    E --> F["Chunk written to disk (repository)"]
    F --> G["Recording: one or more chunks"]
```

- **Thread-local buffers.** Fixed-size buffers owned by one thread. Writing an event is a few stores and an index bump with no synchronization, because no other thread writes there.
- **Global buffers.** When a thread-local buffer is full, or at a periodic flush, its contents are moved to a set of global buffers, which are then written out by JFR's own thread. Moving a whole buffer is a bulk operation, so contention is on buffers and not on individual events.
- **Chunks.** The output is split into chunks. Each chunk is a self-contained section of the file with a header, the event data, a constant pool (stack traces, class names and strings are stored once and referenced by id) and the metadata for the event types. A new chunk starts when the size limit is reached or the recording rotates. Because every chunk carries its own metadata and constants, a reader can start at any chunk.
- **Repository.** While JFR runs it writes chunks to a temporary repository directory. Dumping a recording copies the chunks it needs into one `.jfr` file.

The buffer sizes and counts are tunable (`threadbuffersize`, `globalbuffersize`, `numglobalbuffers`, `maxchunksize` and `memorysize` among the `jdk.jfr` options). The defaults suit normal programs.

## Why the overhead is low

The default settings are designed for roughly one percent overhead. It comes from several choices, not one trick:

- Writing an event is lock free and thread local, as above. There is no system call on the hot path.
- Events carry a threshold. A duration event shorter than its threshold, such as a monitor wait under 20 ms in the default settings, is dropped before it is written, so frequent short things cost almost nothing.
- Disabled events are nearly free. An event class checks a per-type flag first, and the JIT compiler can often fold that check, so `commit()` on a disabled type does close to no work.
- Sampling, not tracing. Method profiles come from the `jdk.ExecutionSample` event, taken every 10 or 20 ms from a few threads at a time, and not by instrumenting every call.
- Data is binary and deduplicated through the constant pool, so each event is small, and file writes are done by a background thread.

The real number depends on the workload and on which events you enable, so measure before relying on it. Stack traces on high-rate events are the usual way to make JFR expensive.

## Built-in events and settings profiles

The JDK ships two settings files in `lib/jfr`. A recording starts from one of them:

| Profile | Intent |
| --- | --- |
| `default` | Low overhead, meant for continuous production use. |
| `profile` | More events and lower thresholds, with a bit more overhead, for a focused investigation. |

You choose one at startup or at run time, for example:

```text
java -XX:StartFlightRecording:filename=app.jfr,settings=profile,duration=60s -jar app.jar
jcmd <pid> JFR.start name=run1 settings=default
jcmd <pid> JFR.dump name=run1 filename=run1.jfr
jcmd <pid> JFR.stop name=run1
```

Each setting is per event type: `enabled`, `threshold`, `period` and `stackTrace`. You can override any of them on the command line, such as `jdk.FileRead#threshold=1ms`. The tool `jfr print --events jdk.GarbageCollection run1.jfr` prints events from a file, and `jfr summary` lists the events by count. JDK Mission Control is a graphical viewer.

## Custom events

An application event is a class that extends `jdk.jfr.Event`. Each non-static field becomes an event field, and annotations such as `@Name`, `@Label` and `@Category` describe it. The code sets the fields and calls `commit()`. Calling `begin()` first sets the start time so the event has a duration, and `commit()` records the end. When the event type is disabled, `commit()` writes nothing, and you can check `isEnabled()` first to skip any work to fill the fields.

```java
@Name("guide.OrderProcessed")
@Label("Order processed")
@Category("Guide")
static class OrderProcessed extends Event {
    @Label("Order id") long orderId;
    @Label("Customer") String customer;
    @Label("Items") int items;
}
```

The event type is registered the first time it is used while JFR is running. A custom event is enabled by default in a recording only if its class says so, and the example enables it by name with `recording.enable("guide.OrderProcessed")`.

## Reading a recording

`jdk.jfr.consumer.RecordingFile` opens a `.jfr` file and iterates over its events, and `RecordingFile.readAllEvents(path)` returns them as a list. Each `RecordedEvent` has typed getters (`getLong`, `getString`, `getInt`), plus `getStartTime`, `getDuration`, `getThread`, `getStackTrace` and `getEventType` for the metadata.

## Event streaming

Since JDK 14 ([JEP 349](https://openjdk.org/jeps/349)) a program can consume events while the recording runs, without a dump and without waiting for a file. `jdk.jfr.consumer.RecordingStream` is a recording whose events are delivered to handlers registered with `onEvent`. Streaming reads the same data after it is flushed to the repository, which by default happens about once a second, so a handler runs shortly after `commit()` and not at the same instant. `startAsync()` runs the stream on its own thread.

```mermaid
flowchart TB
    A["commit() in application thread"] --> B["Thread-local buffer, then global buffer"]
    B --> C["Chunk in repository"]
    C --> D["RecordingFile: read after the fact"]
    C --> E["RecordingStream: onEvent handlers, near real time"]
```

## The example

[`CustomEvents.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/17-flight-recorder) defines the event above, records two of them with an in-process `Recording`, dumps it to `target/jfr/orders.jfr`, reads the file back with `RecordingFile`, then uses a `RecordingStream` to receive one more event. The file is deleted at the end, and `target/` is ignored by git. The output is:

```text
1. recording started, event enabled: true
2. file written: true
3. events read back with RecordingFile:
   guide.OrderProcessed orderId=1001 customer=acme items=3 thread=main durationNonNegative=true
   guide.OrderProcessed orderId=1002 customer=globex items=7 thread=main durationNonNegative=true
4. streamed event received: initech/5
5. file deleted: true
```

The event type, field values and emitting thread come back exactly as they were committed. Timestamps are not printed because they change on every run. The stream part keeps emitting until the handler has run, since a stream only sees events committed after it started and delivers them with a small delay.

## What varies by machine

- Timestamps, durations, stack traces, thread ids and the set of built-in events and their values depend on the run, the JDK build and the platform.
- Overhead depends on the workload and the enabled events. Use `jfr summary` to see which events dominate a file.
- Some built-in events are platform specific, such as OS and native memory information.
- Settings files and their thresholds can differ slightly between JDK versions.

## Common misconceptions

- **"JFR is a commercial feature."** It has been in OpenJDK since JDK 11 and needs no unlock flag.
- **"Enabling JFR slows every operation."** Event writes are thread local and lock free, and events under their threshold are dropped. The cost is in what you enable, especially stack traces on frequent events.
- **"A custom event records itself."** The code must call `commit()`, and a recording must have the event type enabled.
- **"Streaming is instantaneous."** Events pass through the buffers and are flushed periodically, so handlers see them after a short delay.
- **"A `.jfr` file is a log."** It is a binary format of chunks with its own metadata, read with `jfr`, JMC or `RecordingFile`.

## Check yourself

**1. Why can a thread emit an event without taking a lock?**

<details markdown="1">
<summary>Answer</summary>

It writes into its own thread-local buffer, which no other thread writes to. Only when the buffer is full is its content moved in bulk to a global buffer.

</details>

**2. What is a chunk and why does each one repeat the metadata?**

<details markdown="1">
<summary>Answer</summary>

A chunk is a self-contained section of a recording with a header, events, a constant pool and event type metadata. Repeating the metadata lets a reader start at any chunk and handle chunks on their own.

</details>

**3. Name two reasons the default profile has low overhead.**

<details markdown="1">
<summary>Answer</summary>

Lock free thread-local writes, and thresholds that drop short events before they are written. Disabled event types are close to free, and sampling replaces tracing for method profiling.

</details>

**4. What does `begin()` add compared with calling only `commit()`?**

<details markdown="1">
<summary>Answer</summary>

It sets the start time, so the event has a duration from `begin()` to `commit()`. With `commit()` only, the event is instantaneous.

</details>

**5. When do you use `RecordingStream` instead of `RecordingFile`?**

<details markdown="1">
<summary>Answer</summary>

When you want to react to events while the program runs, for example to export metrics, and not after dumping a recording. Delivery is near real time, not immediate.

</details>

## References

- [JEP 328: Flight Recorder](https://openjdk.org/jeps/328)
- [JEP 349: JFR Event Streaming](https://openjdk.org/jeps/349)
- [`jdk.jfr` package API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jfr/jdk/jfr/package-summary.html)
- [`jdk.jfr.Event` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jfr/jdk/jfr/Event.html)
- [`jdk.jfr.consumer` package API, JDK 21 (`RecordingFile`, `RecordingStream`)](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jfr/jdk/jfr/consumer/package-summary.html)
- [`jfrEvent.hpp` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/jfr/recorder/service/jfrEvent.hpp)
- [JFR storage (buffers) sources, OpenJDK 21](https://github.com/openjdk/jdk/tree/jdk-21-ga/src/hotspot/share/jfr/recorder/storage)
- [Default settings file `default.jfc`, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/jdk.jfr/share/conf/jfr/default.jfc)

## Next

Chapter 18 covers memory outside the heap, which JFR and NMT both report on: [Off-heap memory in the JVM](18-off-heap-memory.md).
