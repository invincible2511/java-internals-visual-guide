/**
 * Each thread has its own stack of frames. This program recurses until the stack overflows
 * and reports roughly how deep it got, first on the main thread and then on threads created
 * with an explicit stack size.
 *
 *   java StackDepth.java
 *   java -Xss512k StackDepth.java      (changes the default for new threads, and usually main)
 *
 * Depths vary from run to run: interpreted frames are larger than compiled ones, and the
 * JIT may compile the method part-way through. Treat the numbers as orders of magnitude.
 */
public class StackDepth {

    static int depth;

    static void recurse(long a, long b) {
        depth++;
        recurse(a + 1, b + 1);
    }

    static int measure() {
        depth = 0;
        try {
            recurse(0, 0);
        } catch (StackOverflowError expected) {
            // The frames are unwound by now, so there is room to return normally.
        }
        return depth;
    }

    public static void main(String[] args) throws InterruptedException {
        System.out.printf("main thread:            depth ~%,d%n", measure());
        for (long size : new long[] {256 * 1024, 1024 * 1024, 4 * 1024 * 1024}) {
            int[] result = new int[1];
            Thread t = new Thread(null, () -> result[0] = measure(), "sized", size);
            t.start();
            t.join();
            System.out.printf("thread with %,9d B: depth ~%,d%n", size, result[0]);
        }
    }
}
