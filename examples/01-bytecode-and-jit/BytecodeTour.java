import java.util.function.IntUnaryOperator;

/**
 * A few tiny methods whose bytecode is worth reading.
 *
 * Compile and disassemble:
 *   javac -d out BytecodeTour.java
 *   javap -c -p out/BytecodeTour.class
 */
public class BytecodeTour {

    static int add(int a, int b) {
        return a + b;
    }

    static int countUp(int n) {
        int total = 0;
        for (int i = 0; i < n; i++) {
            total += i;
        }
        return total;
    }

    static String greet(String name, int visits) {
        return "Hello " + name + ", visit #" + visits;
    }

    static IntUnaryOperator doubler() {
        return x -> x * 2;
    }

    public static void main(String[] args) {
        System.out.println(add(2, 3));
        System.out.println(countUp(5));
        System.out.println(greet("Ada", 3));
        System.out.println(doubler().applyAsInt(21));
    }
}
