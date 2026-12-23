package ndl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the nets written as operations on other nets, before anything else looks at them:
 *
 *   net Check = compare(A, B);   runs A and B side by side on the same inputs. Its outputs are
 *                                same (1 while every output they share is equal) and, for each
 *                                shared output o, diff_o = A's o minus B's o.
 *   net Both = merge(A, B);      A and B side by side in one net. Inputs with the same name are
 *                                shared; all outputs are kept, as A_o and B_o if both have an o.
 *   net Half = split(N, o, p);   N with only the outputs o and p, and only the lets and inputs
 *                                they need.
 *
 * The result is an ordinary net, written as if by hand: compare and merge use A and B inside it,
 * as in "let x = A(p: p, q: q);", and split is a copy of N with the rest left out.
 */
final class NetOps {
    private final Ast ast;
    private final List<Diag> diags;
    private final Map<String, Ast.NetDecl> byName = new LinkedHashMap<>();
    private final Set<Ast.NetDecl> done = new HashSet<>();

    private NetOps(Ast ast, List<Diag> diags) { this.ast = ast; this.diags = diags; }

    static void expand(Ast ast, List<Diag> diags) {
        if (!ast.netOps.isEmpty()) new NetOps(ast, diags).run();
    }

    private void run() {
        for (Ast.NetDecl d : ast.nets) {
            if (d.label != null) byName.putIfAbsent(d.label.text(), d);
            byName.putIfAbsent(d.name.text(), d);
        }
        for (Ast.NetDecl d : ast.nets) {
            Ast.NetOp op = ast.netOps.get(d);
            if (op == null) { done.add(d); continue; }
            try {
                switch (op.op().text()) {
                    case "compare" -> compare(d, op);
                    case "merge" -> merge(d, op);
                    default -> split(d, op);
                }
            } catch (Mistake m) {
                diags.add(Diag.error(m.at, m.getMessage()));
            }
            done.add(d);
        }
    }

    private static final class Mistake extends RuntimeException {
        final Token at;
        Mistake(Token at, String msg) { super(msg, null, false, false); this.at = at; }
    }

    /** A net named in an operation. It must be defined above, so the file reads top to bottom. */
    private Ast.NetDecl net(Token name, Ast.NetOp op) {
        Ast.NetDecl d = byName.get(name.text());
        if (d == null) throw new Mistake(name, "there is no net called '" + name.text() + "'");
        if (!done.contains(d))
            throw new Mistake(name, "'" + name.text() + "' must be defined above this line to be used in " + op.op().text());
        if (!d.netInputs.isEmpty())
            throw new Mistake(name, "'" + name.text() + "' takes a net as an input ('" + d.netInputs.keySet().iterator().next()
                    + "'), so it cannot be used in " + op.op().text() + "; give it number inputs in a net of its own first");
        return d;
    }

    private List<Ast.NetDecl> two(Ast.NetOp op) {
        if (op.args().size() != 2)
            throw new Mistake(op.op(), op.op().text() + " takes two nets, as in " + op.op().text() + "(A, B)");
        return List.of(net(op.args().get(0), op), net(op.args().get(1), op));
    }

