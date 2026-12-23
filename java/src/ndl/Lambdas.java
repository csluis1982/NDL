package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lambdas: abstract functions, such as  square = \x. x * x;  or  twice = \f x. f(f(x));
 *
 * A wire carries a number, never a function, so lambdas live only while the program is
 * compiled: every call of a lambda is replaced by its body, with the arguments put in
 * for the parameters (beta reduction). What is left is ordinary NDL, so the simulator,
 * the Java output and the C output never see a lambda.
 *
 * - A lambda can take and give lambdas:  compose = \f g x. f(g(x));
 * - Give fewer arguments and you get a lambda back:  add = \a b. a + b;  inc = add(1);
 * - Inside a net,  let sq = \x. x * x;  makes a lambda only that net knows.
 * - A choice  test ? a : b  whose test is known while compiling (numbers, consts, PI)
 *   keeps only the branch it picks, so a lambda may call itself when it stops that way:
 *   fact = \n. n <= 1 ? 1 : n * fact(n - 1);  fact(5)  becomes 5 * (4 * ...).
 */
final class Lambdas {
    /** How deep calls of lambdas may go inside each other. */
    static final int DEPTH = 400;
    /** How many steps the expansion of the whole program may take. */
    static final int WORK = 2_000_000;
    /** How big one expanded expression may grow, counting every copy of a shared part. */
    static final long SIZE = 200_000;

    private static final class Stop extends RuntimeException {
        Stop() { super(null, null, false, false); }
    }

    /** What an expression stands for while compiling: either code (a number or array) or a lambda. */
    private sealed interface Val permits Code, Clo {}
    /** param: it was given for a parameter of a lambda, so calling it is a mistake. */
    private record Code(Ast.Expr e, boolean param) implements Val {
        Code(Ast.Expr e) { this(e, false); }
    }
    /** name says what to call it in messages. env holds the names the body sees. */
    private record Clo(String name, List<Token> params, Ast.Expr body, Scope env) implements Val {}

    /** Names in force. lookup gives null for a name it does not bind. */
    private interface Scope { Val lookup(String name); }

    private record Bind(Map<String, Val> vars, Scope parent) implements Scope {
        public Val lookup(String name) {
            Val v = vars.get(name);
            return v != null ? v : parent.lookup(name);
        }
    }

    private final Ast ast;
    private final List<Diag> diags;
    private final Map<String, Ast.Let> globals = new HashMap<>();
    private final Map<String, Double> consts = new HashMap<>();
    private final Scope global;
    private int depth, work;
    /** The lambda called last, for the message when Java runs out of stack first. */
    private Clo last;
    private Token lastAt;
    /** The size of each expression made, as a tree: a part used twice counts twice. */
    private final Map<Ast.Expr, Long> sizes = new java.util.IdentityHashMap<>();

    private Lambdas(Ast ast, List<Diag> diags) {
        this.ast = ast;
        this.diags = diags;
        global = this::globalLambda;
    }

    private final Map<String, Val> globalDone = new HashMap<>();
    private final Set<String> globalBusy = new HashSet<>();

    /** A top-level definition, worked out the first time it is used. */
    private Val globalLambda(String name) {
        Ast.Let l = globals.get(name);
        if (l == null) return null;
        if (l.value() instanceof Ast.Fn f) return new Clo(name, f.params(), f.body(), global);
        Val v = globalDone.get(name);
        if (v != null) return v;
        if (!globalBusy.add(name)) throw stop(l.name(), "'" + name + "' is defined in terms of itself; write it as a lambda, \\x. ...");
        try { v = norm(l.value(), global); }
        finally { globalBusy.remove(name); }
        if (v instanceof Code) throw stop(l.name(), "'" + name + "' is a number, not a lambda; write  const " + name + " = ...;  for a number");
        globalDone.put(name, v = named(v, name));
        return v;
    }

    static void expand(Ast ast, List<Diag> diags) {
        if (!ast.lambdas.isEmpty() || uses(ast)) new Lambdas(ast, diags).run();
        ast.lambdas.clear();
    }

