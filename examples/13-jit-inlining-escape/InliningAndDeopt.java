public class InliningAndDeopt {
    interface Shape { int sides(); }
    static final class Triangle implements Shape { public int sides() { return 3; } }
    static final class Square implements Shape { public int sides() { return 4; } }

    static int add(int a, int b) { return a + b; }

    static int total(int n) {
        int t = 0;
        for (int i = 0; i < n; i++) t = add(t, i & 7);
        return t;
    }

    static int count(Shape s, int n) {
        int t = 0;
        for (int i = 0; i < n; i++) t += s.sides();
        return t;
    }

    public static void main(String[] args) {
        System.out.println("total:   " + total(1_000_000));
        Shape tri = new Triangle();
        for (int i = 0; i < 200; i++) count(tri, 10_000);
        System.out.println("phase 1: " + count(tri, 1000) + " (only Triangle seen)");
        Shape sq = new Square();
        for (int i = 0; i < 200; i++) count(sq, 10_000);
        System.out.println("phase 2: " + count(sq, 1000) + " (Square arrives)");
    }
}
