---
title: "How Java code runs: javac, bytecode, class loading and the JIT"
description: "How Java code runs on the JVM: javac and bytecode, class loading and initialisation, the interpreter, and C1/C2 tiered JIT compilation in Java 21."
---

# How Java code runs: javac, bytecode, class loading and the JIT

> [!TIP]
> **In one minute**
>
> - Your Java code never runs as written: `javac` turns it into bytecode, a compact set of instructions that the JVM (Java virtual machine) runs.
> - The JVM loads each class only when it is first needed, and starts running the bytecode right away in a slow interpreter.
> - Methods that run often are compiled to fast machine code in the background (the JIT): quickly by C1 first, then carefully by C2.
> - So slow first requests that later speed up are usually warm-up, not a bug. Measure speed with JMH, not a simple loop.

Java source never runs directly. `javac` turns it into bytecode, the JVM loads that bytecode one class at a time, an interpreter starts executing it immediately, and the methods that turn out to be hot are compiled to machine code while the program runs. Most of the performance behaviour people find surprising (slow first requests, "warm-up", code that gets faster after a few seconds) comes from this pipeline.

Everything here describes HotSpot, the JVM in OpenJDK and most commercial JDKs, as of JDK 21.

## The pipeline

```mermaid
flowchart LR
    src["Foo.java"] -->|javac| cls["Foo.class<br/>(bytecode + constant pool)"]
    cls -->|"class loader:<br/>load, link, initialise"| rt["Class in the running JVM"]
    rt --> interp["Interpreter<br/>(tier 0, collects profiles)"]
    interp -->|"hot method or loop"| c1["C1 compiler<br/>(tiers 1-3, quick)"]
    c1 -->|"still hot, profile ready"| c2["C2 compiler<br/>(tier 4, optimising)"]
    c2 -.->|"assumption broken:<br/>deoptimise"| interp
    c1 --> cache[("Code cache")]
    c2 --> cache
```

### 1. javac produces bytecode, not machine code

A `.class` file holds a constant pool (names, literals, method references) and, for each method, a sequence of bytecode instructions for a stack-based virtual machine. `javac` does very little optimisation; constant folding is the main exception. The heavy optimisation happens later, at run time, where real profiling data is available.

Disassembling [`BytecodeTour.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/01-bytecode-and-jit) with `javap -c -p` shows what that looks like. `a + b` is four instructions on an operand stack:

```text
static int add(int, int);
  Code:
     0: iload_0
     1: iload_1
     2: iadd
     3: ireturn
```

Two things in the same output are worth knowing about because they changed how modern Java compiles:

- String concatenation such as `"Hello " + name + ", visit #" + visits` compiles to a single `invokedynamic` instruction bootstrapped by `StringConcatFactory.makeConcatWithConstants` (JEP 280, JDK 9). The concatenation strategy is chosen at run time, not baked into your class file.
- A lambda compiles to a private synthetic method (`lambda$doubler$0`) plus an `invokedynamic` call site that `LambdaMetafactory` links on first use. No anonymous inner class file is written.

### 2. Class loading is lazy and layered

The JVM loads a class when it is first needed, not when the program starts. The JVM specification splits this into **loading** (find the bytes and create the class), **linking** (verification, preparation of static fields with default values, and resolution of symbolic references) and **initialisation** (running static initialisers). Initialisation happens on first active use, for example `new`, a static method call, or reading a static field that is not a compile-time constant.

Since JDK 9 there are three built-in loaders:

```mermaid
flowchart BT
    app["Application class loader<br/>(your classpath / module path)"] -->|parent| platform["Platform class loader<br/>(e.g. java.sql)"]
    platform -->|parent| boot["Bootstrap loader<br/>(java.base, inside the JVM, shown as null)"]
```

By default a loader asks its parent first and only defines the class itself if the parent cannot. [`ClassLoaders.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/01-bytecode-and-jit) prints the loader for a few classes. Compiled and run from the classpath it printed:

```text
String                   module=java.base  loader=null
Connection               module=java.sql   loader=jdk.internal.loader.ClassLoaders$PlatformClassLoader@19469ea2
ClassLoaders             module=null       loader=jdk.internal.loader.ClassLoaders$AppClassLoader@70dea4e
```

Run as `java ClassLoaders.java` (the source-file launcher from JEP 330) the program's own class is defined by an in-memory loader whose parent is the application loader. That is a detail of the launcher, not of normal deployments.

Application servers and frameworks add their own loaders on top. Spring Boot's executable jar, for example, uses a custom loader to read nested jars.

### 3. The interpreter starts immediately

HotSpot begins by interpreting bytecode. Interpreting is slow per instruction but has no start-up cost, and while it runs it counts method invocations and loop back-edges and, for methods that get warm, records profiles: which branches are taken, which concrete classes appear at each call site.

### 4. Tiered compilation: C1, then C2

When counters cross thresholds, the method is queued for compilation on background compiler threads. With tiered compilation (the default) there are five levels:

| Tier | What runs | Purpose |
|------|-----------|---------|
| 0 | Interpreter | Start immediately, gather counts |
| 1 | C1, no profiling | Trivial methods (getters) that C2 could not improve |
| 2 | C1, light profiling | Used when the C2 queue is long |
| 3 | C1, full profiling | The usual stepping stone: fast code plus profiles for C2 |
| 4 | C2 | Aggressive optimisation driven by the profiles |

The common path is 0 → 3 → 4. The thresholds are heuristics (see the `Tier3*` and `Tier4*` flags in `java -XX:+PrintFlagsFinal -version`) and also react to how busy the compiler queues are.

