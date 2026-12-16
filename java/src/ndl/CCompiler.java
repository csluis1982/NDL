package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Checked network -> C source for a stand-alone program. It does the same work as the
 * Java output and prints the same table. Build it with:
 *     cc -O2 -ffp-contract=off -o prog prog.c -lm -lpthread
 */
public final class CCompiler {
    /** C for each builtin; %s is one argument. Java's rules for NaN and -0.0 are kept. */
    private static final Map<String, String> BUILTINS = Map.ofEntries(
            Map.entry("sin", "sin(%s)"), Map.entry("cos", "cos(%s)"), Map.entry("tan", "tan(%s)"),
            Map.entry("asin", "asin(%s)"), Map.entry("acos", "acos(%s)"), Map.entry("atan", "atan(%s)"),
            Map.entry("tanh", "tanh(%s)"), Map.entry("exp", "exp(%s)"), Map.entry("log", "log(%s)"),
            Map.entry("sqrt", "sqrt(%s)"), Map.entry("abs", "fabs(%s)"), Map.entry("floor", "floor(%s)"),
            Map.entry("ceil", "ceil(%s)"), Map.entry("round", "rint(%s)"), Map.entry("sign", "ndl_sign(%s)"),
            Map.entry("min", "ndl_min(%s, %s)"), Map.entry("max", "ndl_max(%s, %s)"), Map.entry("pow", "ndl_pow(%s, %s)"));

    public static String toC(Network net) {
        StringBuilder s = new StringBuilder(HEAD);
        List<Network.External> ext = net.externals();
        Map<Network.In, Integer> extIndex = new HashMap<>();
        for (int i = 0; i < ext.size(); i++) extIndex.put(ext.get(i).in(), i);

        s.append("/* Every value in the network has a slot here. */\n");
        s.append("static double v[").append(net.slots + 1).append("];\n");
        s.append("static double t, dt = 0.001;\n");
        s.append("\n/* Values you can set on the command line, as Name=number. */\n");
        s.append("#define INPUTS ").append(ext.size()).append("\n");
        s.append("static const char *inNames[] = {");
        for (Network.External e : ext) s.append(quote(e.name())).append(", ");
        s.append("0};\nstatic double in[] = {");
        for (Network.External e : ext) s.append(num(e.in().value)).append(", ");
        s.append("0};\n");

        // Only functions the nodes call, with numbered C names, since NDL names may use letters C does not allow.
        java.util.Set<String> called = new java.util.LinkedHashSet<>();
        for (Network.Node n : net.nodes) for (Network.Out o : n.outputs) calls(o.body, net, called);
        List<Network.Func> funcs = net.funcs.values().stream().filter(f -> called.contains(f.name())).toList();
        Map<String, String> funcNames = new HashMap<>();
        for (Network.Func f : funcs) funcNames.put(f.name(), "f" + funcNames.size());
        if (!funcs.isEmpty()) {
            s.append("\n/* Functions. A function that calls itself too deeply stops the program. */\n");
            s.append("static long depth;\n");
            s.append("static void too_deep(void) { fputs(\"A function calls itself without stopping.\\n\", stderr); exit(1); }\n");
            for (Network.Func f : funcs) s.append(proto(f, funcNames)).append(";\n");
            for (Network.Func f : funcs) {
                Map<String, String> scope = new HashMap<>();
                for (int i = 0; i < f.params().size(); i++) scope.put(f.params().get(i), "p" + i);
                s.append("\n").append(proto(f, funcNames)).append(" { /* ").append(comment(f.name())).append(" */\n")
                 .append("    if (++depth > 1000000) too_deep();\n");
                for (int i = 0; i < f.params().size(); i++)
                    if (!uses(f.body(), f.params().get(i))) s.append("    (void)p").append(i).append(";\n");
                s
                 .append("    double r = ").append(c(f.body(), scope, funcNames)).append(";\n")
                 .append("    depth--;\n    return r;\n}\n");
            }
        }

        for (Network.Node n : net.nodes) {
            s.append("\n/* node ").append(comment(n.title())).append(" */\nstatic void n").append(n.index).append("(void) {\n");
            java.util.Set<String> used = new java.util.HashSet<>();
            for (Network.Out o : n.outputs)
                o.scope.forEach((k, i) -> { if (uses(o.body, k)) used.add("x" + i); });
            for (int i = 0; i < n.inputs.size(); i++) {
                Network.In in = n.inputs.get(i);
                if (!used.contains("x" + i)) continue;
                s.append("    double x").append(i).append(" = ").append(switch (in.source) {
                    case WIRE -> "v[" + in.slot + "]";
                    case TIME -> "t";
                    case DT -> "dt";
                    case CONSTANT -> num(in.value);
                    case EXTERNAL -> "in[" + extIndex.get(in) + "]";
                }).append(";").append(" /* ").append(comment(in.name)).append(" */\n");
            }
            for (Network.Out o : n.outputs) {
                Map<String, String> scope = new HashMap<>();
                o.scope.forEach((k, i) -> scope.put(k, "x" + i));
                s.append("    v[").append(o.slot).append("] = ").append(c(o.body, scope, funcNames))
                 .append("; /* ").append(comment(o.name)).append(" */\n");
            }
            s.append("}\n");
        }

        s.append("\n/* One step: every node, in an order where a node runs after what it reads. */\nstatic void step(void) {\n");
        for (Network.Node n : net.order) s.append("    n").append(n.index).append("();\n");
        s.append("}\n\nstatic void run(long steps) {\n    puts(")
         .append(quote("t" + String.join("", net.terminals.stream().map(o -> "\t" + o.label()).toList())))
         .append(");\n    for (long k = 0; k < steps; k++) {\n        t = k * dt;\n        step();\n        put_num(t);\n");
        for (Network.Terminal o : net.terminals)
            s.append("        putchar('\\t'); put_num(v[").append(o.slot()).append("]);\n");
        s.append("        putchar('\\n');\n    }\n}\n");
        s.append(MAIN.replace("@BIG_STACK@", funcs.isEmpty() ? "0" : "1"));
        return s.toString();
    }

