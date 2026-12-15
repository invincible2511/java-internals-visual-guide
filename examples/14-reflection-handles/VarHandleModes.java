import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** VarHandle access modes on a field and on an array, and what a final field allows. */
public class VarHandleModes {
    volatile int counter;
    int plain;
    final int fixed = 5;

    static final VarHandle COUNTER, PLAIN, FIXED, ARRAY;

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            COUNTER = l.findVarHandle(VarHandleModes.class, "counter", int.class);
            PLAIN = l.findVarHandle(VarHandleModes.class, "plain", int.class);
            FIXED = l.findVarHandle(VarHandleModes.class, "fixed", int.class);
            ARRAY = MethodHandles.arrayElementVarHandle(int[].class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static void main(String[] args) {
        VarHandleModes o = new VarHandleModes();

        System.out.println("COUNTER coordinates:  " + COUNTER.coordinateTypes() + " -> " + COUNTER.varType());
        System.out.println("ARRAY coordinates:    " + ARRAY.coordinateTypes() + " -> " + ARRAY.varType());

        COUNTER.set(o, 10);
        System.out.println("getAndAdd(o, 5) was:  " + (int) COUNTER.getAndAdd(o, 5) + ", now " + o.counter);
        System.out.println("CAS 15 -> 20:         " + COUNTER.compareAndSet(o, 15, 20));
        System.out.println("CAS 15 -> 99:         " + COUNTER.compareAndSet(o, 15, 99) + " (value " + o.counter + ")");
        System.out.println("compareAndExchange:   witnessed " + (int) COUNTER.compareAndExchange(o, 20, 21));

        PLAIN.setRelease(o, 1);
        System.out.println("getAcquire:           " + (int) PLAIN.getAcquire(o));
        System.out.println("getOpaque:            " + (int) PLAIN.getOpaque(o));

        int[] arr = new int[3];
        ARRAY.setVolatile(arr, 1, 42);
        System.out.println("array [1] volatile:   " + (int) ARRAY.getVolatile(arr, 1));
        System.out.println("array getAndAdd:      " + (int) ARRAY.getAndAdd(arr, 1, 8) + ", now " + arr[1]);

        System.out.println();
        for (VarHandle.AccessMode m : new VarHandle.AccessMode[] {
                VarHandle.AccessMode.GET, VarHandle.AccessMode.SET, VarHandle.AccessMode.COMPARE_AND_SET }) {
            System.out.println("final field supports " + m + ": " + FIXED.isAccessModeSupported(m));
        }
        try {
            FIXED.set(o, 6);
        } catch (UnsupportedOperationException e) {
            System.out.println("FIXED.set throws:     " + e.getClass().getSimpleName());
        }

        try {
            Object bad = COUNTER.get("not a VarHandleModes");
            System.out.println("unexpected " + bad);
        } catch (ClassCastException e) {
            System.out.println("wrong receiver:       " + e.getClass().getSimpleName());
        }
        try {
            ARRAY.get(new int[1], 5);
        } catch (ArrayIndexOutOfBoundsException e) {
            System.out.println("bad index:            " + e.getClass().getSimpleName());
        }
    }
}