C2 optimises speculatively. If profiles say a call site has only ever seen one class, C2 can inline that class's method and add a cheap guard. When the guard fails, or a newly loaded class invalidates an assumption, the compiled code is **deoptimised**: execution falls back to the interpreter, and the method can be recompiled later with better information.

A long-running loop cannot wait for the next call to its method, so HotSpot can also compile the loop body while it is running and jump into the compiled version mid-loop. This is **on-stack replacement** (OSR).

### Seeing it happen

[`TieredCompilation.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/01-bytecode-and-jit) calls a tiny method in a loop. With `-XX:+PrintCompilation`, filtered to the program's own methods, one run printed:

```text
    191   69       3       TieredCompilation::mix (10 bytes)
    192   70       4       TieredCompilation::mix (10 bytes)
    192   69       3       TieredCompilation::mix (10 bytes)   made not entrant
    195   71 %     3       TieredCompilation::main @ 22 (118 bytes)
    198   73 %     4       TieredCompilation::main @ 22 (118 bytes)
    209   71 %     3       TieredCompilation::main @ 22 (118 bytes)   made not entrant
```

Columns are: milliseconds since start, compile id, flags (`%` = OSR), tier, method. `mix` went to tier 3 and then tier 4, after which the tier 3 version was "made not entrant" (no new calls go into it). `main @ 22` is an OSR compilation of the loop at bytecode index 22.

Timings for the same loop on one machine (2 million calls per round):

| Mode | Typical round |
|------|---------------|
| `-Xint` (interpreter only) | about 100 ms |
| `-XX:TieredStopAtLevel=1` (C1 only) | about 5 ms |
| default (up to C2) | about 2-3 ms once compiled |

The absolute numbers mean little; the ratio between interpreted and compiled code is the point.

### Where the compiled code lives

Compiled methods are stored in the **code cache**, native memory outside the Java heap. Since JDK 9 it is split into segments for non-method code, profiled (C1) code and non-profiled (C2) code (JEP 197); chapter 2 shows these pools from a running JVM. If the code cache fills up, the JIT stops compiling and the JVM prints a warning, which shows up as a sudden, lasting slowdown.

## Common misconceptions

- **"Java is interpreted, so it is slow."** Hot code is compiled to machine code, and C2 can use run-time profiles that an ahead-of-time compiler does not have. Cold code and start-up are where the interpreter shows.
- **"javac optimises my code."** Very little. Writing bytecode-level micro-optimisations by hand rarely helps and often makes code harder for the JIT to analyse.
- **"All classes are loaded at start-up."** Classes are loaded and initialised on demand. A static initialiser runs on first active use, which is why a heavy static block can make the first request slow.
- **"Once compiled, code stays compiled."** Deoptimisation is routine. Class loading, a rare branch being taken, or a new receiver type at a call site can all send execution back to the interpreter.
- **"Benchmarks with a simple loop and `System.nanoTime` are fine."** Warm-up, OSR, dead-code elimination and deoptimisation all distort naive measurements. Use JMH.

## Check yourself

**1. Why does the JVM interpret code first instead of compiling everything at start-up?**

<details markdown="1">
<summary>Answer</summary>

Compiling everything up front would delay start-up and waste effort on code that runs once. Interpreting first also produces profiles (branch frequencies, receiver types) that C2 later uses for optimisations an up-front compiler could not justify.

</details>

**2. A static field `static final int LIMIT = 10;` is read from another class. Does that trigger initialisation of the declaring class?**

<details markdown="1">
<summary>Answer</summary>

No. `LIMIT` is a compile-time constant, so `javac` copies the value into the reading class. Reading a static field that is not a constant variable, such as `static final String VALUE = compute();`, does trigger initialisation.

</details>

**3. What does `%` mean in `-XX:+PrintCompilation` output, and why is it needed?**

<details markdown="1">
<summary>Answer</summary>

It marks an on-stack-replacement compilation. A method that is called once but loops for a long time (like `main` with a big loop) would otherwise never get to use compiled code, because normal compiled code is only entered on the next call.

</details>

**4. Which class loader defines `java.lang.String`, and why does `String.class.getClassLoader()` return `null`?**

<details markdown="1">
<summary>Answer</summary>

The bootstrap loader. It is implemented inside the JVM rather than as a Java `ClassLoader` object, so there is nothing to return and the API uses `null` to represent it.

</details>

**5. What does `invokedynamic` give string concatenation that the older `StringBuilder` translation did not?**

<details markdown="1">
<summary>Answer</summary>

The concatenation strategy is chosen by the JDK at run time when the call site is linked, so it can improve in newer JDKs without recompiling the application, and the class file stays small.

</details>

## References

- [The Java Virtual Machine Specification, Java SE 21, chapter 4 (class file format) and chapter 5 (loading, linking, initializing)](https://docs.oracle.com/javase/specs/jvms/se21/html/index.html)
- [The Java Language Specification, Java SE 21, section 12.4.1 (when initialization occurs)](https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html#jls-12.4.1)
- [JEP 280: Indify String Concatenation](https://openjdk.org/jeps/280)
- [JEP 197: Segmented Code Cache](https://openjdk.org/jeps/197)
- [JEP 330: Launch Single-File Source-Code Programs](https://openjdk.org/jeps/330)
- [`ClassLoader` API documentation (delegation model, built-in loaders)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ClassLoader.html)
- [Java Virtual Machine Guide, JDK 21: "Java HotSpot Virtual Machine Performance Enhancements" (tiered compilation, compressed oops)](https://docs.oracle.com/en/java/javase/21/vm/java-hotspot-virtual-machine-performance-enhancements.html)
- [`javap` tool reference](https://docs.oracle.com/en/java/javase/21/docs/specs/man/javap.html)
