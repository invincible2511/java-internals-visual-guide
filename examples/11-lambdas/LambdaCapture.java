import java.lang.reflect.Field;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

/**
 * What a lambda becomes at run time: the class the JVM generates for it, the fields that hold
 * captured values, when the same object is reused, when a method reference evaluates its
 * receiver, and how a lambda appears in a stack trace.
 *
 *   java LambdaCapture.java
 *
 * To see the invokedynamic call sites and the lambda$ methods javac writes:
 *   javac -d out LambdaCapture.java && javap -c -p out/LambdaCapture.class
 * To see the generated class's own frame in part 4:
 *   java -XX:+UnlockDiagnosticVMOptions -XX:+ShowHiddenFrames LambdaCapture.java
 */
public class LambdaCapture {

    private final int base;

    LambdaCapture(int base) {
        this.base = base;
    }

    static IntUnaryOperator doubler() {
        return x -> x * 2;                  // captures nothing
    }

    static IntUnaryOperator adder(int n) {
        return x -> x + n;                  // captures the local variable n
    }

    IntUnaryOperator offset() {
        return x -> x + base;               // reads a field, so it captures this
    }

    static IntUnaryOperator absolute() {
        return Math::abs;                   // a static method: nothing to capture
    }

    static Supplier<Integer> lengthOf(String s) {
        return s::length;                   // a bound receiver: captures s
    }

    static Function<String, Integer> length() {
        return String::length;              // an unbound receiver: the argument becomes the receiver
    }

    static String current = "short";

    public static void main(String[] args) {
        System.out.println("1. The class behind each lambda");
        describe("x -> x * 2", doubler());
        describe("x -> x + n", adder(10));
        describe("x -> x + base", new LambdaCapture(5).offset());
        describe("Math::abs", absolute());
        describe("s::length", lengthOf("hello"));
        String name = doubler().getClass().getName();
        try {
            Class.forName(name);
            System.out.println("   Class.forName found " + name);
        } catch (ClassNotFoundException e) {
            System.out.println("   Class.forName(\"" + name + "\") throws ClassNotFoundException");
        }

        System.out.println();
        System.out.println("2. Distinct objects from evaluating the same expression three times");
        distinct("x -> x * 2", doubler(), doubler(), doubler());
        distinct("x -> x + n", adder(10), adder(10), adder(10));
        distinct("String::length", length(), length(), length());
        distinct("s::length", lengthOf("hello"), lengthOf("hello"), lengthOf("hello"));

        System.out.println();
        System.out.println("3. When the receiver of a method reference is evaluated");
        current = "short";
        Supplier<Integer> reference = current::length;      // reads current now
        Supplier<Integer> lambda = () -> current.length();  // reads current on every get()
        current = "a much longer string";
        System.out.println("   current::length          get() = " + reference.get());
        System.out.println("   () -> current.length()   get() = " + lambda.get());
        String missing = null;
        try {
            Supplier<Integer> s = missing::length;
            System.out.println("   missing::length created " + s);
        } catch (NullPointerException e) {
            System.out.println("   missing::length          NullPointerException when the reference is evaluated");
        }
        Supplier<Integer> deferred = () -> missing.length();
        try {
            deferred.get();
        } catch (NullPointerException e) {
            System.out.println("   () -> missing.length()   created; NullPointerException only from get()");
        }

        System.out.println();
        System.out.println("4. The stack seen from inside a lambda (frames of this program only)");
        Runnable r = () -> {
            for (StackTraceElement frame : new Throwable().getStackTrace()) {
                if (frame.getClassName().startsWith("LambdaCapture")) {
                    System.out.println("   at " + frame);
                }
            }
        };
        r.run();
    }

    static void describe(String expression, Object function) {
        Class<?> c = function.getClass();
        StringBuilder fields = new StringBuilder();
        for (Field f : c.getDeclaredFields()) {
            fields.append(fields.isEmpty() ? "" : ", ").append(f.getType().getSimpleName()).append(' ').append(f.getName());
        }
        System.out.printf("   %-14s %s%n", expression, c.getName());
        System.out.printf("   %-14s hidden: %b, fields: %s%n", "", c.isHidden(), fields.isEmpty() ? "none" : fields);
    }

    static void distinct(String expression, Object... evaluations) {
        Set<Object> objects = Collections.newSetFromMap(new IdentityHashMap<>());
        Collections.addAll(objects, evaluations);
        System.out.printf("   %-15s %d evaluations -> %d distinct object(s)%n", expression, evaluations.length, objects.size());
    }
}
