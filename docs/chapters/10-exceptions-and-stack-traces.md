---
title: "How Java exceptions work internally: exception tables, stack traces and their cost"
description: "How Java 21 exceptions work: exception tables and finally in bytecode, when stack traces are captured, what an exception costs, StackWalker, and OmitStackTraceInFastThrow."
---

# How Java exceptions work internally: exception tables, stack traces and their cost

> [!TIP]
> **In one minute**
>
> - A `try` block costs nothing when nothing is thrown. The JVM only looks up its handler table when an exception actually happens.
> - The expensive part is creating the exception: its constructor records the whole call stack, so it costs more the deeper your code runs.
> - When the JVM throws the same exception, such as `NullPointerException`, very often, the JIT compiler may reuse one object with no stack trace or message.
> - So do not use exceptions for everyday control flow. If your logs show bare exceptions, find the earliest ones: they still carry the full trace.

A `try` block adds no instructions to the path that does not throw. When something is thrown, the JVM looks for a handler in a table that `javac` wrote into each method, frame by frame. The exception object has a cost of its own: its constructor records the whole call stack, and printing or logging it turns that record into objects. This chapter follows an exception from `javac` to the log file in OpenJDK 21, then looks at the optimisation that makes stack traces disappear from production logs. The private fields and HotSpot internals it names are implementation details, not part of any API contract.

## Throwing and catching in bytecode

`javac` does not compile a `try` statement into instructions that run on entry. It compiles the protected code as ordinary straight-line bytecode and adds, for each `catch` and `finally`, an entry to the method's **exception table** (JVMS 4.7.3). Each entry says: if an exception whose class is `type` (or a subclass) is thrown while executing instructions `from` up to but not including `to`, continue at `target`.

