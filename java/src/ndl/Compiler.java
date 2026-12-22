package ndl;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/** NDL text -> checked network -> Java source -> runnable jar. */
public final class Compiler {
    /** network is null when there are errors. */
    public record Result(Network network, List<Diag> diags) {
        public boolean ok() { return network != null; }
    }

    public static final String CLASS = "NdlProgram";

    public static Result check(String src) { return check(src, null); }

    /** file is where src was read from; imported modules are looked for next to it. */
    public static Result check(String src, Path file) {
        List<Diag> ds = new ArrayList<>();
        Network n = null;
        Ast ast = null;
        try {
            ast = Parser.parse(src, ds);
            if (ast.modern && ds.stream().noneMatch(Diag::isError)) Modules.link(ast, ds, file);
            if (ast.modern && ds.stream().noneMatch(Diag::isError)) NetOps.expand(ast, ds);
            if (ast.modern && ds.stream().noneMatch(Diag::isError)) Lambdas.expand(ast, ds);
            if (ast.modern && ds.stream().noneMatch(Diag::isError)) ArrayExpander.expand(ast, ds);
            if (ds.stream().noneMatch(Diag::isError)) n = ast.modern ? NetBuilder.build(ast, ds) : Linker.link(ast, ds);
        } catch (StackOverflowError e) {
            ds.add(new Diag(Diag.Level.ERROR, "an expression is nested too deeply", 1, 1, 0, 0));
        }
        if (ast != null && !ast.origins.isEmpty()) {
            List<Diag> placed = new ArrayList<>();
            for (Diag d : ds) { Diag p = Modules.place(ast, d); if (p != null) placed.add(p); }
            ds = placed;
        }
        ds = new ArrayList<>(new java.util.LinkedHashSet<>(ds)); // a net used twice reports its mistakes once
        boolean bad = ds.stream().anyMatch(Diag::isError);
        ds.sort(Comparator.comparingInt(Diag::start));
        return new Result(bad ? null : n, ds);
    }

    /** Java source for a stand-alone program that runs the network. */
    public static String toJava(Network net) {
        StringBuilder s = new StringBuilder("// Made by the NDL compiler.\nfinal class " + CLASS + " {\n");
        List<Network.External> ext = net.externals();
        Map<Network.In, Integer> extIndex = new HashMap<>();
        for (int i = 0; i < ext.size(); i++) extIndex.put(ext.get(i).in(), i);
        s.append("    static final double[] v = new double[").append(net.slots).append("];\n");
        s.append("    static double t, dt = 0.001;\n");
        s.append("    static final String[] inNames = {").append(join(ext.stream().map(e -> quote(e.name())).toList())).append("};\n");
        s.append("    static final double[] in = {").append(join(ext.stream().map(e -> value(e.in())).toList())).append("};\n");
        s.append("    /** 0 a number, 1 a Bool, 2 a String, 3 a UInt. */\n");
        s.append("    static final int[] inTypes = {").append(join(ext.stream().map(e -> "" + e.in().type().ordinal()).toList())).append("};\n\n");
        if (text(net)) {
            s.append("    static final java.util.ArrayList<String> S = new java.util.ArrayList<>(java.util.List.of(")
             .append(join(net.strings.stream().map(Compiler::javaString).toList())).append("));\n");
            s.append(RUNTIME);
        } else {
            s.append("    static double text(String s) { return 0; }   // no Strings in this program\n\n");
        }
        s.append(net.uints ? UINTS : "    static double uparse(String s) { return 0; }   // no UInts in this program\n\n");

        Map<String, String> funcNames = new HashMap<>();
        for (Network.Func f : net.funcs.values()) funcNames.put(f.name(), "f_" + f.name().replace('.', '$'));
        for (Network.Func f : net.funcs.values()) {
            Map<String, String> scope = new HashMap<>();
            List<String> ps = new ArrayList<>();
            for (String p : f.params()) { scope.put(p, "p" + ps.size()); ps.add("double p" + ps.size()); }
            s.append("    static double f_").append(f.name().replace('.', '$')).append("(").append(join(ps)).append(") { return ")
             .append(java(f.body(), scope, net)).append("; }\n");
        }
        for (Network.Node n : net.nodes) {
            s.append("\n    /* node ").append(n.name).append(" */\n    static void n").append(n.index).append("() {\n");
            for (int i = 0; i < n.inputs.size(); i++) {
                Network.In in = n.inputs.get(i);
                s.append("        double x").append(i).append(" = ").append(switch (in.source) {
                    case WIRE -> "v[" + in.slot + "]";
                    case TIME -> "t";
                    case DT -> "dt";
                    case CONSTANT -> value(in);
                    case EXTERNAL -> "in[" + extIndex.get(in) + "]";
                }).append(";\n");
            }
            for (Network.Out o : n.outputs) {
                Map<String, String> scope = new HashMap<>();
                o.scope.forEach((k, i) -> scope.put(k, "x" + i));
                s.append("        v[").append(o.slot).append("] = ").append(java(o.body, scope, net)).append(";\n");
            }
            s.append("    }\n");
        }
        s.append("\n    static void step() {\n");
        for (Network.Node n : net.order) s.append("        n").append(n.index).append("();\n");
        s.append("    }\n\n    static void run(int steps) {\n        System.out.println(")
         .append(quote("t" + String.join("", net.terminals.stream().map(o -> "\t" + o.label()).toList())))
         .append(");\n        for (int k = 0; k < steps; k++) {\n            t = k * dt;\n            step();\n            System.out.println(t");
        for (Network.Terminal o : net.terminals) s.append(" + \"\\t\" + ").append(switch (o.type()) {
            case NUM -> "v[" + o.slot() + "]";
            case BOOL -> "(v[" + o.slot() + "] != 0 ? \"true\" : \"false\")";
            case STR -> "esc(get(v[" + o.slot() + "]))";
            case UINT -> "Long.toUnsignedString(l(v[" + o.slot() + "]))";
        });
        s.append(" + \"\");\n        }\n    }\n").append(MAIN).append("}\n");
        return s.toString();
    }

