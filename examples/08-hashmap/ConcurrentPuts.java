import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Four threads put distinct keys into one shared map at the same time.
 * HashMap is not thread-safe: entries go missing, an exception is thrown, or a thread spins
 * forever inside a corrupted bucket. ConcurrentHashMap keeps every entry.
 *
 *   java ConcurrentPuts.java
 *
 * The HashMap outcome differs on every run and can even come out right by luck. Writer
 * threads are daemons with a time limit, so a stuck one cannot keep the JVM alive.
 */
public class ConcurrentPuts {

    static final int THREADS = 4;
    static final int PER_THREAD = 50_000;
    static final long TIME_LIMIT_MS = 5_000;

    public static void main(String[] args) throws InterruptedException {
        System.out.printf("expected size %,d%n", THREADS * PER_THREAD);
        for (int run = 1; run <= 3; run++) {
            String outcome = fill(new HashMap<>());
            System.out.printf("run %d  HashMap: %s%n", run, outcome);
            if (outcome.contains("stuck")) {
                break;    // stuck threads keep burning CPU; don't start more
            }
        }
        System.out.printf("       ConcurrentHashMap: %s%n", fill(new ConcurrentHashMap<>()));

        Map<String, Integer> counts = new ConcurrentHashMap<>();
        Thread[] threads = new Thread[THREADS];
        for (int t = 0; t < THREADS; t++) {
            threads[t] = new Thread(() -> {
                for (int i = 0; i < PER_THREAD; i++) {
                    counts.merge(i % 2 == 0 ? "even" : "odd", 1, Integer::sum);   // atomic per key
                }
            });
            threads[t].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        System.out.println("merge() counts: " + counts);
    }

    static String fill(Map<Integer, Integer> map) throws InterruptedException {
        Thread[] threads = new Thread[THREADS];
        Throwable[] failure = new Throwable[1];
        for (int t = 0; t < THREADS; t++) {
            int base = t * PER_THREAD;
            threads[t] = new Thread(() -> {
                for (int i = 0; i < PER_THREAD; i++) {
                    map.put(base + i, i);
                }
            });
            threads[t].setDaemon(true);
            threads[t].setUncaughtExceptionHandler((th, e) -> failure[0] = e);
            threads[t].start();
        }
        long deadline = System.currentTimeMillis() + TIME_LIMIT_MS;
        int stuck = 0;
        for (Thread t : threads) {
            t.join(Math.max(1, deadline - System.currentTimeMillis()));
            if (t.isAlive()) {
                stuck++;
            }
        }
        if (stuck > 0) {
            return stuck + " writer thread(s) stuck after " + TIME_LIMIT_MS + " ms (an infinite loop in a corrupted bucket)";
        }
        String result = String.format("size %,d", map.size());
        return failure[0] == null ? result : result + ", and a writer threw " + failure[0];
    }
}
