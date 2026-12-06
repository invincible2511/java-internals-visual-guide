/**
 * Calls one small method many times so HotSpot compiles it, first with C1 and then with C2.
 *
 *   java -XX:+PrintCompilation TieredCompilation.java | grep "TieredCompilation::"
 *
 * In PrintCompilation output the column after the flags is the tier: 1-3 are C1 variants,
 * 4 is C2. A '%' flag marks an on-stack-replacement (OSR) compilation of a running loop.
 * "made not entrant" means an older version of the code will no longer be entered.
 * The exact lines differ between runs and machines; that is expected.
 */
public class TieredCompilation {

    static int mix(int x) {
        return (x * 31) ^ (x >>> 7);
    }

    public static void main(String[] args) {
        int acc = 0;
        long[] micros = new long[5];
        for (int round = 0; round < micros.length; round++) {
            long start = System.nanoTime();
            for (int i = 0; i < 2_000_000; i++) {
                acc += mix(i);
            }
            micros[round] = (System.nanoTime() - start) / 1_000;
        }
        // Results go to stderr: the JVM writes its compilation log to stdout, and keeping
        // the two streams apart lets you filter the log without losing these lines.
        for (int round = 0; round < micros.length; round++) {
            System.err.printf("round %d took %,d us%n", round, micros[round]);
        }
        System.err.println("Tiered done, result " + acc);
    }
}
