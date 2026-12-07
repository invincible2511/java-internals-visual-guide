import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;

/**
 * Looks inside a few strings: which encoding each one uses (compact strings), how long its
 * backing byte[] is, how many heap bytes it takes, and how the hash code is cached.
 *
 *   java --add-opens java.base/java.lang=ALL-UNNAMED StringLayout.java
 *   java --add-opens java.base/java.lang=ALL-UNNAMED -XX:-CompactStrings StringLayout.java
 *
 * Reading String's private fields needs an explicit opt-in, and their names are an OpenJDK
 * implementation detail that can change in any release. Only read access is used.
 * Labels spell non-ASCII characters as Java escape sequences so they print on any console.
 */
public class StringLayout {

    static final Field VALUE = field("value");
    static final Field CODER = field("coder");
    static final Field HASH = field("hash");
    static final Field HASH_IS_ZERO = field("hashIsZero");

    static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] args) throws Exception {
        System.out.println("1. Encoding chosen per string (CompactStrings=" + flag("CompactStrings") + ")");
        String mixed = "price: 5 \u20ac";
        describe("\"hello, world\"", "hello, world");
        describe("\"caf\\u00e9\"", "caf\u00e9");                      // e-acute is in Latin-1
        describe("\"price: 5 \\u20ac\"", mixed);                       // the euro sign is not
        describe("same, .substring(0, 5)", mixed.substring(0, 5));    // "price" fits Latin-1 again
        describe("\"\\uD83D\\uDE00\" (one emoji)", "\uD83D\uDE00");    // a surrogate pair
        describe("\"\" (empty)", "");

        System.out.println();
        System.out.println("2. The hash code is computed on first use and cached in the object");
        String fresh = new String("hello".toCharArray());
        System.out.printf("   before hashCode(): hash=%d hashIsZero=%b%n", HASH.get(fresh), HASH_IS_ZERO.get(fresh));
        int h = fresh.hashCode();
        System.out.printf("   after  hashCode(): hash=%d hashIsZero=%b (returned %d)%n",
                HASH.get(fresh), HASH_IS_ZERO.get(fresh), h);
        String zero = new String("f5a5a608".toCharArray());           // its hash code really is 0
        System.out.printf("   \"f5a5a608\".hashCode()=%d: hash=%d hashIsZero=%b%n",
                zero.hashCode(), HASH.get(zero), HASH_IS_ZERO.get(zero));
    }

    static void describe(String label, String s) throws Exception {
        byte[] value = (byte[]) VALUE.get(s);
        String coder = (byte) CODER.get(s) == 0 ? "LATIN1" : "UTF16";
        System.out.printf("   %-30s length()=%2d  coder=%-6s  value=byte[%2d]  heap ~%d bytes%n",
                label, s.length(), coder, value.length, heapBytes(s, value));
    }

    /** String object plus its own byte[], measured by counting this thread's allocations. */
    static long heapBytes(String s, byte[] value) {
        int n = 10_000;
        Object[] keep = new Object[n];
        long before = THREADS.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < n; i++) {
            keep[i] = new String(s);      // copies the fields and shares the array: String object only
        }
        long strings = THREADS.getCurrentThreadAllocatedBytes() - before;
        before = THREADS.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < n; i++) {
            keep[i] = value.clone();      // an array of the same length
        }
        long arrays = THREADS.getCurrentThreadAllocatedBytes() - before;
        return Math.round((strings + arrays) / (double) n);
    }

    static Field field(String name) {
        try {
            Field f = String.class.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("Run with --add-opens java.base/java.lang=ALL-UNNAMED", e);
        }
    }

    static String flag(String name) {
        var bean = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
        return bean.getVMOption(name).getValue();
    }
}
