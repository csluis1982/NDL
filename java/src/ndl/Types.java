package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import ndl.Network.Type;

/**
 * Works out whether each value of a built network is a number, a Bool or a String, checks
 * that they are used in ways that make sense, and rewrites what depends on the type:
 *
 * - "text" becomes the number of that text in the string table, true and false become 1 and 0;
 * - a + b on Strings joins them ($cat), a < b on Strings compares them ($cmp);
 * - str, num, len, sub and find become $str, $strb, $num, $len, $sub and $find.
 *
 * A Bool is 1 or 0 and mixes freely with numbers: in maths it counts as 1 or 0, and a
 * number used as a test is true unless it is 0. A String never mixes with either.
 * Equal strings have the same number, so == and != need no rewriting.
 *
 * Types go round loops (a let that reads its own value of the step before): every value
 * starts unknown and the types are worked out again until nothing changes.
 */
final class Types {
    private final Network net;
    private final Ast ast;
    private final List<Diag> diags;
    private final Map<String, Integer> ids = new HashMap<>();
    /** func name -> the types of its values and of its result. */
    private final Map<String, List<Type>> params = new HashMap<>();
    private final Map<String, Type> results = new HashMap<>();
    /** The type of each slot; null while unknown. */
    private final Type[] slot;
    private boolean strict;

    private Types(Network net, Ast ast, List<Diag> diags) {
        this.net = net;
        this.ast = ast;
        this.diags = diags;
        slot = new Type[net.slots];
        for (int i = 0; i < net.strings.size(); i++) ids.put(net.strings.get(i), i);
    }

    // ---- type names ----
    /** Float, Bool, String, or a name given to one of those with "type"; null if t is null or unknown. */
    static Type resolve(Ast ast, Token t) {
        if (t == null) return null;
        String s = t.text();
        for (int i = 0; i <= ast.aliases.size() && s != null; i++) {
            Type b = basic(s);
            if (b != null) return b;
            String name = s;
            s = ast.aliases.stream().filter(a -> a.name().text().equals(name)).map(a -> a.target().text()).findFirst().orElse(null);
        }
        return null;
    }

    static Type basic(String s) {
        return switch (s) {
            case "Float" -> Type.NUM;
            case "Bool" -> Type.BOOL;
            case "String" -> Type.STR;
            default -> null;
        };
    }

    static boolean isBasic(String s) { return basic(s) != null; }

    // ---- the pass ----
    static void check(Network net, Ast ast, List<Diag> diags) { new Types(net, ast, diags).run(); }

    private void run() {
        for (Ast.Func f : ast.funcs) {
            List<Type> ps = new ArrayList<>();
            if (f.inputs() != null) for (Ast.Input i : f.inputs()) ps.add(or(resolve(ast, i.type())));
            params.put(f.name().text(), ps);
            results.put(f.name().text(), or(resolve(ast, f.result())));
        }

        // Types of slots, going round loops until they settle.
        for (Network.Node n : net.nodes) for (Network.Out o : n.outputs) slot[o.slot] = o.want;
        for (int round = 0; round < 4 * net.slots + 4; round++) {
            boolean changed = false;
            for (Network.Node n : net.nodes)
                for (Network.Out o : n.outputs) {
                    if (o.want != null || o.body == null) continue;
                    Type t = type(o.body, scope(n, o));
                    if (t != null && t != slot[o.slot]) { slot[o.slot] = t; changed = true; }
                }
            if (!changed) break;
        }
        for (int i = 0; i < slot.length; i++) if (slot[i] == null) slot[i] = Type.NUM;

        strict = true;
        for (Network.Func f : List.copyOf(net.funcs.values())) func(f);
        for (Network.Node n : net.nodes) {
            for (Network.In in : n.inputs) input(n, in);
            for (Network.Out o : n.outputs) output(n, o);
        }
        for (int k = 0; k < net.terminals.size(); k++) {
            Network.Terminal t = net.terminals.get(k);
            Type got = slot[t.slot()];
            Type want = t.type() == null ? got : t.type();
            if (got == Type.STR && want != Type.STR || got != Type.STR && want == Type.STR) {
                Token at = net.terminalAt.get(k);
                if (at != null) error(at, "output '" + t.label() + "' is " + want.said + " but gets " + got.said + hint(want));
            }
            net.terminals.set(k, new Network.Terminal(t.label(), t.slot(), want));
        }
    }

