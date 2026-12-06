import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * execute() and submit() treat a failing task differently.
 *  - execute(r): the exception reaches the worker thread's uncaught exception handler,
 *    which by default prints it to stderr.
 *  - submit(r): the exception is stored in the returned Future and nothing is printed.
 *    If nobody calls get(), the failure is silent.
 *
 *   java LostExceptions.java
 *
 * ExecutorService has implemented AutoCloseable since JDK 19; close() waits for submitted
 * tasks to finish, which is what the try-with-resources below relies on.
 */
public class LostExceptions {

    public static void main(String[] args) throws InterruptedException {
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            pool.execute(() -> { throw new IllegalStateException("from execute()"); });
            Thread.sleep(200);    // let the stack trace print before the next section
            System.out.println("--- above: execute() printed the exception via the uncaught handler");

            Future<?> future = pool.submit(() -> { throw new IllegalStateException("from submit()"); });
            Thread.sleep(200);
            System.out.println("--- submit(): nothing printed yet, future.isDone() = " + future.isDone());
            try {
                future.get();
            } catch (ExecutionException e) {
                System.out.println("--- only get() reveals it: " + e.getCause());
            }
        }
    }
}
