/**
 * Prints which class loader defined a few classes and walks the parent chain.
 *
 *   java ClassLoaders.java
 *   java -Xlog:class+load:file=classload.txt ClassLoaders.java   (every class the JVM loads)
 *
 * A null loader means the bootstrap loader, which is implemented inside the JVM
 * and has no Java object.
 */
public class ClassLoaders {

    public static void main(String[] args) throws Exception {
        describe(String.class);                          // java.base
        describe(Class.forName("java.sql.Connection"));  // java.sql
        describe(ClassLoaders.class);                    // this program

        System.out.println();
        System.out.println("Parent chain starting from this program's loader:");
        ClassLoader loader = ClassLoaders.class.getClassLoader();
        while (loader != null) {
            System.out.println("  " + loader);
            loader = loader.getParent();
        }
        System.out.println("  null (bootstrap)");

        System.out.println();
        System.out.println("Initialisation is lazy: Lazy runs its static initialiser only on first use:");
        System.out.println("  " + Lazy.VALUE);
    }

    static void describe(Class<?> type) {
        System.out.printf("%-24s module=%-10s loader=%s%n",
                type.getSimpleName(), type.getModule().getName(), type.getClassLoader());
    }

    static class Lazy {
        static final String VALUE = initialise();

        static String initialise() {
            System.out.println("  Lazy is being initialised now");
            return "initialised";
        }
    }
}
