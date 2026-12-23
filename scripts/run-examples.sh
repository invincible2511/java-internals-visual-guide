#!/usr/bin/env bash
# Compiles every example with javac -Werror, then runs each one with the JVM flags its
# chapter uses. Fails if anything does not compile, exits non-zero, or runs too long.
#
#   ./scripts/run-examples.sh            compile and run everything
#   ./scripts/run-examples.sh 06         only examples whose directory starts with 06
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
out="$root/target/examples"
filter="${1:-}"

# directory | main class | JVM flags
examples=(
  "01-bytecode-and-jit|BytecodeTour|"
  "01-bytecode-and-jit|ClassLoaders|"
  "01-bytecode-and-jit|TieredCompilation|-XX:+PrintCompilation"
  "02-memory-areas|MemoryAreas|"
  "02-memory-areas|ObjectSizes|"
  "02-memory-areas|StackDepth|"
  "03-garbage-collection|AllocationChurn|-Xmx128m -Xlog:gc"
  "03-garbage-collection|AllocationChurn|-Xmx128m -XX:+UseZGC -XX:+ZGenerational -Xlog:gc"
  "04-memory-model|VisibilityBug|"
  "04-memory-model|StoreBuffering|"
  "05-locks|Counters|"
  "05-locks|DeadlockDetection|"
  "06-virtual-threads|MountUnmount|"
  "06-virtual-threads|Pinning|-Djdk.virtualThreadScheduler.parallelism=1 -Djdk.tracePinnedThreads=short"
  "07-executors|WhoRunsWhat|"
  "07-executors|LostExceptions|"
  "08-hashmap|HashMapTrace|--add-opens java.base/java.util=ALL-UNNAMED"
  "08-hashmap|ConcurrentPuts|"
  "09-strings|StringLayout|--add-opens java.base/java.lang=ALL-UNNAMED"
  "09-strings|StringPool|"
  "09-strings|Deduplication|--add-opens java.base/java.lang=ALL-UNNAMED"
  "09-strings|Deduplication|--add-opens java.base/java.lang=ALL-UNNAMED -XX:+UseStringDeduplication"
  "10-exceptions|TryCatchFinally|"
  "10-exceptions|ExceptionCost|"
  "10-exceptions|FastThrow|"
  "10-exceptions|FastThrow|-XX:-OmitStackTraceInFastThrow"
  "11-lambdas|LambdaCapture|"
  "11-lambdas|LambdaCapture|-XX:+UnlockDiagnosticVMOptions -XX:+ShowHiddenFrames"
  "11-lambdas|LambdaLinkage|"
  "12-records-sealed-switch|RecordInternals|"
  "12-records-sealed-switch|PatternSwitch|"
  "13-jit-inlining-escape|InliningAndDeopt|"
  "13-jit-inlining-escape|EscapeAnalysis|"
  "13-jit-inlining-escape|EscapeAnalysis|-XX:-DoEscapeAnalysis"
  "14-reflection-handles|InvokePaths|"
  "14-reflection-handles|VarHandleModes|"
  "15-safepoints|SafepointTrigger|-Xlog:safepoint -Xlog:handshake"
  "15-safepoints|TimeToSafepoint|-XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=0 -Xlog:safepoint"
  "15-safepoints|TimeToSafepoint|-XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=0 -XX:-UseCountedLoopSafepoints -XX:LoopStripMiningIter=0 -Xlog:safepoint"
  "16-class-data-sharing|AppCds|"
  "17-flight-recorder|CustomEvents|"
  "18-off-heap-memory|OffHeap|-XX:NativeMemoryTracking=summary -XX:MaxDirectMemorySize=64m"
  "19-thread-dumps|DeadlockDiagnosis|"
  "20-nio-selectors|SelectorEcho|"
)

java -version 2>&1 | head -1

for dir in "$root"/examples/*/; do
  name="$(basename "$dir")"
  [[ -n "$filter" && "$name" != "$filter"* ]] && continue
  echo "== compile $name"
  mkdir -p "$out/$name"
  javac --release 21 -Xlint:all -Werror -d "$out/$name" "$dir"*.java
done

for entry in "${examples[@]}"; do
  IFS='|' read -r dir main flags <<< "$entry"
  [[ -n "$filter" && "$dir" != "$filter"* ]] && continue
  echo
  echo "== run $dir/$main ${flags}"
  # shellcheck disable=SC2086  # flags are intentionally word-split
  if [[ "$flags" == *PrintCompilation* ]]; then
    # The compilation log covers the whole JDK; keep only this program's lines.
    log="$out/$dir/$main.log"
    timeout 120 java $flags -cp "$out/$dir" "$main" > "$log"
    grep -E "$main::" "$log" || true
  else
    timeout 120 java $flags -cp "$out/$dir" "$main"
  fi
done

echo
echo "All examples compiled and ran."
