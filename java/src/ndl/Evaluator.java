package ndl;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Turns expressions into small runnable objects. */
final class Evaluator {
    interface Code { double run(double[] env); }

    private static final class Body { Code code; }

    private final Network net;
    private final Map<String, Body> bodies = new HashMap<>();
    /** The strings of the running network. */
    final Strings strings;

    Evaluator(Network net) { this.net = net; strings = new Strings(net.strings); }

    double constant(Ast.Expr e) { return guard(code(e, Map.of()), new double[0]); }

    static double guard(Code c, double[] env) {
        try {
            return c.run(env);
        } catch (StackOverflowError x) {
            throw new SimulationException("a function calls itself without stopping");
        }
    }

    /** Parses a user-typed input: a number or a formula of t. */
    Code input(String text) {
        List<Diag> ds = new java.util.ArrayList<>();
        Ast.Expr e = Parser.parseExpr(text, ds);
        if (e != null) unknown(e, ds);
        if (!ds.isEmpty()) throw new SimulationException("bad value '" + text + "': " + ds.get(0).message());
        return code(e, Map.of("t", 0));
    }

    private void unknown(Ast.Expr e, List<Diag> ds) {
        if (e instanceof Ast.NodeCall || e instanceof Ast.Member) ds.add(Diag.error(e.at(), "nodes cannot be used here"));
        else if (e instanceof Ast.Call c && Builtins.TYPED.contains(c.name())) ds.add(Diag.error(c.at(), "'" + c.name() + "' cannot be used here"));
        else if (e instanceof Ast.Var v && !v.name().equals("t") && !v.name().equals("PI")) {
            Network.Func f = net.funcs.get(v.name());
            if (f == null || !f.params().isEmpty()) ds.add(Diag.error(v.at(), "unknown name '" + v.name() + "'"));
        } else if (e instanceof Ast.Call c) {
            Network.Func f = net.funcs.get(c.name());
            Builtins.Fn b = Builtins.ALL.get(c.name());
            int want = f != null ? f.params().size() : b != null ? b.arity() : -1;
            if (want != c.args().size()) ds.add(Diag.error(c.at(), "cannot call '" + c.name() + "' like this"));
            for (Ast.Expr a : c.args()) unknown(a, ds);
        } else if (e instanceof Ast.Unary u) unknown(u.arg(), ds);
        else if (e instanceof Ast.Binary b) { unknown(b.left(), ds); unknown(b.right(), ds); }
        else if (e instanceof Ast.Cond c) { unknown(c.test(), ds); unknown(c.yes(), ds); unknown(c.no(), ds); }
    }

    private Body body(Network.Func f) {
        Body b = bodies.get(f.name());
        if (b != null) return b;
        bodies.put(f.name(), b = new Body());
        Map<String, Integer> scope = new HashMap<>();
        for (int i = 0; i < f.params().size(); i++) scope.put(f.params().get(i), i);
        b.code = code(f.body(), scope);
        return b;
    }

