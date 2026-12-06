import java.util.concurrent.atomic.AtomicInteger;

/**
 * The "store buffering" litmus test. Two threads each write one variable and then read the other:
 *
 *   thread A: x = 1; r1 = y;        thread B: y = 1; r2 = x;
 *
 * If every action happened in some single interleaving, at least one thread would see the
 * other's write, so r1 == 0 && r2 == 0 would be impossible. With plain fields the Java Memory
 * Model allows it, and real hardware produces it (on x86, stores wait in a store buffer while
 * the later load runs). With volatile fields the JMM forbids it.
 *
 *   java StoreBuffering.java
 *
 * Counts depend on the CPU and timing; the plain count can occasionally be zero on a short run.
 * Use jcstress (https://github.com/openjdk/jcstress) for serious testing of this kind.
 */
public class StoreBuffering {

    static final int ROUNDS = 200_000;

    static int x, y;
    static volatile int vx, vy;
    static int r1, r2;

    static volatile int round = -1;
    static final AtomicInteger finished = new AtomicInteger();

    public static void main(String[] args) throws InterruptedException {
        System.out.println("plain fields:    both reads saw 0 in " + run(false) + " of " + ROUNDS + " rounds");
        System.out.println("volatile fields: both reads saw 0 in " + run(true) + " of " + ROUNDS + " rounds");
    }

    static int run(boolean useVolatile) throws InterruptedException {
        round = -1;
        Thread a = new Thread(() -> {
            for (int i = 0; i < ROUNDS; i++) {
                while (round != i) { Thread.onSpinWait(); }
                if (useVolatile) { vx = 1; r1 = vy; } else { x = 1; r1 = y; }
                finished.incrementAndGet();
            }
        });
        Thread b = new Thread(() -> {
            for (int i = 0; i < ROUNDS; i++) {
                while (round != i) { Thread.onSpinWait(); }
                if (useVolatile) { vy = 1; r2 = vx; } else { y = 1; r2 = x; }
                finished.incrementAndGet();
            }
        });
        a.start();
        b.start();

        int bothZero = 0;
        for (int i = 0; i < ROUNDS; i++) {
            x = 0; y = 0; vx = 0; vy = 0; r1 = -1; r2 = -1;
            finished.set(0);
            round = i;                          // volatile write: releases the reset above
            while (finished.get() != 2) { Thread.onSpinWait(); }
            if (r1 == 0 && r2 == 0) {
                bothZero++;
            }
        }
        a.join();
        b.join();
        return bothZero;
    }
}
