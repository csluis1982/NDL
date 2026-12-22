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
        for (Network.External e : ext) s.append(e.in().type() == Network.Type.UINT ? "0" : num(e.in().value)).append(", ");
        s.append("0};\n/* 0 a number, 1 a Bool, 2 a String, 3 a UInt. */\nstatic const int inTypes[] = {");
        for (Network.External e : ext) s.append(e.in().type().ordinal()).append(", ");
        s.append("0};\n");
        if (net.uints) s.append(UINTS);
        boolean text = Compiler.text(net);
        if (text) {
            s.append("\n/* The strings written in the program; a String value is the number of its text. */\n");
            s.append("static const char *LIT[] = {");
            for (String x : net.strings) s.append(cString(x)).append(", ");
            s.append("0};\nstatic const size_t LITN[] = {");
            for (String x : net.strings) s.append(x.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).append(", ");
            s.append("0};\n").append(TEXT);
            if (net.uints) s.append(UINT_TEXT);
        }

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
                    case CONSTANT -> in.type() == Network.Type.UINT ? uint(UInts.bits(in.value)) : num(in.value);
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
            s.append("        putchar('\\t'); ").append(switch (o.type()) {
                case NUM -> "put_num(v[" + o.slot() + "]);";
                case BOOL -> "fputs(v[" + o.slot() + "] != 0 ? \"true\" : \"false\", stdout);";
                case STR -> "put_text(v[" + o.slot() + "]);";
                case UINT -> "put_uint(v[" + o.slot() + "]);";
            }).append("\n");
        s.append("        putchar('\\n');\n    }\n}\n");
        // C cannot call a function in a table of starting values, so UInts are filled in by main.
        StringBuilder uints = new StringBuilder();
        for (int i = 0; i < ext.size(); i++)
            if (ext.get(i).in().type() == Network.Type.UINT)
                uints.append("    in[").append(i).append("] = ").append(uint(UInts.bits(ext.get(i).in().value))).append(";\n");
        s.append(MAIN.replace("@BIG_STACK@", funcs.isEmpty() ? "0" : "1")
                .replace("@TEXT@\n", text ? "    for (i = 0; LIT[i]; i++) s_text(LIT[i], LITN[i]);\n" : "")
                .replace("    @UINTS@\n", uints)
                .replace("@UINT_INPUT@", net.uints ? "if (inTypes[k] == 3) { if (!ui_read(eq + 1, &in[k])) usage(\"Not a UInt: \", eq + 1); }\n            else " : "")
                .replace("@STR_INPUT@", text ? "if (inTypes[k] == 2) in[k] = s_text(eq + 1, strlen(eq + 1));\n            else " : ""));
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
        if (e instanceof Ast.UInt n) return uint(n.bits());
        if (e instanceof Ast.Var v) {
            String local = scope.get(v.name());
            return local != null ? local : funcs.containsKey(v.name()) ? funcs.get(v.name()) + "()" : "NDL_PI";
        }
        if (e instanceof Ast.Call call) {
            List<String> args = call.args().stream().map(a -> c(a, scope, funcs)).toList();
            if (funcs.containsKey(call.name())) return funcs.get(call.name()) + "(" + String.join(", ", args) + ")";
            if (call.name().startsWith("$u")) return "ui_" + call.name().substring(2) + "(" + String.join(", ", args) + ")";
            if (call.name().startsWith("$")) return "s_" + call.name().substring(1) + "(" + String.join(", ", args) + ")";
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

    private static String uint(long bits) { return "ui_box(0x" + Long.toHexString(bits) + "ULL)"; }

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

    /** A C string literal of the UTF-8 bytes; octal escapes, since a hex escape would eat the digits after it. */
    private static String cString(String s) {
        StringBuilder q = new StringBuilder("\"");
        for (byte b : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if (c == '"' || c == '\\') q.append('\\').append((char) c);
            else if (c >= 32 && c < 127 && c != '?') q.append((char) c);    // no ?, so no trigraphs
            else q.append(String.format("\\%03o", c));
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

        /* Writes a number the way Java does: 0.5, 120.0, 1.0E-4, NaN, Infinity. */
        static void fmt_num(char *o, double x) {
            char buf[40], digits[20];
            int p, e, n, i;
            if (x != x) { strcpy(o, "NaN"); return; }
            if (isinf(x)) { strcpy(o, x > 0 ? "Infinity" : "-Infinity"); return; }
            if (signbit(x)) { *o++ = '-'; x = -x; }
            if (x == 0) { strcpy(o, "0.0"); return; }
            /* Fewest digits that read back as x. A shorter number shows up in 15 digits with zeros
               at the end, which go below; only the tiniest numbers hold fewer than 15 good digits. */
            for (p = x < 2.3e-308 ? 1 : 14; ; p++) {
                snprintf(buf, sizeof buf, "%.*e", p, x);
                if (p == 16 || strtod(buf, 0) == x) break;
            }
            for (n = 0, i = 0; buf[i] != 'e'; i++) if (buf[i] != '.') digits[n++] = buf[i];
            e = atoi(buf + i + 1);
            while (n > 1 && digits[n - 1] == '0') n--;
            digits[n] = 0;
            if (x >= 1e-3 && x < 1e7) {
                if (e >= 0) {
                    for (i = 0; i <= e; i++) *o++ = i < n ? digits[i] : '0';
                    *o++ = '.';
                    if (n > e + 1) { strcpy(o, digits + e + 1); o += strlen(o); } else *o++ = '0';
                } else {
                    *o++ = '0';
                    *o++ = '.';
                    for (i = 1; i < -e; i++) *o++ = '0';
                    strcpy(o, digits);
                    o += strlen(o);
                }
                *o = 0;
            } else {
                sprintf(o, "%c.%sE%d", digits[0], n > 1 ? digits + 1 : "0", e);
            }
        }

        static void put_num(double x) { char b[64]; fmt_num(b, x); fputs(b, stdout); }

        """;

    /** The string table, with the same rules as Strings in the simulator. Lengths and places count UTF-8 characters. */
    private static final String TEXT = """

        static char **S;
        static size_t *SN, nS, capS;
        static long *H;            /* hash table of places in S, -1 when empty */
        static size_t capH;

        static size_t s_hash(const char *p, size_t n) {
            size_t h = 1469598103934665603u, i;
            for (i = 0; i < n; i++) h = (h ^ (unsigned char)p[i]) * 1099511628211u;
            return h;
        }

        static inline void *s_more(void *p, size_t n) {
            p = realloc(p, n);
            if (!p) { fputs("Out of memory for strings.\\n", stderr); exit(1); }
            return p;
        }

        /* The number of the text p (n bytes), adding it to the table if it is new. */
        static inline double s_text(const char *p, size_t n) {
            size_t h, i;
            long k;
            if (2 * (nS + 1) > capH) {
                capH = capH ? 2 * capH : 64;
                H = s_more(H, capH * sizeof *H);
                for (i = 0; i < capH; i++) H[i] = -1;
                for (i = 0; i < nS; i++) {
                    h = s_hash(S[i], SN[i]) & (capH - 1);
                    while (H[h] >= 0) h = (h + 1) & (capH - 1);
                    H[h] = (long)i;
                }
            }
            h = s_hash(p, n) & (capH - 1);
            while ((k = H[h]) >= 0) {
                if (SN[k] == n && !memcmp(S[k], p, n)) return (double)k;
                h = (h + 1) & (capH - 1);
            }
            if (nS == capS) {
                capS = capS ? 2 * capS : 64;
                S = s_more(S, capS * sizeof *S);
                SN = s_more(SN, capS * sizeof *SN);
            }
            S[nS] = s_more(0, n + 1);
            memcpy(S[nS], p, n);
            S[nS][n] = 0;
            SN[nS] = n;
            H[h] = (long)nS;
            return (double)nS++;
        }

        /* The place of x in the table; anything else reads as "" (place 0). */
        static size_t s_at(double x) {
            size_t k;
            if (!(x >= 0 && x < (double)nS)) return 0;
            k = (size_t)x;
            return (double)k == x ? k : 0;
        }

        static inline int s_lead(unsigned char c) { return (c & 0xC0) != 0x80; }

        static size_t s_chars(const char *p, size_t n) {
            size_t i, c = 0;
            for (i = 0; i < n; i++) c += s_lead((unsigned char)p[i]);
            return c;
        }

        /* The byte where character number c starts (or n). */
        static size_t s_byte(const char *p, size_t n, size_t c) {
            size_t i = 0;
            while (i < n && c > 0) { i++; while (i < n && !s_lead((unsigned char)p[i])) i++; c--; }
            return i;
        }

        static inline double s_cat(double a, double b) {
            size_t x = s_at(a), y = s_at(b);
            char *p = s_more(0, SN[x] + SN[y] + 1);
            double r;
            memcpy(p, S[x], SN[x]);
            memcpy(p + SN[x], S[y], SN[y]);
            r = s_text(p, SN[x] + SN[y]);
            free(p);
            return r;
        }

        static inline double s_cmp(double a, double b) {
            size_t x = s_at(a), y = s_at(b), n = SN[x] < SN[y] ? SN[x] : SN[y];
            int c = memcmp(S[x], S[y], n);
            if (c) return c < 0 ? -1 : 1;
            return SN[x] < SN[y] ? -1 : SN[x] > SN[y] ? 1 : 0;
        }

        static inline double s_len(double s) { size_t x = s_at(s); return (double)s_chars(S[x], SN[x]); }

        static inline double s_sub(double s, double i, double n) {
            size_t x = s_at(s), chars = s_chars(S[x], SN[x]), from, to;
            double f = floor(i), c = floor(n);
            if (f < 0 || f != f) f = 0;
            if (!(f < (double)chars) || !(c > 0)) return 0;
            if (c > (double)chars - f) c = (double)chars - f;
            from = s_byte(S[x], SN[x], (size_t)f);
            to = s_byte(S[x], SN[x], (size_t)(f + c));
            return s_text(S[x] + from, to - from);
        }

        static inline double s_find(double s, double t) {
            size_t x = s_at(s), y = s_at(t), i;
            if (SN[y] > SN[x]) return -1;
            for (i = 0; i + SN[y] <= SN[x]; i++)
                if (!memcmp(S[x] + i, S[y], SN[y])) return (double)s_chars(S[x], i);
            return -1;
        }

        static inline double s_str(double x) {
            char b[64];
            size_t n;
            fmt_num(b, x);
            n = strlen(b);
            if (n > 2 && b[n - 2] == '.' && b[n - 1] == '0') n -= 2;
            return s_text(b, n);
        }

        static inline double s_strb(double x) { return x != 0 ? s_text("true", 4) : s_text("false", 5); }

        /* The number a string spells, or NaN. Spaces around it are allowed; nothing else is. */
        static inline double s_num(double s) {
            size_t x = s_at(s), a = 0, b = SN[x], i, d = 0;
            const char *p = S[x];
            char *copy;
            double r;
            while (a < b && (unsigned char)p[a] <= ' ') a++;
            while (b > a && (unsigned char)p[b - 1] <= ' ') b--;
            i = a;
            if (i < b && (p[i] == '+' || p[i] == '-')) i++;
            while (i < b && p[i] >= '0' && p[i] <= '9') { i++; d++; }
            if (i < b && p[i] == '.') { i++; while (i < b && p[i] >= '0' && p[i] <= '9') { i++; d++; } }
            if (d == 0) return NAN;
            if (i < b && (p[i] == 'e' || p[i] == 'E')) {
                size_t e = 0;
                i++;
                if (i < b && (p[i] == '+' || p[i] == '-')) i++;
                while (i < b && p[i] >= '0' && p[i] <= '9') { i++; e++; }
                if (e == 0) return NAN;
            }
            if (i != b) return NAN;
            copy = s_more(0, b - a + 1);
            memcpy(copy, p + a, b - a);
            copy[b - a] = 0;
            r = strtod(copy, 0);
            free(copy);
            return r;
        }

        /* A String in the table of results: tabs and line breaks are written \\t, \\n and \\r. */
        static inline void put_text(double s) {
            size_t x = s_at(s), i;
            for (i = 0; i < SN[x]; i++) {
                char c = S[x][i];
                if (c == '\\t') fputs("\\\\t", stdout);
                else if (c == '\\n') fputs("\\\\n", stdout);
                else if (c == '\\r') fputs("\\\\r", stdout);
                else putchar(c);
            }
        }
        """;

    /** The same rules as UInts, for the C program. */
    private static final String UINTS = """

        /* A UInt is 64 bits without a sign, carried by the double that has the same bits.
         * This needs a machine that copies doubles unchanged, as every 64-bit one does. */
        #include <errno.h>
        #include <stdint.h>
        static inline double ui_box(uint64_t x) { double d; memcpy(&d, &x, sizeof d); return d; }
        static inline uint64_t ui_bits(double d) { uint64_t x; memcpy(&x, &d, sizeof x); return x; }
        static inline double ui_add(double a, double b) { return ui_box(ui_bits(a) + ui_bits(b)); }
        static inline double ui_sub(double a, double b) { return ui_box(ui_bits(a) - ui_bits(b)); }
        static inline double ui_mul(double a, double b) { return ui_box(ui_bits(a) * ui_bits(b)); }
        static inline double ui_div(double a, double b) { return ui_bits(b) ? ui_box(ui_bits(a) / ui_bits(b)) : 0; }
        static inline double ui_mod(double a, double b) { return ui_bits(b) ? ui_box(ui_bits(a) % ui_bits(b)) : 0; }
        static inline double ui_and(double a, double b) { return ui_box(ui_bits(a) & ui_bits(b)); }
        static inline double ui_or(double a, double b) { return ui_box(ui_bits(a) | ui_bits(b)); }
        static inline double ui_xor(double a, double b) { return ui_box(ui_bits(a) ^ ui_bits(b)); }
        static inline double ui_not(double a) { return ui_box(~ui_bits(a)); }
        static inline double ui_shl(double a, double n) { return ui_bits(n) < 64 ? ui_box(ui_bits(a) << ui_bits(n)) : 0; }
        static inline double ui_shr(double a, double n) { return ui_bits(n) < 64 ? ui_box(ui_bits(a) >> ui_bits(n)) : 0; }
        static inline double ui_cmp(double a, double b) {
            uint64_t x = ui_bits(a), y = ui_bits(b);
            return x < y ? -1 : x > y ? 1 : 0;
        }
        static inline double ui_num(double a) { return (double)ui_bits(a); }
        static inline double ui_int(double x) {
            if (!(x >= 1)) return 0;
            return ui_box(x >= 18446744073709551616.0 ? UINT64_MAX : (uint64_t)x);
        }
        static inline void put_uint(double a) { printf("%llu", (unsigned long long)ui_bits(a)); }

        /* Reads 17, 17u, 0xff or 0xffu; returns 0 when s is none of those. */
        static inline int ui_read(const char *s, double *to) {
            int hex = s[0] == '0' && (s[1] == 'x' || s[1] == 'X');
            const char *digits = hex ? s + 2 : s;
            size_t n = strspn(digits, hex ? "0123456789abcdefABCDEF" : "0123456789");
            if (n == 0 || (digits[n] && strcmp(digits + n, "u"))) return 0;
            errno = 0;
            *to = ui_box(strtoull(digits, 0, hex ? 16 : 10));
            return errno == 0;
        }
        """;

    /** Needs both UINTS and TEXT. */
    private static final String UINT_TEXT = """

        static inline double ui_str(double a) {
            char b[24];
            return s_text(b, (size_t)sprintf(b, "%llu", (unsigned long long)ui_bits(a)));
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
            @TEXT@
            @UINTS@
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
                    @STR_INPUT@@UINT_INPUT@if (inTypes[k] == 1 && (!strcmp(eq + 1, "true") || !strcmp(eq + 1, "false"))) in[k] = !strcmp(eq + 1, "true");
                    else in[k] = number(eq + 1);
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