    private static Type or(Type t) { return t == null ? Type.NUM : t; }

    private Function<String, Type> scope(Network.Node n, Network.Out o) {
        return name -> {
            Integer k = o.scope == null ? null : o.scope.get(name);
            return k == null || k >= n.inputs.size() ? null : inType(n.inputs.get(k));
        };
    }

    /** What the node sees: its declared type when it has one (a mismatch is reported once, at the wire). */
    private Type inType(Network.In in) {
        if (in.want != null) return in.want;
        return switch (in.source) {
            case WIRE -> in.slot >= 0 ? slot[in.slot] : Type.NUM;
            case TIME, DT -> Type.NUM;
            case CONSTANT, EXTERNAL -> in.type();
        };
    }

    private void func(Network.Func f) {
        List<Type> ps = params.getOrDefault(f.name(), List.of());
        Map<String, Type> types = new HashMap<>();
        for (int i = 0; i < f.params().size(); i++) types.put(f.params().get(i), i < ps.size() ? ps.get(i) : Type.NUM);
        Typed b = typed(f.body(), types::get);
        Type want = results.getOrDefault(f.name(), Type.NUM);
        net.funcs.put(f.name(), new Network.Func(f.name(), f.params(), fit(b, want, "the result of func '" + f.name() + "'", f.body().at())));
    }

    /** A declared input gets the right kind of value; a String default becomes its number. */
    private void input(Network.Node n, Network.In in) {
        if (in.want != Type.STR) return;
        if (in.source == Network.Source.EXTERNAL || in.source == Network.Source.CONSTANT) {
            if (in.text != null) in.value = id(in.text);
            else if (in.source == Network.Source.EXTERNAL) in.value = 0;
            else error(in.at != null ? in.at : where(n), "input '" + in.name + "' is a String but gets a number" + hint(Type.STR));
        } else if (in.source == Network.Source.WIRE && slot[in.slot] != Type.STR && in.at != null) {
            error(in.at, "input '" + in.name + "' is a String but gets " + slot[in.slot].said + hint(Type.STR));
        }
    }

    private void output(Network.Node n, Network.Out o) {
        if (o.body == null) return;
        for (Network.In in : n.inputs)
            if (in.want != null && in.want != Type.STR && in.source == Network.Source.WIRE && slot[in.slot] == Type.STR && in.at != null)
                error(in.at, "input '" + in.name + "' is " + in.want.said + " but gets a String" + hint(in.want));
        Typed b = typed(o.body, scope(n, o));
        Type want = o.want == null ? b.type : o.want;
        String name = o.name.equals("value") ? n.name : n.name + "." + o.name;
        o.body = fit(b, want, "'" + name + "'", o.body.at());
        o.type = want;
    }

    /** b as a value of type want: a number becomes a Bool by != 0; a String never changes kind. */
    private Ast.Expr fit(Typed b, Type want, String what, Token at) {
        if (b.type == want) return b.e;
        if (b.type == Type.STR || want == Type.STR) {
            error(at, what + " is " + want.said + " but gets " + b.type.said + hint(want));
            return b.e;
        }
        return want == Type.BOOL ? new Ast.Binary(at, "!=", b.e, new Ast.Num(at, 0)) : b.e;
    }

    private static String hint(Type want) {
        return want == Type.STR ? "; turn it into text with str(...)" : "; read a number from text with num(...)";
    }

    private static Token where(Network.Node n) { return new Token(Token.Kind.EOF, n.name, 1, 1, 0, 0); }

    private double id(String s) {
        Integer k = ids.get(s);
        if (k == null) { k = net.strings.size(); net.strings.add(s); ids.put(s, k); }
        return k;
    }

    private void error(Token at, String m) { if (strict) diags.add(Diag.error(at, m)); }

    // ---- types of expressions ----
    private record Typed(Ast.Expr e, Type type) {}

