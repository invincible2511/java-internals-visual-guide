import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.WrongMethodTypeException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Shows how reflection and method handles reach the same method, and what invokeExact checks. */
public class InvokePaths {

    public static int boom(int x) {
        throw new IllegalStateException("from boom " + x);
    }

    public static int twice(int x) {
        return x * 2;
    }

    static final MethodHandle STATIC_HANDLE = find();

    static MethodHandle find() {
        try {
            return MethodHandles.lookup()
                    .findStatic(InvokePaths.class, "twice", MethodType.methodType(int.class, int.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static void main(String[] args) throws Throwable {
        // 1. The stack under Method.invoke (JEP 416: reflection is built on method handles).
        Method boom = InvokePaths.class.getMethod("boom", int.class);
        try {
            boom.invoke(null, 7);
        } catch (InvocationTargetException e) {
            System.out.println("Method.invoke, frames above main (cause: " + e.getCause().getMessage() + "):");
            for (StackTraceElement f : e.getCause().getStackTrace()) {
                System.out.println("  " + f.getClassName() + "." + f.getMethodName());
            }
        }

        // 2. A MethodHandle is typed. invokeExact needs the call site to match exactly.
        MethodHandle twice = STATIC_HANDLE;
        System.out.println();
        System.out.println("handle type:             " + twice.type());
        int a = (int) twice.invokeExact(21);
        System.out.println("invokeExact (int)int:    " + a);

        try {
            Object o = (Object) twice.invokeExact(21);
            System.out.println("unexpected: " + o);
        } catch (WrongMethodTypeException e) {
            System.out.println("invokeExact (int)Object: " + e.getMessage());
        }

        long b = (long) twice.invoke(21);
        System.out.println("invoke (int)long:        " + b + " (adapted by asType)");

        // 3. Handles can be adapted. bindTo fixes the receiver.
        MethodHandle length = MethodHandles.lookup()
                .findVirtual(String.class, "length", MethodType.methodType(int.class));
        MethodHandle lengthOfHello = length.bindTo("hello");
        System.out.println("bound handle type:       " + lengthOfHello.type());
        System.out.println("bound invokeExact:       " + (int) lengthOfHello.invokeExact());

        // 4. Access is checked once, when the handle is looked up.
        try {
            MethodHandles.lookup().findVirtual(String.class, "isLatin1", MethodType.methodType(boolean.class));
        } catch (IllegalAccessException | NoSuchMethodException e) {
            System.out.println("private lookup fails:    " + e.getClass().getSimpleName());
        }

        timing(InvokePaths.class.getMethod("twice", int.class));
    }

    static void timing(Method m) throws Throwable {
        int n = 5_000_000;
        long sink = 0;
        MethodHandle local = MethodHandles.lookup()
                .findStatic(InvokePaths.class, "twice", MethodType.methodType(int.class, int.class));
        for (int round = 0; round < 3; round++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) sink += twice(i);
            long direct = System.nanoTime() - t0;

            t0 = System.nanoTime();
            for (int i = 0; i < n; i++) sink += (int) m.invoke(null, i);
            long refl = System.nanoTime() - t0;

            t0 = System.nanoTime();
            for (int i = 0; i < n; i++) sink += (int) STATIC_HANDLE.invokeExact(i);
            long constant = System.nanoTime() - t0;

            t0 = System.nanoTime();
            for (int i = 0; i < n; i++) sink += (int) local.invokeExact(i);
            long nonConstant = System.nanoTime() - t0;

            if (round == 2) {
                System.out.println();
                System.out.println("MACHINE-DEPENDENT, ns per call after warmup (checksum " + sink + "):");
                System.out.println("  direct call:                " + direct / n);
                System.out.println("  Method.invoke:              " + refl / n);
                System.out.println("  static final MethodHandle:  " + constant / n);
                System.out.println("  non-constant MethodHandle:  " + nonConstant / n);
            }
        }
    }
}