    // ---- compare ----
    private void compare(Ast.NetDecl d, Ast.NetOp op) {
        List<Ast.NetDecl> ab = two(op);
        Ast.NetDecl a = ab.get(0), b = ab.get(1);
        Token at = op.op();
        shareInputs(d, a, b, op);
        String x = free(d, "x"), y = free(d, "y");
        d.lets.add(call(x, a, at));
        d.lets.add(call(y, b, at));

        List<String> shared = new ArrayList<>(), onlyOne = new ArrayList<>();
        for (Token o : a.outputs) {
            if (has(b, o.text())) shared.add(o.text());
            else onlyOne.add(a.name.text() + "." + o.text());
        }
        for (Token o : b.outputs) if (!has(a, o.text())) onlyOne.add(b.name.text() + "." + o.text());
        if (shared.isEmpty())
            throw new Mistake(at, "'" + a.name.text() + "' and '" + b.name.text() + "' have no output with the same name, so there is nothing to compare");
        if (!onlyOne.isEmpty())
            diags.add(Diag.warn(at, "not compared, because the other net has no output of that name: " + String.join(", ", onlyOne)));

        Ast.Expr same = null;
        d.outputs.add(tok(at, "same"));
        List<Ast.Let> diffs = new ArrayList<>();
        for (String o : shared) {
            List<Ast.Expr> da = dims(a, o), db = dims(b, o);
            if (!text(da).equals(text(db)))
                throw new Mistake(at, "output '" + o + "' is " + shape(da) + " in '" + a.name.text() + "' but " + shape(db)
                        + " in '" + b.name.text() + "'");
            Network.Type ta = kind(a, o), tb = kind(b, o);
            if (ta != tb && !(ta.mixes() && tb.mixes()))
                throw new Mistake(at, "output '" + o + "' is " + ta.said + " in '" + a.name.text() + "' but " + tb.said + " in '" + b.name.text() + "'");
            String oa = object(a.outputTypes.get(o)), ob = object(b.outputTypes.get(o));
            if (!java.util.Objects.equals(oa, ob))
                throw new Mistake(at, "output '" + o + "' is " + (oa == null ? ta.said : "a " + oa) + " in '" + a.name.text() + "' but "
                        + (ob == null ? tb.said : "a " + ob) + " in '" + b.name.text() + "'");
            if (oa != null && !oa.startsWith(Types.REF))
                throw new Mistake(at, "compare cannot yet compare objects ('" + o + "' is a " + oa + "); give the nets outputs for its fields");
            Ast.Expr eq = new Ast.Binary(at, "==", member(x, o, at), member(y, o, at));
            if (!da.isEmpty()) eq = new Ast.Call(at, "min", List.of(eq));      // every element equal
            same = same == null ? eq : new Ast.Binary(at, "&&", same, eq);
            String name = "diff_" + o;
            d.outputs.add(tok(at, name));
            if (!da.isEmpty()) d.outputDims.put(name, da);
            Ast.Expr diff = new Ast.Binary(at, "-", member(x, o, at), member(y, o, at));
            if (ta == Network.Type.UINT || oa != null)       // as Floats, so that it can be below 0
                diff = new Ast.Binary(at, "-", new Ast.Call(at, "num", List.of(member(x, o, at))), new Ast.Call(at, "num", List.of(member(y, o, at))));
            if (ta == Network.Type.STR) {      // two texts: nothing when equal, otherwise both
                if (!da.isEmpty()) throw new Mistake(at, "compare cannot yet compare arrays of Strings ('" + o + "')");
                diff = new Ast.Cond(at, eq, new Ast.Str(at, ""),
                        new Ast.Binary(at, "+", new Ast.Binary(at, "+", member(x, o, at), new Ast.Str(at, " / ")), member(y, o, at)));
                d.outputTypes.put(name, a.outputTypes.get(o));
            }
            diffs.add(new Ast.Let(tok(at, name), diff));
        }
        d.outputTypes.put("same", tok(at, "Bool"));
        d.results.add(new Ast.Let(tok(at, "same"), same));
        d.results.addAll(diffs);
    }

    // ---- merge ----
    private void merge(Ast.NetDecl d, Ast.NetOp op) {
        List<Ast.NetDecl> ab = two(op);
        Ast.NetDecl a = ab.get(0), b = ab.get(1);
        Token at = op.op();
        shareInputs(d, a, b, op);
        String x = free(d, "x"), y = free(d, "y");
        d.lets.add(call(x, a, at));
        d.lets.add(call(y, b, at));
        boolean sameNet = a.name.text().equals(b.name.text());
        for (int side = 0; side < 2; side++) {
            Ast.NetDecl n = side == 0 ? a : b, other = side == 0 ? b : a;
            for (Token o : n.outputs) {
                String name = has(other, o.text())
                        ? (sameNet ? (side == 0 ? "x_" : "y_") : n.name.text() + "_") + o.text() : o.text();
                d.outputs.add(tok(at, name));
                if (n.outputTypes.containsKey(o.text())) d.outputTypes.put(name, n.outputTypes.get(o.text()));
                List<Ast.Expr> ds = dims(n, o.text());
                if (!ds.isEmpty()) d.outputDims.put(name, ds);
                d.results.add(new Ast.Let(tok(at, name), member(side == 0 ? x : y, o.text(), at)));
            }
        }
    }

