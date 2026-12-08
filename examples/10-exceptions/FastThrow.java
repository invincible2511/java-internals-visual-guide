/**
 * The same NullPointerException, thrown from the same line many times. Once C2 has compiled
 * the code and decided the throw is hot, it throws a preallocated exception that has no stack
 * trace and no message (OmitStackTraceInFastThrow, on by default).
 *
 *   java FastThrow.java
 *   java -XX:-OmitStackTraceInFastThrow FastThrow.java     every exception keeps its trace
 */
public class FastThrow {

    static final int THROWS = 1_000_000;

    static int length(String s) {
        return s.length();       // throws NullPointerException when s is null
    }

    public static void main(String[] args) {
        NullPointerException first = null;
        NullPointerException firstWithout = null;
        int firstWithoutAt = 0;
        NullPointerException previous = null;
        int withTrace = 0;
        int sameAsPrevious = 0;

        for (int i = 1; i <= THROWS; i++) {
            try {
                length(null);
            } catch (NullPointerException e) {
                if (first == null) {
                    first = e;
                }
                if (e.getStackTrace().length > 0) {
                    withTrace++;
                } else if (firstWithout == null) {
                    firstWithout = e;
                    firstWithoutAt = i;
                }
                if (e == previous) {
                    sameAsPrevious++;
                }
                previous = e;
            }
        }

        System.out.println("Throw #1");
        describe(first);
        if (firstWithout != null) {
            System.out.printf("%nThrow #%,d, the first without a stack trace%n", firstWithoutAt);
            describe(firstWithout);
        }
        System.out.printf("%n%,d throws: %,d with a stack trace, %,d without%n",
                THROWS, withTrace, THROWS - withTrace);
        System.out.printf("%,d throws were the same object as the throw before%n", sameAsPrevious);
    }

    static void describe(NullPointerException e) {
        System.out.println("   getMessage(): " + e.getMessage());
        System.out.println("   printStackTrace():");
        e.printStackTrace(System.out);
    }
}
