import java.lang.management.ClassLoadingMXBean;
import java.lang.management.ManagementFactory;
import java.util.function.Supplier;

/**
 * What linking costs: the first evaluation of each lambda expression runs its bootstrap method,
 * which generates and defines a class; every later evaluation goes straight to the linked call
 * site. An anonymous class is compiled ahead of time and only has to be loaded.
 *
 *   java LambdaLinkage.java
 *
 * The timings are a rough measurement with System.nanoTime, not a JMH benchmark. The numbers
 * depend on your machine; the gap between first and second evaluations is the point.
 * Add -Xlog:class+load to see the generated classes being defined.
 */
public class LambdaLinkage {

    static Supplier<String> plain() {
        return () -> "plain";
    }

    static Supplier<String> capturing(String s) {
        return () -> s;
    }

    static Supplier<String> reference(String s) {
        return s::trim;
    }

    static Supplier<String> anonymous() {
        return new Supplier<>() {
            @Override
            public String get() {
                return "anonymous";
            }
        };
    }

    static final ClassLoadingMXBean CLASSES = ManagementFactory.getClassLoadingMXBean();

    record Sample(String label, long firstNanos, long firstClasses, long secondNanos, long secondClasses) { }

    static int next;
    static final Sample[] samples = new Sample[4];

    public static void main(String[] args) {
        // Measure everything first and print afterwards, so printing does not link anything in between.
        measure("a non-capturing lambda", 0);
        measure("a capturing lambda", 1);
        measure("a bound method reference", 2);
        measure("an anonymous class", 3);

        System.out.println("Evaluating each expression for the first and the second time");
        System.out.println("   expression                   first evaluation    second evaluation");
        for (Sample s : samples) {
            System.out.printf("   %-26s %,10d ns %4d cl  %,10d ns %4d cl%n",
                    s.label(), s.firstNanos(), s.firstClasses(), s.secondNanos(), s.secondClasses());
        }
        System.out.println("   (cl = classes loaded or defined during the evaluation)");
    }

    /** A switch rather than a lambda per case, so that nothing is linked before it is measured. */
    static Supplier<String> evaluate(int which) {
        return switch (which) {
            case 0 -> plain();
            case 1 -> capturing("x");
            case 2 -> reference(" x ");
            default -> anonymous();
        };
    }

    static void measure(String label, int which) {
        long[] nanos = new long[2];
        long[] classes = new long[2];
        for (int i = 0; i < 2; i++) {
            long loadedBefore = CLASSES.getTotalLoadedClassCount();
            long start = System.nanoTime();
            Supplier<String> result = evaluate(which);
            nanos[i] = System.nanoTime() - start;
            classes[i] = CLASSES.getTotalLoadedClassCount() - loadedBefore;
            if (result.get().isEmpty()) {
                throw new AssertionError();
            }
        }
        samples[next++] = new Sample(label, nanos[0], classes[0], nanos[1], classes[1]);
    }
}