    /** d gets the inputs of a and b; an input both have is one input that feeds both. */
    private void shareInputs(Ast.NetDecl d, Ast.NetDecl a, Ast.NetDecl b, Ast.NetOp op) {
        Map<String, Ast.Input> seen = new LinkedHashMap<>();
        for (Ast.NetDecl n : List.of(a, b))
            for (Ast.Input i : n.inputs) {
                Ast.Input first = seen.get(i.name().text());
                if (first == null) { seen.put(i.name().text(), i); continue; }
                if (!text(first.dims()).equals(text(i.dims())))
                    throw new Mistake(op.op(), "input '" + i.name().text() + "' is " + shape(first.dims()) + " in '" + a.name.text()
                            + "' but " + shape(i.dims()) + " in '" + b.name.text() + "', so they cannot share it");
                String of = object(first.type()), oi = object(i.type());
                if (!java.util.Objects.equals(of, oi))
                    throw new Mistake(op.op(), "input '" + i.name().text() + "' is " + (of == null ? kind(first).said : "a " + of) + " in '" + a.name.text()
                            + "' but " + (oi == null ? kind(i).said : "a " + oi) + " in '" + b.name.text() + "', so they cannot share it");
                if (kind(first) != kind(i))
                    throw new Mistake(op.op(), "input '" + i.name().text() + "' is " + kind(first).said + " in '" + a.name.text()
                            + "' but " + kind(i).said + " in '" + b.name.text() + "', so they cannot share it");
                if (first.hasDefault() && i.hasDefault() && first.initial() != i.initial())
                    diags.add(Diag.warn(op.op(), "input '" + i.name().text() + "' starts at " + num(first.initial()) + " in '"
                            + a.name.text() + "' but at " + num(i.initial()) + " in '" + b.name.text() + "'; both get "
                            + num(first.initial())));
            }
        for (Ast.Input i : seen.values()) d.inputs.add(new Ast.Input(tok(op.name(), i.name().text()), i.initial(), i.hasDefault(), i.dims(), i.type(), i.text(), i.uint()));
    }

    /** let x = A(p: p, q: q); */
    private static Ast.Let call(String let, Ast.NetDecl n, Token at) {
        List<Token> names = new ArrayList<>();
        List<Ast.Expr> args = new ArrayList<>();
        for (Ast.Input i : n.inputs) {
            names.add(tok(at, i.name().text()));
            args.add(new Ast.Var(at, i.name().text()));
        }
        return new Ast.Let(tok(at, let), new Ast.NodeCall(at, n.name.text(), names, args));
    }

    /** A name for a let that no input or output of d uses. */
    private static String free(Ast.NetDecl d, String want) {
        Set<String> taken = new HashSet<>();
        for (Ast.Input i : d.inputs) taken.add(i.name().text());
        for (Ast.Let l : d.lets) taken.add(l.name().text());
        String s = want;
        while (taken.contains(s)) s += "_";
        return s;
    }

    // ---- split ----
    private void split(Ast.NetDecl d, Ast.NetOp op) {
        if (op.args().size() < 2) throw new Mistake(op.op(), "split takes a net and the outputs to keep, as in split(A, out1, out2)");
        Ast.NetDecl n = net(op.args().get(0), op);
        Set<String> keep = new LinkedHashSet<>();
        for (Token o : op.args().subList(1, op.args().size())) {
            if (!has(n, o.text())) throw new Mistake(o, "'" + n.name.text() + "' has no output called '" + o.text() + "'");
            if (!keep.add(o.text())) throw new Mistake(o, "output '" + o.text() + "' is named twice");
        }
        // What the kept outputs need: start from their formulas and follow the names they use.
        Map<String, Ast.Let> lets = new LinkedHashMap<>();
        for (Ast.Let l : n.lets) lets.put(l.name().text(), l);
        Set<String> needed = new HashSet<>();
        List<Ast.Expr> todo = new ArrayList<>();
        for (Ast.Let r : n.results) if (keep.contains(r.name().text())) todo.add(r.value());
        while (!todo.isEmpty()) {
            Set<String> names = new HashSet<>();
            names(todo.remove(todo.size() - 1), names);
            for (String s : names)
                if (needed.add(s) && lets.containsKey(s)) todo.add(lets.get(s).value());
        }
        for (Ast.Input i : n.inputs) if (needed.contains(i.name().text())) d.inputs.add(i);
        for (Ast.Let l : n.lets) if (needed.contains(l.name().text())) d.lets.add(l);
        n.letTypes.forEach((k, v) -> { if (needed.contains(k)) d.letTypes.put(k, v); });
        for (Token o : n.outputs) if (keep.contains(o.text())) {
            d.outputs.add(o);
            if (n.outputTypes.containsKey(o.text())) d.outputTypes.put(o.text(), n.outputTypes.get(o.text()));
            if (n.outputDims.containsKey(o.text())) d.outputDims.put(o.text(), n.outputDims.get(o.text()));
        }
        for (Ast.Let r : n.results) if (keep.contains(r.name().text())) d.results.add(r);
    }

