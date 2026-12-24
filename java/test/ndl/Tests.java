package ndl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Run with ./build.sh test */
public final class Tests {
    private static int bad, count;

    private static void is(String what, Object got, Object want) {
        count++;
        if (!want.equals(got)) { bad++; System.out.println("FAIL " + what + ": got " + got + ", want " + want); }
    }

    private static Network net(String src) {
        Compiler.Result r = Compiler.check(src);
        if (!r.ok()) throw new AssertionError(r.diags() + "\n" + src);
        return r.network();
    }

    private static double out(Network n, Map<String, String> in, int steps, double dt) {
        Simulation s = new Simulation(n, dt);
        in.forEach(s::setInput);
        for (int i = 0; i < steps; i++) s.step();
        return s.value(n.terminals.get(0).slot());
    }

    private static double eval(String e) { return out(net("node A { in: x = 3; out: y = " + e + "; } NET { y:A -> END }"), Map.of(), 1, 1); }

    private static void fails(String src, String part) {
        Compiler.Result r = Compiler.check(src);
        is("error '" + part + "' in " + r.diags(), !r.ok() && r.diags().stream().anyMatch(d -> d.isError() && d.message().contains(part)), true);
    }

    private static Network file(String f) throws Exception { return net(Files.readString(Path.of("test/old", f))); }
    private static Network fresh(String f) throws Exception { return net(Files.readString(Path.of("examples", f))); }
    private static Network body(String b) { return net(NEW + "net N(p: Num = 4, q: Num) -> (out: Num) { " + b + " }"); }
    private static void badBody(String b, String part) { fails(NEW + "net N(p: Num) -> (out: Num) { " + b + " }", part); }
    private static final String NEW = "type Num = Float; node Add(x: Num, y: Num = 10) -> (h: Num) { h = x + y; } "
            + "node Two(x: Num) -> (a: Num, b: Num) { a = x + 1; b = x * 2; } ";

    private static void nested() throws Exception {
        String src = Files.readString(Path.of("examples/sort8.ndl"));
        is("sort8 has no warnings", Compiler.check(src).diags().toString(), "[]");
        Network n = net(src);
        String[] names = {"a.a", "a.b", "a.c", "a.d", "b.a", "b.b", "b.c", "b.d"};
        is("sort8 inputs", n.externals().stream().map(Network.External::name).toList(), java.util.List.of(names));
        // A sorting network that sorts every mix of 0 and 1 sorts everything.
        int wrong = 0;
        for (int bits = 0; bits < 256; bits++) {
            Simulation s = new Simulation(n, 1);
            for (int i = 0; i < 8; i++) s.setInput(names[i], "" + (bits >> i & 1));
            s.step();
            for (int i = 0; i < 8; i++) if (s.value(n.terminals.get(i).slot()) != (i >= 8 - Integer.bitCount(bits) ? 1 : 0)) wrong++;
        }
        is("sort8 sorts", wrong, 0);
        same(n, 3);

        String dbl = NEW + "net D Double(x: Num, k: Num = 2) -> (r: Num) { r = x * k; } ";
        is("call by name, default, inline", out(net(dbl + "net N(p: Num = 5) -> (o: Num) { let a = Double(x: p); o = a + Double(x: a, k: 3) + D(x: -1).r; }"), Map.of(), 1, 1), 38.0);
        Network two = net(dbl + "net Q Quad(x: Num) -> (r: Num) { r = Double(x: Double(x: x)); } net N() -> (o: Num) { o = Quad(x: 3); }");
        is("two levels", out(two, Map.of(), 1, 1), 12.0);
        same(two, 2);
        Network cnt = net("net C(x: Float) -> (n: Float) { let k = k + x; n = k; } net N() -> (o: Float) { let a = C(x: 1); let b = C(x: 10); o = a + b; }");
        is("each copy has its own memory", out(cnt, Map.of(), 4, 1), 44.0);
        same(cnt, 5);
        Network loop = net(dbl + "net N() -> (o: Num) { let a = Double(x: b); let b = a + 1; o = b; }");
        is("loop through a net", out(loop, Map.of(), 3, 1), 7.0);
        is("net defined later", out(net("net Z() -> (o: Float) { o = 4; } net N() -> (o: Float) { o = Z(); }"), Map.of(), 1, 1), 4.0);
        is("inline net as input", out(net(dbl + "net U(d: net D) -> (o: Num) { o = d.r + 1; } net N() -> (o: Num) { o = U(d: Double(x: 4)); }"), Map.of(), 1, 1), 9.0);
        Network open = net(dbl + "net U(d: net D) -> (o: Num) { o = d + 1; } net N(u: net U) -> (o: Num) { o = u; }");
        is("inputs two levels down", out(open, Map.of("u.d.x", "7"), 1, 1), 15.0);
        fails(dbl + "net N(p: Num) -> (o: Num) { o = Double(z: p); }", "has no input 'z'");
        fails(dbl + "net N(p: Num) -> (o: Num) { o = Double(k: p); }", "missing input 'x'");
        fails(dbl + "net N(p: Num) -> (o: Num) { o = Double(p); }", "name the inputs");
        fails(dbl + "net N(p: Num) -> (o: Num) { let d = Double(x: p); o = d.q; }", "no output 'q'");
        fails(dbl + "net U(d: net D) -> (o: Num) { o = d.r; } net N(p: Num) -> (o: Num) { o = U(d: p); }", "needs a net 'Double'");
        fails(dbl + "net N(d: net Zed) -> (o: Num) { o = 1; }", "no net called 'Zed'");
        fails(dbl + "net N(d: D) -> (o: Num) { o = 1; }", "write net D");
        fails("net N(x: Float) -> (o: Float) { o = N(x: x); }", "contains itself");
        fails("net P(x: Float) -> (o: Float) { o = Q(x: x); } net Q(x: Float) -> (o: Float) { o = P(x: x); }", "contains itself");
        fails("net N(n: net N) -> (o: Float) { o = 1; }", "contains itself");
        fails("net Bad(x: Float) -> (o: Float) { o = nope; } net N() -> (o: Float) { o = 1; }", "unknown name 'nope'");
        fails("net Bad(x: Float) -> (o: Float) { o = nope; } net N() -> (o: Float) { o = Bad(x: 1) + Bad(x: 2); }", "unknown name 'nope'");
        fails("net N(x: Float) -> (o: Float) { o = 1; } net N(x: Float) -> (o: Float) { o = 1; }", "defined twice");
        fails("net N(x: Float) -> (o: net N) { o = x; }", "only the inputs");
        StringBuilder huge = new StringBuilder("net N0(x: Float) -> (o: Float) { o = x; } ");
        for (int i = 1; i < 30; i++) huge.append("net N" + i + "(x: Float) -> (o: Float) { o = N" + (i - 1) + "(x: x) + N" + (i - 1) + "(x: x); } ");
        fails(huge.toString(), "more than");
    }

    private static void newSyntax() throws Exception {
        is("new netexamp", out(fresh("netexamp.ndl"), Map.of("p", "3", "q", "4", "r", "5"), 1, 1), 17.0);
        is("new ex", out(fresh("ex.ndl"), Map.of(), 1, 1), 33.0);
        for (String f : new String[]{"eating", "economic"})
            is("new " + f, out(fresh(f + ".ndl"), Map.of("wage_rate", "10"), 1, 1), out(file(f + ".ndl"), Map.of("wage_rate", "10"), 1, 1));
        is("new LCR equals old", out(fresh("LCR.ndl"), Map.of("R", "2", "L", "0.1"), 500, 0.001), out(file("LCR.ndl"), Map.of("R", "2", "L", "0.1"), 500, 0.001));
        for (String f : new String[]{"netexamp", "ex", "eating", "economic", "LCR"}) {
            is("no warnings in " + f, Compiler.check(Files.readString(Path.of("examples", f + ".ndl"))).diags().toString(), "[]");
            same(fresh(f + ".ndl"), 100);
        }
        is("same node twice, default, nesting", out(body("let a = Add(x: p); let b = Add(x: a, y: Add(x: q, y: -2)); out = b;"), Map.of(), 1, 1), 13.0);
        Network ports = body("let t = Two(x: p); out = t.a * t.b - p + max(q, Two(x: 3).b);");
        is("ports and maths", out(ports, Map.of(), 1, 1), 42.0);
        same(ports, 3);
        is("counter", out(body("let n = n + 1; out = n;"), Map.of(), 5, 1), 5.0);
        is("input passed straight out", out(body("out = p;"), Map.of(), 1, 1), 4.0);
        is("early use warns", Compiler.check(NEW + "net N(p: Num) -> (out: Num) { let a = Add(x: b); let b = p * 2; out = a; }").diags().size(), 1);
        is("unused warns", Compiler.check(NEW + "net N(p: Num) -> (out: Num) { out = 1; }").diags().size(), 1);
        is("recursive func", out(net("func f(n: Float) -> (r: Float) { r = n < 2 ? 1 : n * f(n - 1); } net N() -> (o: Float) { o = f(5); }"), Map.of(), 1, 1), 120.0);

        badBody("out = Add(x: p, z: 1);", "has no input 'z'");
        badBody("out = Add(y: p);", "missing input 'x'");
        badBody("out = Add(x: p, x: p);", "given twice");
        badBody("out = Add(p, p);", "name the inputs");
        badBody("out = Nope(x: p);", "no node or net called 'Nope'");
        badBody("out = Two(x: p);", "has 2 outputs");
        badBody("let t = Two(x: p); out = t.c;", "has no output 'c'");
        badBody("out = nope;", "unknown name 'nope'");
        badBody("let p = 1; out = p;", "already used");
        badBody("let a = p;", "never set");
        badBody("out = p; out = p;", "set twice");
        badBody("zzz = p; out = p;", "not an output");
        badBody("out = (p).x.y;", "followed by '.'");
        badBody("out = p.q.r;", "followed by '.'");
        fails("type A = B; type B = A; net N(p: A) -> (o: A) { o = p; }", "defined by itself");
        fails("net N(p: Nope) -> (o: Float) { o = p; }", "unknown type");
        fails("node A(x: Float) -> (y: Float) { y = B(x: 1); }", "only be used inside net");
        fails("node A(x: Float) -> (y: Float) { z = 1; }", "not an output");
        fails("type Num = Float; NET { }", "cannot mix");
        fails("type Num = Float;", "no net");
    }

    private static double arr(String src, Map<String, String> in, int steps) { return out(net(src), in, steps, 1); }
    private static double arr(String b) { return arr(NEW + "node Scale(v: Num[3], k: Num) -> (w: Num[3]) { w = v * k; } net N(p: Num = 2) -> (o: Num) { " + b + " }", Map.of(), 1); }
    private static void badArr(String b, String part) { fails(NEW + "node Scale(v: Num[3], k: Num) -> (w: Num[3]) { w = v * k; } net N(p: Num = 2) -> (o: Num) { " + b + " }", part); }

