package ndl;

import static org.junit.Assert.*;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** The engine in the app must do exactly what ndl.jar does, on every example. */
public class EngineTest {
    static final Path EXAMPLES = Path.of(System.getProperty("ndl.examples"));

    private static List<Path> examples() throws Exception {
        try (var s = Files.walk(EXAMPLES)) {
            List<Path> all = s.filter(p -> p.toString().endsWith(".ndl")).sorted().toList();
            assertTrue(all.size() > 15);
            return all;
        }
    }

    /** ndl.jar as it is, apart from the classes of the app. */
    private static final class Desktop implements AutoCloseable {
        final URLClassLoader loader;
        final Class<?> compiler, network;
        Desktop() throws Exception {
            loader = new URLClassLoader(new URL[]{new File(System.getProperty("ndl.desktop")).toURI().toURL()}, ClassLoader.getSystemClassLoader().getParent());
            compiler = loader.loadClass("ndl.Compiler");
            network = loader.loadClass("ndl.Network");
        }
        Object check(String src, Path p) throws Exception { return compiler.getMethod("check", String.class, Path.class).invoke(null, src, p); }
        Object get(Object r, String what) throws Exception { return r.getClass().getMethod(what).invoke(r); }
        String text(String type, Object net) throws Exception {
            return type.equals("c") ? (String) loader.loadClass("ndl.CCompiler").getMethod("toC", network).invoke(null, net)
                    : (String) compiler.getMethod("toJava", network).invoke(null, net);
        }
        String run(Object net, int steps) throws Exception {
            Class<?> sim = loader.loadClass("ndl.Simulation");
            Object s = sim.getConstructor(network, double.class).newInstance(net, 0.001);
            Method step = sim.getMethod("step"), snap = sim.getMethod("snapshot");
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < steps; i++) { step.invoke(s); for (double d : (double[]) snap.invoke(s)) b.append(Double.doubleToRawLongBits(d)).append(' '); }
            return b.toString();
        }
        @Override public void close() throws Exception { loader.close(); }
    }

    private static String run(Network n, int steps) {
        Simulation s = new Simulation(n, 0.001);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < steps; i++) { s.step(); for (double d : s.snapshot()) b.append(Double.doubleToRawLongBits(d)).append(' '); }
        return b.toString();
    }

    @Test public void sameMessagesCodeAndValues() throws Exception {
        try (Desktop d = new Desktop()) {
            int ran = 0;
            for (Path p : examples()) {
                String src = Compat.readString(p);
                Object theirs = d.check(src, p);
                Compiler.Result ours = Compiler.check(src, p);
                assertEquals(p + " messages", d.get(theirs, "diags").toString(), ours.diags().toString());
                Object net = d.get(theirs, "network");
                assertEquals(p + " ok", net != null, ours.ok());
                if (net == null) continue;
                assertEquals(p + " Java", d.text("java", net), Compiler.toJava(ours.network()));
                assertEquals(p + " C", d.text("c", net), CCompiler.toC(ours.network()));
                int steps = ours.network().nodes.size() > 2000 ? 5 : 100;
                assertEquals(p + " values", d.run(net, steps), run(ours.network(), steps));
                ran++;
            }
            System.out.println("examples run on both: " + ran + " of " + examples().size());
            assertTrue(ran > 12);
        }
    }

    @Test public void sameMessagesForMistakes() throws Exception {
        String[] bad = {"", "net", "node A(x: Num) -> (h: Num) { h = y; }", "import Nothing;\nnet N(p: Float) -> (o: Float) { o = p; }",
                "net N(p: Float) -> (o: Float) { o = q; }", "net N(p: Float) -> (o: Float) { o = \"a\" + p; }", "\"never closed", "net N(p: Float) -> (o: Float) { o = "
                + "(".repeat(300) + "p" + ")".repeat(300) + "; }"};
        try (Desktop d = new Desktop()) {
            for (String s : bad) assertEquals(s, d.get(d.check(s, EXAMPLES.resolve("x.ndl")), "diags").toString(),
                    Compiler.check(s, EXAMPLES.resolve("x.ndl")).diags().toString());
        }
    }

    private static String java(File jar, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java", "-Xshare:auto", "-XX:TieredStopAtLevel=1", "-Xmx256m", "-jar", jar.getPath()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), "UTF-8");
        return p.waitFor() + "\n" + out;
    }

    @Test public void jarsPrintTheSame() throws Exception {
        File dir = Files.createTempDirectory("ndl-jars").toFile();
        int made = 0;
        try (Desktop d = new Desktop()) {
            for (Path p : examples()) {
                String src = Compat.readString(p);
                Compiler.Result r = Compiler.check(src, p);
                if (!r.ok()) continue;
                File ours = new File(dir, "ours.jar"), theirs = new File(dir, "theirs.jar");
                try (FileOutputStream o = new FileOutputStream(ours)) { JarMaker.toJar(r.network(), new File(System.getProperty("ndl.stubs")), new File(dir, "work"), o); }
                d.compiler.getMethod("toJar", d.network, Path.class).invoke(null, d.get(d.check(src, p), "network"), theirs.toPath());
                assertEquals(p + " jar", java(theirs, "--steps", "20"), java(ours, "--steps", "20"));
                assertEquals(p + " usage", java(theirs, "nonsense"), java(ours, "nonsense"));
                made++;
            }
        } finally {
            for (File f : new File[]{new File(dir, "ours.jar"), new File(dir, "theirs.jar"), new File(dir, "work"), dir}) f.delete();
        }
        System.out.println("jars compared: " + made);
        assertTrue(made > 12);
    }

    /** The layout of the graph uses Compat here and java.awt there. */
    @Test public void sameGraphLayout() throws Exception {
        java.util.Random r = new java.util.Random(7);
        // The tests are compiled for Android, so java.awt has to be asked for by name.
        Class<?> num = double.class, box = Class.forName("java.awt.geom.Rectangle2D$Double");
        Method cross = Class.forName("java.awt.geom.Line2D").getMethod("linesIntersect", num, num, num, num, num, num, num, num);
        Method in = box.getMethod("intersectsLine", num, num, num, num);
        for (int k = 0; k < 200_000; k++) {
            Object[] o = new Object[8];
            double[] v = new double[8];
            for (int i = 0; i < 8; i++) o[i] = v[i] = k % 2 == 0 ? r.nextInt(5) : r.nextDouble();        // small whole numbers touch often
            String what = java.util.Arrays.toString(v);
            assertEquals(what, cross.invoke(null, o), Compat.linesIntersect(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7]));
            assertEquals(what, in.invoke(box.getConstructor(num, num, num, num).newInstance(v[0], v[1], v[2] + 1, v[3] + 1), v[4], v[5], v[6], v[7]),
                    new Compat.Box(v[0], v[1], v[2] + 1, v[3] + 1).intersectsLine(v[4], v[5], v[6], v[7]));
        }
        try (Desktop d = new Desktop()) {
            Method m = d.loader.loadClass("ndl.GraphLayout").getDeclaredMethod("place", double[].class, double[].class, List.class, double.class);
            m.setAccessible(true);
            for (int n : new int[]{1, 2, 7, 15, 30, 50, 90, 150}) {
                double[] w = new double[n], h = new double[n];
                List<int[]> ends = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    w[i] = 84 + r.nextInt(100);
                    h[i] = r.nextBoolean() ? 44 : 22;
                    for (int j = 0; j < 2; j++) ends.add(new int[]{i, r.nextInt(n)});
                }
                assertArrayEquals(n + " boxes", (double[][]) m.invoke(null, w, h, ends, 1.3), GraphLayout.place(w, h, ends, 1.3));
            }
        }
    }

    /** Nothing that Android lacks may be left in the engine. */
    @Test public void noDesktopClassesLeft() throws Exception {
        String jar = Compiler.class.getProtectionDomain().getCodeSource().getLocation().getPath();
        try (var z = new java.util.zip.ZipFile(jar)) {
            for (var e : java.util.Collections.list(z.entries())) {
                String s = new String(z.getInputStream(e).readAllBytes(), "ISO-8859-1");
                for (String no : new String[]{"java/awt", "javax/swing", "javax/tools", "ProcessHandle"}) assertFalse(e.getName() + " uses " + no, s.contains(no));
            }
            assertNotNull(z.getEntry("ndl/LambdacTerminal$Session.class"));
        }
    }

    // The pattern of the desktop editor.
    private static final java.util.regex.Pattern C_TOKENS = java.util.regex.Pattern.compile(
            "(/\\*.*?\\*/)|(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*')|(^#[^\\n]*)"
            + "|\\b(static|inline|double|void|int|long|char|const|return|if|else|for|while|size_t|pthread_t|pthread_attr_t)\\b"
            + "|\\b(\\d+\\.?\\d*(?:[eE][-+]?\\d+)?|NAN|INFINITY|NDL_PI)\\b",
            java.util.regex.Pattern.DOTALL | java.util.regex.Pattern.MULTILINE);
    private static final int[] C_COLORS = {Ui.GREY, Ui.GREEN, Ui.BLUE, Ui.PURPLE, Ui.AMBER};

    private static List<Colours.Part> desktopC(String src) {
        List<Colours.Part> out = new ArrayList<>();
        java.util.regex.Matcher m = C_TOKENS.matcher(src);
        while (m.find())
            for (int g = 1; g <= 5; g++)
                if (m.group(g) != null) out.add(new Colours.Part(m.start(), m.end(), C_COLORS[g - 1], g == 4));
        return out;
    }

    @Test public void colourOfC() throws Exception {
        for (Path p : examples()) {
            Compiler.Result r = Compiler.check(Compat.readString(p), p);
            if (r.ok()) { String c = CCompiler.toC(r.network()); assertEquals(p.toString(), desktopC(c), Colours.c(c)); }
        }
        for (String c : new String[]{"1.5f 1. 1.x 1e5 1e+ 1e5x 1.5e-3 0x1p64 10u a1 \"open", "/* open 'a' '\\'' #no\n#yes", "int_ int NAN 3.14.15 .5 7"})
            assertEquals(c, desktopC(c), Colours.c(c));
    }
}