    /** Every name e reads. */
    private static void names(Ast.Expr e, Set<String> out) {
        if (e instanceof Ast.Var v) out.add(v.name());
        else if (e instanceof Ast.Call c) { out.add(c.name()); c.args().forEach(a -> names(a, out)); }
        else if (e instanceof Ast.Unary u) names(u.arg(), out);
        else if (e instanceof Ast.Binary b) { names(b.left(), out); names(b.right(), out); }
        else if (e instanceof Ast.Cond c) { names(c.test(), out); names(c.yes(), out); names(c.no(), out); }
        else if (e instanceof Ast.NodeCall c) c.args().forEach(a -> names(a, out));
        else if (e instanceof Ast.Obj o) o.args().forEach(a -> names(a, out));
        else if (e instanceof Ast.With w) { names(w.base(), out); w.args().forEach(a -> names(a, out)); }
        else if (e instanceof Ast.Member m) names(m.base(), out);
        else if (e instanceof Ast.ArrayLit a) a.items().forEach(i -> names(i, out));
        else if (e instanceof Ast.Comp c) { names(c.body(), out); names(c.lo(), out); names(c.hi(), out); }
        else if (e instanceof Ast.Index i) { names(i.base(), out); names(i.index(), out); }
        else if (e instanceof Ast.Fn f) names(f.body(), out);
        else if (e instanceof Ast.Apply a) { names(a.fn(), out); a.args().forEach(x -> names(x, out)); }
    }

    // ---- small helpers ----
    private Network.Type kind(Ast.NetDecl n, String output) {
        Network.Type t = Types.resolve(ast, n.outputTypes.get(output));
        return t == null ? Network.Type.NUM : t;
    }

    private String object(Token type) { return type == null ? null : Types.object(ast, type.text()); }

    private Network.Type kind(Ast.Input i) {
        Network.Type t = Types.resolve(ast, i.type());
        return t == null ? Network.Type.NUM : t;
    }

    private static boolean has(Ast.NetDecl n, String output) {
        return n.outputs.stream().anyMatch(o -> o.text().equals(output));
    }

    private static List<Ast.Expr> dims(Ast.NetDecl n, String output) { return n.outputDims.getOrDefault(output, List.of()); }

    private static Ast.Expr member(String let, String port, Token at) {
        return new Ast.Member(at, new Ast.Var(at, let), tok(at, port));
    }

    /** A token with new text, placed where at is, so messages point at the operation. */
    private static Token tok(Token at, String text) {
        return new Token(Token.Kind.IDENT, text, at.line(), at.col(), at.start(), at.end());
    }

    /** Array sizes as text, to compare them: [3][N]. */
    private static String text(List<Ast.Expr> dims) {
        StringBuilder s = new StringBuilder();
        for (Ast.Expr e : dims) s.append('[').append(text(e)).append(']');
        return s.toString();
    }

    private static String text(Ast.Expr e) {
        if (e instanceof Ast.Num n) return num(n.value());
        if (e instanceof Ast.UInt n) return Long.toUnsignedString(n.bits()) + "u";
        if (e instanceof Ast.Var v) return v.name();
        if (e instanceof Ast.Unary u) return u.op() + text(u.arg());
        if (e instanceof Ast.Binary b) return "(" + text(b.left()) + b.op() + text(b.right()) + ")";
        return "?" + System.identityHashCode(e);
    }

    private static String shape(List<Ast.Expr> dims) { return dims.isEmpty() ? "one number" : "Num" + text(dims); }

    private static String num(double d) { return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d); }
}
