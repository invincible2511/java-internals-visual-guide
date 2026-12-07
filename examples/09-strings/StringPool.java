import java.lang.management.ManagementFactory;

/**
 * Which strings are the same object: literals, constant expressions, run-time concatenation,
 * new String(...) and intern(). Then what += in a loop costs compared with a StringBuilder.
 *
 *   java StringPool.java
 *
 * == is used on purpose here to show object identity. Compare string contents with equals.
 * To see the invokedynamic call site javac emits for concatenation:
 *   javac -d out StringPool.java && javap -c -v -p out/StringPool.class
 */
public class StringPool {

    /** A separate class file with its own constant pool. */
    static class Other {
        static String greeting() {
            return "hello";
        }
    }

    public static void main(String[] args) {
        String literal = "hello";
        String hel = "hel";                // not final, so hel + "lo" is computed at run time
        final String helConst = "hel";     // a constant variable (final, initialised with a constant)

        System.out.println("1. Identity (==) of strings equal to \"hello\"");
        show("\"hello\" == \"hello\"", literal == "hello");
        show("\"hello\" == Other.greeting() (another class)", literal == Other.greeting());
        show("\"hello\" == \"hel\" + \"lo\"", literal == "hel" + "lo");
        show("\"hello\" == helConst + \"lo\"", literal == helConst + "lo");
        show("\"hello\" == hel + \"lo\"", literal == hel + "lo");
        show("\"hello\" == (hel + \"lo\").intern()", literal == (hel + "lo").intern());
        show("\"hello\" == new String(\"hello\")", literal == new String("hello"));
        show("\"hello\".equals(new String(\"hello\"))", literal.equals(new String("hello")));

        System.out.println();
        System.out.println("2. Building a 20,000-character string one character at a time");
        int n = 20_000;
        for (int round = 0; round < 2; round++) {    // the first round includes call-site linkage
            long before = allocated();
            String s = "";
            for (int i = 0; i < n; i++) {
                s += "x";                            // a new String (and byte[]) every iteration
            }
            long plus = allocated() - before;

            before = allocated();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                sb.append('x');                      // appends into a growing buffer
            }
            String t = sb.toString();
            long builder = allocated() - before;

            if (round == 1) {
                System.out.printf("   s += \"x\"        allocated %,13d bytes (result length %,d)%n", plus, s.length());
                System.out.printf("   StringBuilder   allocated %,13d bytes (result length %,d)%n", builder, t.length());
            }
        }
    }

    static void show(String expression, boolean result) {
        System.out.printf("   %-44s %b%n", expression, result);
    }

    static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean())
                .getCurrentThreadAllocatedBytes();
    }
}