[`TryCatchFinally.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/10-exceptions) has this method:

```java
static int parse(String s) {
    try {
        return Integer.parseInt(s.strip());   // NullPointerException if s is null
    } catch (NumberFormatException e) {
        return -1;
    } finally {
        finallyRuns++;
    }
}
```

`javap -c -p` shows its bytecode:

```text
   0: aload_0
   1: invokevirtual #7     // Method java/lang/String.strip:()Ljava/lang/String;
   4: invokestatic  #13    // Method java/lang/Integer.parseInt:(Ljava/lang/String;)I
   7: istore_1
   8: getstatic     #19    // Field finallyRuns:I      <- finally, copy 1: normal return
  11: iconst_1
  12: iadd
  13: putstatic     #19
  16: iload_1
  17: ireturn
  18: astore_1                                          <- catch (NumberFormatException e)
  19: iconst_m1
  20: istore_2
  21: getstatic     #19    // Field finallyRuns:I      <- finally, copy 2: after the catch
  24: iconst_1
  25: iadd
  26: putstatic     #19
  29: iload_2
  30: ireturn
  31: astore_3                                          <- any other exception
  32: getstatic     #19    // Field finallyRuns:I      <- finally, copy 3: then rethrow
  35: iconst_1
  36: iadd
  37: putstatic     #19
  40: aload_3
  41: athrow
Exception table:
   from    to  target type
       0     8    18   Class java/lang/NumberFormatException
       0     8    31   any
      18    21    31   any
```

Reading it:

- When nothing is thrown, the method runs instructions 0 to 17 and never looks at the table. Entering a `try` block costs nothing.
- The `finally` block appears three times, once on each way out: after a normal return, after the `catch`, and for any other exception (type `any`), which it rethrows with `athrow`. Older compilers shared one copy through the `jsr` and `ret` instructions; class files of version 51.0 (Java 7) and later may not contain them (JVMS 4.9.1), so `javac` copies the block. A large `finally` block makes the method's bytecode larger in proportion.
- The third entry covers the `catch` handler itself (18 up to 21), so `finally` also runs if the handler throws.

The example's first part runs `parse` with three inputs, one for each way out:

```text
1. One method, three exits, and finally runs on each
   parse("42") returned 42, finally has run 1 time(s)
   parse("forty-two") returned -1, finally has run 2 time(s)
   parse(null) threw NullPointerException, finally has run 3 time(s)
```

### How the JVM finds a handler

An exception is thrown either by an explicit `athrow` instruction (a `throw` statement) or by the JVM itself when an instruction fails: a null reference, an index out of bounds, a division by zero, a failed cast (JLS 11.1.2). Either way the JVM searches the current method's exception table in order and uses the first entry whose range covers the current instruction and whose type matches. If none does, the frame is popped, and the search repeats in the caller at the instruction that made the call (JVMS 2.10, and the description of `athrow` in JVMS 6.5).

```mermaid
flowchart TD
    t(["exception thrown at instruction pc"]) --> s{"current method: an entry whose range<br/>covers pc and whose type matches?"}
    s -->|"yes, first such entry"| h["clear the operand stack, push the exception,<br/>continue at target"]
    s -->|no| sync{"synchronized method?"}
    sync -->|yes| unlock["release its monitor"] --> pop
    sync -->|no| pop["pop the frame"]
    pop --> caller{"is there a calling frame?"}
    caller -->|"yes: pc = the call instruction"| s
    caller -->|no| un["the thread terminates; its<br/>UncaughtExceptionHandler is called"]
```

If no frame handles the exception, the thread ends, and before it does the JVM calls the thread's `UncaughtExceptionHandler`. The default one prints the stack trace to `System.err`, which is the familiar `Exception in thread "main" ...` output. Chapter 7 shows how a thread pool changes this picture: `submit()` catches the exception in a `FutureTask`, so it never reaches the handler.

### try-with-resources and suppressed exceptions

A `finally` block that throws replaces whatever was being thrown: the first exception is "discarded and forgotten" (JLS 14.20.2). That matters when closing a resource fails after the body has already failed. `try`-with-resources is specified as a translation into `try`, `catch` and `finally` that keeps the body's exception and attaches the one from `close()` to it with `addSuppressed` (JLS 14.20.3.1). The second part of the example has a resource whose body and `close()` both throw:

```text
2. The body throws, then close() throws as well
   try/finally         caught: java.lang.IllegalStateException: from close()
   try-with-resources  caught: java.lang.IllegalArgumentException: from the body
                       suppressed: java.lang.IllegalStateException: from close()
```

With `try`/`finally` the cause of the failure is lost and only the follow-up error from `close()` remains. With `try`-with-resources the original exception arrives, and `printStackTrace` lists the suppressed one under it. In the bytecode, `javac` generates an exception-table entry of type `Throwable` around the body, and another around the `close()` call in the handler that leads to `addSuppressed`.

## What a stack trace is and when it is captured

Every constructor of `Throwable` calls `fillInStackTrace()`, unless a subclass passes `writableStackTrace = false` to the protected four-argument constructor. So the stack trace describes where the exception object was **created**, not where it was thrown. Usually that is the same line, because most code writes `throw new ...`.

```mermaid
flowchart TD
    new(["new RuntimeException()"]) --> fill["Throwable constructor calls<br/>fillInStackTrace()"]
    fill --> walk["the JVM walks the thread's stack:<br/>method + bytecode index per frame,<br/>at most MaxJavaStackTraceDepth"]
    walk --> bt[("backtrace:<br/>compact internal arrays")]
    bt -.->|"only if someone asks"| get["getStackTrace(), printStackTrace(),<br/>a logger printing the exception"]
    get --> ste["StackTraceElement[]:<br/>class, method, file, line per frame"]
```

The two steps happen at different times ([`Throwable.java`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/Throwable.java), [`javaClasses.cpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/classfile/javaClasses.cpp)):

1. **Capture, in the constructor.** The native part of `fillInStackTrace` walks the thread's stack and stores, for each frame, the method and the bytecode index it was executing. It skips the frames of `fillInStackTrace` itself and of the exception's constructors, so the trace starts at the code that wrote `new`. Methods the JIT has inlined still appear as separate frames, because compiled code keeps the information needed to reconstruct them. The result goes into the private `backtrace` field in a compact internal form, filled in chunks of 32 frames.
2. **Conversion, on demand.** The first call to `getStackTrace()` or `printStackTrace()` turns the backtrace into an array of `StackTraceElement` objects, with class names, method names, file names and line numbers, and caches it in the exception.