    private void run() {
        Set<String> taken = new HashSet<>();
        for (Ast.NodeDecl d : ast.nodes) taken.add(d.name.text());
        for (Ast.Func f : ast.funcs) taken.add(f.name().text());
        for (Ast.NetDecl d : ast.nets) { taken.add(d.name.text()); if (d.label != null) taken.add(d.label.text()); }
        for (Ast.Let c : ast.consts) taken.add(c.name().text());
        for (Ast.Let l : ast.lambdas) {
            String n = l.name().text();
            if (globals.containsKey(n)) error(l.name(), "lambda '" + n + "' is defined twice");
            else if (taken.contains(n)) error(l.name(), "'" + n + "' is already the name of a node, func, net or const");
            else if (Builtins.has(n) || ArrayExpander.REDUCERS.contains(n)) error(l.name(), "'" + n + "' is a built-in function; choose another name");
            else globals.put(n, l);
        }
        if (diags.stream().anyMatch(Diag::isError)) return;
        for (Ast.Let l : ast.lambdas) {
            try { global.lookup(l.name().text()); } catch (Stop s) { /* reported */ }
        }

        // consts first, so that a test such as n <= N is known when a lambda calls itself
        for (int k = 0; k < ast.consts.size(); k++) {
            Ast.Let c = ast.consts.get(k);
            Ast.Expr e = top(c.value(), global, c.name().text());
            if (e == null) continue;
            ast.consts.set(k, new Ast.Let(c.name(), e, c.dims()));
            Double v = known(e);
            if (v != null) consts.put(c.name().text(), v);
        }
        for (Ast.NodeDecl d : ast.nodes) {
            Map<String, Val> own = new HashMap<>();
            d.inputs.forEach(i -> own.put(i.name().text(), code(i.name())));
            d.outputs.forEach(o -> own.put(o.name.text(), code(o.name)));
            Scope s = new Bind(own, global);
            for (Ast.Input i : d.inputs) dims(i.dims());
            for (Ast.Output o : d.outputs) {
                o.dims = dims(o.dims);
                if (o.lambda == null) continue;
                Scope in = s;
                if (o.lambda.params() != null) in = new Bind(codes(o.lambda.params()), s);
                Ast.Expr e = top(o.lambda.body(), in, o.name.text());
                if (e != null) o.lambda = new Ast.Lambda(o.lambda.params(), e);
            }
        }
        for (int k = 0; k < ast.funcs.size(); k++) {
            Ast.Func f = ast.funcs.get(k);
            Map<String, Val> own = new HashMap<>();
            if (f.lambda().params() != null) own.putAll(codes(f.lambda().params()));
            if (f.inputs() != null) f.inputs().forEach(i -> own.put(i.name().text(), code(i.name())));
            Ast.Expr e = top(f.lambda().body(), new Bind(own, global), f.name().text());
            if (e != null) ast.funcs.set(k, new Ast.Func(f.name(), new Ast.Lambda(f.lambda().params(), e), f.inputs(), f.result()));
        }
        for (Ast.NetDecl d : ast.nets) net(d);
    }

    // ---- nets: a let may hold a lambda ----
    private void net(Ast.NetDecl d) {
        Map<String, Ast.Let> lets = new HashMap<>();
        for (Ast.Let l : d.lets) lets.putIfAbsent(l.name().text(), l);
        Map<String, Val> done = new HashMap<>();
        Set<String> busy = new HashSet<>();
        Map<String, Val> own = new HashMap<>();
        d.inputs.forEach(i -> own.put(i.name().text(), code(i.name())));
        d.outputs.forEach(o -> own.put(o.text(), code(o)));
        Scope outer = new Bind(own, global);
        Scope[] self = new Scope[1];
        // A let is worked out the first time it is needed. One that reads itself, as in
        // let c = c + 1, reads the wire of the step before, which is plain code.
        self[0] = name -> {
            Ast.Let l = lets.get(name);
            if (l == null) return outer.lookup(name);
            Val v = done.get(name);
            if (v == null) {
                if (!busy.add(name)) return code(l.name());
                try { v = value(l.value(), self[0]); }
                finally { busy.remove(name); }
                done.put(name, v);
            }
            return v instanceof Clo ? v : code(l.name());
        };
        for (Ast.Input i : d.inputs) dims(i.dims());
        d.outputDims.replaceAll((k, v) -> dims(v));
        List<Ast.Let> kept = new ArrayList<>();
        for (Ast.Let l : d.lets) {
            Val v;
            try {
                v = done.containsKey(l.name().text()) && lets.get(l.name().text()) == l ? done.get(l.name().text()) : value(l.value(), self[0]);
            } catch (Stop s) { continue; }
            if (v instanceof Clo) {
                if (l.dims() != null) error(l.name(), "'" + l.name().text() + "' is a lambda, so it cannot have a type");
                continue;    // a lambda is no wire: it is gone once its calls are expanded
            }
            kept.add(new Ast.Let(l.name(), ((Code) v).e(), l.dims() == null ? null : dims(l.dims())));
        }
        d.lets.clear();
        d.lets.addAll(kept);
        for (int k = 0; k < d.results.size(); k++) {
            Ast.Let r = d.results.get(k);
            Ast.Expr e = top(r.value(), self[0], r.name().text());
            if (e != null) d.results.set(k, new Ast.Let(r.name(), e, r.dims()));
        }
    }