    private static void arrays() throws Exception {
        Network in = net("net N(x: Float[3]) -> (o: Float) { o = sum(x); }");
        is("array input names", in.externals().stream().map(Network.External::name).toList(), java.util.List.of("x[0]", "x[1]", "x[2]"));
        is("array input sum", out(in, Map.of("x[0]", "1", "x[1]", "2", "x[2]", "4"), 1, 1), 7.0);
        is("const, range, index, len", arr("const N = 4; net N() -> (o: Float) { let a = [i * i for i in 0..N]; o = a[3] + len(a); }", Map.of(), 1), 13.0);
        is("node with array input and output", arr("let s = Scale(v: [1, 2, 3], k: p); o = s.w[2] + sum(s.w);"), 18.0);
        is("array of nodes", arr("let a = [Add(x: i) for i in 0..3]; o = sum(a) + a[1].h;"), 44.0);
        is("output of every node", arr("let a = [Add(x: i, y: 0) for i in 0..3]; o = sum(a.h);"), 3.0);
        is("2D and dot", arr("let m = [[1, 2], [3, 4]]; o = dot(m[1], m[0]) + m[1][1];"), 15.0);
        is("index known while running", arr("let k = p; o = [10, 20, 30][k] + [[1, 2], [3, 4], [5, 6]][k][1];"), 36.0);
        is("index out of range while running", Double.isNaN(arr("o = [10, 20][p];")), true);
        is("element by element", arr("o = sum(abs([-1, 2, -3]) * 2 + 1);"), 15.0);
        is("min and max", arr("o = max([3, 9, 2]) * 10 + min([3, 9, 2]) + max(1, 2) * 100;"), 292.0);
        is("range", arr("let a = [0..10]; o = len(a) * 100 + sum(a) + a[9];"), 1054.0);
        is("range with consts and maths", arr("const N = 4; net N() -> (o: Float) { let a = [N - 2..N * 2]; o = a[0] * 100 + len(a) * 10 + a[5]; }", Map.of(), 1), 267.0);
        is("range is an ordinary array", arr("o = dot([0..3] * p, [1..4]) + sum([[0..2], [5..7]][1]) + sum([4..4]);"), 27.0);
        is("range inside a comprehension", arr("let m = [[i..i + 3] for i in 0..2]; o = m[1][2] * 10 + len(m);"), 32.0);
        is("range in a lambda", arr("upto = \\n. [0..n]; net N(p: Float = 2) -> (o: Float) { o = sum(upto(5)) * p; }", Map.of(), 1), 20.0);
        is("range equals the long form", CCompiler.toC(net("net N() -> (o: Float[5]) { o = [2..7]; }")), CCompiler.toC(net("net N() -> (o: Float[5]) { o = [i for i in 2..7]; }")));
        is("generator", arr("o = sum(i for i in 0..5) + prod(i + 1 for i in 0..4);"), 34.0);
        is("known test skips the other side", arr("net N() -> (o: Float) { let p: Float[3] = [i == 0 ? 7 : p[i - 1] for i in 0..3]; o = p[2]; }", Map.of(), 3), 7.0);
        is("array reads its earlier elements from the step before", arr("net N() -> (o: Float) { let p: Float[3] = [i == 0 ? 7 : p[i - 1] for i in 0..3]; o = p[2]; }", Map.of(), 2), 0.0);
        is("shift register", arr("net N() -> (o: Float) { let n = n + 1; let p = [i == 0 ? n : p[i - 1] for i in 0..3]; o = p[2] * 100 + p[0]; }", Map.of(), 5), 305.0);
        is("delay lets do not warn", Compiler.check("net N() -> (o: Float) { let n = n + 1; let p = [i == 0 ? n : p[i - 1] for i in 0..3]; o = p[2]; }").diags().toString(), "[]");
        is("cond picks arrays", arr("o = sum(p > 1 ? [1, 2] : [5, 5]);"), 3.0);
        is("empty sum", arr("o = sum([i for i in 0..0]) + prod([]);"), 1.0);
        is("func with array input", arr("func norm(v: Float[2]) -> (r: Float) { r = sqrt(dot(v, v)); } net N() -> (o: Float) { o = norm([3, 4]); }", Map.of(), 1), 5.0);
        is("func used element by element", arr("func sq(x: Float) -> (r: Float) { r = x * x; } net N() -> (o: Float) { o = sum(sq([1, 2, 3])); }", Map.of(), 1), 14.0);
        is("state with a type", arr("let c: Num[2] = c + [1, 2]; o = c[1];".replace("Num", "Float").transform(b -> "net N() -> (o: Float) { " + b + " }"), Map.of(), 3), 6.0);
        is("state without a type", arr("net N() -> (o: Float) { let c = c + [1, 2]; o = c[0] + c[1]; }", Map.of(), 4), 12.0);
        is("size from a later let", arr("net N() -> (o: Float) { let a = b * 2; let b = [1, 2, 3]; o = sum(a); }", Map.of(), 2), 12.0);
        Network nested = net("net V(a: Float[2]) -> (s: Float[2]) { s = a * 2; } net N(q: Float[2]) -> (o: Float[2]) { let v = V(a: q + 1); o = v.s; }");
        is("net with arrays", nested.terminals.stream().map(Network.Terminal::label).toList(), java.util.List.of("o[0]", "o[1]"));
        Simulation s = new Simulation(nested, 1);
        s.setInput("q[0]", "3"); s.setInput("q[1]", "4");
        s.step();
        is("nested net with arrays", s.value(nested.terminals.get(1).slot()), 10.0);
        same(nested, 2);
        Network xor = fresh("xor.ndl");
        is("xor has no warnings", Compiler.check(Files.readString(Path.of("examples/xor.ndl"))).diags().toString(), "[]");
        is("xor learns", out(xor, Map.of(), 20000, 0.001) < 0.001, true);
        same(xor, 30);
        sameC(xor, 300);
        Network lam = fresh("lambda.ndl");
        is("lambda has no warnings", Compiler.check(Files.readString(Path.of("examples/lambda.ndl"))).diags().toString(), "[]");
        String[] want = {"5", "4", "3", "1 1 3 1 1 3 1 4 3 4 5", "1 1 3 5 5", "1 1 3 1 4 3 4",
                "1 1 3 1 1 3 1 4 3 1 1 3 1 4 4 3 1 4 4"};
        for (int k = 0; k < want.length; k++) {
            Simulation ls = new Simulation(lam, 0.01);
            ls.setInput("term", "" + k);
            for (int i = 0; i < 20; i++) ls.step();
            StringBuilder got = new StringBuilder();
            for (int j = 0; j < 32; j++) {
                double c = ls.value(lam.terminals.get(j).slot());
                if (c != 0) got.append(got.length() > 0 ? " " : "").append((int) c);
            }
            is("lambda compiles example " + k, got.toString(), want[k]);
            is("lambda example " + k + " is done", ls.value(lam.terminals.get(33).slot()), 1.0);
        }
        same(lam, 15);
        sameC(lam, 15);
        String skiSrc = Files.readString(Path.of("examples/ski.ndl"));
        Network ski = fresh("ski.ndl");
        is("ski has no warnings", Compiler.check(Files.readString(Path.of("examples/ski.ndl"))).diags().toString(), "[]");
        String[] answers = {"20", "20", "1 1 20 22 1 21 22", "1 25 1 25 43", "1 25 1 26 43", "1 1 25 44 43",
                "1 25 1 25 1 25 1 25 43", null};
        for (int k = 0; k < answers.length; k++) {
            Simulation ss = new Simulation(ski, 0.01);
            ss.setInput("program", "" + k);
            for (int i = 0; i < 130; i++) ss.step();
            StringBuilder got = new StringBuilder();
            for (int j = 0; j < 64; j++) {
                double c = ss.value(ski.terminals.get(j).slot());
                if (c != 0) got.append(got.length() > 0 ? " " : "").append((int) c);
            }
            if (answers[k] != null) is("ski runs example " + k, got.toString(), answers[k]);
            is("ski example " + k + " stops", ss.value(ski.terminals.get(65).slot()), answers[k] != null ? 3.0 : 4.0);
        }
        Simulation given = new Simulation(ski, 0.01);   // program = -1 runs the codes in given[...]: here K a b
        given.setInput("program", "-1");
        double[] kab = {1, 1, 4, 20, 21};
        for (int j = 0; j < kab.length; j++) given.setInput("given[" + j + "]", "" + kab[j]);
        for (int i = 0; i < 5; i++) given.step();
        is("ski runs given codes", given.value(ski.terminals.get(0).slot()) + " " + given.value(ski.terminals.get(1).slot())
                + " stage " + given.value(ski.terminals.get(65).slot()), "20.0 0.0 stage 3.0");
        String xorSrc = Files.readString(Path.of("examples/xor.ndl"));
        SkiTerminal term = new SkiTerminal(() -> Compiler.check(skiSrc));
        is("terminal defines", term.command("two = \\f x. f (f x)"), "  two defined (7 codes)");
        is("terminal knows definitions", term.command(":defs"), "  two");
        is("terminal free names", term.command("foo a"), "  mistake: 'foo' is not defined; free variables must be one letter, a to z");
        is("terminal brackets", term.command("(\\x. x"), "  mistake: a ( is missing its )");
        is("terminal one-letter names", term.command("f = \\x. x"), "  mistake: one-letter names are free letters; use a longer name");
        is("terminal shows codes", SkiTerminal.show(new double[]{1, 2, 2, 11, 20}), "(λv1. λv2. v1) a");
        is("terminal needs the machine", new SkiTerminal(() -> Compiler.check(xorSrc)).command("K a b"),
                "  this terminal runs the SKI machine: open examples/ski.ndl in the editor");
        same(ski, 12);
        sameC(ski, 12);
        sameC(nested, 2);
        sameC(net("""
            type Num = Float;
            func fact(n: Num) -> (r: Num) { r = n < 2 ? 1 : n * fact(n - 1); }
            func seven(n: Num) -> (r: Num) { r = 7; }
            net Edge(t: Num, dt: Num, a: Num = 2.5, b: Num = -2.5) -> (f: Num, ra: Num, rb: Num, nan: Num, inf: Num,
                    nz: Num, tiny: Num, big: Num, p1: Num, mn: Num, mx: Num, sg: Num, md: Num, c: Num, pi: Num, ts: Num) {
                f = fact(a * 4); ra = round(a); rb = round(b); nan = 0 / 0; inf = -1 / 0; nz = -0 * 1;
                tiny = 0.000123 * (t + 1); big = 12345678.9 * (t + 1); p1 = 1 ^ (0/0); mn = min(0/0, 1);
                mx = max(-0 * 1, 0); sg = sign(b); md = -7 % 3; c = seven(1); pi = PI; ts = t * dt;
            }"""), 20);

        badArr("o = [1, 2][2];", "outside 0..1");
        badArr("o = [1, 2][0.5];", "whole number");
        badArr("o = sum([1, 2] + [1, 2, 3]);", "cannot be combined");
        badArr("o = [1, 2];", "is one number but gets an array[2]");
        badArr("o = p[0];", "is not an array");
        badArr("let a = [a, a]; o = sum(a);", "cannot work out the size");
        badArr("o = sum([1, [2]]);", "same size");
        badArr("o = sum(i for i in 0..p);", "known before the program runs");
        badArr("o = sum(i for i in 3..1);", "goes backwards");
        badArr("o = sum([3..1]);", "goes backwards");
        badArr("o = sum([0..p]);", "known before the program runs");
        badArr("o = sum([0..2.5]);", "whole number");
        badArr("o = sum([0..3, 7]);", "expected ']'");
        badArr("o = Scale(v: [1, 2], k: 1).w[0];", "is an array[3] but gets an array[2]");
        badArr("o = Scale(v: [1, 2, 3], k: 1).w[0];", "name the node with let first");
        badArr("let c: Num[3] = [1, 2]; o = c[0];", "is an array[3] but gets an array[2]");
        badArr("o = len(p);", "len needs a String or an array");
        badArr("o = dot([1], [1, 2]);", "same size");
        badArr("o = [1, 2][Add(x: 1)];", "must be a let first");
        fails("net N(p: Float) -> (o: Float) { o = 1; } const C = p;", "known before");
        fails("const C = 1; const C = 2; net N() -> (o: Float) { o = C; }", "defined twice");
        fails("func f(x: Float) -> (r: Float[2]) { r = [x, x]; } net N() -> (o: Float) { o = 1; }", "not an array");
        fails("net N(x: Float[-1]) -> (o: Float) { o = 1; }", "below 0");
        fails("node A { out: y = [1][0]; } NET { A -> END }", "arrays need the new syntax");
        try {
            new Simulation(in, 1).setInput("x[0]", "[1][0]");
            is("arrays not allowed in simulator inputs", false, true);
        } catch (SimulationException e) { is("arrays not allowed in simulator inputs", e.getMessage().contains("cannot be used here"), true); }
    }

