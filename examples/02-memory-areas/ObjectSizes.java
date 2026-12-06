import java.lang.management.ManagementFactory;

/**
 * Estimates the heap size of a few object shapes by counting bytes allocated by this thread.
 * No agents or libraries: it relies on com.sun.management.ThreadMXBean, which HotSpot provides.
 *
 *   java ObjectSizes.java
 *   java -XX:-UseCompressedOops ObjectSizes.java
 *   java -XX:-UseCompressedClassPointers ObjectSizes.java
 *
 * For exact field offsets use JOL (https://github.com/openjdk/jol). This program only shows
 * totals, which is enough to see headers, padding and alignment at work.
 */
public class ObjectSizes {

    static final int COUNT = 100_000;

    static class Empty {}
    static class OneInt { int a; }
    static class OneLong { long a; }
    static class IntAndLong { int a; long b; }
    static class ByteIntLong { byte a; int b; long c; }
    static class OneRef { Object a; }

    interface Factory { Object create(); }

    static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] args) {
        // Warm up so class loading and lambda linkage are not counted.
        for (int i = 0; i < 3; i++) {
            run(false);
        }
        System.out.println("UseCompressedOops=" + flag("UseCompressedOops")
                + "  UseCompressedClassPointers=" + flag("UseCompressedClassPointers"));
        run(true);
    }

    static void run(boolean print) {
        measure(print, "new Object()", Object::new);
        measure(print, "class Empty {}", Empty::new);
        measure(print, "class { int }", OneInt::new);
        measure(print, "class { long }", OneLong::new);
        measure(print, "class { int; long }", IntAndLong::new);
        measure(print, "class { byte; int; long }", ByteIntLong::new);
        measure(print, "class { Object ref }", OneRef::new);
        measure(print, "new int[0]", () -> new int[0]);
        measure(print, "new int[3]", () -> new int[3]);
        measure(print, "new long[1]", () -> new long[1]);
        measure(print, "new byte[17]", () -> new byte[17]);
    }

    static void measure(boolean print, String label, Factory factory) {
        Object[] keep = new Object[COUNT];   // allocated before measuring, so not counted
        long before = THREADS.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < COUNT; i++) {
            keep[i] = factory.create();      // stored, so escape analysis cannot remove it
        }
        long after = THREADS.getCurrentThreadAllocatedBytes();
        if (print) {
            double perObject = (after - before) / (double) COUNT;
            System.out.printf("  %-28s ~%.0f bytes%n", label, perObject);
        }
    }

    static String flag(String name) {
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
        return bean.getVMOption(name).getValue();
    }
}
