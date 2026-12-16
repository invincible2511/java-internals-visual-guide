/** Shows a counted loop delaying a safepoint when its poll is removed. Run with and without -XX:-UseCountedLoopSafepoints. */
public class TimeToSafepoint {

    static volatile boolean running = true;
    static volatile long sink;

    // An int-counted loop with no calls: the case where the JIT may omit the safepoint poll.
    static long spin(int iterations) {
        long x = 88172645463325252L;
        for (int i = 0; i < iterations; i++) {
            x ^= x << 13;
            x ^= x >>> 7;
            x ^= x << 17;
        }
        return x;
    }

    public static void main(String[] args) throws Exception {
        Thread worker = new Thread(() -> {
            while (running) {
                sink = spin(400_000_000);
            }
        }, "worker");
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(500); // let the loop be OSR-compiled and be deep inside one call

        long start = System.nanoTime();
        System.gc(); // needs every Java thread to reach a safepoint
        long ms = (System.nanoTime() - start) / 1_000_000;
        running = false;

        System.out.println("MACHINE-DEPENDENT: System.gc() took " + ms + " ms");
        System.out.println("waited for the loop to finish (more than 300 ms): " + (ms > 300));
    }
}
