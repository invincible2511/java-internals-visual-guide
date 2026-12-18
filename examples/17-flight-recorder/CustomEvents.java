import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import jdk.jfr.consumer.RecordingStream;

/** Records a custom event in process, reads it back from a file, then streams it live. */
public class CustomEvents {

    @Name("guide.OrderProcessed")
    @Label("Order processed")
    @Category("Guide")
    static class OrderProcessed extends Event {
        @Label("Order id")
        long orderId;
        @Label("Customer")
        String customer;
        @Label("Items")
        int items;
    }

    private static void emit(long id, String customer, int items) {
        OrderProcessed e = new OrderProcessed();
        e.begin();
        e.orderId = id;
        e.customer = customer;
        e.items = items;
        e.commit();
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of("target", "jfr");
        Files.createDirectories(dir);
        Path file = dir.resolve("orders.jfr");
        try {
            try (Recording recording = new Recording()) {
                recording.enable("guide.OrderProcessed");
                recording.start();
                System.out.println("1. recording started, event enabled: "
                        + new OrderProcessed().isEnabled());
                emit(1001, "acme", 3);
                emit(1002, "globex", 7);
                recording.stop();
                recording.dump(file);
            }
            System.out.println("2. file written: " + Files.exists(file));

            System.out.println("3. events read back with RecordingFile:");
            List<RecordedEvent> events = RecordingFile.readAllEvents(file);
            List<String> lines = new ArrayList<>();
            for (RecordedEvent e : events) {
                lines.add("   " + e.getEventType().getName()
                        + " orderId=" + e.getLong("orderId")
                        + " customer=" + e.getString("customer")
                        + " items=" + e.getInt("items")
                        + " thread=" + e.getThread().getJavaName()
                        + " durationNonNegative=" + !e.getDuration().isNegative());
            }
            lines.forEach(System.out::println);

            CountDownLatch got = new CountDownLatch(1);
            String[] seen = new String[1];
            try (RecordingStream rs = new RecordingStream()) {
                rs.enable("guide.OrderProcessed");
                rs.onEvent("guide.OrderProcessed", e -> {
                    seen[0] = e.getString("customer") + "/" + e.getInt("items");
                    got.countDown();
                });
                rs.startAsync();
                // The event is emitted after the stream is started, so keep emitting until delivered.
                while (!got.await(100, TimeUnit.MILLISECONDS)) {
                    emit(2001, "initech", 5);
                }
                rs.awaitTermination(Duration.ofMillis(1));
            }
            System.out.println("4. streamed event received: " + seen[0]);
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
        System.out.println("5. file deleted: " + !Files.exists(file));
    }
}
