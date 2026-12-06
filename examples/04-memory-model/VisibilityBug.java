/**
 * A worker spins on a stop flag that another thread clears. With a plain field nothing
 * forces the worker to see the write, and once the JIT compiles the loop it is allowed to
 * read the field once and never again. With a volatile field the write must become visible.
 *
 *   java VisibilityBug.java
 *
 * The plain case is a data race, so the Java Memory Model permits either outcome. On HotSpot
 * with the JIT enabled it usually never stops; with -Xint it usually does. Neither result is
 * a guarantee, which is the point: correct code cannot depend on luck.
 */
public class VisibilityBug {

    static boolean plainRunning = true;
    static volatile boolean volatileRunning = true;

    public static void main(String[] args) throws InterruptedException {
        Thread plain = new Thread(() -> {
            long spins = 0;
            while (plainRunning) {
                spins++;
            }
            System.out.println("  plain worker saw the write after " + spins + " spins");
        }, "plain-worker");

        Thread withVolatile = new Thread(() -> {
            long spins = 0;
            while (volatileRunning) {
                spins++;
            }
            System.out.println("  volatile worker saw the write after " + spins + " spins");
        }, "volatile-worker");

        // Daemon threads cannot keep the JVM alive if a worker never sees the write.
        plain.setDaemon(true);
        withVolatile.setDaemon(true);
        plain.start();
        withVolatile.start();

        Thread.sleep(1_000);           // long enough for the loops to be JIT-compiled
        System.out.println("main: clearing both flags");
        plainRunning = false;
        volatileRunning = false;

        withVolatile.join(2_000);
        plain.join(2_000);
        System.out.println("volatile worker still running after 2 s: " + withVolatile.isAlive());
        System.out.println("plain worker still running after 2 s:    " + plain.isAlive());
    }
}