    /** Every output of n after some steps, by label. */
    private static Map<String, Double> outs(Network n, Map<String, String> in, int steps) {
        Simulation s = new Simulation(n, 0.01);
        in.forEach(s::setInput);
        for (int i = 0; i < steps; i++) s.step();
        Map<String, Double> m = new java.util.LinkedHashMap<>();
        for (var o : n.terminals) m.put(o.label(), s.value(o.slot()));
        return m;
    }

    /** Checks src as if it were the file main.ndl in dir. */
    private static Compiler.Result inDir(Path dir, String src) { return Compiler.check(src, dir.resolve("main.ndl")); }

    private static void modulesFails(Path dir, String src, String part) {
        Compiler.Result r = inDir(dir, src);
        is("error '" + part + "' in " + r.diags(), !r.ok() && r.diags().stream().anyMatch(d -> d.isError() && d.message().contains(part)), true);
    }

    private static void modules() throws Exception {
        // The example project: every sum of two numbers 0..15 is right.
        Path ex = Path.of("examples/modules/main.ndl");
        Compiler.Result r = Compiler.check(Files.readString(ex), ex);
        is("modules example has no warnings", r.diags().toString(), "[]");
        Network add = r.network();
        int wrong = 0;
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++)
            if (outs(add, Map.of("x", "" + x, "y", "" + y), 1).get("same") != 1.0) wrong++;
        is("4-bit adder from modules", wrong, 0);
        same(add, 2);
        sameC(add, 2);
        for (String f : new String[]{"Gates", "Adder"}) {
            Path p = Path.of("examples/modules/" + f + ".ndl");
            is(f + " runs on its own", Compiler.check(Files.readString(p), p).ok(), true);
        }

        Path dir = Files.createTempDirectory("ndl-modules");
        Files.writeString(dir.resolve("Units.ndl"), "module Units; type Num = Float; const TWO = 2; func square(x: Num) -> (y: Num) { y = x * x; }");
        Files.writeString(dir.resolve("shapes.ndl"), "module Shapes; import Units as U; type Num = Float; const SIDES = 4; "
                + "node Box(s: Num) -> (area: Num, edge: Num) { area = U.square(s); edge = SIDES * s; } "
                + "net Disc(r: Num = 1) -> (area: Num, edge: Num) { let k = PI; area = k * U.square(r); edge = U.TWO * PI * r; } "
                + "net Twice(r: Num = 1) -> (area: Num) { let d = Disc(r: r); area = 2 * d.area; } "
                + "net Sum(v: U.Num[SIDES] = 1) -> (total: Num) { total = sum(v); }");
        String H = "type Num = Float; ";
        Network m = inDir(dir, "import Shapes; import Units; " + H + "net M(r: Num = 2) -> (disc: Num, box: Num, twice: Num, sides: Num, sq: Num, total: Num) { "
                + "let b = Shapes.Box(s: r); disc = Shapes.Disc(r: r).area; box = b.area + b.edge; twice = Shapes.Twice(r: r); "
                + "sides = Shapes.SIDES; sq = Units.square(3); total = Shapes.Sum(v: [1, 2, 3, r]); }").network();
        is("names from modules", outs(m, Map.of(), 1).toString(),
                "{disc=" + 4 * Math.PI + ", box=12.0, twice=" + 8 * Math.PI + ", sides=4.0, sq=9.0, total=8.0}");
        sameC(m, 1);
        is("Java names for module funcs", Compiler.toJava(m).contains("f_Units$square("), true);
        is("import as", out(inDir(dir, "import Shapes as S; " + H + "net M() -> (o: Num) { o = S.Disc(r: 1).edge; }").network(), Map.of(), 1, 1), 2 * Math.PI);
        is("a module's types", inDir(dir, "import Shapes; net M(x: Shapes.Num = 3) -> (o: Shapes.Num) { o = x; }").ok(), true);
        is("same names in two files", out(inDir(dir, "import Shapes as S; " + H + "net Disc(r: Num = 1) -> (area: Num) { area = 3 * r * r; } "
                + "net M() -> (o: Num) { o = Disc(r: 1).area - S.Disc(r: 1).area; }").network(), Map.of(), 1, 1), 3 - Math.PI);
        is("compare across files", inDir(dir, "import Shapes as S; " + H + "net Disc(r: Num = 1) -> (area: Num) { area = PI * r * r; } "
                + "net C = compare(S.Disc, Disc);").ok(), true);
        is("a local hides nothing", out(inDir(dir, "import Shapes as S; " + H + "net M(r: Num = 1) -> (o: Num) { let Box = r; o = Box + 1; }").network(), Map.of(), 1, 1), 2.0);
        is("a module alone, without a net", inDir(dir, Files.readString(dir.resolve("Units.ndl"))).ok(), true);
        is("a module alone runs its last net", outs(inDir(dir, Files.readString(dir.resolve("shapes.ndl"))).network(), Map.of(), 1).toString(), "{total=4.0}");
        Files.writeString(dir.resolve("Both.ndl"), "module Both; import Units; import Shapes; type Num = Float; net D(x: Num = 2) -> (o: Num) { o = Units.square(x) + Shapes.SIDES; }");
        is("one module reached twice", out(inDir(dir, "import Both; import Units as U; " + H + "net M() -> (o: Num) { o = Both.D(x: 3) + U.square(2); }").network(), Map.of(), 1, 1), 17.0);

