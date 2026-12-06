import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Several threads increment one counter. count++ is a read, an add and a write, so without
 * mutual exclusion two threads can read the same value and one increment is lost.
 *
 *   java Counters.java
 *
 * The timings are printed only to show that every correct option has a cost; they are not a
 * benchmark (use JMH for that) and will vary a lot between machines.
 */
public class Counters {

    static final int THREADS = 4;
    static final int PER_THREAD = 1_000_000;

    interface Counter {
        void increment();
        long get();
    }

    static class Plain implements Counter {
        long count;
        public void increment() { count++; }
        public long get() { return count; }
    }

    static class VolatileOnly implements Counter {
        volatile long count;
        public void increment() { count++; }   // visible, but still not atomic
        public long get() { return count; }
    }

    static class Synchronized implements Counter {
        long count;
        public synchronized void increment() { count++; }
        public synchronized long get() { return count; }
    }

    static class Locked implements Counter {
        final ReentrantLock lock = new ReentrantLock();
        long count;
        public void increment() {
            lock.lock();
            try {
                count++;
            } finally {
                lock.unlock();
            }
        }
        public long get() {
            lock.lock();
            try {
                return count;
            } finally {
                lock.unlock();
            }
        }
    }

    static class Atomic implements Counter {
        final AtomicLong count = new AtomicLong();
        public void increment() { count.incrementAndGet(); }
        public long get() { return count.get(); }
    }

    static class Adder implements Counter {
        final LongAdder count = new LongAdder();
        public void increment() { count.increment(); }
        public long get() { return count.sum(); }
    }

    public static void main(String[] args) throws InterruptedException {
        long expected = (long) THREADS * PER_THREAD;
        System.out.printf("%d threads x %,d increments, expected %,d%n%n", THREADS, PER_THREAD, expected);
        for (Counter counter : List.of(new Plain(), new VolatileOnly(), new Synchronized(),
                new Locked(), new Atomic(), new Adder())) {
            long start = System.nanoTime();
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                Thread thread = new Thread(() -> {
                    for (int i = 0; i < PER_THREAD; i++) {
                        counter.increment();
                    }
                });
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();     // join gives main a happens-before edge to each thread's writes
            }
            long millis = (System.nanoTime() - start) / 1_000_000;
            long got = counter.get();
            System.out.printf("%-13s %,11d  lost %,11d  %5d ms%n",
                    counter.getClass().getSimpleName(), got, expected - got, millis);
        }
    }
}
