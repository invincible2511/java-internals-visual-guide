/** Exhaustive pattern switch over a sealed type, and what happens when the hierarchy changes. */
public class PatternSwitch {

    sealed interface Shape permits Circle, Square, Rect {}
    record Circle(double r) implements Shape {}
    record Square(double side) implements Shape {}
    record Rect(double w, double h) implements Shape {}

    static String describe(Shape s) {
        return switch (s) {
            case Circle c when c.r() == 0 -> "dot";
            case Circle c -> "circle r=" + c.r();
            case Square q -> "square " + q.side();
            case Rect(double w, double h) -> "rect " + w + "x" + h;
        };
    }

    static String kind(Object o) {
        return switch (o) {
            case null -> "null";
            case Integer i when i > 9 -> "big int";
            case Integer i -> "int";
            case String str -> "string of " + str.length();
            default -> "other";
        };
    }

    public static void main(String[] args) {
        System.out.println(describe(new Circle(0)));
        System.out.println(describe(new Circle(2)));
        System.out.println(describe(new Square(3)));
        System.out.println(describe(new Rect(2, 5)));
        System.out.println(kind(null) + ", " + kind(42) + ", " + kind(7) + ", " + kind("hey") + ", " + kind(1.5));
    }
}