    Code code(Ast.Expr e, Map<String, Integer> scope) {
        if (e instanceof Ast.Num n) { double v = n.value(); return env -> v; }
        if (e instanceof Ast.UInt n) { double v = UInts.box(n.bits()); return env -> v; }
        if (e instanceof Ast.Bool b) { double v = b.value() ? 1 : 0; return env -> v; }
        if (e instanceof Ast.Var v) {
            Integer slot = scope.get(v.name());
            if (slot != null) { int i = slot; return env -> env[i]; }
            Network.Func f = net.funcs.get(v.name());
            return f != null ? call(f, new Code[0]) : env -> Math.PI;
        }
        if (e instanceof Ast.Call c) {
            Code[] args = c.args().stream().map(a -> code(a, scope)).toArray(Code[]::new);
            Network.Func f = net.funcs.get(c.name());
            if (f != null) return call(f, args);
            if (c.name().startsWith("$")) return typed(c.name(), args);
            var fn = Builtins.ALL.get(c.name()).apply();
            return env -> fn.applyAsDouble(values(args, env));
        }
        if (e instanceof Ast.Unary u) {
            Code a = code(u.arg(), scope);
            return u.op().equals("-") ? env -> -a.run(env) : env -> bool(a.run(env) == 0);
        }
        if (e instanceof Ast.Cond c) {
            Code t = code(c.test(), scope), y = code(c.yes(), scope), n = code(c.no(), scope);
            return env -> t.run(env) != 0 ? y.run(env) : n.run(env);
        }
        Ast.Binary b = (Ast.Binary) e;
        Code l = code(b.left(), scope), r = code(b.right(), scope);
        return switch (b.op()) {
            case "+" -> env -> l.run(env) + r.run(env);
            case "-" -> env -> l.run(env) - r.run(env);
            case "*" -> env -> l.run(env) * r.run(env);
            case "/" -> env -> l.run(env) / r.run(env);
            case "%" -> env -> l.run(env) % r.run(env);
            case "^" -> env -> Math.pow(l.run(env), r.run(env));
            case "<" -> env -> bool(l.run(env) < r.run(env));
            case "<=" -> env -> bool(l.run(env) <= r.run(env));
            case ">" -> env -> bool(l.run(env) > r.run(env));
            case ">=" -> env -> bool(l.run(env) >= r.run(env));
            case "==" -> env -> bool(l.run(env) == r.run(env));
            case "!=" -> env -> bool(l.run(env) != r.run(env));
            case "&&" -> env -> bool(l.run(env) != 0 && r.run(env) != 0);
            case "||" -> env -> bool(l.run(env) != 0 || r.run(env) != 0);
            default -> throw new IllegalStateException(b.op());
        };
    }

    /** The functions on Strings and UInts that Types writes. */
    private Code typed(String name, Code[] a) {
        Strings s = strings;
        return switch (name) {
            case "$cat" -> env -> s.cat(a[0].run(env), a[1].run(env));
            case "$cmp" -> env -> s.cmp(a[0].run(env), a[1].run(env));
            case "$len" -> env -> s.len(a[0].run(env));
            case "$sub" -> env -> s.sub(a[0].run(env), a[1].run(env), a[2].run(env));
            case "$find" -> env -> s.find(a[0].run(env), a[1].run(env));
            case "$str" -> env -> s.str(a[0].run(env));
            case "$strb" -> env -> s.strb(a[0].run(env));
            case "$num" -> env -> s.num(a[0].run(env));
            case "$uadd" -> env -> UInts.add(a[0].run(env), a[1].run(env));
            case "$usub" -> env -> UInts.sub(a[0].run(env), a[1].run(env));
            case "$umul" -> env -> UInts.mul(a[0].run(env), a[1].run(env));
            case "$udiv" -> env -> UInts.div(a[0].run(env), a[1].run(env));
            case "$umod" -> env -> UInts.mod(a[0].run(env), a[1].run(env));
            case "$uand" -> env -> UInts.and(a[0].run(env), a[1].run(env));
            case "$uor" -> env -> UInts.or(a[0].run(env), a[1].run(env));
            case "$uxor" -> env -> UInts.xor(a[0].run(env), a[1].run(env));
            case "$unot" -> env -> UInts.not(a[0].run(env));
            case "$ushl" -> env -> UInts.shl(a[0].run(env), a[1].run(env));
            case "$ushr" -> env -> UInts.shr(a[0].run(env), a[1].run(env));
            case "$ucmp" -> env -> UInts.cmp(a[0].run(env), a[1].run(env));
            case "$unum" -> env -> UInts.toFloat(a[0].run(env));
            case "$uint" -> env -> UInts.of(a[0].run(env));
            case "$ustr" -> env -> s.id(UInts.text(a[0].run(env)));
            default -> throw new IllegalStateException(name);
        };
    }

    private Code call(Network.Func f, Code[] args) {
        Body b = body(f);
        return env -> {
            if (Thread.currentThread().isInterrupted()) throw new SimulationException("stopped");
            return b.code.run(values(args, env));
        };
    }

    private static double[] values(Code[] args, double[] env) {
        double[] v = new double[args.length];
        for (int i = 0; i < v.length; i++) v[i] = args[i].run(env);
        return v;
    }

    private static double bool(boolean b) { return b ? 1 : 0; }
}