    private static String proto(Network.Func f, Map<String, String> names) {
        List<String> ps = new ArrayList<>();
        for (int i = 0; i < f.params().size(); i++) ps.add("double p" + i);
        return "static double " + names.get(f.name()) + "(" + (ps.isEmpty() ? "void" : String.join(", ", ps)) + ")";
    }

    /** Adds every function e calls, and the ones those call. */
    private static void calls(Ast.Expr e, Network net, java.util.Set<String> found) {
        String f = e instanceof Ast.Call c ? c.name() : e instanceof Ast.Var v ? v.name() : null;
        if (f != null && net.funcs.containsKey(f) && found.add(f)) calls(net.funcs.get(f).body(), net, found);
        if (e instanceof Ast.Call c) for (Ast.Expr a : c.args()) calls(a, net, found);
        if (e instanceof Ast.Unary u) calls(u.arg(), net, found);
        if (e instanceof Ast.Cond k) { calls(k.test(), net, found); calls(k.yes(), net, found); calls(k.no(), net, found); }
        if (e instanceof Ast.Binary b) { calls(b.left(), net, found); calls(b.right(), net, found); }
    }

    private static boolean uses(Ast.Expr e, String name) {
        if (e instanceof Ast.Var v) return v.name().equals(name);
        if (e instanceof Ast.Call c) return c.args().stream().anyMatch(a -> uses(a, name));
        if (e instanceof Ast.Unary u) return uses(u.arg(), name);
        if (e instanceof Ast.Cond k) return uses(k.test(), name) || uses(k.yes(), name) || uses(k.no(), name);
        if (e instanceof Ast.Binary b) return uses(b.left(), name) || uses(b.right(), name);
        return false;
    }

    private static String c(Ast.Expr e, Map<String, String> scope, Map<String, String> funcs) {
        if (e instanceof Ast.Num n) return num(n.value());
        if (e instanceof Ast.Var v) {
            String local = scope.get(v.name());
            return local != null ? local : funcs.containsKey(v.name()) ? funcs.get(v.name()) + "()" : "NDL_PI";
        }
        if (e instanceof Ast.Call call) {
            List<String> args = call.args().stream().map(a -> c(a, scope, funcs)).toList();
            if (funcs.containsKey(call.name())) return funcs.get(call.name()) + "(" + String.join(", ", args) + ")";
            return String.format(BUILTINS.get(call.name()), args.toArray());
        }
        if (e instanceof Ast.Unary u) {
            String a = c(u.arg(), scope, funcs);
            return u.op().equals("-") ? "(-" + a + ")" : "(" + a + " == 0 ? 1.0 : 0.0)";
        }
        if (e instanceof Ast.Cond k)
            return "(" + c(k.test(), scope, funcs) + " != 0 ? " + c(k.yes(), scope, funcs) + " : " + c(k.no(), scope, funcs) + ")";
        Ast.Binary b = (Ast.Binary) e;
        String l = c(b.left(), scope, funcs), r = c(b.right(), scope, funcs);
        return switch (b.op()) {
            case "+", "-", "*", "/" -> "(" + l + " " + b.op() + " " + r + ")";
            case "%" -> "fmod(" + l + ", " + r + ")";
            case "^" -> "ndl_pow(" + l + ", " + r + ")";
            case "&&", "||" -> "(" + l + " != 0 " + b.op() + " " + r + " != 0 ? 1.0 : 0.0)";
            default -> "(" + l + " " + b.op() + " " + r + " ? 1.0 : 0.0)";
        };
    }

    /** A C literal with exactly the same value. */
    static String num(double d) {
        if (Double.isNaN(d)) return "NAN";
        if (Double.isInfinite(d)) return d > 0 ? "INFINITY" : "(-INFINITY)";
        String s = Double.toString(d);
        return d < 0 || s.startsWith("-") ? "(" + s + ")" : s;
    }

