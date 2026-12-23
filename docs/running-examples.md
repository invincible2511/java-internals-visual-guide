---
title: "Running the Java 21 examples"
description: "How to run the runnable Java 21 examples for the JVM internals guide: single-file programs, the JVM flags each one uses, and the script used in CI."
---

# Running the examples

Every example is a single Java 21 source file with no dependencies, in the [`examples/` directory](https://github.com/invincible2511/java-internals-visual-guide/tree/main/examples). You need a JDK 21 or later on your `PATH`.

## One example

Run a file directly with the source launcher:

```bash
cd examples/04-memory-model
java VisibilityBug.java
```

For examples that look at JIT or GC behaviour, compiling first gives cleaner output, because the source launcher runs `javac` inside the same JVM:

```bash
javac -d out examples/01-bytecode-and-jit/TieredCompilation.java
java -XX:+PrintCompilation -cp out TieredCompilation | grep "TieredCompilation::"
```

## Flags used by each example

| Example | Run with |
|---------|----------|
| `01-bytecode-and-jit/BytecodeTour` | `javac -d out BytecodeTour.java && javap -c -p out/BytecodeTour.class` |
| `01-bytecode-and-jit/ClassLoaders` | no flags; `-Xlog:class+load` to see every class loaded |
| `01-bytecode-and-jit/TieredCompilation` | `-XX:+PrintCompilation`; compare with `-Xint` and `-XX:TieredStopAtLevel=1` |
| `02-memory-areas/MemoryAreas` | no flags; try `-XX:+UseZGC` or `-XX:+UseSerialGC` |
| `02-memory-areas/ObjectSizes` | no flags; try `-XX:-UseCompressedOops` and `-XX:-UseCompressedClassPointers` |
| `02-memory-areas/StackDepth` | no flags; try `-Xss512k` |
| `03-garbage-collection/AllocationChurn` | `-Xmx128m -Xlog:gc`; try `-XX:+UseZGC -XX:+ZGenerational` |
| `04-memory-model/VisibilityBug` | no flags; compare with `-Xint` |
| `04-memory-model/StoreBuffering` | no flags |
| `05-locks/Counters`, `05-locks/DeadlockDetection` | no flags |
| `06-virtual-threads/MountUnmount` | no flags |
| `06-virtual-threads/Pinning` | `-Djdk.virtualThreadScheduler.parallelism=1`; add `-Djdk.tracePinnedThreads=short` to see where |
| `07-executors/WhoRunsWhat`, `07-executors/LostExceptions` | no flags |
| `08-hashmap/HashMapTrace` | `--add-opens java.base/java.util=ALL-UNNAMED` |
| `08-hashmap/ConcurrentPuts` | no flags |
| `09-strings/StringLayout` | `--add-opens java.base/java.lang=ALL-UNNAMED`; try `-XX:-CompactStrings` |
| `09-strings/StringPool` | no flags; add `-XX:+PrintStringTableStatistics` to see the StringTable |
| `09-strings/Deduplication` | `--add-opens java.base/java.lang=ALL-UNNAMED`, with and without `-XX:+UseStringDeduplication`; add `-Xlog:stringdedup` |
| `10-exceptions/TryCatchFinally` | no flags; `javac -d out TryCatchFinally.java && javap -c -p out/TryCatchFinally.class` for the exception tables |
| `10-exceptions/ExceptionCost` | no flags; try `-XX:MaxJavaStackTraceDepth=50` |
| `10-exceptions/FastThrow` | no flags, then `-XX:-OmitStackTraceInFastThrow` |
| `11-lambdas/LambdaCapture` | no flags, then `-XX:+UnlockDiagnosticVMOptions -XX:+ShowHiddenFrames`; `javac -d out LambdaCapture.java && javap -c -p out/LambdaCapture.class` for the bytecode; add `-Djdk.invoke.LambdaMetafactory.dumpProxyClassFiles` to write the generated classes to disk |
| `11-lambdas/LambdaLinkage` | no flags; add `-Xlog:class+load` to see each generated class defined |
| `12-records-sealed-switch/RecordInternals` | no flags; `javac -d out RecordInternals.java && javap -v -p 'out/RecordInternals$Point.class'` for the `Record` attribute and bootstrap methods |
| `12-records-sealed-switch/PatternSwitch` | no flags; `javap -c -p out/PatternSwitch.class` for `typeSwitch` and the `tableswitch` |
| `13-jit-inlining-escape/InliningAndDeopt` | no flags, then `-XX:+PrintCompilation`, then `-XX:+UnlockDiagnosticVMOptions -XX:+PrintInlining` |
| `13-jit-inlining-escape/EscapeAnalysis` | no flags, then `-XX:-DoEscapeAnalysis`; try `-Xint` |
| `14-reflection-handles/InvokePaths` | no flags; the last block is machine-dependent timing |
| `14-reflection-handles/VarHandleModes` | no flags |
| `15-safepoints/SafepointTrigger` | `-Xlog:safepoint -Xlog:handshake`; log numbers are machine-dependent |
| `15-safepoints/TimeToSafepoint` | `-XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=0`, then add `-XX:-UseCountedLoopSafepoints -XX:LoopStripMiningIter=0`; the second run takes a few seconds |
| `16-class-data-sharing/AppCds` | starts three child JVMs; writes a temporary archive under `target/cds` and deletes it; timings are machine-dependent |
| `17-flight-recorder/CustomEvents` | no flags; writes a temporary recording under `target/jfr` and deletes it |
| `18-off-heap-memory/OffHeap` | `-XX:NativeMemoryTracking=summary -XX:MaxDirectMemorySize=64m`; writes a temporary file under `target/offheap` and deletes it; the last line is machine-dependent |
| `19-thread-dumps/DeadlockDiagnosis` | no flags; builds a deliberate deadlock between daemon threads and exits in about a second |
| `20-nio-selectors/SelectorEcho` | no flags; one selector thread echoes for five virtual-thread clients on loopback and exits in about a second; the last line is machine-dependent |

## All examples

`scripts/run-examples.sh` compiles every example with `-Xlint:all -Werror` and runs each with the flags above. It is what the GitHub Actions workflow runs. On Windows, run it from Git Bash.

```bash
./scripts/run-examples.sh        # everything
./scripts/run-examples.sh 06     # only chapter 6
```

Several examples demonstrate races. They report what happened rather than asserting a particular outcome, because the point is that the outcome is not guaranteed.
