import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Runs itself as a child JVM three times and reads -Xlog:class+load from each:
 * with the default CDS archive, with an AppCDS archive made by -XX:ArchiveClassesAtExit,
 * and with that archive in use. The archive goes under target/ and is deleted afterwards.
 */
public class AppCds {
    static final class Greeter { String hello() { return "hello"; } }
    static final class Counter { int next(int i) { return i + 1; } }

    /** Child mode: load a few JDK and application classes, then exit. */
    static void work() {
        System.out.println(new Greeter().hello() + " " + new Counter().next(41));
        System.out.println(java.util.stream.IntStream.range(0, 5).boxed().toList());
    }

    record Result(long shared, long total, boolean greeterShared, boolean greeterFromFile, long millis) {}

    static Result run(String label, String cp, List<String> jvmFlags) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var cmd = new java.util.ArrayList<String>();
        cmd.add(java);
        cmd.addAll(jvmFlags);
        cmd.addAll(List.of("-Xlog:class+load", "-cp", cp, "AppCds", "child"));
        long t0 = System.nanoTime();
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        List<String> lines = new String(p.getInputStream().readAllBytes()).lines().toList();
        if (p.waitFor() != 0) throw new IllegalStateException(label + " failed:\n" + String.join("\n", lines));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        var loads = lines.stream().filter(l -> l.contains("[class,load]")).toList();
        long shared = loads.stream().filter(l -> l.contains("shared objects file")).count();
        var greeter = loads.stream().filter(l -> l.contains("AppCds$Greeter")).findFirst().orElse("");
        return new Result(shared, loads.size(), greeter.contains("shared objects file"),
                greeter.contains("source: file:"), ms);
    }

    /** The archive lives under target/, which is gitignored; a lingering mapping on Windows is not an error. */
    static void cleanUp(Path p) {
        try { Files.deleteIfExists(p); } catch (java.io.IOException ignored) { }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("child")) { work(); return; }

        Path dir = Path.of("target", "cds");
        Files.createDirectories(dir);
        // AppCDS cannot archive classes from a directory, so pack them into a jar first.
        String jar = dir.resolve("app.jar").toString();
        java.util.spi.ToolProvider.findFirst("jar").orElseThrow()
                .run(System.out, System.err, "cf", jar, "-C", System.getProperty("java.class.path"), ".");
        Path jsa = dir.resolve("app.jsa");
        cleanUp(jsa);
        try {
            Result base = run("default", jar, List.of("-Xshare:auto"));
            System.out.println("1. default archive: most classes shared: " + (base.shared * 2 > base.total));
            System.out.println("   AppCds$Greeter shared: " + base.greeterShared
                    + ", loaded from file: " + base.greeterFromFile);

            run("dump", jar, List.of("-XX:ArchiveClassesAtExit=" + jsa));
            System.out.println("2. archive written: " + Files.exists(jsa));

            Result app = run("app", jar, List.of("-XX:SharedArchiveFile=" + jsa));
            System.out.println("3. with AppCDS: AppCds$Greeter shared: " + app.greeterShared
                    + ", loaded from file: " + app.greeterFromFile);

            System.out.println("MACHINE-DEPENDENT: child run, default " + base.millis + " ms, AppCDS " + app.millis
                    + " ms; classes shared " + base.shared + "/" + base.total + " and " + app.shared + "/" + app.total);
        } finally {
            cleanUp(dir.resolve("app.jar"));
            cleanUp(jsa);
        }
    }
}