    /** The type only, while going round loops: null when it is not known yet. */
    private Type type(Ast.Expr e, Function<String, Type> scope) {
        if (e instanceof Ast.Num) return Type.NUM;
        if (e instanceof Ast.Bool) return Type.BOOL;
        if (e instanceof Ast.Str) return Type.STR;
        if (e instanceof Ast.Var v) {
            Type t = scope.apply(v.name());
            if (t != null) return t;
            return results.containsKey(v.name()) ? results.get(v.name()) : Type.NUM;
        }
        if (e instanceof Ast.Call c) {
            if (results.containsKey(c.name())) return results.get(c.name());
            return switch (c.name()) {
                case "str", "sub" -> Type.STR;
                default -> Type.NUM;
            };
        }
        if (e instanceof Ast.Unary u) return u.op().equals("!") ? Type.BOOL : Type.NUM;
        if (e instanceof Ast.Binary b) {
            if (!b.op().equals("+")) return switch (b.op()) {
                case "-", "*", "/", "%", "^" -> Type.NUM;
                default -> Type.BOOL;
            };
            Type l = type(b.left(), scope), r = type(b.right(), scope);
            if (l == Type.STR || r == Type.STR) return Type.STR;
            return l == null && r == null ? null : Type.NUM;
        }
        if (e instanceof Ast.Cond c) {
            if (outside(c.no())) return type(c.yes(), scope);
            Type y = type(c.yes(), scope), n = type(c.no(), scope);
            if (y == Type.STR || n == Type.STR) return Type.STR;
            if (y == null) return n;
            if (n == null) return y;
            return y == Type.BOOL && n == Type.BOOL ? Type.BOOL : Type.NUM;
        }
        return Type.NUM;
    }

    /** The NaN that a[i] gives when i is outside the array (see ArrayExpander.pick); as a String it reads "". */
    private static boolean outside(Ast.Expr e) { return e instanceof Ast.Num n && Double.isNaN(n.value()); }

    /** The checked and rewritten expression, with its type. */
    private Typed typed(Ast.Expr e, Function<String, Type> scope) {
        if (e instanceof Ast.Num) return new Typed(e, Type.NUM);
        if (e instanceof Ast.Bool b) return new Typed(new Ast.Num(b.at(), b.value() ? 1 : 0), Type.BOOL);
        if (e instanceof Ast.Str s) return new Typed(new Ast.Num(s.at(), id(s.value())), Type.STR);
        if (e instanceof Ast.Var v) {
            Type t = scope.apply(v.name());
            return new Typed(e, t != null ? t : results.getOrDefault(v.name(), Type.NUM));
        }
        if (e instanceof Ast.Call c) return call(c, scope);
        if (e instanceof Ast.Unary u) {
            Typed a = typed(u.arg(), scope);
            if (a.type == Type.STR) error(u.at(), u.op().equals("!")
                    ? "a String is not true or false; compare it, as in s != \"\"" : "a String cannot be made negative");
            return new Typed(new Ast.Unary(u.at(), u.op(), a.e), u.op().equals("!") ? Type.BOOL : Type.NUM);
        }
        if (e instanceof Ast.Binary b) return binary(b, scope);
        if (e instanceof Ast.Cond c) {
            Typed t = typed(c.test(), scope), y = typed(c.yes(), scope), n = typed(c.no(), scope);
            if (t.type == Type.STR) error(c.at(), "the test before ? is a String; compare it, as in s != \"\"");
            if (outside(c.no())) return new Typed(new Ast.Cond(c.at(), t.e, y.e, n.e), y.type);
            if ((y.type == Type.STR) != (n.type == Type.STR))
                error(c.at(), "the two sides of ? : must both be Strings, or neither; here one is " + y.type.said + " and the other " + n.type.said);
            Type r = y.type == Type.STR ? Type.STR : y.type == Type.BOOL && n.type == Type.BOOL ? Type.BOOL : Type.NUM;
            return new Typed(new Ast.Cond(c.at(), t.e, y.e, n.e), r);
        }
        return new Typed(e, Type.NUM);
    }

