import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Prints the thread that runs each stage of a few CompletableFuture pipelines.
 *
 *   java WhoRunsWhat.java
 *
 * Rules shown here:
 *  - supplyAsync(fn, executor) runs fn on that executor.
 *  - A non-async stage (thenApply) runs on whichever thread completes the previous stage,
 *    or on the caller if the previous stage is already complete when the stage is added.
 *  - An async stage (thenApplyAsync) without an executor runs on ForkJoinPool.commonPool().
 */
public class WhoRunsWhat {

    public static void main(String[] args) throws Exception {
        AtomicInteger counter = new AtomicInteger();
        ExecutorService io = Executors.newFixedThreadPool(2, r -> new Thread(r, "io-" + counter.incrementAndGet()));
        try {
            System.out.println("1. Stage added before the source completes");
            CountDownLatch gate = new CountDownLatch(1);
            CompletableFuture<Integer> pending = CompletableFuture.supplyAsync(() -> {
                await(gate);
                return log("supplyAsync", 20);
            }, io);
            CompletableFuture<Integer> chained = pending.thenApply(x -> log("thenApply", x + 1));
            gate.countDown();                       // let the source finish now
            chained.join();

            System.out.println();
            System.out.println("2. Stage added after the source completed");
            CompletableFuture<Integer> done = CompletableFuture.supplyAsync(() -> log("supplyAsync", 1), io);
            done.join();
            done.thenApply(x -> log("thenApply", x + 1)).join();

            System.out.println();
            System.out.println("3. Async stages");
            CompletableFuture.supplyAsync(() -> log("supplyAsync", 1), io)
                    .thenApplyAsync(x -> log("thenApplyAsync (no executor)", x + 1))
                    .thenApplyAsync(x -> log("thenApplyAsync (io)", x + 1), io)
                    .join();

            System.out.println();
            System.out.println("4. Failure skips thenApply and reaches the handler");
            String result = CompletableFuture.supplyAsync(() -> {
                        if (true) throw new IllegalStateException("boom");
                        return "unreachable";
                    }, io)
                    .thenApply(s -> log("thenApply (skipped)", s))
                    .exceptionally(e -> "recovered from " + e)
                    .join();
            System.out.println("  " + result);

            System.out.println();
            System.out.println("5. Fan out and join");
            var a = CompletableFuture.supplyAsync(() -> log("price", 40), io);
            var b = CompletableFuture.supplyAsync(() -> log("tax", 2), io);
            int total = a.thenCombine(b, Integer::sum).join();
            System.out.println("  total " + total);
        } finally {
            io.shutdown();
        }
    }

    static <T> T log(String stage, T value) {
        System.out.printf("  %-30s on %s%n", stage, Thread.currentThread().getName());
        return value;
    }

    static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
