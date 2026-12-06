import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;

/**
 * Lists the memory pools the running JVM reports, grouped into heap and non-heap.
 * Pool names depend on the garbage collector, so try it with different ones:
 *
 *   java MemoryAreas.java
 *   java -XX:+UseSerialGC MemoryAreas.java
 *   java -XX:+UseZGC MemoryAreas.java
 */
public class MemoryAreas {

    public static void main(String[] args) {
        System.out.println("JVM: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version"));
        for (var type : java.lang.management.MemoryType.values()) {
            System.out.println();
            System.out.println(type);
            for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                if (pool.getType() != type) {
                    continue;
                }
                MemoryUsage usage = pool.getUsage();
                System.out.printf("  %-34s used %8s  committed %8s  max %8s%n",
                        pool.getName(), mb(usage.getUsed()), mb(usage.getCommitted()), mb(usage.getMax()));
            }
        }
    }

    static String mb(long bytes) {
        return bytes < 0 ? "undef" : String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
