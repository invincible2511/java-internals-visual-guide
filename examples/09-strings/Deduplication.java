import java.lang.reflect.Field;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Builds many equal but separate String objects, keeps them alive through several GCs,
 * and counts how many distinct backing byte arrays they use. With string deduplication
 * the GC points equal strings at one shared array; the String objects stay distinct.
 *
 *   java --add-opens java.base/java.lang=ALL-UNNAMED Deduplication.java
 *   java --add-opens java.base/java.lang=ALL-UNNAMED -XX:+UseStringDeduplication Deduplication.java
 *
 * Add -Xlog:stringdedup to see the deduplication thread's statistics. Deduplication runs in
 * the background, so the program polls for a few seconds and reports what it saw.
 * Reading String's private field is for illustration only; its name is an OpenJDK detail.
 */
public class Deduplication {

    static final int COUNT = 10_000;
    static final int DISTINCT_VALUES = 10;
    static final long TIME_LIMIT_MS = 5_000;

    static final Field VALUE;
    static {
        try {
            VALUE = String.class.getDeclaredField("value");
            VALUE.setAccessible(true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException(
                    "Run with --add-opens java.base/java.lang=ALL-UNNAMED", e);
        }
    }

    public static void main(String[] args) throws Exception {
        String[] strings = new String[COUNT];
        for (int i = 0; i < COUNT; i++) {
            // new String(char[]) copies, so every String gets its own new array.
            strings[i] = new String(("customer-status-" + (i % DISTINCT_VALUES)).toCharArray());
        }

        System.out.println("UseStringDeduplication=" + flag("UseStringDeduplication"));
        System.out.printf("%,d strings, %d distinct values, %,d distinct String objects%n",
                COUNT, DISTINCT_VALUES, distinctObjects(strings));
        System.out.printf("  before any GC:  %,6d distinct byte[] arrays%n", distinctArrays(strings));

        long deadline = System.currentTimeMillis() + TIME_LIMIT_MS;
        int gcs = 0;
        int arrays;
        do {
            System.gc();    // each GC ages the strings; dedup candidates are found during GC
            gcs++;
            Thread.sleep(100);
            arrays = distinctArrays(strings);
        } while (arrays > DISTINCT_VALUES && System.currentTimeMillis() < deadline);
        System.out.printf("  after %2d GC(s): %,6d distinct byte[] arrays%n", gcs, arrays);
        System.out.printf("  strings[0] == strings[%d]: %b, equals: %b%n", DISTINCT_VALUES,
                strings[0] == strings[DISTINCT_VALUES], strings[0].equals(strings[DISTINCT_VALUES]));
    }

    static int distinctArrays(String[] strings) throws IllegalAccessException {
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        for (String s : strings) {
            seen.put(VALUE.get(s), Boolean.TRUE);
        }
        return seen.size();
    }

    static int distinctObjects(String[] strings) {
        Map<Object, Boolean> seen = new IdentityHashMap<>();
        for (String s : strings) {
            seen.put(s, Boolean.TRUE);
        }
        return seen.size();
    }

    static String flag(String name) {
        var bean = java.lang.management.ManagementFactory
                .getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
        return bean.getVMOption(name).getValue();
    }
}