The walk stops after `-XX:MaxJavaStackTraceDepth` frames, 1024 by default ([`globals.hpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/globals.hpp)). The first part of [`ExceptionCost.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/10-exceptions) creates an exception below a recursive helper with a growing number of frames:

```text
1. Frames recorded in the stack trace (MaxJavaStackTraceDepth limits it)
      10 extra frames on the stack -> getStackTrace().length = 13
     100 extra frames on the stack -> getStackTrace().length = 103
   1,000 extra frames on the stack -> getStackTrace().length = 1,003
   2,000 extra frames on the stack -> getStackTrace().length = 1,024
```

The three extra frames are the lambda that creates the exception, the outermost call of the helper and `main`. At 2,000 frames the trace is cut at 1,024, which is why the stack trace of a `StackOverflowError` shows only the innermost 1,024 frames of the recursion.

## What an exception costs

The second part of `ExceptionCost` measures, at three stack depths, the average time to create a `RuntimeException`, to create one and call `getStackTrace()`, and to create an exception that skips the capture. The timings come from `System.nanoTime` around a loop, not from a benchmark harness such as JMH, so treat them as orders of magnitude. One run:

```text
2. Average time per operation, at three stack depths
   depth   new RuntimeException()   + getStackTrace()   stackless exception
      10               2,429 ns           22,516 ns                134 ns
     100               9,499 ns           52,138 ns                122 ns
   1,000              99,275 ns          485,490 ns                140 ns
```

Reading it:

- Creating an exception costs time in proportion to the depth of the stack, because the constructor walks it. Going from 100 to 1,000 frames made it about ten times slower.
- Turning the trace into `StackTraceElement` objects costs several times more than capturing it. That conversion happens whenever an exception is logged with its stack trace.
- An exception created with `writableStackTrace = false` costs the same at any depth, and far less than the others.
- Running the same program with `-XX:MaxJavaStackTraceDepth=50` makes the 100 and 1,000 rows cost about the same, because the walk stops after 50 frames.

In a server application, request-handling code usually runs below many frames of framework code. An exception used for ordinary control flow there, such as `NumberFormatException` from `Integer.parseInt` for every invalid form field, walks all of those frames each time, where a check would have cost a few comparisons. When an exception really is expected and its stack trace is never used, a subclass can skip the capture:

```java
class StacklessException extends RuntimeException {
    StacklessException() {
        super(null, null, false, false);   // message, cause, enableSuppression, writableStackTrace
    }
}
```

Its `getStackTrace()` returns an empty array, so an unexpected occurrence is hard to trace; keep it for cases that are handled close to where they are thrown. Overriding `fillInStackTrace()` to return `this` has the same effect, and is what code written before Java 7 did.

## StackWalker: asking "who called me"

Some code needs only a few frames: a logger that records the calling method, a framework that checks its caller's class. `new Throwable().getStackTrace()` captures up to 1,024 frames and converts all of them to get one. `StackWalker` (JEP 259, Java 9) gives lazy access to the frames as a stream, so a walk that stops after a few frames does not pay for the rest. The third part of the example finds the caller of a method that is 1,000 frames deep:

```text
3. Finding the calling method, 1,000 frames deep
   new Throwable().getStackTrace()[1]    565,105 ns  -> main
   StackWalker, first frame after mine    36,813 ns  -> main
```

```java
static final StackWalker WALKER = StackWalker.getInstance();

String caller = WALKER.walk(frames -> frames.skip(1).findFirst())
        .orElseThrow().getMethodName();
```

`StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)` also gives each frame's `Class` object, and with that option `getCallerClass()` returns the class of the method that called the method calling it. Neither needs an exception.

## Missing stack traces: OmitStackTraceInFastThrow

A common surprise in production logs is a run of exceptions with no stack trace at all, just `java.lang.NullPointerException`. [`FastThrow.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/10-exceptions) calls `s.length()` on `null` one million times from the same loop and looks at each exception it catches:

```text
Throw #1
   getMessage(): Cannot invoke "String.length()" because "<parameter1>" is null
   printStackTrace():
java.lang.NullPointerException: Cannot invoke "String.length()" because "<parameter1>" is null
	at FastThrow.length(FastThrow.java:14)
	at FastThrow.main(FastThrow.java:27)

Throw #7,946, the first without a stack trace
   getMessage(): null
   printStackTrace():
java.lang.NullPointerException

1,000,000 throws: 50,953 with a stack trace, 949,047 without
949,045 throws were the same object as the throw before
```

The first throws carry a full stack trace and a detailed message. From throw #7,946 on, most exceptions have neither, and they are all **the same object**. After a later stretch of throws with traces, every remaining throw was that one object. The exact numbers differ from run to run, because they depend on when the JIT compiles and recompiles the loop.

This is C2, the optimising JIT compiler (chapter 1), at work. In [`graphKit.cpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/opto/graphKit.cpp) (`GraphKit::builtin_throw`):

```mermaid
flowchart TD
    i(["the interpreter and C1 throw<br/>normal exceptions"]) --> c2["C2 compiles the method and turns the rare<br/>null check into an uncommon trap"]
    c2 --> trap{"null actually seen?"}
    trap -->|"yes: deoptimise, the interpreter<br/>throws a normal exception"| rec["the trap is recorded;<br/>the method is recompiled later"]
    rec --> hot["the recompiled code treats this throw as hot"]
    hot --> flag{"OmitStackTraceInFastThrow?<br/>(default true)"}
    flag -->|true| pre["throw a preallocated exception:<br/>no stack trace, message cleared"]
    flag -->|false| slow["keep creating a normal exception<br/>with a full stack trace"]
```

- At first, C2 compiles the code that would throw as an **uncommon trap**: if the null actually turns up, the compiled code is abandoned (deoptimised) and the interpreter creates and throws a normal exception.
- When the method is recompiled and its profile shows that this trap has fired, the recompiled code treats the throw as hot. (The exact rules also count traps across the whole method and check whether the method has a matching handler of its own.) With `-XX:+OmitStackTraceInFastThrow`, which is the default, it then throws a single preallocated instance whose stack trace is empty and whose message is set to `null` before each throw.
- It applies only to exceptions the JVM raises itself in C2-compiled code, and in JDK 21 to five types: `NullPointerException`, `ArithmeticException` (division by zero), `ArrayIndexOutOfBoundsException`, `ClassCastException` and `ArrayStoreException`. An explicit `throw new ...` is never replaced.

With `-XX:-OmitStackTraceInFastThrow` the same run reports `1,000,000 throws: 1,000,000 with a stack trace, 0 without`, at the cost of creating a million full exceptions.

When a log shows exceptions without a trace, search for the earliest occurrences of the same exception type from the same process: those were thrown before C2 recompiled the code, and they carry the full trace. If there are none (the log rotated), restart with `-XX:-OmitStackTraceInFastThrow` until the cause is found. The optimisation only hides a frequent failure; the real fix is to stop the code from failing so often.

### Helpful NullPointerException messages

The detailed message on the first throw comes from JEP 358 (JDK 14), on by default in JDK 21 (`-XX:+ShowCodeDetailsInExceptionMessages`). The JVM does not build it when the exception is created. `NullPointerException.getMessage()` computes it on demand by analysing the bytecode of the method at the failing instruction, since many exceptions are caught and never printed ([`NullPointerException.java`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/NullPointerException.java)). Two consequences:

- Local variable names appear only if the class was compiled with `-g`; otherwise the message uses placeholders such as `"<parameter1>"` or `"<local4>"`, as above.
- The message is computed from the method and bytecode index at the top of the exception's backtrace ([`jvm.cpp`](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/prims/jvm.cpp), `JVM_GetExtendedNPEMessage`). The preallocated fast-throw instance has no backtrace, which is why its `getMessage()` returned `null`.

## Common misconceptions

- **"`try` blocks are slow."** Entering and leaving a `try` block executes no instructions; the exception table is consulted only when something is thrown. What costs time is creating the exception, mostly capturing the stack.
- **"The stack trace shows where the exception was thrown."** It shows where the exception object was created, because the constructor captures it. An exception that is created once and thrown many times reports the creation point every time.
- **"Every exception in the log has a stack trace."** With the default `-XX:+OmitStackTraceInFastThrow`, a frequently thrown `NullPointerException`, `ArithmeticException`, `ArrayIndexOutOfBoundsException`, `ClassCastException` or `ArrayStoreException` in C2-compiled code is a preallocated object with no trace and no message.
- **"`finally` runs once, in one place."** `javac` copies the `finally` block onto every exit path. It always runs, but a `return` or `throw` inside it replaces the exception or value already on its way out.
- **"A `StackOverflowError` trace shows the whole recursion."** The JVM records at most `MaxJavaStackTraceDepth` frames, 1,024 by default, starting from the innermost.
- **"`Thread.currentThread().getStackTrace()` is a cheap way to find the caller."** It captures and converts the whole stack, just like an exception. `StackWalker` can stop after the frames it needs.

## Check yourself

**1. A `try` block executes `return 1;` and its `finally` block executes `return 2;`. What does the method return, and what if the `try` block had thrown an exception instead?**

<details markdown="1">
<summary>Answer</summary>

It returns 2 in both cases. A `finally` block that completes abruptly, here with `return`, decides how the whole `try` statement completes; the pending return value or exception is discarded (JLS 14.20.2). A thrown exception would be lost without a trace, which is why `return` in `finally` is a well-known bug pattern.

</details>

**2. The same custom exception is cheap to create in a unit test and expensive in production. Why?**

<details markdown="1">
<summary>Answer</summary>

Its constructor walks the whole stack, and in production it is created below hundreds of frames of framework code (servlet container, filters, proxies), while in a unit test the stack is short. The cost grows with the depth, up to `MaxJavaStackTraceDepth` frames. If the exception is also logged with its stack trace, converting the frames costs several times more again.

</details>

**3. A service's log shows thousands of `java.lang.NullPointerException` lines with no `at ...` lines and no message. What happened, and how do you find the code?**

<details markdown="1">
<summary>Answer</summary>

C2 compiled the failing code and, because the exception was thrown often, replaced it with a preallocated instance (`OmitStackTraceInFastThrow`). Look for the first occurrences of the exception after the process started, which were created by the interpreter or earlier compiled code with a full trace and message. Failing that, run with `-XX:-OmitStackTraceInFastThrow`.

</details>

**4. Can you make an explicit `throw new IllegalStateException()` cheaper without changing the stack depth?**

<details markdown="1">
<summary>Answer</summary>

Not for `IllegalStateException` itself: its constructors always capture the stack. A subclass that calls `super(message, cause, false, false)` skips the capture, and then costs the same at any stack depth. The trade is that it has no stack trace, so it suits expected conditions handled near where they are thrown, not errors someone will have to debug.

</details>

**5. A logging helper calls `new Throwable().getStackTrace()[2]` to find its caller on every log call. What does `StackWalker` save?**

<details markdown="1">
<summary>Answer</summary>

The `Throwable` version captures up to 1,024 frames and converts every one of them into a `StackTraceElement`, only to read one. `StackWalker.walk` provides the frames lazily as a stream, so `skip(2).findFirst()` examines only the frames it needs. In the run shown above, 1,000 frames deep, it was about 15 times faster.

</details>

## References

- [The Java Language Specification, Java SE 21, chapter 11: Exceptions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html) (section [11.1.2: The Causes of Exceptions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html#jls-11.1.2))
- [The Java Language Specification, Java SE 21, section 14.20.2: Execution of try-finally and try-catch-finally](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.20.2) and [14.20.3.1: Basic try-with-resources](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.20.3.1)
- [The Java Virtual Machine Specification, Java SE 21, section 2.10: Exceptions](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html#jvms-2.10)
- [The Java Virtual Machine Specification, Java SE 21, section 3.12: Throwing and Handling Exceptions](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-3.html#jvms-3.12)
- [The Java Virtual Machine Specification, Java SE 21, section 4.7.3: The Code Attribute (exception table)](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.7.3) and [4.9.1: Static Constraints (no `jsr` or `ret` from version 51.0)](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-4.html#jvms-4.9.1)
- [The Java Virtual Machine Specification, Java SE 21, `athrow`](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-6.html#jvms-6.5.athrow)
- [JEP 259: Stack-Walking API](https://openjdk.org/jeps/259)
- [JEP 358: Helpful NullPointerExceptions](https://openjdk.org/jeps/358)
- [`Throwable` API documentation, JDK 21 (`fillInStackTrace`, the protected four-argument constructor, `addSuppressed`)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Throwable.html)
- [`StackWalker` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/StackWalker.html)
- [`Thread.UncaughtExceptionHandler` API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.UncaughtExceptionHandler.html)
- [The `java` command, JDK 21 (`-XX:+ShowCodeDetailsInExceptionMessages`)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
- [`Throwable.java` source, OpenJDK 21 (`backtrace`, `fillInStackTrace`, `getOurStackTrace`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/Throwable.java)
- [`NullPointerException.java` source, OpenJDK 21 (message computed on demand)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/java.base/share/classes/java/lang/NullPointerException.java)
- [`javaClasses.cpp` source, OpenJDK 21 (`java_lang_Throwable::fill_in_stack_trace`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/classfile/javaClasses.cpp)
- [`graphKit.cpp` source, OpenJDK 21 (`GraphKit::builtin_throw`, preallocated exceptions)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/opto/graphKit.cpp)
- [`globals.hpp` source, OpenJDK 21 (`OmitStackTraceInFastThrow`, `MaxJavaStackTraceDepth`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/globals.hpp)

Next: [How Java lambdas work internally](11-lambdas-and-method-references.md) follows a lambda from the `lambda$` method `javac` writes to the hidden class generated on its first evaluation, and explains the `lambda$` frames in stack traces.