    private static final String MAIN = """

            static int steps = 1;

            static void usage(String problem) {
                System.err.println(problem);
                System.err.println("Use: [--steps N] [--dt X] [Node.input=number ...]");
                System.err.println("Inputs: " + String.join(", ", inNames));
                System.exit(2);
            }

            public static void main(String[] args) throws Exception {
                try {
                    for (int i = 0; i < args.length; i++) {
                        if (args[i].equals("--steps") && i + 1 < args.length) steps = Integer.parseInt(args[++i]);
                        else if (args[i].equals("--dt") && i + 1 < args.length) dt = Double.parseDouble(args[++i]);
                        else {
                            int eq = args[i].indexOf('=');
                            int k = eq < 0 ? -1 : java.util.Arrays.asList(inNames).indexOf(args[i].substring(0, eq));
                            if (k < 0) usage("Unknown option or input: " + args[i]);
                            String x = args[i].substring(eq + 1);
                            in[k] = inTypes[k] == 2 ? text(x) : inTypes[k] == 3 ? uparse(x) : inTypes[k] == 1 && (x.equals("true") || x.equals("false"))
                                    ? (x.equals("true") ? 1 : 0) : Double.parseDouble(x);
                        }
                    }
                } catch (NumberFormatException e) { usage("Not a number: " + e.getMessage()); }
                if (!(dt > 0) || Double.isInfinite(dt)) usage("dt must be greater than 0");
                if (steps < 1) usage("steps must be at least 1");
                // A large stack lets recursive functions go deep.
                boolean[] failed = {false};
                Thread w = new Thread(null, () -> {
                    try { run(steps); } catch (StackOverflowError e) {
                        System.err.println("A function calls itself without stopping.");
                        failed[0] = true;
                    }
                }, "ndl", 256L << 20);
                w.start();
                w.join();
                if (failed[0]) System.exit(1);
            }
        """;