    private static String quote(String s) {
        StringBuilder q = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '\\' -> q.append("\\\\");
                case '"' -> q.append("\\\"");
                case '\t' -> q.append("\\t");
                case '\n' -> q.append("\\n");
                default -> q.append(ch);
            }
        }
        return q.append('"').toString();
    }

    private static String comment(String s) { return s.replace("*/", "* /"); }

    private static final String HEAD = """
        /* Made by the NDL compiler.
         * Build: cc -O2 -ffp-contract=off -o prog prog.c -lm -lpthread
         * Run:   ./prog --steps 10 --dt 0.01 [Node.input=number ...]
         */
        #include <math.h>
        #include <pthread.h>
        #include <stdio.h>
        #include <stdlib.h>
        #include <string.h>

        #define NDL_PI 3.141592653589793

        /* Java's rules, so the numbers match the NDL simulator. */
        static inline double ndl_sign(double x) { return x > 0 ? 1.0 : x < 0 ? -1.0 : x; }
        static inline double ndl_min(double a, double b) {
            if (a != a) return a;
            if (b != b) return b;
            if (a == 0 && b == 0) return signbit(a) ? a : b;
            return a < b ? a : b;
        }
        static inline double ndl_max(double a, double b) {
            if (a != a) return a;
            if (b != b) return b;
            if (a == 0 && b == 0) return signbit(a) ? b : a;
            return a > b ? a : b;
        }
        static inline double ndl_pow(double x, double y) {
            if (y != y || (isinf(y) && fabs(x) == 1)) return NAN;
            return pow(x, y);
        }

        /* Prints a number the way Java does: 0.5, 120.0, 1.0E-4, NaN, Infinity. */
        static void put_num(double x) {
            char buf[40], digits[20];
            int p, e, n, i;
            if (x != x) { fputs("NaN", stdout); return; }
            if (isinf(x)) { fputs(x > 0 ? "Infinity" : "-Infinity", stdout); return; }
            if (signbit(x)) { putchar('-'); x = -x; }
            if (x == 0) { fputs("0.0", stdout); return; }
            for (p = 1; p < 17; p++) {           /* fewest digits that read back as x */
                snprintf(buf, sizeof buf, "%.*e", p, x);
                if (strtod(buf, 0) == x) break;
            }
            snprintf(buf, sizeof buf, "%.*e", p, x);
            for (n = 0, i = 0; buf[i] != 'e'; i++) if (buf[i] != '.') digits[n++] = buf[i];
            e = atoi(buf + i + 1);
            while (n > 1 && digits[n - 1] == '0') n--;
            digits[n] = 0;
            if (x >= 1e-3 && x < 1e7) {
                if (e >= 0) {
                    for (i = 0; i <= e; i++) putchar(i < n ? digits[i] : '0');
                    putchar('.');
                    if (n > e + 1) fputs(digits + e + 1, stdout); else putchar('0');
                } else {
                    fputs("0.", stdout);
                    for (i = 1; i < -e; i++) putchar('0');
                    fputs(digits, stdout);
                }
            } else {
                printf("%c.%sE%d", digits[0], n > 1 ? digits + 1 : "0", e);
            }
        }

        """;

    private static final String MAIN = """

        static long steps = 1;

        static void usage(const char *problem, const char *what) {
            int i;
            fprintf(stderr, "%s%s\\n", problem, what);
            fputs("Use: [--steps N] [--dt X] [Node.input=number ...]\\nInputs: ", stderr);
            for (i = 0; i < INPUTS; i++) fprintf(stderr, "%s%s", i ? ", " : "", inNames[i]);
            fputc('\\n', stderr);
            exit(2);
        }

        static double number(const char *s) {
            char *end;
            double d = strtod(s, &end);
            if (*s == 0 || *end != 0) usage("Not a number: ", s);
            return d;
        }

        static void *worker(void *unused) { (void)unused; run(steps); return 0; }

        int main(int argc, char **argv) {
            int i, k;
            for (i = 1; i < argc; i++) {
                if (!strcmp(argv[i], "--steps") && i + 1 < argc) {
                    double d = number(argv[++i]);
                    if (d != floor(d) || d > 2147483647.0) usage("Not a number: ", argv[i]);
                    steps = (long)d;
                } else if (!strcmp(argv[i], "--dt") && i + 1 < argc) {
                    dt = number(argv[++i]);
                } else {
                    const char *eq = strchr(argv[i], '=');
                    for (k = 0; eq && k < INPUTS; k++)
                        if (strlen(inNames[k]) == (size_t)(eq - argv[i]) && !strncmp(inNames[k], argv[i], eq - argv[i])) break;
                    if (!eq || k == INPUTS) usage("Unknown option or input: ", argv[i]);
                    in[k] = number(eq + 1);
                }
            }
            if (!(dt > 0) || isinf(dt)) usage("dt must be greater than 0", "");
            if (steps < 1) usage("steps must be at least 1", "");
            if (@BIG_STACK@) {   /* a large stack lets recursive functions go deep */
                pthread_t th;
                pthread_attr_t at;
                pthread_attr_init(&at);
                pthread_attr_setstacksize(&at, (size_t)1 << 30);
                if (pthread_create(&th, &at, worker, 0) == 0) { pthread_join(th, 0); return 0; }
            }
            run(steps);
            return 0;
        }
        """;

    private CCompiler() {}
}
