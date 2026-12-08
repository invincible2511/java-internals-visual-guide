import java.util.function.Supplier;

/**
 * What creating an exception costs: the stack is captured when the exception is constructed,
 * so the cost grows with the depth of the stack. Then StackWalker as a cheaper way to ask
 * "who called me".
 *
 *   java ExceptionCost.java
 *
 * The timings are a rough measurement with System.nanoTime, not a JMH benchmark. The
 * differences are large enough to see anyway; the exact numbers depend on your machine.
 * Try -XX:MaxJavaStackTraceDepth=50 and watch section 1 and the deep rows of section 2 change.
 */
public class ExceptionCost {

    /** An exception that skips stack capture, using the constructor Throwable provides for it. */
    static class StacklessException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        StacklessException() {
            super(null, null, false, false);
        }
    }

    static long sink;     // results go here so the JIT cannot discard the work

    /** Calls action with depth extra frames on the stack. */
    static <T> T atDepth(int depth, Supplier<T> action) {
        return depth == 0 ? action.get() : atDepth(depth - 1, action);
    }

    public static void main(String[] args) {
        System.out.println("1. Frames recorded in the stack trace (MaxJavaStackTraceDepth limits it)");
        for (int depth : new int[] {10, 100, 1_000, 2_000}) {
            int frames = atDepth(depth, () -> new RuntimeException().getStackTrace().length);
            System.out.printf("   %,5d extra frames on the stack -> getStackTrace().length = %,d%n", depth, frames);
        }

        System.out.println();
        System.out.println("2. Average time per operation, at three stack depths");
        System.out.println("   depth   new RuntimeException()   + getStackTrace()   stackless exception");
        for (int round = 0; round < 2; round++) {   // the first round is warm-up
            for (int depth : new int[] {10, 100, 1_000}) {
                long create = atDepth(depth, () -> time(20_000, () -> new RuntimeException()));
                long trace = atDepth(depth, () -> time(2_000, () -> new RuntimeException().getStackTrace()));
                long stackless = atDepth(depth, () -> time(20_000, StacklessException::new));
                if (round == 1) {
                    System.out.printf("   %,5d   %,17d ns   %,14d ns   %,16d ns%n", depth, create, trace, stackless);
                }
            }
        }

        System.out.println();
        System.out.println("3. Finding the calling method, 1,000 frames deep");
        for (int round = 0; round < 2; round++) {
            long viaThrowable = atDepth(1_000, () -> time(2_000, ExceptionCost::callerViaThrowable));
            long viaWalker = atDepth(1_000, () -> time(2_000, ExceptionCost::callerViaStackWalker));
            if (round == 1) {
                System.out.printf("   new Throwable().getStackTrace()[1]   %,8d ns  -> %s%n",
                        viaThrowable, callerViaThrowable());
                System.out.printf("   StackWalker, first frame after mine  %,8d ns  -> %s%n",
                        viaWalker, callerViaStackWalker());
            }
        }
        if (sink == 42) {
            System.out.println();   // never true in practice; keeps sink alive
        }
    }

    static String callerViaThrowable() {
        StackTraceElement caller = new Throwable().getStackTrace()[1];
        return caller.getMethodName();
    }

    static final StackWalker WALKER = StackWalker.getInstance();

    static String callerViaStackWalker() {
        return WALKER.walk(frames -> frames.skip(1).findFirst()).orElseThrow().getMethodName();
    }

    /** Average nanoseconds per call of action over n calls. */
    static long time(int n, Supplier<?> action) {
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            sink += System.identityHashCode(action.get());
        }
        return (System.nanoTime() - start) / n;
    }
}
