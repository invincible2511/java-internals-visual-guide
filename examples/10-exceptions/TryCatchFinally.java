/**
 * How try, catch and finally run, and what try-with-resources does with a second exception.
 *
 *   java TryCatchFinally.java
 *
 * To see the exception table and the copies of the finally block javac emits:
 *   javac -d out TryCatchFinally.java && javap -c -p out/TryCatchFinally.class
 */
public class TryCatchFinally {

    static int finallyRuns = 0;

    static int parse(String s) {
        try {
            return Integer.parseInt(s.strip());   // NullPointerException if s is null
        } catch (NumberFormatException e) {
            return -1;
        } finally {
            finallyRuns++;
        }
    }

    /** A resource whose close() fails, like a stream whose final flush hits a closed socket. */
    static class Resource implements AutoCloseable {
        void use() {
            throw new IllegalArgumentException("from the body");
        }

        @Override
        public void close() {
            throw new IllegalStateException("from close()");
        }
    }

    static void withTryFinally() {
        Resource r = new Resource();
        try {
            r.use();
        } finally {
            r.close();
        }
    }

    static void withTryWithResources() {
        try (Resource r = new Resource()) {
            r.use();
        }
    }

    public static void main(String[] args) {
        System.out.println("1. One method, three exits, and finally runs on each");
        for (String s : new String[] {"42", "forty-two", null}) {
            try {
                System.out.printf("   parse(%s) returned %d", s == null ? "null" : '"' + s + '"', parse(s));
            } catch (RuntimeException e) {
                System.out.printf("   parse(null) threw %s", e.getClass().getSimpleName());
            }
            System.out.printf(", finally has run %d time(s)%n", finallyRuns);
        }

        System.out.println();
        System.out.println("2. The body throws, then close() throws as well");
        report("try/finally", TryCatchFinally::withTryFinally);
        report("try-with-resources", TryCatchFinally::withTryWithResources);
    }

    static void report(String label, Runnable code) {
        try {
            code.run();
        } catch (RuntimeException e) {
            System.out.printf("   %-19s caught: %s%n", label, e);
            for (Throwable s : e.getSuppressed()) {
                System.out.printf("   %-19s suppressed: %s%n", "", s);
            }
        }
    }
}
