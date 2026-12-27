---
title: "How the HotSpot JIT inlines, deoptimizes and removes allocations: PrintInlining, made not entrant and escape analysis"
description: "How HotSpot C2 inlines hot methods, deoptimizes when a profile assumption breaks, and uses escape analysis and scalar replacement to remove allocations, shown with PrintCompilation, PrintInlining and ThreadMXBean."
---

# How the HotSpot JIT inlines, deoptimizes and removes allocations: PrintInlining, made not entrant and escape analysis

> [!TIP]
> **In one minute**
>
> - C2, the JIT compiler for hot code, copies small methods into their callers (inlining), so small helper methods rarely cost anything once code is hot.
> - C2 also bets on what it has seen, like one class at a call site. When a bet fails, it returns to the interpreter and recompiles.
> - If an object never leaves a compiled method, C2 can skip the allocation and keep its fields in registers (escape analysis).
> - So `made not entrant` in a compilation log is normal bookkeeping. Worry only when the same method shows it again and again.

Chapter 1 showed that HotSpot compiles hot methods. This chapter looks at three things the optimizing compiler (C2) does with that freedom. It inlines small hot methods into their callers. It bets on what the profile saw, and throws the compiled code away when the bet fails, which is called deoptimization. And when an object never leaves the compiled method, it can skip the allocation entirely, which is escape analysis with scalar replacement. All three can be observed with flags and a counter, and the programs below print the output. The shape of the output is stable. The numbers, timestamps and compile ids are not.

## Inlining

Inlining copies the body of the callee into the caller, so the call disappears and the optimizer can see across it. HotSpot decides per call site, using the callee's bytecode size and how often the call site ran. Small methods (under `MaxInlineSize`, 35 bytes of bytecode) are inlined whenever possible, and hot ones up to `FreqInlineSize` (325 bytes) are inlined too, within depth and total size limits.