    // ---- turning a value into code ----
    /** e as code; null after an error (already reported). */
    private Ast.Expr top(Ast.Expr e, Scope s, String what) {
        try {
            return need(value(e, s), e.at(), "'" + what + "'");
        } catch (Stop x) {
            return null;
        }
    }

    private Val value(Ast.Expr e, Scope s) {
        try {
            return norm(e, s);
        } catch (StackOverflowError x) {
            throw stop(lastAt == null ? e.at() : lastAt, (last == null ? "a lambda" : about(last)) + " calls itself too deeply; " + WHY);
        }
    }


    private List<Ast.Expr> dims(List<Ast.Expr> ds) {
        if (ds == null || ds.isEmpty()) return ds;
        List<Ast.Expr> out = new ArrayList<>();
        for (Ast.Expr d : ds) { Ast.Expr e = top(d, global, "an array size"); out.add(e == null ? d : e); }
        return out;
    }

    private Ast.Expr need(Val v, Token at, String what) {
        if (v instanceof Code c) return c.e();
        Clo f = (Clo) v;
        throw stop(at, what + " is " + about(f) + ", not a number: it still needs " + (f.params().size() == 1 ? "its argument " : "its arguments ")
                + String.join(", ", f.params().stream().map(Token::text).toList()));
    }

    private static final String WHY = "a lambda is expanded when the program is compiled, "
            + "so it may call itself only when its stopping test is known then (numbers, consts, PI)";

    private static String about(Clo f) { return f.name().equals("λ") ? "a lambda" : "the lambda '" + f.name() + "'"; }


    // ---- beta reduction ----
    private Val norm(Ast.Expr e, Scope s) {
        if (++work > WORK) throw stop(e.at(), "the lambdas take too long to expand (over " + WORK + " steps); "
                + "a lambda is copied in at every call, so calls inside calls multiply");
        if (e instanceof Ast.Num || e instanceof Ast.UInt || e instanceof Ast.Str || e instanceof Ast.Bool) return new Code(e);
        if (e instanceof Ast.Var v) {
            Val b = s.lookup(v.name());
            return b != null ? named(b, v.name()) : new Code(v);
        }
        if (e instanceof Ast.Fn f) return new Clo("λ", f.params(), f.body(), s);
        if (e instanceof Ast.Apply a) return apply(norm(a.fn(), s), args(a.args(), s), a.at());
        if (e instanceof Ast.Call c) {
            Val f = s.lookup(c.name());
            if (f instanceof Clo) return apply(named(f, c.name()), args(c.args(), s), c.at());
            if (f instanceof Code k && k.param())
                throw stop(c.at(), "'" + c.name() + "' was given a number, not a lambda, so it cannot be called");
            List<Ast.Expr> as = new ArrayList<>();
            for (Ast.Expr a : c.args()) as.add(arg(norm(a, s), a, c.name()));
            return made(new Ast.Call(c.at(), c.name(), as));
        }
        if (e instanceof Ast.NodeCall c) {
            List<Ast.Expr> as = new ArrayList<>();
            for (Ast.Expr a : c.args()) as.add(arg(norm(a, s), a, c.name()));
            return made(new Ast.NodeCall(c.at(), c.name(), c.argNames(), as));
        }
        if (e instanceof Ast.Obj o) return made(new Ast.Obj(o.at(), o.type(), o.names(), nums(o.args(), s)));
        if (e instanceof Ast.With w) return made(new Ast.With(w.at(), num(w.base(), s), w.names(), nums(w.args(), s)));
        if (e instanceof Ast.Unary u) return made(new Ast.Unary(u.at(), u.op(), num(u.arg(), s)));
        if (e instanceof Ast.Binary b) return made(new Ast.Binary(b.at(), b.op(), num(b.left(), s), num(b.right(), s)));
        if (e instanceof Ast.Cond c) {
            Ast.Expr test = num(c.test(), s);
            Double k = known(test);
            if (k != null) return norm(k != 0 ? c.yes() : c.no(), s);   // only the branch taken is expanded
            Val yes = norm(c.yes(), s), no = norm(c.no(), s);
            if (yes instanceof Clo || no instanceof Clo)
                throw stop(c.at(), "to choose between lambdas, the test must be known when the program is compiled (numbers, consts, PI)");
            return made(new Ast.Cond(c.at(), test, ((Code) yes).e(), ((Code) no).e()));
        }
        if (e instanceof Ast.Member m) return made(new Ast.Member(m.at(), num(m.base(), s), m.port()));
        if (e instanceof Ast.Index i) return made(new Ast.Index(i.at(), num(i.base(), s), num(i.index(), s)));
        if (e instanceof Ast.ArrayLit a) {
            List<Ast.Expr> items = new ArrayList<>();
            for (Ast.Expr x : a.items()) items.add(num(x, s));
            return made(new Ast.ArrayLit(a.at(), items));
        }
        if (e instanceof Ast.Comp c) {
            Scope in = new Bind(Map.of(c.var().text(), code(c.var())), s);
            return made(new Ast.Comp(c.at(), num(c.body(), in), c.var(), num(c.lo(), s), num(c.hi(), s)));
        }
        throw new IllegalStateException(e.getClass().getName());
    }