    private static String java(Ast.Expr e, Map<String, String> scope, Network net) {
        if (e instanceof Ast.Num n) return num(n.value());
        if (e instanceof Ast.UInt n) return uint(n.bits());
        if (e instanceof Ast.Var v) {
            String local = scope.get(v.name());
            return local != null ? local : net.funcs.containsKey(v.name()) ? "f_" + v.name().replace('.', '$') + "()" : "Math.PI";
        }
        if (e instanceof Ast.Call c) {
            List<String> args = c.args().stream().map(a -> java(a, scope, net)).toList();
            if (net.funcs.containsKey(c.name())) return "f_" + c.name().replace('.', '$') + "(" + join(args) + ")";
            if (c.name().startsWith("$")) return c.name().substring(1) + "(" + join(args) + ")";
            return String.format(Builtins.ALL.get(c.name()).template(), args.toArray());
        }
        if (e instanceof Ast.Unary u) {
            String a = java(u.arg(), scope, net);
            return u.op().equals("-") ? "(-" + a + ")" : "(" + a + " == 0 ? 1.0 : 0.0)";
        }
        if (e instanceof Ast.Cond c)
            return "(" + java(c.test(), scope, net) + " != 0 ? " + java(c.yes(), scope, net) + " : " + java(c.no(), scope, net) + ")";
        Ast.Binary b = (Ast.Binary) e;
        String l = java(b.left(), scope, net), r = java(b.right(), scope, net);
        return switch (b.op()) {
            case "+", "-", "*", "/", "%" -> "(" + l + " " + b.op() + " " + r + ")";
            case "^" -> "Math.pow(" + l + ", " + r + ")";
            case "&&", "||" -> "(" + l + " != 0 " + b.op() + " " + r + " != 0 ? 1.0 : 0.0)";
            default -> "(" + l + " " + b.op() + " " + r + " ? 1.0 : 0.0)";
        };
    }

    /** True when the program has Strings, so the output needs the string table. */
    static boolean text(Network net) {
        if (net.strings.size() > 1) return true;
        for (Network.Node n : net.nodes) {
            for (Network.Out o : n.outputs) if (o.type == Network.Type.STR) return true;
            for (Network.In i : n.inputs) if (i.type() == Network.Type.STR) return true;
        }
        return false;
    }

