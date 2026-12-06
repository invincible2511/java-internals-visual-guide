import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * Peeks at HashMap's private bucket array to show resizing and treeification.
 *
 * Reading JDK internals needs an explicit opt-in, and the field names are an implementation
 * detail of OpenJDK that can change in any release. Only read access is used.
 *
 *   java --add-opens java.base/java.util=ALL-UNNAMED HashMapTrace.java
 */
public class HashMapTrace {

    /** Every instance has the same hash code, so all of them land in one bucket. */
    record Colliding(int id) implements Comparable<Colliding> {
        @Override public int hashCode() { return 42; }
        @Override public int compareTo(Colliding o) { return Integer.compare(id, o.id); }
    }

    static final Field TABLE;
    static {
        try {
            TABLE = HashMap.class.getDeclaredField("table");
            TABLE.setAccessible(true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException(
                    "Run with --add-opens java.base/java.util=ALL-UNNAMED", e);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("1. Resizing with well-spread keys (default capacity 16, load factor 0.75)");
        Map<Integer, String> map = new HashMap<>();
        System.out.println("   before first put: table = " + describe(map));
        int lastLength = 0;
        for (int i = 1; i <= 100; i++) {
            map.put(i, "v" + i);
            int length = table(map).length;
            if (length != lastLength) {
                System.out.printf("   after put #%-3d table length %3d (resizes when size > %d)%n",
                        i, length, (int) (length * 0.75));
                lastLength = length;
            }
        }

        System.out.println();
        System.out.println("2. Where keys go when the table doubles from 16 to 32");
        for (int key : new int[] {5, 21, 37, 53}) {
            int h = spread(Integer.valueOf(key).hashCode());
            System.out.printf("   key %2d: index %2d in 16 buckets -> index %2d in 32 (hash & 16 = %2d)%n",
                    key, h & 15, h & 31, h & 16);
        }

        System.out.println();
        System.out.println("3. Many keys in one bucket: list, resize, then tree");
        Map<Colliding, Integer> bad = new HashMap<>();
        for (int i = 1; i <= 12; i++) {
            bad.put(new Colliding(i), i);
            Object[] tab = table(bad);
            Object bin = tab[spread(42) & (tab.length - 1)];
            System.out.printf("   size %2d  table length %3d  bucket node type %s%n",
                    bad.size(), tab.length, bin.getClass().getSimpleName());
        }
    }

    /** Same mixing step HashMap applies before choosing a bucket: h ^ (h >>> 16). */
    static int spread(int h) {
        return h ^ (h >>> 16);
    }

    static Object[] table(Map<?, ?> map) throws IllegalAccessException {
        return (Object[]) TABLE.get(map);
    }

    static String describe(Map<?, ?> map) throws IllegalAccessException {
        Object[] t = table(map);
        return t == null ? "null (allocated lazily on first put)" : "length " + t.length;
    }
}