    private Typed binary(Ast.Binary b, Function<String, Type> scope) {
        Typed l = typed(b.left(), scope), r = typed(b.right(), scope);
        boolean ls = l.type == Type.STR, rs = r.type == Type.STR;
        Token at = b.at();
        switch (b.op()) {
            case "+" -> {
                if (ls && rs) return new Typed(new Ast.Call(at, "$cat", List.of(l.e, r.e)), Type.STR);
                if (ls || rs) error(at, "a String and " + (ls ? r : l).type.said + " cannot be added; turn the number into text with str(...)");
                return new Typed(new Ast.Binary(at, "+", l.e, r.e), Type.NUM);
            }
            case "-", "*", "/", "%", "^" -> {
                if (ls || rs) error(at, "'" + b.op() + "' works on numbers, not on Strings");
                return new Typed(new Ast.Binary(at, b.op(), l.e, r.e), Type.NUM);
            }
            case "&&", "||" -> {
                if (ls || rs) error(at, "a String is not true or false; compare it, as in s != \"\"");
                return new Typed(new Ast.Binary(at, b.op(), l.e, r.e), Type.BOOL);
            }
            default -> {   // == != < <= > >=
                if (ls != rs) error(at, "a String can only be compared with a String, not with " + (ls ? r : l).type.said);
                if (ls && rs && !b.op().equals("==") && !b.op().equals("!="))
                    return new Typed(new Ast.Binary(at, b.op(), new Ast.Call(at, "$cmp", List.of(l.e, r.e)), new Ast.Num(at, 0)), Type.BOOL);
                return new Typed(new Ast.Binary(at, b.op(), l.e, r.e), Type.BOOL);
            }
        }
    }

    private Typed call(Ast.Call c, Function<String, Type> scope) {
        List<Typed> args = new ArrayList<>();
        for (Ast.Expr a : c.args()) args.add(typed(a, scope));
        List<Ast.Expr> es = args.stream().map(Typed::e).toList();
        Token at = c.at();
        String f = c.name();
        if (results.containsKey(f)) {
            List<Type> ps = params.getOrDefault(f, List.of());
            List<Ast.Expr> fixed = new ArrayList<>();
            for (int k = 0; k < args.size(); k++) {
                Type want = k < ps.size() ? ps.get(k) : Type.NUM;
                fixed.add(fit(args.get(k), want, "value " + (k + 1) + " of '" + f + "'", c.args().get(k).at()));
            }
            return new Typed(new Ast.Call(at, f, fixed), results.get(f));
        }
        if (!Builtins.TEXT.contains(f) && !f.startsWith("$")) {
            for (int k = 0; k < args.size(); k++)
                if (args.get(k).type == Type.STR) error(c.args().get(k).at(), "'" + f + "' takes numbers, not a String");
            return new Typed(new Ast.Call(at, f, es), Type.NUM);
        }
        Type a0 = args.isEmpty() ? Type.NUM : args.get(0).type;
        switch (f) {
            case "str" -> {
                if (a0 == Type.STR) return args.get(0);
                return new Typed(new Ast.Call(at, a0 == Type.BOOL ? "$strb" : "$str", es), Type.STR);
            }
            case "num" -> {
                return a0 == Type.STR ? new Typed(new Ast.Call(at, "$num", es), Type.NUM) : new Typed(es.get(0), Type.NUM);
            }
            case "len" -> {
                if (a0 != Type.STR) error(at, "len needs a String or an array, but gets " + a0.said);
                return new Typed(new Ast.Call(at, "$len", es), Type.NUM);
            }
            case "sub" -> {
                need(c, args, Type.STR, Type.NUM, Type.NUM);
                return new Typed(new Ast.Call(at, "$sub", es), Type.STR);
            }
            case "find" -> {
                need(c, args, Type.STR, Type.STR);
                return new Typed(new Ast.Call(at, "$find", es), Type.NUM);
            }
            default -> { return new Typed(new Ast.Call(at, f, es), Type.NUM); }
        }
    }

    /** STR must be a String; NUM may be a number or a Bool. */
    private void need(Ast.Call c, List<Typed> args, Type... want) {
        for (int k = 0; k < want.length && k < args.size(); k++) {
            boolean str = args.get(k).type == Type.STR;
            if (str != (want[k] == Type.STR))
                error(c.args().get(k).at(), "value " + (k + 1) + " of '" + c.name() + "' must be " + (want[k] == Type.STR ? "a String" : "a number")
                        + ", not " + args.get(k).type.said);
        }
    }
}
