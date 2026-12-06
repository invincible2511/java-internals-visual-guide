import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Allocates a steady stream of short-lived objects while keeping a bounded window of
 * longer-lived ones, which is the pattern generational collectors are built for.
 * Run it with GC logging and a small heap so collections happen quickly:
 *
 *   java -Xmx128m -Xlog:gc AllocationChurn.java
 *   java -Xmx128m -Xlog:gc* AllocationChurn.java              (much more detail)
 *   java -Xmx128m -XX:+UseZGC -XX:+ZGenerational -Xlog:gc AllocationChurn.java
 *   java -Xmx128m -XX:+UseSerialGC -Xlog:gc AllocationChurn.java
 */
public class AllocationChurn {

    public static void main(String[] args) {
        int windowSize = 20_000;              // objects that survive for a while
        Deque<byte[]> window = new ArrayDeque<>(windowSize);
        long checksum = 0;

        for (int i = 0; i < 3_000_000; i++) {
            byte[] temp = new byte[64];       // dies almost immediately
            temp[i % 64] = (byte) i;
            checksum += temp[i % 64];

            if (i % 10 == 0) {                // one in ten lives longer
                window.addLast(new byte[1024]);
                if (window.size() > windowSize) {
                    window.removeFirst();     // now unreachable, eventually old garbage
                }
            }
        }
        System.out.println("done, checksum " + checksum + ", window " + window.size());
    }
}