    /** New code, as long as it is not too big. */
    private Code made(Ast.Expr e) {
        long n = size(e);
        if (n > SIZE) throw stop(e.at(), "the lambdas expand into too much code (over " + SIZE + " pieces in one expression); "
                + "a lambda is copied in at every call, so calls inside calls multiply");
        return new Code(e);
    }

    private long size(Ast.Expr e) {
        Long k = sizes.get(e);
        if (k != null) return k;
        long n = 1;
        if (e instanceof Ast.Call c) for (Ast.Expr a : c.args()) n += size(a);
        else if (e instanceof Ast.NodeCall c) for (Ast.Expr a : c.args()) n += size(a);
        else if (e instanceof Ast.Obj o) for (Ast.Expr a : o.args()) n += size(a);
        else if (e instanceof Ast.With w) { n += size(w.base()); for (Ast.Expr a : w.args()) n += size(a); }
        else if (e instanceof Ast.Unary u) n += size(u.arg());
        else if (e instanceof Ast.Binary b) n += size(b.left()) + size(b.right());
        else if (e instanceof Ast.Cond c) n += size(c.test()) + size(c.yes()) + size(c.no());
        else if (e instanceof Ast.Member m) n += size(m.base());
        else if (e instanceof Ast.Index i) n += size(i.base()) + size(i.index());
        else if (e instanceof Ast.ArrayLit a) for (Ast.Expr x : a.items()) n += size(x);
        else if (e instanceof Ast.Comp c) n += size(c.body()) + size(c.lo()) + size(c.hi());
        n = Math.min(n, Long.MAX_VALUE / 4);
        sizes.put(e, n);
        return n;
    }

    private Ast.Expr num(Ast.Expr e, Scope s) { return need(norm(e, s), e.at(), "this"); }

    private List<Ast.Expr> nums(List<Ast.Expr> es, Scope s) {
        List<Ast.Expr> out = new ArrayList<>();
        for (Ast.Expr e : es) out.add(num(e, s));
        return out;
    }

    /** An argument of a func, node or built-in, which takes numbers only. */
    private Ast.Expr arg(Val v, Ast.Expr at, String callee) {
        if (v instanceof Code c) return c.e();
        throw stop(at.at(), "'" + callee + "' takes numbers, but this is " + about((Clo) v)
                + "; only a lambda can take a lambda");
    }

    private List<Val> args(List<Ast.Expr> as, Scope s) {
        List<Val> out = new ArrayList<>();
        for (Ast.Expr a : as) out.add(norm(a, s));
        return out;
    }

    /** A lambda bound to a parameter or let is called by that name in messages. */
    private static Val named(Val f, String name) {
        return f instanceof Clo c && c.name().equals("λ") ? new Clo(name, c.params(), c.body(), c.env()) : f;
    }

    private Val apply(Val f, List<Val> args, Token at) {
        if (args.isEmpty()) return f;
        if (!(f instanceof Clo c)) throw stop(at, "this is a number, not a lambda, so it cannot be called");
        int n = Math.min(c.params().size(), args.size());
        Map<String, Val> bound = new HashMap<>();
        for (int i = 0; i < n; i++) {
            Val a = args.get(i);
            bound.put(c.params().get(i).text(), a instanceof Code k ? new Code(k.e(), true) : a);
        }
        Scope env = new Bind(bound, c.env());
        Val r;
        if (n < c.params().size()) {
            r = new Clo(c.name(), c.params().subList(n, c.params().size()), c.body(), env);   // partly applied
        } else {
            if (++depth > DEPTH)
                throw stop(at, about(c) + " calls itself too deeply (more than " + DEPTH + " levels); " + WHY);
            last = c;
            lastAt = at;
            try { r = norm(c.body(), env); }
            finally { depth--; }
        }
        if (r instanceof Code && n < args.size())
            throw stop(at, about(c) + " takes " + n + (n == 1 ? " argument" : " arguments") + " but is given " + args.size());
        return apply(r, args.subList(n, args.size()), at);
    }

