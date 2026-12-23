import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/** One selector thread echoes for several clients; each client is a virtual thread that blocks. */
public class SelectorEcho {
    static final int CLIENTS = 5;
    static final int MESSAGES = 3;

    static final AtomicInteger selectCalls = new AtomicInteger();
    static volatile boolean running = true;

    public static void main(String[] args) throws Exception {
        Selector selector = Selector.open();
        ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        server.configureBlocking(false);
        SelectionKey serverKey = server.register(selector, SelectionKey.OP_ACCEPT);
        System.out.println("server key interest=" + ops(serverKey.interestOps()));
        int port = ((InetSocketAddress) server.getLocalAddress()).getPort();

        ConcurrentHashMap<String, Integer> served = new ConcurrentHashMap<>();
        Thread loop = Thread.ofPlatform().name("selector-loop").start(
                () -> runLoop(selector, server, served));

        TreeMap<String, String> replies = new TreeMap<>();
        try (ExecutorService clients = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String[]>> futures = new ArrayList<>();
            for (int i = 0; i < CLIENTS; i++) {
                int id = i;
                futures.add(clients.submit(() -> client(port, id)));
            }
            for (Future<String[]> f : futures) {
                String[] r = f.get();
                replies.put(r[0], r[1]);
            }
        }
        replies.forEach((k, v) -> System.out.println(k + " -> " + v));

        running = false;
        selector.wakeup();
        loop.join();
        System.out.println("messages echoed: " + served.values().stream().mapToInt(i -> i).sum());
        System.out.println("selector thread served " + CLIENTS + " connections: "
                + (served.size() == CLIENTS));
        System.out.println("selector closed after wakeup: " + !selector.isOpen());
        // The provider differs per OS: EPoll, KQueue or WEPoll (Windows).
        System.out.println("provider (machine-dependent): "
                + java.nio.channels.spi.SelectorProvider.provider().getClass().getSimpleName());
        server.close();
    }

    static void runLoop(Selector selector, ServerSocketChannel server,
                        ConcurrentHashMap<String, Integer> served) {
        try (selector) {
            ByteBuffer buf = ByteBuffer.allocate(256);
            while (running) {
                selector.select();
                selectCalls.incrementAndGet();
                Iterator<SelectionKey> it = selector.selectedKeys().iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();
                    if (key.isAcceptable()) {
                        SocketChannel ch = server.accept();
                        if (ch == null) continue;
                        ch.configureBlocking(false);
                        ch.register(selector, SelectionKey.OP_READ, new int[1]);
                    } else if (key.isReadable()) {
                        SocketChannel ch = (SocketChannel) key.channel();
                        buf.clear();
                        int n = ch.read(buf);
                        if (n < 0) {
                            ch.close();
                            continue;
                        }
                        buf.flip();
                        while (buf.hasRemaining()) ch.write(buf);
                        int[] count = (int[]) key.attachment();
                        count[0]++;
                        served.put(String.valueOf(System.identityHashCode(ch)), count[0]);
                    }
                }
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    static String[] client(int port, int id) throws IOException {
        String name = "client-" + id;
        try (SocketChannel ch = SocketChannel.open(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), port))) {
            StringBuilder all = new StringBuilder();
            for (int m = 0; m < MESSAGES; m++) {
                byte[] out = (name + " msg-" + m).getBytes(StandardCharsets.UTF_8);
                ch.write(ByteBuffer.wrap(out));
                ByteBuffer in = ByteBuffer.allocate(out.length);
                while (in.hasRemaining()) {
                    if (ch.read(in) < 0) throw new IOException("closed early");
                }
                if (m > 0) all.append(", ");
                all.append(new String(in.array(), StandardCharsets.UTF_8).substring(name.length() + 1));
            }
            return new String[] {name, all.toString()};
        }
    }

    static String ops(int ops) {
        List<String> s = new ArrayList<>();
        if ((ops & SelectionKey.OP_ACCEPT) != 0) s.add("OP_ACCEPT");
        if ((ops & SelectionKey.OP_READ) != 0) s.add("OP_READ");
        if ((ops & SelectionKey.OP_WRITE) != 0) s.add("OP_WRITE");
        if ((ops & SelectionKey.OP_CONNECT) != 0) s.add("OP_CONNECT");
        return String.join("|", s);
    }
}