[`InliningAndDeopt.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/13-jit-inlining-escape) calls a 4 byte method `add` from a hot loop. Run with `-XX:+UnlockDiagnosticVMOptions -XX:+PrintInlining` and the lines for it look like this:

```text
@ 14   InliningAndDeopt::add (4 bytes)   inline
@ 14   InliningAndDeopt::add (4 bytes)   inline (hot)
```

`@ 14` is the bytecode index of the call in `total`. The word after the size is the verdict. `inline` means it was accepted, `(hot)` means the call site was frequent. A refusal prints a reason instead, such as `too big`, `callee is too large` or `no static binding`. The same call site appears several times because each compilation, at tier 3 by C1 and at tier 4 by C2, makes its own decisions.

`-XX:+PrintCompilation` prints one line per compilation. The columns are the time in milliseconds, the compile id, flags such as `%` for on-stack replacement of a running loop, the tier (1 to 4), the method with `@ bci` for an OSR entry, and the bytecode size:

```text
115   66       3       InliningAndDeopt::add (4 bytes)
115   67       4       InliningAndDeopt::add (4 bytes)
118   68 %     3       InliningAndDeopt::total @ 4 (26 bytes)
```

## Deoptimization

C2 compiles with assumptions taken from the profile: a call site that has only ever seen one receiver class, a branch that was never taken, a class that has no subclasses yet. It guards those assumptions, or registers a dependency on the class hierarchy. When one breaks, the compiled code jumps back to the interpreter at the exact bytecode, and the compiled method is marked "made not entrant" so that no new call enters it.

The example runs `count(Shape s, int n)` first with only `Triangle`, then introduces `Square`. The first phase lets C2 inline `Triangle.sides()` behind a type check. The second makes that check fail:

```text
160  127 %     4       InliningAndDeopt::count @ 4 (26 bytes)
163  128       4       InliningAndDeopt::count (26 bytes)
phase 1: 3000 (only Triangle seen)
168  128       4       InliningAndDeopt::count (26 bytes)   made not entrant
168  135       4       InliningAndDeopt::count (26 bytes)
169  134       1       InliningAndDeopt$Square::sides (2 bytes)
phase 2: 4000 (Square arrives)
```

The tier 4 version with id 128 is made not entrant once `Square` shows up, and a new tier 4 version, id 135, is compiled with both receivers in its profile. Earlier `made not entrant` lines for tier 3 code are normal too: they appear when a tier 4 version replaces it. So the phrase alone does not mean something went wrong. A method that is made not entrant again and again is the sign of a bad speculation, and `-Xlog:deoptimization=debug` gives the reason for each one.

```mermaid
flowchart TB
    A["Interpreter and C1 collect a profile"] --> B["C2 compiles with assumptions<br/>and inlines the likely callee"]
    B --> C["Compiled code runs fast"]
    C --> D{"Assumption still true?"}
    D -- "yes" --> C
    D -- "no: new class, untaken branch" --> E["Deoptimize:<br/>continue in the interpreter,<br/>mark code made not entrant"]
    E --> A
```

## Escape analysis and scalar replacement

An object escapes if a reference to it can be seen outside the compiled method after inlining, for example by being stored in a field or static, returned, or passed to code that was not inlined. If C2 proves that it does not escape, `new` does not have to touch the heap. C2 can replace the object with its fields held in registers or on the stack (scalar replacement), and the allocation, the header writes and the later garbage collection work all disappear.

[`EscapeAnalysis.java`](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples/13-jit-inlining-escape) creates a `Point` record per iteration. In one loop the point stays local. In the other it is also stored in a static field. It reads `ThreadMXBean.getThreadAllocatedBytes` before and after each loop. The default run prints:

```text
iterations:                5000000
object that stays local:   0 bytes per iteration
object stored in a static: 24 bytes per iteration
```

and with `-XX:-DoEscapeAnalysis`:

```text
iterations:                5000000
object that stays local:   24 bytes per iteration
object stored in a static: 24 bytes per iteration
```

A `Point` with two `int` fields is 24 bytes on this JVM (12 byte header, two ints, padded to 8). With escape analysis on, the local point allocates nothing, and the escaping one still allocates because the reference leaves the method. With it off, both allocate. The result depends on `sumLocal` being compiled by C2 first, which is why the program warms both loops before measuring. Run it with `-Xint` and both lines show 24, because the interpreter never does this optimization.

```mermaid
flowchart TB
    A["new Point(i, i + 1)"] --> B["inline accessors and constructor"]
    B --> C{"Does the reference escape<br/>the compiled code?"}
    C -- "no" --> D["Scalar replacement:<br/>x and y live in registers,<br/>no heap allocation"]
    C -- "yes: stored in a static,<br/>returned, passed to a call" --> E["Allocate on the heap"]
```

Escape analysis depends on inlining. If a method that receives the object is not inlined, the object escapes into it as far as the compiler can tell. This is one reason very large methods and deep call chains can lose the optimization.

## What varies by machine

- Compile ids, timestamps, and the exact set and order of `PrintCompilation` lines vary with CPU count, compiler threads and timing. Tier and `made not entrant` lines for the same method will appear, but not at the same millisecond.
- `PrintInlining` is a diagnostic flag and its text format can change between JDK builds. The verdict words (`inline`, `inline (hot)`, `too big`) are not a specification.
- The 24 byte object size assumes 64-bit HotSpot with compressed class pointers (a 12 byte header). Other configurations differ.
- Whether a particular allocation is removed depends on the JDK version and on C2's inlining and size limits. The zero above was produced on OpenJDK 21.0.2. Do not treat it as a guarantee.
- The allocated-bytes counter can advance in buffer-sized steps, so the per-iteration figure is an average over many iterations, not a per-object measurement.

## Common misconceptions

- **"Escape analysis allocates objects on the stack."** HotSpot does not put whole objects on the stack. It scalar-replaces them, so the fields become separate values and the object never exists.
- **"`made not entrant` means a bug or a crash."** It is normal bookkeeping when compiled code is replaced, and only a repeated pattern on the same method points to a problem.
- **"Small methods cost a call."** Hot small methods are inlined, so extracting a helper rarely costs anything once C2 compiles the caller. In the interpreter it does cost.
- **"Interfaces are always slow."** A call site that has seen one or two receiver classes is inlined behind a type check. Only a site with many receiver classes (megamorphic) falls back to a table call.
- **"Allocation counts in a microbenchmark show what production does."** The compiler can remove or keep an allocation depending on the surrounding inlining, so the result is only valid for code compiled the same way.

## Check yourself

**1. What does `inline (hot)` mean in `PrintInlining` output?**

<details markdown="1">
<summary>Answer</summary>

The callee was inlined and the call site was frequent enough to use the larger `FreqInlineSize` limit instead of the small method limit.

</details>

**2. Why does the example's `count` method get compiled again after `Square` appears?**

<details markdown="1">
<summary>Answer</summary>

The tier 4 code was compiled assuming only `Triangle` receivers. A `Square` breaks that assumption, so the code is deoptimized and made not entrant, and C2 compiles a new version whose profile includes both classes.

</details>

**3. Why does the escaping `Point` still allocate 24 bytes with escape analysis on?**

<details markdown="1">
<summary>Answer</summary>

It is stored in a static field, so the reference outlives the compiled method. Scalar replacement requires that no reference is visible outside the compiled code.

</details>

**4. Why does the example warm up both loops before measuring?**

<details markdown="1">
<summary>Answer</summary>

Escape analysis is a C2 optimization. Until the loops are compiled at tier 4, the interpreter and C1 allocate every object, so a cold measurement would show 24 bytes for both.

</details>

**5. Which output in this chapter would you not compare across machines?**

<details markdown="1">
<summary>Answer</summary>

Timestamps, compile ids and line order from `PrintCompilation`. The tier and `made not entrant` pattern, and the allocation figures in bytes per iteration, are what carry over.

</details>

## References

- [JEP 165: Compiler Control](https://openjdk.org/jeps/165)
- [JEP 197: Segmented Code Cache](https://openjdk.org/jeps/197)
- [The `java` command, JDK 21 documentation (`-XX:+PrintCompilation`, `-XX:+DoEscapeAnalysis` and unified logging with `-Xlog`)](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html)
- [HotSpot Virtual Machine Garbage Collection Tuning Guide, JDK 21](https://docs.oracle.com/en/java/javase/21/gctuning/)
- [`ThreadMXBean` (`com.sun.management`) API documentation, JDK 21](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html)
- [`escape.cpp` source, OpenJDK 21 (C2 escape analysis, `ConnectionGraph`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/opto/escape.cpp)
- [`bytecodeInfo.cpp` source, OpenJDK 21 (inlining decisions, `InlineTree`)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/opto/bytecodeInfo.cpp)
- [`deoptimization.cpp` source, OpenJDK 21 (uncommon traps and deoptimization)](https://github.com/openjdk/jdk/blob/jdk-21-ga/src/hotspot/share/runtime/deoptimization.cpp)

Next: [chapter 14](14-reflection-methodhandles-varhandles.md) looks at reflection, method handles and VarHandles, the dynamic call machinery behind lambdas.
