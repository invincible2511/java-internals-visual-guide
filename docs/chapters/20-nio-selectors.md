---
title: "Non-blocking I/O in Java: NIO selectors, SelectionKey, epoll, kqueue and virtual threads"
description: "How Java NIO selectors work: channels in non-blocking mode, Selector and SelectionKey interest and ready sets, the epoll, kqueue and Windows backends, wakeup(), and how virtual threads park on blocking socket calls instead."
---

# Non-blocking I/O in Java: NIO selectors, SelectionKey, epoll, kqueue and virtual threads

> [!TIP]
> **In one minute**
>
> - Non-blocking I/O lets one thread look after many sockets: channel calls return at once, and a `Selector` asks the operating system which channels are ready.
> - Each `SelectionKey` has an interest set (what you want to hear about) and a ready set (what is possible now). Remove each handled key yourself.
> - The JDK uses `epoll` on Linux and `kqueue` on macOS, so the cost follows activity, not the number of open connections.
> - So you have a choice: write the selector loop yourself, or use virtual threads with plain blocking calls and let the JDK run that loop for you.

A thread that calls a blocking socket read waits until data arrives. To serve thousands of connections with few threads, Java offers a second model: put channels in non-blocking mode and let one thread ask the operating system which of them are ready. This chapter covers channels, the `Selector`, interest and ready sets, the OS backends, `wakeup()`, and how this differs from virtual threads, which keep the blocking style. The program runs one selector thread that echoes for five clients. The output shown is from that program.

## Channels in non-blocking mode

`SocketChannel` and `ServerSocketChannel` start in blocking mode. After `configureBlocking(false)`, `read`, `write`, `accept` and `connect` return immediately:

- `read` returns the bytes available now, `0` if none, or `-1` at end of stream.
- `accept` returns `null` if no connection is waiting.
- `write` may write fewer bytes than the buffer holds, when the socket send buffer is full.

Without something to say when to try again, the thread would spin. That is the job of the selector.

## Selector and SelectionKey

```mermaid
flowchart TB
    A["channel.register(selector, ops, attachment)"] --> B["SelectionKey: interest set"]
    B --> C["selector.select() blocks in the OS"]
    C --> D["OS reports ready channels"]
    D --> E["Ready keys added to selectedKeys"]
    E --> F["Loop: handle each key, then remove it"]
    F --> C
```

`channel.register(selector, ops, attachment)` returns a `SelectionKey` that links one channel to one selector. A key has two bit sets:

| Set | Meaning | Who changes it |
|---|---|---|
| Interest set (`interestOps`) | Operations you want to hear about: `OP_ACCEPT`, `OP_CONNECT`, `OP_READ`, `OP_WRITE` | Your code |
| Ready set (`readyOps`) | Operations the selector found possible on the last `select` | The selector |

A selector holds three key sets: all registered keys (`keys()`), the selected keys (`selectedKeys()`) and the cancelled keys. `select()` blocks until at least one channel is ready, adds ready keys to the selected set and returns the count of keys whose ready set changed. The selector never removes keys from `selectedKeys()`. The loop must call `remove()` on each key it handles, or the key stays in the set and is seen again.

`OP_WRITE` needs care. A socket is nearly always writable, so keeping `OP_WRITE` in the interest set makes `select()` return at once, every time. Register it only after a `write` that did not finish, and clear it when the buffer is drained. The attachment is a convenient place for per-connection state, such as a partial buffer.

In the program the selector is used from one thread only, because the key sets are not thread safe. Registering from another thread while `select()` runs is allowed but may block until the select returns, so the usual pattern is to queue the work and call `wakeup()`.

## OS backends

`Selector.open()` asks the default `SelectorProvider` for an implementation. The JDK has one per platform, all behind the same API:

| OS | Implementation in JDK 21 | Kernel facility |
|---|---|---|
| Linux | `EPollSelectorImpl` | `epoll` (`epoll_create`, `epoll_ctl`, `epoll_wait`) |
| macOS | `KQueueSelectorImpl` | `kqueue` (`kevent`) |
| Windows | `WEPollSelectorImpl` | `wepoll`, an epoll-like layer over Windows AFD poll, bundled in the JDK |
| AIX | `PollSelectorImpl` | `poll` |

The older `select` and `poll` calls take the full list of descriptors on every call, so the cost grows with the number of registered channels. `epoll` and `kqueue` keep the interest list in the kernel. `register` and interest changes become `epoll_ctl` calls, `select()` becomes one `epoll_wait`, and the kernel returns only the ready descriptors, so the cost grows with activity, not with total connections. The JDK also queues interest changes and applies them at the start of the next `select`, so changing the interest set is cheap.

## wakeup()

`select()` blocks inside the kernel, so another thread needs a way to interrupt it. `selector.wakeup()` makes a blocked `select()` return immediately, or makes the next `select()` return at once if none is blocked. The JDK implements it with an internal pipe or eventfd registered with the selector: `wakeup` writes to it and the kernel reports it as ready. Use it to stop the loop, to apply newly queued registrations, or after changing interest ops from another thread. `close()` on the selector also wakes it.

## Where virtual threads fit

```mermaid
flowchart TB
    A["Virtual thread calls SocketChannel.read"] --> B["JDK sees a non-ready socket"]
    B --> C["Register with internal poller, park the virtual thread"]
    C --> D["Carrier thread is free for other virtual threads"]
    D --> E["Poller (epoll, kqueue, wepoll) sees data ready"]
    E --> F["Virtual thread is unparked and read returns"]
```

