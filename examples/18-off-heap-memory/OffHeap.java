import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.management.ObjectName;

public class OffHeap {
    static BufferPoolMXBean pool(String name) {
        return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(p -> p.getName().equals(name)).findFirst().orElseThrow();
    }

    static long otherCommittedKb() throws Exception {
        String report = (String) ManagementFactory.getPlatformMBeanServer().invoke(
                new ObjectName("com.sun.management:type=DiagnosticCommand"),
                "vmNativeMemory", new Object[] {new String[] {"summary"}},
                new String[] {String[].class.getName()});
        Matcher m = Pattern.compile("-\\s+Other \\(reserved=\\d+KB, committed=(\\d+)KB").matcher(report);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    public static void main(String[] args) throws Exception {
        BufferPoolMXBean direct = pool("direct");
        BufferPoolMXBean mapped = pool("mapped");

        ByteBuffer heap = ByteBuffer.allocate(1024);
        ByteBuffer off = ByteBuffer.allocateDirect(1024);
        System.out.println("1. heap buffer: isDirect=" + heap.isDirect() + " hasArray=" + heap.hasArray());
        System.out.println("   direct buffer: isDirect=" + off.isDirect() + " hasArray=" + off.hasArray());

        long nmtBefore = otherCommittedKb();
        List<ByteBuffer> held = new ArrayList<>();
        for (int i = 0; i < 32; i++) held.add(ByteBuffer.allocateDirect(1 << 20));
        long nmtAfter = otherCommittedKb();
        System.out.println("2. 32 MiB of direct buffers held: pool count >= 32: " + (direct.getCount() >= 32)
                + ", capacity >= 32 MiB: " + (direct.getTotalCapacity() >= 32L << 20));
        System.out.println("   NMT 'Other' grew by at least 32 MiB: "
                + (nmtBefore < 0 ? "n/a (run with -XX:NativeMemoryTracking=summary)"
                        : String.valueOf(nmtAfter - nmtBefore >= 32 * 1024)));

        held.clear();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (direct.getTotalCapacity() >= 32L << 20 && System.nanoTime() < deadline) {
            System.gc();
            Thread.sleep(50);
        }
        System.out.println("3. after dropping references and System.gc(), Cleaner freed the memory: "
                + (direct.getTotalCapacity() < 32L << 20));

        Path dir = Path.of("target", "offheap");
        Files.createDirectories(dir);
        Path file = dir.resolve("data.bin");
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            MappedByteBuffer map = ch.map(FileChannel.MapMode.READ_WRITE, 0, 1 << 20);
            map.putInt(0, 0xCAFEBABE);
            map.force();
            System.out.println("4. mapped 1 MiB: mapped pool count=" + mapped.getCount()
                    + ", file size=" + ch.size() + ", int read back=" + Integer.toHexString(map.getInt(0)));
        }
        Files.delete(file);
        Files.delete(dir);
        System.out.println("   temp file deleted: " + !Files.exists(file));

        List<ByteBuffer> hog = new ArrayList<>();
        try {
            while (true) hog.add(ByteBuffer.allocateDirect(1 << 20));
        } catch (OutOfMemoryError e) {
            int n = hog.size();
            hog.clear();
            System.out.println("5. direct allocation hit the limit: " + e.getMessage()
                    + " (buffers before failure: " + n + ")");
        }
    }
}