    // ---- what is known while compiling ----
    /** The value of e if it uses only numbers, consts, PI and built-ins; otherwise null. */
    private Double known(Ast.Expr e) {
        if (e instanceof Ast.Num n) return n.value();
        if (e instanceof Ast.Bool b) return b.value() ? 1.0 : 0.0;
        if (e instanceof Ast.Var v) return v.name().equals("PI") ? (Double) Math.PI : consts.get(v.name());
        if (e instanceof Ast.Unary u) {
            Double a = known(u.arg());
            return a == null ? null : u.op().equals("-") ? -a : a == 0 ? 1.0 : 0.0;
        }
        if (e instanceof Ast.Cond c) {
            Double t = known(c.test());
            return t == null ? null : known(t != 0 ? c.yes() : c.no());
        }
        if (e instanceof Ast.Call c && Builtins.has(c.name()) && Builtins.ALL.get(c.name()).apply() != null
                && Builtins.ALL.get(c.name()).arity() == c.args().size()) {
            double[] as = new double[c.args().size()];
            for (int i = 0; i < as.length; i++) { Double a = known(c.args().get(i)); if (a == null) return null; as[i] = a; }
            return Builtins.ALL.get(c.name()).apply().applyAsDouble(as);
        }
        if (!(e instanceof Ast.Binary b)) return null;
        Double l = known(b.left()), r = known(b.right());
        if (l == null || r == null) return null;
        return switch (b.op()) {
            case "+" -> l + r;
            case "-" -> l - r;
            case "*" -> l * r;
            case "/" -> l / r;
            case "%" -> l % r;
            case "^" -> Math.pow(l, r);
            case "<" -> bool(l < r);
            case "<=" -> bool(l <= r);
            case ">" -> bool(l > r);
            case ">=" -> bool(l >= r);
            case "==" -> bool(l.doubleValue() == r.doubleValue());
            case "!=" -> bool(l.doubleValue() != r.doubleValue());
            case "&&" -> bool(l != 0 && r != 0);
            case "||" -> bool(l != 0 || r != 0);
            default -> null;
        };
    }

    private static double bool(boolean b) { return b ? 1 : 0; }

    // ---- small helpers ----
    private static Code code(Token name) { return new Code(new Ast.Var(name, name.text())); }

    private static Map<String, Val> codes(List<Token> names) {
        Map<String, Val> m = new HashMap<>();
        for (Token t : names) m.put(t.text(), code(t));
        return m;
    }

    private void error(Token at, String msg) { diags.add(Diag.error(at, msg)); }

    private Stop stop(Token at, String msg) { error(at, msg); return new Stop(); }

    /** True when some expression holds a lambda or calls the result of a call. */
    private static boolean uses(Ast ast) {
        for (Ast.NetDecl d : ast.nets) {
            for (Ast.Let l : d.lets) if (has(l.value())) return true;
            for (Ast.Let l : d.results) if (has(l.value())) return true;
        }
        for (Ast.NodeDecl d : ast.nodes) for (Ast.Output o : d.outputs) if (o.lambda != null && has(o.lambda.body())) return true;
        for (Ast.Func f : ast.funcs) if (has(f.lambda().body())) return true;
        for (Ast.Let c : ast.consts) if (has(c.value())) return true;
        return false;
    }

    static boolean has(Ast.Expr e) {
        if (e instanceof Ast.Fn || e instanceof Ast.Apply) return true;
        if (e instanceof Ast.Call c) return c.args().stream().anyMatch(Lambdas::has);
        if (e instanceof Ast.NodeCall c) return c.args().stream().anyMatch(Lambdas::has);
        if (e instanceof Ast.Obj o) return o.args().stream().anyMatch(Lambdas::has);
        if (e instanceof Ast.With w) return has(w.base()) || w.args().stream().anyMatch(Lambdas::has);
        if (e instanceof Ast.Unary u) return has(u.arg());
        if (e instanceof Ast.Binary b) return has(b.left()) || has(b.right());
        if (e instanceof Ast.Cond c) return has(c.test()) || has(c.yes()) || has(c.no());
        if (e instanceof Ast.Member m) return has(m.base());
        if (e instanceof Ast.Index i) return has(i.base()) || has(i.index());
        if (e instanceof Ast.ArrayLit a) return a.items().stream().anyMatch(Lambdas::has);
        if (e instanceof Ast.Comp c) return has(c.body()) || has(c.lo()) || has(c.hi());
        return false;
    }
}
