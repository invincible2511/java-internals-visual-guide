import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

public class EscapeAnalysis {
    record Point(int x, int y) {}

    static Point kept;

    static long sumLocal(int n) {
        long sum = 0;
        for (int i = 0; i < n; i++) {
            Point p = new Point(i, i + 1);
            sum += p.x() + p.y();
        }
        return sum;
    }

    static long sumEscaping(int n) {
        long sum = 0;
        for (int i = 0; i < n; i++) {
            Point p = new Point(i, i + 1);
            kept = p;
            sum += p.x() + p.y();
        }
        return sum;
    }

    interface Work { long run(int n); }

    static long bytesFor(Work w, int n) {
        ThreadMXBean mx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().threadId();
        long before = mx.getThreadAllocatedBytes(id);
        long r = w.run(n);
        long after = mx.getThreadAllocatedBytes(id);
        if (r == 42) System.out.println();
        return after - before;
    }

    public static void main(String[] args) {
        int n = 5_000_000;
        for (int i = 0; i < 20; i++) {
            sumLocal(100_000);
            sumEscaping(100_000);
        }
        long local = bytesFor(EscapeAnalysis::sumLocal, n);
        long escaping = bytesFor(EscapeAnalysis::sumEscaping, n);
        System.out.println("iterations:                " + n);
        System.out.println("object that stays local:   " + local / n + " bytes per iteration");
        System.out.println("object stored in a static: " + escaping / n + " bytes per iteration");
    }
}