        Files.writeString(dir.resolve("Wrong.ndl"), "module Other; type Num = Float;");
        Files.writeString(dir.resolve("Plain.ndl"), "type Num = Float; net X() -> (o: Num) { o = 1; }");
        Files.writeString(dir.resolve("Ca.ndl"), "module Ca; import Cb;");
        Files.writeString(dir.resolve("Cb.ndl"), "module Cb; import Ca;");
        Files.writeString(dir.resolve("Bad.ndl"), "module Bad; type Num = Float; net B() -> (o: Num) { o = nope; }");
        Files.writeString(dir.resolve("Old.ndl"), "module Old; Node A { in: x; out: y = x; }");
        String net = H + "net M() -> (o: Num) { o = 1; }";
        modulesFails(dir, "import Nope; " + net, "cannot find module 'Nope'");
        modulesFails(dir, "import Wrong; " + net, "Wrong.ndl is module 'Other', not 'Wrong'");
        modulesFails(dir, "import Plain; " + net, "Plain.ndl is not a module");
        modulesFails(dir, "import Ca; " + net, "modules cannot import each other in a circle");
        modulesFails(dir, "import Bad; " + net, "in Bad.ndl line 1: unknown name 'nope'");
        modulesFails(dir, "import Old; " + net, "in Old.ndl line 1: a file cannot mix the old and new syntax");
        modulesFails(dir, "import Shapes; " + H + "net M() -> (o: Num) { o = Shapes.Nope(r: 1); }", "module 'Shapes' has no node, net, func, const or lambda called 'Nope'");
        modulesFails(dir, "import Shapes; net M(x: Shapes.Int) -> (o: Shapes.Num) { o = x; }", "module 'Shapes' has no type called 'Int'");
        modulesFails(dir, "import Shapes as S; " + H + "net M() -> (o: Num) { o = Disc(r: 1).area; }", "'Disc' is in module Shapes: write S.Disc");
        modulesFails(dir, H + "import Shapes; net M() -> (o: Num) { o = 1; }", "imports go at the top of the file");
        modulesFails(dir, H + "module Late; net M() -> (o: Num) { o = 1; }", "must be the first line of the file");
        modulesFails(dir, "import Shapes; import Shapes; " + net, "module 'Shapes' is imported twice");
        modulesFails(dir, "import Shapes as S; import Units as S; " + net, "'S' already names a module");
        modulesFails(dir, "import Shapes; " + H + "net M() -> (o: Num) { let Shapes = 2; o = Shapes; }", "'Shapes' is the name of an imported module");
        modulesFails(dir, "import Shapes; " + H, "the program has no net of its own");
        modulesFails(dir, "import Shapes; " + H + "net M() -> (o: Num) { o = Shapes.Sum(v: [1, 2]); }", "is an array[4] but gets an array[2]");
        is("a module's mistake points at the import", inDir(dir, "import Bad; " + net).diags().get(0).col(), 8);
        is("a module's warnings stay out", inDir(dir, "import Shapes; " + net).diags().toString(), "[]");
    }

    private static void lambdacTerminal() {
        is("items", LambdacTerminal.Session.split("a = 1; \"x;y\"; -- c; d\nb # e;\n;c").toString(), "[a = 1, \"x;y\", b, c]");
        is("definition", LambdacTerminal.Session.definition("sq x = x * x"), "sq");
        is("plain definition", LambdacTerminal.Session.definition("pi = 3.14"), "pi");
        is("not a definition", "" + LambdacTerminal.Session.definition("x == 3"), "null");
        is("let is not a definition", "" + LambdacTerminal.Session.definition("let b = 5 in b"), "null");
        is("an expression", "" + LambdacTerminal.Session.definition("sq 4"), "null");
        var prog = LambdacTerminal.Session.program(new java.util.LinkedHashMap<>(Map.of("sq", "sq x =\n x * x")), java.util.List.of("sq 4"));
        is("program", prog.source(), "sq x =\n x * x;\nsq 4;\n");
        is("error in a definition", LambdacTerminal.Session.explain(prog, 2, "oops"), "error in the definition of sq (its line 2): oops");
        is("item lines", LambdacTerminal.Session.itemsOf("a; b;\n-- note\nc =\n  d;\n\n \"e\"").toString(),
                "[Item[text=a, line=1], Item[text=b, line=1], Item[text=c =\n  d, line=3], Item[text=\"e\", line=6]]");
        is("unfinished", LambdacTerminal.Session.complete("f x =") + " " + LambdacTerminal.Session.complete("let a = 1 in (a")
                + " " + LambdacTerminal.Session.complete("if a then b") + " " + LambdacTerminal.Session.complete("g = \\x.")
                + " " + LambdacTerminal.Session.complete("x = 1; \"(\" -- (") + " " + LambdacTerminal.Session.complete(":c ("), "false false false false true true");
        is("error in the input", LambdacTerminal.Session.explain(prog, 3, "oops"), "error: oops");

        LambdacTerminal.Session s = new LambdacTerminal.Session();
        if (s.lambdac == null) { System.out.println("skip: lambdac is not installed"); return; }
        List<String> out = new ArrayList<>();
        for (String l : new String[]{"sq x = x * x", "sq 12", "fact n = if n < 2 then 1 else n * fact (n - 1); fact 5", "bad = 1 +", "sq y", ":defs"})
            s.command(l, out::add, p -> { });
        is("lambdac session", String.join("|", out), "  sq defined|144|120|  fact defined|"
                + "  error in the definition of bad: expected an expression but found ';'|  error: unbound variable 'y'|  sq  fact");
        out.clear();
        s.command("h x =\n  x +\n  zz;\nh 1", out::add, p -> { });
        s.command("a = 1; h2 x = x;\nh2 a;\nh2 q", out::add, p -> { });
        s.command("f x =\n  let a = x * 2 in\n  if a > 3\n  then a\n  else 0;\nf 5;\nf 1", out::add, p -> { });
        is("lambdac input on several lines", String.join("|", out), "  error in the definition of h (line 3): unbound variable 'zz'|"
                + "  error (line 3): unbound variable 'q'|10|0|  f defined");
        out.clear();
        s.command(":target nasm", x -> { }, p -> { });
        s.command("sq 7", out::add, p -> { });
        is("lambdac as assembly", out.toString(), "[49]");
    }

    private static void lambdas() throws Exception {
        String src = Files.readString(Path.of("examples/lambdas.ndl"));
        is("lambdas.ndl has no warnings", Compiler.check(src).diags().toString(), "[]");
        Network ex = net(src);
        is("lambdas example", outs(ex, Map.of(), 1).toString(), "{sq=9.0, quad=81.0, both=28.0, u=0.3, back=2.0, fact5=120.0, total=15.0, "
                + "biggest=25.0, d=55.0, church=6.0, slow=1.5, ys[0]=3.0, ys[1]=6.0, ys[2]=9.0, ys[3]=12.0, ys[4]=15.0}");
        same(ex, 3);
        sameC(ex, 3);

        String sq = "square = \\x. x * x; ";
        is("lambda call", out(net(NEW + sq + "net N(p: Num = 4) -> (o: Num) { o = square(p); }"), Map.of(), 1, 1), 16.0);
        is("λ is a backslash", out(net(NEW + "sq = λx. x * x; net N(p: Num = 4) -> (o: Num) { o = sq(p + 1); }"), Map.of(), 1, 1), 25.0);
        is("partly applied", out(net(NEW + "add = \\a b. a + b; inc = add(1); net N(p: Num = 4) -> (o: Num) { o = inc(p) * add(2)(3); }"), Map.of(), 1, 1), 25.0);
        is("a lambda that gives a lambda", out(net(NEW + "adder = \\n. \\x. x + n; net N(p: Num = 4) -> (o: Num) { o = adder(2)(p); }"), Map.of(), 1, 1), 6.0);
        is("called on the spot", out(net(NEW + "net N(p: Num = 4) -> (o: Num) { o = (\\a b. a - b)(10, p); }"), Map.of(), 1, 1), 6.0);
        is("a parameter hides an input", out(net(NEW + "net N(p: Num = 4) -> (o: Num) { let f = \\p. p * 2; o = f(5) + p; }"), Map.of(), 1, 1), 14.0);
        is("a let lambda sees lets", out(net(NEW + "net N(p: Num = 4) -> (o: Num) { let f = \\x. x + k; let k = p * 10; o = f(1); }"), Map.of(), 1, 1), 41.0);
        is("lambda and state", out(net(NEW + "step = \\s. s + 2; net N(p: Num = 4) -> (o: Num) { let c = step(c); o = c; }"), Map.of(), 3, 1), 6.0);
        is("lambda in a node and a func", out(net(NEW + sq + "func f(a: Num) -> (r: Num) { r = square(a) + 1; } "
                + "node Q(a: Num) -> (b: Num) { b = f(square(a)); } net N(p: Num = 2) -> (o: Num) { o = Q(a: p).b; }"), Map.of(), 1, 1), 17.0);
        is("const from a lambda", out(net(NEW + sq + "const K = square(3); net N(p: Num = 2) -> (o: Num) { o = K; }"), Map.of(), 1, 1), 9.0);
        is("recursion stops at a const", out(net(NEW + "const M = 4; pw = \\n x. n == 0 ? 1 : x * pw(n - 1, x); "
                + "net N(p: Num = 3) -> (o: Num) { o = pw(M, p); }"), Map.of(), 1, 1), 81.0);
        is("over arrays", out(net(NEW + "map = \\f a. [f(a[i]) for i in 0..3]; net N(p: Num = 2) -> (o: Num) { o = sum(map(\\y. y * p, [1, 2, 3])); }"), Map.of(), 1, 1), 12.0);
        Network sp = net(NEW + "net A(x: Num = 3) -> (p: Num, q: Num) { let f = \\z. z * 2; let u = x + 1; p = u; q = f(f(x)); } net B = split(A, q);");
        is("split keeps the lambda a result needs", outs(sp, Map.of(), 1).toString(), "{q=12.0}");

        fails(NEW + sq + "net N(p: Num) -> (o: Num) { o = square; }", "'o' is the lambda 'square', not a number: it still needs its argument x");
        fails(NEW + sq + "net N(p: Num) -> (o: Num) { o = sin(square); }", "'sin' takes numbers, but this is the lambda 'square'");
        fails(NEW + "add = \\a b. a + b; net N(p: Num) -> (o: Num) { o = add(1, 2, 3); }", "the lambda 'add' takes 2 arguments but is given 3");
        fails(NEW + "ap = \\f. f(3); net N(p: Num) -> (o: Num) { o = ap(p); }", "'f' was given a number, not a lambda");
        fails(NEW + "fact = \\n. n <= 1 ? 1 : n * fact(n - 1); net N(p: Num) -> (o: Num) { o = fact(p); }", "calls itself too deeply");
        fails(NEW + "net N(p: Num) -> (o: Num) { o = (p ? \\z. z : \\z. -z)(1); }", "to choose between lambdas, the test must be known");
        fails(NEW + "k = 3; net N(p: Num) -> (o: Num) { o = p; }", "'k' is a number, not a lambda; write  const k");
        fails(NEW + "a = b; b = a; net N(p: Num) -> (o: Num) { o = p; }", "'a' is defined in terms of itself");
        fails(NEW + sq + "square = \\y. y; net N(p: Num) -> (o: Num) { o = p; }", "lambda 'square' is defined twice");
        fails(NEW + "Add = \\y. y; net N(p: Num) -> (o: Num) { o = p; }", "'Add' is already the name of a node, func, net or const");
        fails(NEW + "sum = \\y. y; net N(p: Num) -> (o: Num) { o = p; }", "'sum' is a built-in function");
        fails(NEW + "f = \\x x. x; net N(p: Num) -> (o: Num) { o = p; }", "'x' is a parameter twice");
        fails(NEW + "f = \\x x; net N(p: Num) -> (o: Num) { o = p; }", "expected '.' after the parameters of a lambda");
        fails(NEW + "net N(p: Num) -> (o: Num) { let g: Num = \\z. z; o = g(p); }", "'g' is a lambda, so it cannot have a type");
        fails(NEW + "twice = \\f x. f(f(x)); net N(p: Num) -> (o: Num) { o = twice(twice(twice(twice(twice(twice(\\y. y + y))))))(p); }", "too much code");
        fails("node A { out: y = (\\x. x)(1); } NET { A -> END }", "lambdas need the new syntax");
        List<Diag> ds = new ArrayList<>();
        is("no lambdas in a simulator input", Parser.parseExpr("\\x. x", ds) == null && ds.get(0).message().contains("lambdas cannot be used here"), true);

        Path dir = Files.createTempDirectory("ndllam");
        Files.writeString(dir.resolve("Fun.ndl"), "module Fun; type Num = Float; twice = \\f x. f(f(x)); const K = 10; scale = \\x. x * K; "
                + "net Show(x: Num = 2) -> (y: Num) { let h = \\z. z + 1; y = twice(h, x); }");
        Compiler.Result r = inDir(dir, "import Fun as F; type Num = F.Num; sq = \\x. x * x; "
                + "net M(x: Num = 3) -> (a: Num, b: Num, c: Num) { a = F.twice(sq, x); b = F.compose(F.scale, sq)(x); c = F.Show(x: x).y; }");
        is("module lambda unknown", r.diags().toString().contains("module 'Fun' has no node, net, func, const or lambda called 'compose'"), true);
        r = inDir(dir, "import Fun as F; type Num = F.Num; sq = \\x. x * x; "
                + "net M(x: Num = 3) -> (a: Num, b: Num, c: Num) { a = F.twice(sq, x); b = F.twice(F.scale, sq(x)); c = F.Show(x: x).y; }");
        is("lambdas from a module", r.ok() ? outs(r.network(), Map.of(), 1).toString() : r.diags().toString(), "{a=81.0, b=900.0, c=5.0}");
        modulesFails(dir, "import Fun; type Num = Fun.Num; net M(x: Num = 1) -> (y: Num) { y = twice(\\z. z, x); }", "'twice' is in module Fun: write Fun.twice");
        try (var files = Files.list(dir)) { for (Path f : files.toList()) Files.delete(f); }
        Files.delete(dir);
    }

    /** The text of the first row of results, as the command line prints it. */
    private static String row(String src, Map<String, String> in, int steps) {
        Network n = net(src);
        Simulation s = new Simulation(n, 1);
        in.forEach(s::setInput);
        for (int i = 0; i < steps; i++) s.step();
        StringBuilder b = new StringBuilder();
        for (var o : n.terminals) b.append(b.length() == 0 ? "" : "|").append(s.show(o));
        return b.toString();
    }

    private static void types() throws Exception {
        String src = Files.readString(Path.of("examples/traffic.ndl"));
        is("traffic.ndl has no warnings", Compiler.check(src).diags().toString(), "[]");
        Network tr = net(src);
        is("traffic light", row(src, Map.of("walker", "true", "street", "Elm Road"), 7),
                "red|false|(r)( )( )|WALK|ggggyyr|Elm Road  | stop after 7 steps");
        same(tr, 12);
        sameC(tr, 12);

        String T = "type Num = Float; ";
        is("join and length", row(T + "net A(s: String = \"ab\") -> (o: String, n: Num) { o = s + \"-\" + s; n = len(s + \"é\"); }", Map.of(), 1), "ab-ab|3.0");
        is("a String input from outside", row(T + "net A(s: String = \"ab\") -> (o: String) { o = \"<\" + s + \">\"; }", Map.of("s", "x y"), 1), "<x y>");
        is("Bool input and output", row(T + "net A(b: Bool = false, x: Num = 3) -> (o: Bool, p: Bool, q: Num) { o = !b; p = x; q = b + 1; }", Map.of("b", "true"), 1), "false|true|2.0");
        is("compare Strings", row(T + "net A(x: Num = 1) -> (a: Bool, b: Bool, c: Bool, d: Bool) { a = \"a\" < \"b\"; b = \"b\" <= \"a\"; c = \"x\" == \"x\"; d = \"x\" != \"x\" + \"\"; }", Map.of(), 1), "true|false|true|false");
        is("str and num", row(T + "net A(x: Num = 2.5) -> (a: String, b: String, c: Num, d: Num) { a = str(x) + str(3) + str(true); b = str(1 / 0); c = num(\" 12e1 \") + 1; d = num(\"1x\"); }", Map.of(), 1), "2.53true|Infinity|121.0|NaN");
        is("sub and find", row(T + "net A(x: Num = 1) -> (a: String, b: String, c: Num, d: Num, e: String) { a = sub(\"héllo\", 1, 3); b = sub(\"abc\", 2, 10); c = find(\"banana\", \"na\"); d = find(\"abc\", \"z\"); e = sub(\"abc\", -2, 2) + sub(\"abc\", 5, 1); }", Map.of(), 1), "éll|c|2.0|-1.0|ab");
        is("escapes", row(T + "net A(x: Num = 1) -> (o: String, n: Num) { o = \"a\\tb\\\\\\\"\"; n = len(\"\\n\"); }", Map.of(), 1), "a\\tb\\\"|1.0");
        is("a String that remembers", row(T + "net A(x: Num = 1) -> (o: String) { let s = s + \"ab\"; o = s; }", Map.of(), 3), "ababab");
        is("String const and alias", row(T + "type Name = String; const HI = \"hi\"; node N(n: Name = \"yo\") -> (o: Name) { o = n + \"!\"; } net A(x: Num = 1) -> (o: Name) { o = N().o + N(n: HI).o; }", Map.of(), 1), "yo!hi!");
        is("String func", row(T + "func twice(s: String) -> (r: String) { r = s + s; } net A(x: Num = 1) -> (o: String) { o = twice(twice(\"ab\")); }", Map.of(), 1), "abababab");
        is("String array element", row(T + "net A(i: Num = 1) -> (o: String, n: Num) { let w = [\"a\", \"b\", \"c\"]; o = w[2] + w[i]; n = len(w); }", Map.of(), 1), "cb|3.0");
        is("lambda on Strings", row(T + "wrap = \\l r s. l + s + r; br = wrap(\"[\", \"]\"); net A(x: Num = 1) -> (o: String) { o = br(\"x\"); }", Map.of(), 1), "[x]");
        Network cmp = net(T + "net P(s: String = \"a\") -> (o: String) { o = s + s; } net Q(s: String = \"a\") -> (o: String) { o = s + \"a\"; } net C = compare(P, Q);");
        is("compare Strings", row(T + "net P(s: String = \"a\") -> (o: String) { o = s + s; } net Q(s: String = \"a\") -> (o: String) { o = s + \"b\"; } net C = compare(P, Q);", Map.of(), 1), "false|aa / ab");
        is("compare equal Strings", outs(cmp, Map.of(), 1).get("same"), 1.0);
        same(net(T + "net A(s: String = \"ab\", b: Bool = true) -> (o: String, p: Bool, q: Num) { let h = sub(h + s, 0, 7); o = h + str(len(h)) + str(b); p = h < \"abab\"; q = find(h, \"ba\"); }"), 5);
        sameC(net(T + "net A(s: String = \"ab\", b: Bool = true) -> (o: String, p: Bool, q: Num) { let h = sub(h + s, 0, 7); o = h + str(len(h)) + str(b) + str(0.1 * 3) + \"\\t\" + \"é\"; p = h < \"abab\"; q = find(h, \"ba\") + num(\" 2.5\"); }"), 5);

        String S = T + "node Show(s: String) -> (o: String) { o = s; } ";
        fails(S + "net A(x: Num = 2) -> (o: String) { o = \"n=\" + x; }", "a String and a number cannot be added; turn the number into text with str(...)");
        fails(S + "net A(x: Num = 2) -> (o: String) { o = x; }", "output 'o' is a String but gets a number");
        fails(S + "net A(x: Num = 2) -> (o: Num) { o = \"a\"; }", "output 'o' is a number but gets a String; read a number from text with num(...)");
        fails(S + "net A(x: Num = 2) -> (o: Num) { o = \"a\" * x; }", "'*' works on numbers, not on Strings");
        fails(S + "net A(x: Num = 2) -> (o: Bool) { o = \"a\" < x; }", "a String can only be compared with a String");
        fails(S + "net A(x: Num = 2) -> (o: Num) { o = sin(\"a\") + x; }", "'sin' takes numbers, not a String");
        fails(S + "net A(x: Num = 2) -> (o: String) { o = x > 1 ? \"big\" : 0; }", "the two sides of ? : must both be Strings, or neither");
        fails(S + "net A(x: Num = 2) -> (o: String) { o = Show(s: x).o; }", "input 's' is a String but gets a number");
        fails(S + "net A(s: String = \"a\") -> (o: Bool) { o = s && true; }", "a String is not true or false");
        fails(S + "net A(s: String = \"a\") -> (o: Bool) { o = !s; }", "a String is not true or false");
        fails(S + "net A(x: Num = 2) -> (o: Num) { o = len(x); }", "len needs a String or an array, but gets a number");
        fails(S + "net A(x: Num = 2) -> (o: String) { o = sub(\"abc\", \"1\", x); }", "value 2 of 'sub' must be a number, not a String");
        fails(S + "func f(a: String) -> (r: Num) { r = len(a); } net A(x: Num = 1) -> (o: Num) { o = f(x); }", "value 1 of 'f' is a String but gets a number");
        fails(S + "func f(a: Num) -> (r: String) { r = a; } net A(x: Num = 1) -> (o: String) { o = f(x); }", "the result of func 'f' is a String but gets a number");
        fails(S + "net A(x: Num = 1) -> (o: Num) { let u: String = x; o = len(u); }", "'u' is a String but gets a number");
        fails(S + "net A(s: String = \"abc) -> (o: Bool) { o = true; }", "this string is never closed with \" on its line");
        fails(S + "net A(s: String = \"a\\q\") -> (o: Bool) { o = true; }", "unknown escape '\\q' in a string");
        fails(T + "net A(s: Text) -> (o: Bool) { o = true; }", "unknown type 'Text'; the basic types are Float, Bool, String and UInt");
        fails(T + "net P(s: String = \"a\") -> (o: String) { o = s; } net Q(s: Num = 1) -> (o: Num) { o = s; } net C = merge(P, Q);", "input 's' is a String in 'P' but a number in 'Q'");
        fails(T + "net P(s: Num = 1) -> (o: String) { o = str(s); } net Q(s: Num = 1) -> (o: Num) { o = s; } net C = compare(P, Q);", "output 'o' is a String in 'P' but a number in 'Q'");
        fails("node A { out: y = \"a\"; } NET { A -> END }", "strings need the new syntax");
        List<Diag> ds = new ArrayList<>();
        is("no strings in a simulator input", Parser.parseExpr("\"a\"", ds) == null && ds.get(0).message().contains("strings cannot be used here"), true);
    }

    private static void uints() throws Exception {
        String U = "type Num = Float; net A(a: UInt = 17, b: UInt = 5) -> ";
        String max = "18446744073709551615";
        is("UInt maths", row(U + "(p: UInt, q: UInt, r: UInt, s: UInt, u: UInt) { p = a + b; q = a - b; r = a * b; s = a / b; u = a % b; }", Map.of(), 1), "22|12|85|3|2");
        is("UInt wraps around", row(U + "(p: UInt, q: UInt, r: UInt) { p = b - a; q = 0xffffffffffffffff + a; r = a * 9223372036854775809u; }", Map.of(), 1), "18446744073709551604|16|9223372036854775825");
        is("UInt has no sign", row(U + "(p: UInt, q: UInt, r: Bool, s: Num, u: String) { p = a / 2; q = a % 10; r = a > b; s = num(a); u = str(a); }", Map.of("a", max), 1),
                "9223372036854775807|5|true|1.8446744073709552E19|" + max);
        is("UInt divided by 0", row(U + "(p: UInt, q: UInt) { p = a / (b - b); q = a % (b - 5); }", Map.of(), 1), "0|0");
        is("UInt bits", row(U + "(p: UInt, q: UInt, r: UInt, s: UInt) { p = bitand(a, b); q = bitor(a, b); r = bitxor(a, b); s = bitnot(a); }", Map.of(), 1), "1|21|20|18446744073709551598");
        is("UInt shifts", row(U + "(p: UInt, q: UInt, r: UInt, s: UInt) { p = shl(a, 60); q = shr(0xffffffffffffffff, 63); r = shl(a, 64); s = shr(a, b); }", Map.of(), 1), "1152921504606846976|1|0|0");
        // bit patterns that are -0.0 and NaN when read as a double
        is("UInt compared by its bits", row(U + "(p: Bool, q: Bool, r: Bool, s: Num, u: Bool) { p = a == 0; q = !a; r = a && true; s = a ? 1 : 2; u = b == b; }",
                Map.of("a", "0x8000000000000000", "b", "0x7ff8000000000001"), 1), "false|false|true|1.0|true");
        is("uint(...)", row(U + "(p: UInt, q: UInt, r: UInt, s: UInt, u: UInt) { p = uint(2.9); q = uint(0 - 3); r = uint(1e300); s = uint(0 / 0); u = uint(2 ^ 63 + 2 ^ 11); }", Map.of(), 1),
                "2|0|" + max + "|0|9223372036854777856");
        is("num(...) rounds as C does", row(U + "(p: Bool, q: Bool) { p = num(a) == 2 ^ 63; q = num(a + 1) == 2 ^ 63 + 2048; }", Map.of("a", "9223372036854776832"), 1), "true|true");
        is("UInt that remembers", row(U + "(p: UInt, q: Num) { let n: UInt = n + 1; let m = m + 1; p = n; q = m; }", Map.of(), 5), "5|5.0");
        is("UInt const, alias, func and node", row("type Big = UInt; const K = 0xffu; func f(x: Big) -> (r: Big) { r = x * K; } node N(x: Big = 9007199254740993u) -> (o: Big) { o = f(x) + 1; } "
                + "net A(a: Big) -> (p: Big, q: Big) { p = N().o; q = N(x: 2).o + a; }", Map.of("a", "3"), 1), "2296835809958953216|514");
        String big = "node N(x: UInt = 9007199254740993u) -> (o: UInt) { o = x; } net B(y: UInt = 9007199254740993u) -> (o: UInt) { o = y; } "
                + "net A(a: UInt = 18446744073709551557u) -> (p: UInt, q: UInt, r: UInt) { p = a; q = N().o; r = B(y: 0xfffffffffffffff1).o - B().o; }";
        is("big UInt defaults are exact", row(big, Map.of(), 1), "18446744073709551557|9007199254740993|18437736874454810608");
        same(net(big), 2);
        sameC(net(big), 2);
        is("UInt arrays", row(U + "(p: UInt, q: UInt, r: UInt) { let w: UInt[3] = [a, b, 7]; let z = [b, 7u]; p = sum(w) + z[1] - 7; q = w[num(b) - 4]; r = w[num(b)]; }", Map.of(), 1), "29|5|0");
        is("compare UInts", row("net P(a: UInt = 3) -> (o: UInt) { o = a; } net Q(a: UInt = 3) -> (o: UInt) { o = a + 2; } net C = compare(P, Q);", Map.of(), 1), "false|-2.0");
        Network all = net(U + "(p: UInt, q: UInt, r: String, s: Num, u: Bool, w: UInt, x: UInt) { let n = n * 6364136223846793005u + a; p = n; q = bitxor(shr(n, 9), shl(n, b)) % 1000; "
                + "r = str(n) + \"!\"; s = num(n) / 3; u = n > shl(1, 63); w = uint(num(n) / 3) / b; x = bitor(bitnot(n), bitand(n, 0xf0)) - 1; }");
        same(all, 40);
        sameC(all, 40);

        // the way the header of the C file says to build it, where the system headers declare more names
        if (cc) {
            Path c = Files.createTempFile("ndl", ".c"), exe = Files.createTempFile("ndl", ".out");
            Files.writeString(c, CCompiler.toC(all));
            Process p = new ProcessBuilder("cc", "-O2", "-ffp-contract=off", "-o", exe.toString(), c.toString(), "-lm", "-lpthread").redirectErrorStream(true).start();
            String log = new String(p.getInputStream().readAllBytes());
            is("C with UInts compiles in the default mode " + log, p.waitFor(), 0);
            Files.delete(c);
            Files.delete(exe);
        }

        // The first numbers of the C++ generator Ran, from the program in Numerical Recipes.
        String ran = Files.readString(Path.of("examples/modules/Random.ndl"));
        is("Random.ndl has no warnings", Compiler.check(ran).diags().toString(), "[]");
        is("Ran(17), 1st", row(ran, Map.of(), 1), "269952321389814056|0.014634144665917075|3199951144");
        is("Ran(0), 1st", row(ran, Map.of("seed", "0"), 1), "1454121425012434822|0.07882808040280997|1445373830");
        is("Ran(1), 1st", row(ran, Map.of("seed", "1"), 1), "17925598777506749664|0.9717486568838161|1064787168");
        is("Ran(17), 1000th", row(ran, Map.of(), 1000), "13651127523954832666|0.7400291059174248|14857498");
        is("Ran(biggest), 1000th", row(ran, Map.of("seed", max), 1000), "17222304006035424873|0.9336229709274707|3985065577");
        Path dice = Path.of("examples/modules/dice.ndl");
        Compiler.Result d = Compiler.check(Files.readString(dice), dice);
        is("dice.ndl has no warnings", d.diags().toString(), "[]");
        same(d.network(), 200);
        sameC(d.network(), 200);

        fails(U + "(o: UInt) { o = a + 1.5; }", "'+' cannot mix a UInt and a number; use uint(...) or num(...)");
        fails(U + "(o: UInt) { o = a ^ b; }", "write bitxor(a, b)");
        fails(U + "(o: UInt) { o = -a; }", "a UInt is never below 0");
        fails(U + "(o: Num) { o = a; }", "output 'o' is a number but gets a UInt; turn it into a Float with num(...)");
        fails(U + "(o: UInt) { let x = 2.5; o = x; }", "output 'o' is a UInt but gets a number; make it a whole number with uint(...)");
        fails(U + "(o: Num) { o = sin(a); }", "'sin' takes Floats, not a UInt");
        fails(U + "(o: UInt) { o = shl(a, 1.5); }", "value 2 of 'shl' is a UInt but gets a number");
        fails(U + "(o: String) { o = \"n\" + a; }", "a String and a UInt cannot be added; turn the number into text with str(...)");
        fails("net A(a: UInt = 1.5) -> (o: UInt) { o = a; }", "input 'a' is a UInt but gets a number that is not a whole number");
        fails("net A(a: Float = 5u) -> (o: Float) { o = a; }", "input 'a' is a number but gets a UInt");
        fails("node N(a: Float) -> (o: Float) { o = a; } net A(a: UInt) -> (o: Float) { o = N(a: a).o; }", "input 'a' is a number but gets a UInt");
        fails("net A(t: UInt) -> (o: UInt) { o = t; }", "is the clock, so it must be a Float");
        fails("net A(a: UInt) -> (o: UInt) { o = a + 18446744073709551616u; }", "number is too large");
        fails("node A { out: y = 5u; } NET { A -> END }", "needs the new syntax");
        for (String bad : List.of("-1", "1.5", "t", "", "0x")) {
            try { row(U + "(o: UInt) { o = a; }", Map.of("a", bad), 1); is("a UInt input refuses '" + bad + "'", false, true); }
            catch (SimulationException e) { is("a UInt input refuses", e.getMessage().contains("a UInt is a whole number"), true); }
        }
    }

    private static void netOps() throws Exception {
        String nets = Files.readString(Path.of("examples/nets.ndl"));
        is("nets.ndl has no warnings", Compiler.check(nets).diags().toString(), "[]");
        Network xor = net(nets);
        is("compare agrees on bits", outs(xor, Map.of("a", "1", "b", "1"), 1).toString(), "{same=1.0, diff_out=0.0}");
        is("compare finds a difference", outs(xor, Map.of("a", "2", "b", "0"), 1).toString(), "{same=0.0, diff_out=1.0}");
        same(xor, 3);
        sameC(xor, 3);

        String two = "type Num = Float; net A(p: Num = 2, q: Num = 3) -> (o: Num, k: Num) { o = p + q; k = p; } "
                + "net B(p: Num = 2, r: Num = 5) -> (o: Num) { let s = s + p; o = s; } ";
        Network m = net(two + "net M = merge(A, B);");
        is("merge shares inputs", m.externals().stream().map(Network.External::name).toList(), java.util.List.of("p", "q", "r"));
        is("merge keeps every output", outs(m, Map.of("p", "4"), 3).toString(), "{A_o=7.0, k=4.0, B_o=12.0}");
        is("merge a net with itself", outs(net(two + "net M = merge(B, B);"), Map.of(), 2).toString(), "{x_o=4.0, y_o=4.0}");
        Network back = net(two + "net M = merge(A, B); net S = split(M, A_o, k);");
        is("split a merge gives a half back", outs(back, Map.of("p", "4"), 3).toString(), "{A_o=7.0, k=4.0}");
        is("split drops unneeded inputs", back.externals().stream().map(Network.External::name).toList(), java.util.List.of("p", "q"));
        String wide = "type Num = Float; net W(p: Num = 1, q: Num = 2) -> (a: Num, b: Num) { let u = p * 2; let w = q * 3; a = u; b = w; } ";
        is("split keeps only what is needed", net(wide + "net S = split(W, b);").nodes.size(), 2);
        Network cmp = net(two + "net C(p: Num = 2, r: Num = 5) -> (o: Num) { o = p * 2; } net X = compare(B, C);");
        is("compare over time", outs(cmp, Map.of(), 1).get("same") + " " + outs(cmp, Map.of(), 2).get("same"), "0.0 1.0");  // 2 vs 4, then 4 vs 4
        String vec = "type Num = Float; net V(x: Num[3] = 1) -> (v: Num[3]) { v = x * 2; } net U(x: Num[3] = 1) -> (v: Num[3]) { v = x + x; } ";
        is("compare arrays", outs(net(vec + "net X = compare(V, U);"), Map.of("x[1]", "5"), 1).toString(),
                "{same=1.0, diff_v[0]=0.0, diff_v[1]=0.0, diff_v[2]=0.0}");
        is("compare warns about unshared outputs", Compiler.check(two + "net X = compare(A, B);").diags().toString(),
                "[1:167: warning: not compared, because the other net has no output of that name: A.k]");

        fails(two + "net X = compare(A);", "compare takes two nets");
        fails(two + "net X = merge(A, Nope);", "there is no net called 'Nope'");
        fails(two + "net X = merge(A, Y); net Y = merge(A, B);", "'Y' must be defined above this line");
        fails(two + "net X = split(A, zz);", "'A' has no output called 'zz'");
        fails(two + "net X = split(A, o, o);", "output 'o' is named twice");
        fails(two + "net X = split(A);", "split takes a net and the outputs to keep");
        fails(two + "net X = join(A, B);", "expected compare, merge or split but found 'join'");
        fails(two + "net C(z: Num) -> (w: Num) { w = z; } net X = compare(A, C);", "have no output with the same name");
        fails(vec + "net W(x: Num[2] = 1) -> (v: Num[2]) { v = x; } net X = merge(V, W);", "input 'x' is Num[3] in 'V' but Num[2] in 'W'");
        fails(vec + "net W(y: Num = 1) -> (v: Num[2]) { v = [y, y]; } net X = compare(V, W);", "output 'v' is Num[3] in 'V' but Num[2] in 'W'");
        fails(Files.readString(Path.of("examples/sort8.ndl")) + " net X = merge(Merge, Sort8);", "takes a net as an input");
    }

    /** The C program must print the same table as the simulator; maths functions may differ in the last bit. */
    private static void sameC(Network n, int steps) throws Exception {
        if (!cc) return;
        Path dir = Files.createTempDirectory("ndlc"), src = dir.resolve("p.c"), exe = dir.resolve("p");
        Files.writeString(src, CCompiler.toC(n));
        Process b = new ProcessBuilder("cc", "-std=c99", "-Wall", "-Wextra", "-Werror", "-O2", "-ffp-contract=off",
                "-o", exe.toString(), src.toString(), "-lm", "-lpthread").redirectErrorStream(true).start();
        String log = new String(b.getInputStream().readAllBytes());
        is("C compiles without warnings " + log, b.waitFor(), 0);
        String got = "";
        if (Files.exists(exe)) {
            Process p = new ProcessBuilder(exe.toString(), "--steps", "" + steps, "--dt", "0.01").redirectErrorStream(true).start();
            got = new String(p.getInputStream().readAllBytes());
            Files.delete(exe);
        }
        Files.delete(src);
        Files.delete(dir);
        Simulation s = new Simulation(n, 0.01);
        StringBuilder head = new StringBuilder("t");
        for (var o : n.terminals) head.append('\t').append(o.label());
        String[] lines = got.split("\n");
        boolean ok = lines.length == steps + 1 && lines[0].equals(head.toString());
        for (int i = 0; ok && i < steps; i++) {
            String[] cells = lines[i + 1].split("\t");
            ok = cells.length == n.terminals.size() + 1 && Double.parseDouble(cells[0]) == s.time();
            s.step();
            for (int j = 0; ok && j < n.terminals.size(); j++) {
                Network.Terminal o = n.terminals.get(j);
                if (o.type() != Network.Type.NUM) { ok = cells[j + 1].equals(s.show(o)); continue; }
                double c = Double.parseDouble(cells[j + 1]), w = s.value(o.slot());
                ok = Double.compare(c, w) == 0 || Math.abs(c - w) <= 1e-12 * Math.max(1, Math.abs(w));
            }
        }
        is("C equals simulator", ok ? "" : got, "");
    }

    private static final boolean cc = haveCc();

    private static boolean haveCc() {
        try { return new ProcessBuilder("cc", "--version").start().waitFor() == 0; } catch (Exception e) { return false; }
    }

    /** The compiled jar and the simulator must print the same text. */
    private static void same(Network n, int steps) throws Exception {
        Path jar = Files.createTempFile("ndl", ".jar");
        Compiler.toJar(n, jar);
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jar.toString(),
                "--steps", "" + steps, "--dt", "0.01").redirectErrorStream(true).start();
        String got = new String(p.getInputStream().readAllBytes());
        Files.delete(jar);
        Simulation s = new Simulation(n, 0.01);
        StringBuilder want = new StringBuilder("t");
        for (var o : n.terminals) want.append('\t').append(o.label());
        want.append(System.lineSeparator());
        for (int i = 0; i < steps; i++) {
            want.append(s.time());
            s.step();
            for (var o : n.terminals) want.append('\t').append(s.show(o));
            want.append(System.lineSeparator());
        }
        is("jar equals simulator", got, want.toString());
    }

    /** Where people write 0,5 the simulator must still show 0.5, since it reads the inputs back. */
    private static void decimalPoint() {
        java.util.Locale was = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(new java.util.Locale("pt", "BR"));
            Network n = net("net N(p: Float = 0.5) -> (o: Float) { o = p * 2; }");
            String shown = GraphPanel.fmt(n.externals().get(0).in().value);
            is("a decimal point in every language", shown, "0.5000");
            is("a shown input can be read back", shown.contains(",") ? "no" : out(n, Map.of("p", shown), 1, 1), 1.0);
        } finally {
            java.util.Locale.setDefault(was);
        }
    }

    // ---- objects and references ----
    private static final String OBJ = "type Num = Float; type Vec = { x: Num, y: Num }; type Tree = { key: Num, left: Ref Tree, right: Ref Tree }; "
            + "func add(a: Vec, b: Vec) -> (r: Vec) { r = Vec { x: a.x + b.x, y: a.y + b.y }; } "
            + "node Leaf(k: Num) -> (n: Tree) { n = Tree { key: k, left: none, right: none }; } "
            + "net Account(deposit: Num) -> (balance: Num) { let b = b + deposit; balance = b; } ";
    private static Network obj(String b) { return net(OBJ + "net N(p: Num = 4, k: Num = 1) -> (out: Num) { " + b + " }"); }
    private static void badObj(String b, String part) { fails(OBJ + "net N(p: Num = 4, k: Num = 1) -> (out: Num) { " + b + " }", part); }

    private static void objects() throws Exception {
        is("a field", out(obj("let v = Vec { y: 2, x: p }; out = v.x * 10 + v.y;"), Map.of(), 1, 1), 42.0);
        is("with", out(obj("let v = Vec { x: p, y: 2 } with { y: 7 }; out = v.x * 10 + v.y;"), Map.of(), 1, 1), 47.0);
        is("a func gives an object", out(obj("let v = Vec { x: p, y: 2 }; out = add(add(v, v), v).y;"), Map.of(), 1, 1), 6.0);
        is("a choice of objects", out(obj("out = (p > 3 ? Vec { x: 1, y: 2 } : Vec { x: 3, y: 4 }).y;"), Map.of("p", "1"), 1, 1), 4.0);
        is("a node that gives an object", out(obj("let l = Leaf(k: p); out = l.n.key + (l.n.left == none);"), Map.of(), 1, 1), 5.0);
        is("a field reads the object before", out(obj("let v = Vec { x: v.x + 1, y: v.x }; out = v.y;"), Map.of(), 4, 1), 3.0);
        is("a lambda on an object", out(obj("let f = \\v. v.x * v.y; out = f(Vec { x: p, y: 3 });"), Map.of(), 1, 1), 12.0);
        is("equal objects", out(obj("let a = Vec { x: 1, y: p }; out = (a == Vec { x: 1, y: 4 }) + 2 * (a != Vec { x: 1, y: 5 });"), Map.of(), 1, 1), 3.0);
        is("one field of every element", out(obj("let vs = [Vec { x: i, y: p } for i in 0..4]; out = sum(vs.x) + vs[k].y;"), Map.of(), 1, 1), 10.0);
        is("choose a net while running", out(obj("let acc = [Account(deposit: 10 * i) for i in 0..3]; out = acc[k].balance;"), Map.of("k", "2"), 3, 1), 60.0);
        is("inputs and outputs of the net", net(OBJ + "net N(v: Vec, r: Ref Tree) -> (w: Vec) { w = r == none ? v : add(v, v); }").externals()
                .stream().map(Network.External::name).toList(), List.of("v.x", "v.y", "r"));
        is("a Ref input starts at none", out(net(OBJ + "net N(r: Ref Tree) -> (o: Num) { o = num(r); }"), Map.of(), 1, 1), -1.0);
        is("fields may be UInts, Strings and arrays", out(net("type A = { u: UInt, s: String, v: Float[2] }; net N() -> (o: Float) "
                + "{ let a = A { u: 3, s: \"abc\", v: [1, 2] }; let b = a with { s: a.s + str(a.u) }; o = len(b.s) + b.v[1]; }"), Map.of(), 1, 1), 6.0);
        is("a String field stays a String after a lambda is used", out(net("type A = { s: String }; id = \\x. x; func f(a: A) -> (r: String) { r = a.s + \"!\"; } "
                + "net N() -> (o: Float) { o = len(f(id(A { s: \"ab\" }))); }"), Map.of(), 1, 1), 3.0);

        String two = "let ts = [Tree { key: 5, left: 1, right: none }, Tree { key: 6, left: none, right: 0 }]; ";
        is("follow a reference", out(obj(two + "let r = ts[0].left; out = ts[r].key;"), Map.of(), 1, 1), 6.0);
        is("none read through is none", out(obj(two + "let r = ts[p].left; let s = ts[r].left; out = num(s);"), Map.of("p", "1"), 1, 1), -1.0);
        is("the type of a reference goes round a loop", out(obj(two + "let cur = next; let c = ts[cur].left; let next = c == none ? cur : c; out = num(cur);"), Map.of(), 3, 1), 1.0);
        is("ref of a number", out(obj(two + "let r: Ref Tree = ref(p); out = ts[r].key + (ref(-3) == none);"), Map.of("p", "1.5"), 1, 1), 7.0);
        is("a reference in a plain array", out(obj(two + "let d = [7, 9]; out = d[ts[0].left] + d[ts[k].right];"), Map.of(), 1, 1), 16.0);
        same(obj(two + "let cur = next; let c = ts[cur].left; let next = c == none ? cur : c; out = ts[cur].key;"), 3);
        is("a type may have another name", out(net(OBJ + "type T = Tree; type Link = Ref T; net N(r: Link = 0) -> (o: Num) { let ts: T[1] = [T { key: 3, left: r, right: none }]; o = ts[ts[0].left].key; }"), Map.of(), 1, 1), 3.0);

        badObj("let v = Vec { x: 1 }; out = v.x;", "missing field y");
        badObj("let v = Vec { x: 1, y: 2, z: 3 }; out = v.x;", "'Vec' has no field 'z'");
        badObj("let v = Vec { x: 1, x: 2, y: 3 }; out = v.x;", "given twice");
        badObj("let v = Vec { x: 1, y: 2 }; out = v.q;", "'Vec' has no field 'q'; it has x, y");
        badObj("let v = Vec { x: 1, y: 2 }; out = v;", "but gets a Vec");
        badObj("let v = Vec { x: 1, y: 2 }; out = v + 1;", "not on a Vec");
        badObj("let v = Nope { x: 1 }; out = 1;", "'Nope' is not an object type");
        badObj("let v = p with { x: 1 }; out = 1;", "this is one number");
        badObj("let v = p > 1 ? Vec { x: 1, y: 2 } : 0; out = v.x;", "the two sides of ? :");
        badObj(two + "let r = ts[0].left; out = r + 1;", "not on a reference");
        badObj(two + "let r = ts[0].left; out = r;", "num(...) turns a reference");
        badObj(two + "let r = ts[0].left; out = r == p;", "cannot compare a Ref Tree and one number");
        badObj(two + "let r = ts[0].left; out = r ? 1 : 2;", "compare it, as in r != none");
        badObj(two + "let r = ts[0].left; out = r.key;", "read the object from its array");
        badObj(two + "let r: Ref Tree = p; out = num(r);", "or ref(...) of a number");
        badObj(two + "let r = p > 1 ? ts[0].left : p; out = num(r);", "or ref(...) of a number");
        badObj(two + "let vs = [Vec { x: 1, y: 2 }]; out = vs[ts[k].left].x;", "a Ref Tree cannot pick from an array[1] of Vec");
        badObj("let t = Tree { key: 1, left: -1, right: none }; out = t.key;", "but gets one number");
        badObj(two + "out = ts[none].key;", "none points to nothing");
        fails("type A = { a: A }; net N() -> (o: Float) { o = 1; }", "would never end; use Ref A");
        fails("type A = { b: B }; type B = { a: A[2] }; net N() -> (o: Float) { o = 1; }", "would never end");
        fails("type A = { a: Nope }; net N() -> (o: Float) { o = 1; }", "unknown type 'Nope'");
        fails("type A = Ref Float; net N() -> (o: Float) { o = 1; }", "'Float' is not an object type");
        fails("type A = Ref A; net N() -> (o: Float) { o = 1; }", "'A' is not an object type");
        fails("type A = { }; net N() -> (o: Float) { o = 1; }", "has no fields");
        fails("type A = { x: Float, x: Float }; net N() -> (o: Float) { o = 1; }", "repeated");
        fails("type A = { x: Float }; type A = Float; net N() -> (o: Float) { o = 1; }", "defined twice");
        fails(OBJ + "net N(v: Vec = 1) -> (o: Num) { o = v.x; }", "cannot have a default");
        fails(OBJ + "net N(v: Num = none) -> (o: Num) { o = v; }", "cannot start at none");
        fails("type A = { s: String }; net N() -> (o: Float) { let a = A { s: 1 }; o = len(a.s); }", "is a String but gets a number");
        is("an unused object warns once", Compiler.check(OBJ + "net N() -> (o: Num) { let v = Vec { x: 1, y: 2 }; o = 1; }").diags().stream()
                .map(Diag::message).toList(), List.of("'v' is never used"));

        String ops = OBJ + "net A(v: Vec) -> (r: Ref Tree, w: Vec) { let u = add(v, v); r = ref(u.x); w = u; } net B(v: Vec) -> (r: Ref Tree) { r = ref(v.x); } ";
        Network m = net(ops + "net M = merge(A, B);");
        is("merge keeps objects", m.terminals.stream().map(Network.Terminal::label).toList(), List.of("A_r", "w.x", "w.y", "B_r"));
        is("split keeps objects", net(ops + "net S = split(A, w);").terminals.size(), 2);
        is("compare references", out(net(ops + "net C = compare(A, B);"), Map.of("v.x", "0"), 1, 1), 1.0);
        fails(ops + "net A2(v: Vec) -> (w: Vec) { w = v; } net C = compare(A, A2);", "cannot yet compare objects");
        fails(ops + "net D(v: Ref Tree) -> (r: Num) { r = 1; } net C = merge(A, D);", "cannot share it");

        Path dir = Files.createTempDirectory("ndl");
        Files.writeString(dir.resolve("Lib.ndl"), "module Lib; const N = 2; type P = { a: Float, next: Ref P, v: Float[N] }; "
                + "func make(a: Float) -> (p: P) { p = P { a: a, next: none, v: [a, a] }; }");
        Compiler.Result r = Compiler.check("import Lib as L; type Q = L.P; net N() -> (o: Float) { let ps: Q[2] = [L.make(3), L.P { a: 1, next: 0, v: [1, 2] }]; "
                + "o = ps[ps[1].next].v[1] * 10 + (ps[0] with { a: 9 }).a; }", dir.resolve("main.ndl"));
        is("objects from a module " + r.diags(), r.ok() ? out(r.network(), Map.of(), 1, 1) : -1.0, 39.0);
        Files.delete(dir.resolve("Lib.ndl"));
        Files.delete(dir);

        String src = Files.readString(Path.of("examples/bst_objects.ndl"));
        is("bst_objects has no mistakes or warnings", Compiler.check(src).diags().toString(), "[]");
        Network a = net(src), b = fresh("bst.ndl");
        String diff = "";
        for (String find : new String[]{"7", "14", "2"}) {
            Simulation x = new Simulation(a, 1), y = new Simulation(b, 1);
            x.setInput("find", find);
            y.setInput("find", find);
            for (int step = 0; step < 45; step++) {
                if (step == 38) { x.setInput("find", "13"); y.setInput("find", "13"); }
                x.step();
                y.step();
                for (int j = 0; j < 16; j++) for (String f : new String[]{"key", "left", "right"})
                    if (value(a, x, "tree[" + j + "]." + f) != value(b, y, f + "[" + j + "]")) diff += " " + f + j + "@" + step;
                for (String f : new String[]{"size", "inserting", "found", "done"}) if (value(a, x, f) != value(b, y, f)) diff += " " + f + "@" + step;
            }
        }
        is("bst_objects makes the same tree as bst", diff, "");
        same(a, 30);
        sameC(a, 30);
    }

    private static double value(Network n, Simulation s, String label) {
        return s.value(n.terminals.stream().filter(t -> t.label().equals(label)).findFirst().orElseThrow().slot());
    }

    // ---- the scatter plot ----
    private static Fit fit(Fit.Kind k, double from, double to, java.util.function.DoubleUnaryOperator f) {
        double[] x = java.util.stream.IntStream.range(0, 40).mapToDouble(i -> from + (to - from) * i / 39).toArray();
        return Fit.of(k, x, java.util.Arrays.stream(x).map(f).toArray());
    }

    private static void fits(Fit.Kind k, double from, double to, String equation, java.util.function.DoubleUnaryOperator f) {
        Fit t = fit(k, from, to, f);
        is(k + " fit " + t.problem(), t.equation(), equation);
        is(k + " r2", t.r2() > 1 - 1e-9, true);
        double at = from + (to - from) * 0.37;
        is(k + " value", t.curve() != null && Math.abs(t.curve().applyAsDouble(at) - f.applyAsDouble(at)) <= 1e-6 * (1 + Math.abs(f.applyAsDouble(at))), true);
    }

    private static void scatter() throws Exception {
        fits(Fit.Kind.LINE, 0, 10, "y = 2 x + 3", x -> 2 * x + 3);
        fits(Fit.Kind.LINE, 1e6, 1e6 + 1, "y = -0.5 x", x -> -0.5 * x);
        fits(Fit.Kind.QUADRATIC, -3, 5, "y = -1 x² + 4", x -> 4 - x * x);
        fits(Fit.Kind.CUBIC, -2, 2, "y = 1 x³ - 2 x + 0.5", x -> x * x * x - 2 * x + 0.5);
        fits(Fit.Kind.EXPONENTIAL, 0, 4, "y = 3 exp(-1.5 x)", x -> 3 * Math.exp(-1.5 * x));
        fits(Fit.Kind.EXPONENTIAL, 0, 4, "y = -2 exp(0.5 x)", x -> -2 * Math.exp(0.5 * x));
        fits(Fit.Kind.POWER, 1, 9, "y = 5 x^0.5", x -> 5 * Math.sqrt(x));
        fits(Fit.Kind.POWER, 1, 9, "y = 5 x^(-2)", x -> 5 / (x * x));
        fits(Fit.Kind.LOGARITHM, 1, 9, "y = 2 ln(x) - 1", x -> 2 * Math.log(x) - 1);
        for (double s : new double[]{0.2, 1.5, 6})
            fits(Fit.Kind.BELL, 0, 10, "y = 0.25 exp(-(x - m)² / (2 s²)),  m = 5,  s = " + Fit.num(s), x -> 0.25 * Math.exp(-Math.pow((x - 5) / s, 2) / 2));

        // By hand: (1,1) (2,3) (3,2) (4,5) has the line 1.1 x + 0, and r2 = 1.21 * 5 / 8.75.
        Fit hand = Fit.of(Fit.Kind.LINE, new double[]{1, 2, 3, 4}, new double[]{1, 3, 2, 5});
        is("line through scattered points", hand.equation(), "y = 1.1 x");
        is("its r2", Math.abs(hand.r2() - 6.05 / 8.75) < 1e-12, true);
        is("its error", Math.abs(hand.error() - Math.sqrt(2.7 / 4)) < 1e-12, true);
        is("least squares cannot be bettered", betterable(), "");
        is("all y equal", fit(Fit.Kind.LINE, 0, 1, x -> 7).equation() + fit(Fit.Kind.LINE, 0, 1, x -> 7).r2(), "y = 7NaN");
        is("one x", Fit.of(Fit.Kind.LINE, new double[]{2, 2}, new double[]{1, 3}).problem(), "needs points at 2 different x or more");
        is("no points", Fit.of(Fit.Kind.BELL, new double[0], new double[0]).problem(), "needs points at 3 different x or more");
        is("power of 0", fit(Fit.Kind.POWER, 0, 1, x -> x).problem(), "needs every x above 0");
        for (Fit.Kind k : Fit.Kind.values()) for (double big : new double[]{1e-300, 1e150, 1e300}) {
            Fit t = Fit.of(k, new double[]{1, 2, 3, 4, 5}, new double[]{big, 0, -big, big, 3 * big});   // must give an answer or a reason, never hang
            is(k + " of " + big, t.curve() != null || t.problem() != null, true);
        }

        ScatterPanel p = new ScatterPanel();
        paint(p, null);                                       // nothing loaded yet
        List<double[]> rows = new ArrayList<>();
        List<String> names = java.util.Arrays.asList("t", "x", "y", null, "c");
        p.reset(names, rows);
        paint(p, null);
        is("outputs x and y are chosen", p.xs.getSelectedItem() + " " + p.ys.getSelectedItem() + " " + p.curves.getSelectedItem(), "x y Line");
        is("a text output is not offered", p.xs.getItemCount(), 4);
        for (int i = 0; i < 50; i++) rows.add(new double[]{i, 50 - i, 2.0 * (50 - i) + 1, Double.NaN, i == 7 ? Double.NaN : 100});
        p.refresh();
        is("the panel fits a line", p.result.getText(), "y = 2 x + 1     R² = 1.0000     typical error 0     50 points");
        is("the picture has dots and a curve", paint(p, new java.awt.Point(300, 250)), "dots curve");
        p.curves.setSelectedItem("Output c");
        is("an output as the curve", p.result.getText().startsWith("curve: c     R² = "), true);
        paint(p, null);
        p.ys.setSelectedItem("c");
        is("points that are not numbers", p.result.getText().endsWith("49 points (1 left out: not a number)"), true);
        p.reset(java.util.Arrays.asList("t", "a", "b"), rows);
        is("another program", p.xs.getSelectedItem() + " " + p.ys.getSelectedItem(), "a b");
        p.reset(List.of("t", "x"), new ArrayList<>());
        is("one output goes over time", p.xs.getSelectedItem() + " " + p.ys.getSelectedItem(), "t x");
        for (double[] v : new double[][]{{5, 5}, {-1e308, 1e308}, {1e-200, 2e-200}, {1e15, 1e15 + 1}, {0, 0}}) {
            rows.clear();
            for (double x : v) rows.add(new double[]{x, x, x});
            p.reset(List.of("t", "a", "b"), rows);
            paint(p, new java.awt.Point(360, 280));
        }
        is("round ticks", ScatterPanel.Axis.of(new double[]{0, 10}).ticks().toString(), "[0.0, 2.0, 4.0, 6.0, 8.0, 10.0]");

        Path file = Path.of("examples/modules/scatter.ndl");
        Compiler.Result r = Compiler.check(Files.readString(file), file);
        is("scatter example", r.diags().toString(), "[]");
        Simulation s = new Simulation(r.network(), 0.001);
        double[][] v = new double[4][2000];
        for (int i = 0; i < 2000; i++) {
            s.step();
            v[0][i] = value(r.network(), s, "x"); v[1][i] = value(r.network(), s, "y");
            v[2][i] = value(r.network(), s, "bell"); v[3][i] = value(r.network(), s, "density");
        }
        Fit line = Fit.of(Fit.Kind.LINE, v[0], v[1]), bell = Fit.of(Fit.Kind.BELL, v[0], v[2]);
        is("the example's line is found", Math.abs(line.curve().applyAsDouble(0) - 3) < 0.3 && Math.abs(line.curve().applyAsDouble(10) - 23) < 0.3, true);
        is("its noise is found", Math.abs(line.error() - 1.5) < 0.1, true);
        is("the example's bell is found", Fit.r2(java.util.Arrays.stream(v[0]).map(bell.curve()).toArray(), v[3]) > 0.999, true);
    }

    /** Moves each fit a little: the sum of squares must never get smaller. */
    private static String betterable() {
        java.util.Random random = new java.util.Random(5);
        double[] x = new double[60], y = new double[60];
        for (int i = 0; i < 60; i++) { x[i] = 1 + 9 * random.nextDouble(); y[i] = 4 * Math.exp(-Math.pow((x[i] - 5) / 2, 2) / 2) + 0.3 * random.nextGaussian(); }
        StringBuilder bad = new StringBuilder();
        for (Fit.Kind k : Fit.Kind.values()) {
            Fit f = Fit.of(k, x, y);
            double least = f.error();
            for (double by : new double[]{-1e-3, 1e-3}) {
                java.util.List<java.util.function.DoubleUnaryOperator> near = List.of(v -> f.curve().applyAsDouble(v) * (1 + by),
                        k == Fit.Kind.POWER || k == Fit.Kind.LOGARITHM ? v -> f.curve().applyAsDouble(v * (1 + by)) : v -> f.curve().applyAsDouble(v + by));
                for (var g : near) if (Fit.error(java.util.Arrays.stream(x).map(g).toArray(), y) < least) bad.append(k).append(' ');
            }
        }
        return bad.toString();
    }

    /** Draws the panel without a window, and says whether the colours of the dots and the curve are in it. */
    private static String paint(ScatterPanel p, java.awt.Point mouse) {
        p.setSize(720, 560);
        lay(p);
        p.point(mouse);
        var image = new java.awt.image.BufferedImage(720, 560, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        p.paint(g);
        g.dispose();
        boolean dots = false, curve = false;
        for (int x = 0; x < 720; x++) for (int y = 100; y < 560; y++) {
            int c = image.getRGB(x, y) & 0xffffff;
            dots |= c == 0x0284c7;
            curve |= c == 0xc2410c;
        }
        return (dots ? "dots" : "") + (curve ? " curve" : "");
    }

    private static void lay(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component x : c.getComponents()) if (x instanceof java.awt.Container y) lay(y);
    }

    /** The picture of the network: no boxes touch, all are in the panel, and it is the same every time. */
    private static void graph() throws Exception {
        for (String f : new String[]{"LCR", "ex", "traffic", "sort8", "xor", "bst", "lambda"}) {
            Network n = fresh(f + ".ndl");
            for (int[] size : new int[][]{{1200, 700}, {520, 200}}) {
                GraphPanel p = new GraphPanel(), q = new GraphPanel();
                p.setSize(size[0], size[1]);
                q.setSize(size[0], size[1]);
                p.setNetwork(n);
                q.setNetwork(n);
                List<java.awt.geom.Rectangle2D> boxes = p.boxes();
                int touch = 0, outside = 0;
                var panel = new java.awt.Rectangle(-1, -1, size[0] + 2, size[1] + 2);
                for (int i = 0; i < boxes.size(); i++) {
                    if (!panel.contains(boxes.get(i))) outside++;
                    for (int j = 0; j < i; j++) if (boxes.get(i).intersects(boxes.get(j))) touch++;
                }
                is(f + " boxes that touch", touch, 0);
                is(f + " boxes outside the panel", outside, 0);
                is(f + " is drawn the same again", q.boxes().equals(boxes), true);
            }
        }
    }

    public static void main(String[] a) throws Exception {
        graph();
        decimalPoint();
        is("netexamp c + a*b", out(file("netexamp.ndl"), Map.of("c", "5", "a", "3", "b", "4"), 1, 1), 17.0);
        is("call form", out(file("ex.ndl"), Map.of(), 1, 1), 33.0);
        is("eating", out(file("eating.ndl"), Map.of("wage_rate", "10"), 1, 1), 26.0);
        is("economic", out(file("economic.ndl"), Map.of("wage_rate", "10"), 1, 1), 35.0);
        for (String f : new String[]{"netexamp", "ex", "eating", "economic", "LCR"}) same(file(f + ".ndl"), 200);
        for (String f : new String[]{"netexamp", "ex", "eating", "economic", "LCR"}) sameC(file(f + ".ndl"), 200);

        // LCR against the same loop written by hand
        double vc = 0, vr = 0, il = 0, dt = 0.001;
        for (int k = 0; k < 500; k++) {
            double vl = Math.sin(2.0 * 3.14159 * 50.0 * (k * dt)) - vr - vc;
            il = il + (dt / 1) * vl;
            vr = il; vc = vc + (dt / 1) * il;
        }
        is("LCR", out(file("LCR.ndl"), Map.of(), 500, dt), vc);

        is("precedence", eval("2+3*4-6/2"), 11.0);
        is("left to right", eval("10-3-2"), 5.0);
        is("power", eval("-2^2 + 2^3^2"), 508.0);
        is("logic", eval("x > 2 && !(x == 4) ? 1 : 0"), 1.0);
        is("params by position", eval("(q) => (q*2)"), 6.0);
        is("params by name, swapped", out(net("node A { in: a=7, b=2; out: y = (b,a) => a-b; } NET { A -> END }"), Map.of(), 1, 1), 5.0);
        is("input formula of t", out(net("node A { in: x; out: y = x; } NET { A -> END }"), Map.of("x", "t*2"), 4, 0.5), 3.0);
        Network fact = net("FUNC { f = (n) => (n < 2 ? 1 : n * f(n-1)); } node A { in: n=5; out: y = f(n); } NET { A -> END }");
        is("recursion", out(fact, Map.of(), 1, 1), 120.0);
        Network mix = net("FUNC { k = 2; f(x) => x % 3 + k; } node A { in: t, dt; out: a = f(t)+(-2)^2, b = min(t,dt)-PI; } NET { a:A -> END; b:A -> END }");
        same(mix, 50);
        same(net("node A { in: x_prev; out: x_next = x_prev + 1; } NET { A -> END }"), 5);
        Network cast = net("node A { out: p = 10; } node B { out: q = 3; } node C { in: x,y; out: z = x-y; } NET { A -> (y) C; B -> (x) C; C -> return }");
        is("cast", out(cast, Map.of(), 1, 1), -7.0);

        fails("node A { out: y = z; } NET { A -> END }", "unknown name 'z'");
        fails("node A { out: y = 1; } NET { A -> B }", "no node called 'B'");
        fails("node A { out: y = max(1); } NET { A -> END }", "needs 2 values");
        fails("node A { out: y = 1 } NET { A -> END }", "expected ';'");
        fails("node A { out: y = 1; }", "no NET block");
        fails("node A { out: y = 1; } node A { out: y = 1; } NET { A -> END }", "defined twice");
        fails("node A { out: y = 1; } node B { out: z = 1; } NET { A -> B }", "no free input");
        fails("/* open", "never closed");
        fails("node A { out: y = " + "(".repeat(200000), "nested too deeply");
        fails("", "no NET block");
        try {
            out(net("FUNC { f = (n) => f(n+1); } node A { out: y = f(1); } NET { A -> END }"), Map.of(), 1, 1);
            is("endless recursion stops", false, true);
        } catch (SimulationException e) { is("endless recursion stops", true, true); }
        // two mistakes in two blocks are both reported
        is("recovery", Compiler.check("node A { oops } node B { oops } NET { }").diags().stream().filter(Diag::isError).count(), 2L);

        newSyntax();
        nested();
        arrays();
        netOps();
        modules();
        lambdacTerminal();
        lambdas();
        types();
        uints();
        objects();
        scatter();
        System.out.println(count - bad + " of " + count + " checks passed");
        System.exit(bad == 0 ? 0 : 1);
    }
}