Selectors and virtual threads solve the same problem differently. With a selector, you write a state machine: one thread, many connections, and your code must handle partial reads and writes and keep per-connection state. With virtual threads, you write straight-line blocking code, one virtual thread per connection. JEP 444 states that blocking I/O in a virtual thread does not block the carrier: when the socket is not ready, the virtual thread parks and its carrier runs another one.

Underneath, the JDK uses the same OS facilities. For virtual threads it runs internal poller threads (`sun.nio.ch.Poller`, backed by epoll, kqueue or wepoll) that watch the sockets of parked virtual threads and unpark them. So a selector loop and a virtual-thread server both end in `epoll_wait` or its equivalent. The difference is who writes the readiness loop: you, or the JDK.

Limits apply to the blocking style. Not all blocking calls park: file I/O blocks the carrier, and the JDK compensates by temporarily adding carrier capacity. In JDK 21 a virtual thread inside `synchronized` or a native frame pins its carrier (chapter 6). A selector still suits cases that need explicit control over many mostly idle connections, or frameworks such as Netty that already build on it.

## The example

[`SelectorEcho.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/20-nio-selectors) binds a `ServerSocketChannel` to an ephemeral loopback port, sets it non-blocking and registers it for `OP_ACCEPT`. A single platform thread named `selector-loop` accepts connections, registers each for `OP_READ` and echoes what it reads. Five clients run as virtual threads using plain blocking `SocketChannel` calls, each sending three messages and waiting for each echo. Results are collected in a sorted map, so the output is the same on every run. Nothing leaves the machine and it finishes in about a second:

```text
server key interest=OP_ACCEPT
client-0 -> msg-0, msg-1, msg-2
client-1 -> msg-0, msg-1, msg-2
client-2 -> msg-0, msg-1, msg-2
client-3 -> msg-0, msg-1, msg-2
client-4 -> msg-0, msg-1, msg-2
messages echoed: 15
selector thread served 5 connections: true
selector closed after wakeup: true
provider (machine-dependent): WEPollSelectorProvider
```

The client side shows the other model: five blocking reads, each parking a virtual thread, while the server side handles all five on one thread. At the end `main` clears a flag and calls `wakeup()`, which makes the blocked `select()` return so the loop can exit and close the selector.

## What varies by machine

- The last line names the provider: `EPollSelectorProvider` on Linux, `KQueueSelectorProvider` on macOS, `WEPollSelectorProvider` on Windows.
- The number of `select()` returns and how reads are split depend on timing. The program prints only totals that do not.
- The ephemeral port differs on every run.

## Common misconceptions

- **"Non-blocking I/O makes the transfer faster."** It lets one thread wait on many sockets. Each transfer takes as long as before.
- **"`select()` returns only ready channels."** It returns when a key's ready set changed, and you must still handle `read` returning `0` or fewer bytes than expected.
- **"The selector clears `selectedKeys()`."** You must remove each key yourself.
- **"Keep `OP_WRITE` registered."** It makes the loop spin, because sockets are almost always writable.
- **"Virtual threads replace the OS readiness mechanism."** They use it internally through poller threads.
- **"Blocking calls in a virtual thread block a carrier."** Socket I/O parks the virtual thread. File I/O and pinned sections are the exceptions.

## Check yourself

**1. What does `configureBlocking(false)` change for `read` and `accept`?**

<details markdown="1">
<summary>Answer</summary>

They return immediately. `read` can return `0` and `accept` can return `null`, so the caller needs a selector to know when to retry.

</details>

**2. What is the difference between the interest set and the ready set of a `SelectionKey`?**

<details markdown="1">
<summary>Answer</summary>

The interest set is what your code asks to be told about. The ready set is what the selector found possible in the last `select`.

</details>

**3. Why must the loop call `remove()` on each handled key?**

<details markdown="1">
<summary>Answer</summary>

The selector adds keys to `selectedKeys()` but never removes them. A key left in the set is handled again on the next pass.

</details>

**4. Why are `epoll` and `kqueue` better than `poll` for many connections?**

<details markdown="1">
<summary>Answer</summary>

They keep the interest list in the kernel and return only ready descriptors, so the cost follows activity, not the number of registered channels.

</details>

**5. What does a virtual thread do when it reads from a socket with no data?**

<details markdown="1">
<summary>Answer</summary>

It parks. The JDK registers the socket with an internal poller, the carrier thread runs other virtual threads, and the poller unparks it when data is ready.

</details>

## References

- [`java.nio.channels` package, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/package-summary.html)
- [`Selector` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/Selector.html)
- [`SelectionKey` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/SelectionKey.html)
- [`SelectableChannel` API, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/SelectableChannel.html)
- [JEP 444: Virtual Threads](https://openjdk.org/jeps/444)
- [`EPollSelectorImpl.java` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/linux/classes/sun/nio/ch/EPollSelectorImpl.java)
- [`KQueueSelectorImpl.java` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/macosx/classes/sun/nio/ch/KQueueSelectorImpl.java)
- [`WEPollSelectorImpl.java` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/windows/classes/sun/nio/ch/WEPollSelectorImpl.java)
- [`SelectorImpl.java` source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/sun/nio/ch/SelectorImpl.java)
- [`Poller.java` (virtual thread I/O) source, OpenJDK 21](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/sun/nio/ch/Poller.java)
