import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;

/** What javac and the JDK generate for a record, and what a sealed hierarchy records in the class file. */
public class RecordInternals {

    record Point(int x, int y) {}

    record Range(int lo, int hi) {
        Range {
            if (lo > hi) throw new IllegalArgumentException("lo > hi");
        }
    }

    sealed interface Shape permits Circle, Square {}
    record Circle(double r) implements Shape {}
    record Square(double side) implements Shape {}

    public static void main(String[] args) throws Exception {
        Class<?> c = Point.class;
        System.out.println("isRecord:        " + c.isRecord());
        System.out.println("superclass:      " + c.getSuperclass().getName());
        System.out.println("final class:     " + Modifier.isFinal(c.getModifiers()));
        for (RecordComponent rc : c.getRecordComponents()) {
            System.out.println("component:       " + rc.getType() + " " + rc.getName()
                    + " accessor=" + rc.getAccessor().getName());
        }
        System.out.println("declared fields: " + Arrays.stream(c.getDeclaredFields())
                .map(f -> Modifier.toString(f.getModifiers()) + " " + f.getName()).toList());

        Point a = new Point(1, 2), b = new Point(1, 2);
        System.out.println("a == b:          " + (a == b));
        System.out.println("a.equals(b):     " + a.equals(b));
        System.out.println("same hashCode:   " + (a.hashCode() == b.hashCode()));
        System.out.println("toString:        " + a);

        try {
            new Range(5, 1);
        } catch (IllegalArgumentException e) {
            System.out.println("compact ctor:    " + e.getMessage());
        }

        System.out.println("Shape sealed:    " + Shape.class.isSealed());
        System.out.println("permitted:       " + Arrays.stream(Shape.class.getPermittedSubclasses())
                .map(Class::getSimpleName).toList());
    }
}