    /** A Java string literal; characters outside ASCII are written as escapes, so the encoding never matters. */
    static String javaString(String s) {
        StringBuilder q = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') q.append('\\').append(c);
            else if (c >= 32 && c < 127) q.append(c);
            else if (c < 32) q.append(String.format("\\%03o", (int) c));     // octal, since a u-escape of a line break would end the line
            else q.append(String.format("\\u%04x", (int) c));
        }
        return q.append('"').toString();
    }

    /** The same rules as Strings, for the program on its own. */
    private static final String RUNTIME = """
                static final java.util.HashMap<String, Integer> ids = new java.util.HashMap<>();
                static { for (int i = 0; i < S.size(); i++) ids.put(S.get(i), i); }
                static double text(String s) {
                    Integer k = ids.get(s);
                    if (k == null) { k = S.size(); S.add(s); ids.put(s, k); }
                    return k;
                }
                static String get(double x) { int k = (int) x; return k == x && k >= 0 && k < S.size() ? S.get(k) : ""; }
                static String esc(String s) { return s.replace("\\t", "\\\\t").replace("\\n", "\\\\n").replace("\\r", "\\\\r"); }
                static double cat(double a, double b) { return text(get(a) + get(b)); }
                static double cmp(double a, double b) {
                    int[] x = get(a).codePoints().toArray(), y = get(b).codePoints().toArray();
                    for (int i = 0; i < Math.min(x.length, y.length); i++) if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
                    return Integer.compare(x.length, y.length);
                }
                static double len(double s) { String t = get(s); return t.codePointCount(0, t.length()); }
                static double sub(double s, double i, double n) {
                    int[] c = get(s).codePoints().toArray();
                    double from = Math.max(0, Math.floor(i)), count = Math.floor(n);
                    if (!(from < c.length) || !(count > 0)) return 0;
                    int end = (int) Math.min(c.length, from + count);
                    return text(new String(c, (int) from, end - (int) from));
                }
                static double find(double s, double t) {
                    String a = get(s);
                    int k = a.indexOf(get(t));
                    return k < 0 ? -1 : a.codePointCount(0, k);
                }
                static double str(double x) {
                    String s = Double.toString(x);
                    return text(s.endsWith(".0") ? s.substring(0, s.length() - 2) : s);
                }
                static double strb(double x) { return text(x != 0 ? "true" : "false"); }
                static double num(double s) {
                    String t = get(s).strip();
                    return t.matches("[+-]?([0-9]+\\\\.?[0-9]*|\\\\.[0-9]+)([eE][+-]?[0-9]+)?") ? Double.parseDouble(t) : Double.NaN;
                }

            """;

    /** The same rules as UInts, for the program on its own. */
    private static final String UINTS = """
                // A UInt is 64 bits without a sign, carried by the double that has the same bits.
                static double u(long x) { return Double.longBitsToDouble(x); }
                static long l(double x) { return Double.doubleToRawLongBits(x); }
                static double uadd(double a, double b) { return u(l(a) + l(b)); }
                static double usub(double a, double b) { return u(l(a) - l(b)); }
                static double umul(double a, double b) { return u(l(a) * l(b)); }
                static double udiv(double a, double b) { return l(b) == 0 ? 0 : u(Long.divideUnsigned(l(a), l(b))); }
                static double umod(double a, double b) { return l(b) == 0 ? 0 : u(Long.remainderUnsigned(l(a), l(b))); }
                static double uand(double a, double b) { return u(l(a) & l(b)); }
                static double uor(double a, double b) { return u(l(a) | l(b)); }
                static double uxor(double a, double b) { return u(l(a) ^ l(b)); }
                static double unot(double a) { return u(~l(a)); }
                static double ushl(double a, double n) { return Long.compareUnsigned(l(n), 64) < 0 ? u(l(a) << l(n)) : 0; }
                static double ushr(double a, double n) { return Long.compareUnsigned(l(n), 64) < 0 ? u(l(a) >>> l(n)) : 0; }
                static double ucmp(double a, double b) { return Integer.signum(Long.compareUnsigned(l(a), l(b))); }
                static double unum(double a) { long x = l(a); return x >= 0 ? x : ((x >>> 1) | (x & 1)) * 2.0; }
                static double uint(double x) {
                    if (!(x >= 1)) return 0;
                    if (x >= 0x1p64) return u(-1L);
                    return u(x < 0x1p63 ? (long) x : (long) (x - 0x1p63) + Long.MIN_VALUE);
                }
                static double ustr(double a) { return text(Long.toUnsignedString(l(a))); }
                static double uparse(String text) {
                    String s = text.strip();
                    boolean hex = s.startsWith("0x") || s.startsWith("0X");
                    String digits = s.substring(hex ? 2 : 0, s.length() - (s.endsWith("u") ? 1 : 0));
                    if (digits.startsWith("+")) throw new NumberFormatException(s);
                    return u(Long.parseUnsignedLong(digits, hex ? 16 : 10));
                }

            """;

    private static String num(double d) {
        return Double.isNaN(d) ? "Double.NaN" : d == Double.POSITIVE_INFINITY ? "Double.POSITIVE_INFINITY"
                : d == Double.NEGATIVE_INFINITY ? "Double.NEGATIVE_INFINITY" : d < 0 ? "(" + d + ")" : Double.toString(d);
    }

    private static String uint(long bits) { return "u(0x" + Long.toHexString(bits) + "L)"; }
    private static String value(Network.In in) { return in.type() == Network.Type.UINT ? uint(UInts.bits(in.value)) : num(in.value); }

    private static String quote(String s) { return "\"" + s.replace("\t", "\\t") + "\""; }
    private static String join(List<String> xs) { return String.join(", ", xs); }

    public static void toJar(Network net, Path jar) throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) throw new IOException("Making a jar needs a JDK, but this is only a Java runtime.");
        Path dir = Files.createTempDirectory("ndl");
        try {
            Path src = dir.resolve(CLASS + ".java");
            Files.writeString(src, toJava(net));
            StringWriter log = new StringWriter();
            try (var fm = javac.getStandardFileManager(null, null, null)) {
                var opts = List.of("-encoding", "UTF-8", "-d", dir.toString());
                boolean ok = javac.getTask(log, fm, null, opts, null, fm.getJavaFileObjects(src)).call();
                if (!ok) throw new IOException("javac failed:\n" + log);
            }
            Manifest m = new Manifest();
            m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            m.getMainAttributes().put(Attributes.Name.MAIN_CLASS, CLASS);
            try (var files = Files.list(dir);
                 var out = new JarOutputStream(Files.newOutputStream(jar), m)) {
                for (Path f : files.sorted().toList()) {
                    out.putNextEntry(new JarEntry(f.getFileName().toString()));
                    Files.copy(f, out);
                    out.closeEntry();
                }
            }
        } finally {
            try (var files = Files.list(dir)) { for (Path f : files.toList()) Files.delete(f); }
            Files.delete(dir);
        }
    }

    private Compiler() {}
}
