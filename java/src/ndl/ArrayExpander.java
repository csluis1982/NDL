package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Removes arrays before the net is built. An array is only a row of numbered names:
 * "x: Num[3]" becomes the inputs x[0], x[1] and x[2], and "let h = [... for i in 0..3]"
 * becomes three lets. Sizes, indexes and ranges must be known before the program runs.
 * An index that is only known while running picks its element with a ?: chain.
 */
final class ArrayExpander {
    /** A value while expanding: one expression, or an array of values. */
    sealed interface Val permits One, Many {}
    record One(Ast.Expr e) implements Val {}
    record Many(List<Val> items) implements Val {}

    /** The array sizes of the inputs and outputs of a node or net. */
    private record Sig(Map<String, int[]> ins, Map<String, int[]> outs) {}

    private static final class Stop extends RuntimeException {
        Stop() { super(null, null, false, false); }
    }

    static final Set<String> REDUCERS = Set.of("sum", "prod", "len", "dot", "min", "max");
    private static final int LIMIT = 100_000;

    private final Ast ast;
    private List<Diag> diags;
    private final Map<String, Double> consts = new HashMap<>();
    /** const NAME = "text"; */
    private final Map<String, Ast.Expr> literals = new HashMap<>();
    private final Map<String, Sig> sigs = new HashMap<>();
    private final Map<String, List<int[]>> funcs = new HashMap<>();
    /** In the net being expanded: a let or net input that holds a node or net -> what it is. */
    private final Map<String, Sig> instOf = new HashMap<>();
    /** While working out the sizes of lets, indexing one number gives that number. */
    private boolean guessing;
    private Map<String, Val> scope = new HashMap<>();

    private ArrayExpander(Ast ast, List<Diag> diags) { this.ast = ast; this.diags = diags; }

    static void expand(Ast ast, List<Diag> diags) { new ArrayExpander(ast, diags).run(); }

    private Stop error(Token at, String m) { diags.add(Diag.error(at, m)); return new Stop(); }

    private static Token tok(Token at, String text) {
        return new Token(Token.Kind.IDENT, text, at.line(), at.col(), at.start(), at.end());
    }

    // ---- declarations ----
    private void run() {
        for (Ast.Let c : ast.consts) {
            try {
                if (consts.containsKey(c.name().text()) || literals.containsKey(c.name().text())) throw error(c.name(), "const '" + c.name().text() + "' is defined twice");
                Ast.Expr e = one(ex(c.value()), c.value().at());
                if (e instanceof Ast.Str || e instanceof Ast.UInt) { literals.put(c.name().text(), e); continue; }
                Double v = fold(e);
                if (v == null) throw error(c.value().at(), "a const must be a number, a UInt such as 17u, true, false or \"text\", known before the program runs");
                consts.put(c.name().text(), v);
            } catch (Stop s) { /* reported */ }
        }
        try {
            for (Ast.NodeDecl d : ast.nodes) {
                Map<String, int[]> ins = new HashMap<>(), outs = new HashMap<>();
                for (Ast.Input i : d.inputs) ins.put(i.name().text(), sizes(i.dims()));
                for (Ast.Output o : d.outputs) outs.put(o.name.text(), sizes(o.dims));
                sigs.putIfAbsent(d.name.text(), new Sig(ins, outs));
            }
            for (Ast.NetDecl d : ast.nets) {
                Map<String, int[]> ins = new HashMap<>(), outs = new HashMap<>();
                for (Ast.Input i : d.inputs) if (!d.netInputs.containsKey(i.name().text())) ins.put(i.name().text(), sizes(i.dims()));
                for (Token o : d.outputs) outs.put(o.text(), sizes(d.outputDims.getOrDefault(o.text(), List.of())));
                Sig s = new Sig(ins, outs);
                sigs.putIfAbsent(d.name.text(), s);
                if (d.label != null) sigs.putIfAbsent(d.label.text(), s);
            }
            for (Ast.Func f : ast.funcs) {
                if (f.inputs() == null) continue;
                List<int[]> ps = new ArrayList<>();
                for (Ast.Input i : f.inputs()) ps.add(sizes(i.dims()));
                funcs.putIfAbsent(f.name().text(), ps);
            }
        } catch (Stop s) { return; }

        for (Ast.NodeDecl d : ast.nodes) node(d);
        for (int k = 0; k < ast.funcs.size(); k++) {
            Ast.Func f = ast.funcs.get(k);
            if (f.inputs() != null) ast.funcs.set(k, func(f));
        }
        for (Ast.NetDecl d : ast.nets) net(d);
    }

    /** Num[2][3] -> {2, 3} */
    private int[] sizes(List<Ast.Expr> dims) {
        int[] s = new int[dims.size()];
        for (int i = 0; i < s.length; i++) s[i] = whole(ex(dims.get(i)), dims.get(i).at(), "an array size");
        for (int x : s) if (x < 0) throw error(dims.get(0).at(), "an array size cannot be below 0");
        long all = 1;
        for (int x : s) all *= x;
        if (all > LIMIT) throw error(dims.get(0).at(), "an array has more than " + LIMIT + " elements");
        return s;
    }

    /** The names of every element, in order: [0][0], [0][1], ... */
    private static List<String> suffixes(int[] dims) {
        List<String> xs = new ArrayList<>(List.of(""));
        for (int d : dims) {
            List<String> next = new ArrayList<>();
            for (String x : xs) for (int i = 0; i < d; i++) next.add(x + "[" + i + "]");
            xs = next;
        }
        return xs;
    }

    /** The value of a name that is an array: x[0], x[1], ... as variables. */
    private static Val grid(Token at, String name, int[] dims, int from) {
        if (from == dims.length) return new One(new Ast.Var(tok(at, name), name));
        List<Val> items = new ArrayList<>();
        for (int i = 0; i < dims[from]; i++) items.add(grid(at, name + "[" + i + "]", dims, from + 1));
        return new Many(items);
    }

    private List<Ast.Input> inputs(List<Ast.Input> ins, Set<String> nets) {
        List<Ast.Input> out = new ArrayList<>();
        for (Ast.Input i : ins) {
            String name = i.name().text();
            if (nets.contains(name)) { out.add(i); scope.put(name, new One(new Ast.Var(i.name(), name))); continue; }
            int[] d = sizes(i.dims());
            for (String s : suffixes(d)) out.add(i.named(tok(i.name(), name + s)));
            scope.put(name, grid(i.name(), name, d, 0));
        }
        return out;
    }

    private void node(Ast.NodeDecl d) {
        scope = new HashMap<>();
        try {
            List<Ast.Input> ins = inputs(d.inputs, Set.of());
            List<Ast.Output> outs = new ArrayList<>();
            for (Ast.Output o : d.outputs) {
                int[] dims = sizes(o.dims);
                if (o.lambda == null) { outs.add(o); continue; }
                Val v = ex(o.lambda.body());
                List<Ast.Expr> leaves = fit(v, dims, o.name, o.lambda.body().at());
                List<String> names = suffixes(dims);
                for (int k = 0; k < leaves.size(); k++) {
                    Ast.Output x = new Ast.Output(tok(o.name, o.name.text() + names.get(k)));
                    x.lambda = new Ast.Lambda(null, leaves.get(k));
                    x.type = o.type;
                    outs.add(x);
                }
            }
            d.inputs.clear(); d.inputs.addAll(ins);
            d.outputs.clear(); d.outputs.addAll(outs);
        } catch (Stop s) { /* reported */ }
    }

    private Ast.Func func(Ast.Func f) {
        scope = new HashMap<>();
        try {
            List<Ast.Input> ins = inputs(f.inputs(), Set.of());
            List<Token> ps = ins.stream().map(Ast.Input::name).toList();
            return new Ast.Func(f.name(), new Ast.Lambda(ps, one(ex(f.lambda().body()), f.lambda().body().at())), ins, f.result());
        } catch (Stop s) { return f; }
    }

    /** The elements of v in order, after checking that v has the size the name was given. */
    private List<Ast.Expr> fit(Val v, int[] dims, Token name, Token at) {
        int[] got = shape(v);
        if (!java.util.Arrays.equals(got, dims))
            throw error(at, "'" + name.text() + "' is " + describe(dims) + " but gets " + describe(got));
        List<Ast.Expr> xs = new ArrayList<>();
        leaves(v, xs);
        return xs;
    }

    private static String describe(int[] dims) {
        if (dims.length == 0) return "one number";
        StringBuilder s = new StringBuilder("an array");
        for (int d : dims) s.append('[').append(d).append(']');
        return s.toString();
    }

    private void net(Ast.NetDecl d) {
        scope = new HashMap<>();
        instOf.clear();
        try {
            for (var e : d.netInputs.entrySet()) {
                Sig s = sigs.get(e.getValue().text());
                if (s != null) instOf.put(e.getKey(), s);
            }
            List<Ast.Input> ins = inputs(d.inputs, d.netInputs.keySet());
            for (Ast.Let l : d.lets) {
                Sig s = instance(l.value());
                if (s != null) instOf.put(l.name().text(), s);
            }
            Map<String, Token> letTypes = new HashMap<>();
            Map<String, int[]> shapes = letShapes(d);
            if (shapes == null) return;
            bindLets(d, shapes);
            List<Ast.Let> lets = new ArrayList<>();
            for (Ast.Let l : d.lets) {
                try {
                    int[] dims = shapes.get(l.name().text());
                    List<Ast.Expr> leaves = fit(ex(l.value()), dims, l.name(), l.value().at());
                    List<String> names = suffixes(dims);
                    lets.addAll(earlier(l.name(), names, leaves));
                    Token ty = d.letTypes.get(l.name().text());
                    for (int k = 0; k < leaves.size(); k++) {
                        lets.add(new Ast.Let(tok(l.name(), l.name().text() + names.get(k)), leaves.get(k)));
                        if (ty != null) letTypes.put(l.name().text() + names.get(k), ty);
                    }
                } catch (Stop s) { /* reported */ }
            }
            List<Ast.Let> results = new ArrayList<>();
            for (Ast.Let r : d.results) {
                try {
                    List<Ast.Expr> dimExprs = d.outputDims.get(r.name().text());
                    int[] dims = dimExprs == null ? new int[0] : sizes(dimExprs);
                    List<Ast.Expr> leaves = fit(ex(r.value()), dims, r.name(), r.value().at());
                    List<String> names = suffixes(dims);
                    for (int k = 0; k < leaves.size(); k++)
                        results.add(new Ast.Let(tok(r.name(), r.name().text() + names.get(k)), leaves.get(k)));
                } catch (Stop s) { /* reported */ }
            }
            List<Token> outs = new ArrayList<>();
            Map<String, Token> outTypes = new HashMap<>();
            for (Token o : d.outputs) {
                List<Ast.Expr> dimExprs = d.outputDims.get(o.text());
                for (String s : suffixes(dimExprs == null ? new int[0] : sizes(dimExprs))) {
                    outs.add(tok(o, o.text() + s));
                    if (d.outputTypes.containsKey(o.text())) outTypes.put(o.text() + s, d.outputTypes.get(o.text()));
                }
            }
            d.outputTypes.clear(); d.outputTypes.putAll(outTypes);
            d.letTypes.clear(); d.letTypes.putAll(letTypes);
            d.inputs.clear(); d.inputs.addAll(ins);
            d.lets.clear(); d.lets.addAll(lets);
            d.results.clear(); d.results.addAll(results);
            d.outputs.clear(); d.outputs.addAll(outs);
            d.outputDims.clear();
        } catch (Stop s) { /* reported */ }
    }

    /**
     * The elements of an array let are lines in order, so an element that reads an earlier
     * element of the same let would get this step's value. A let that uses its own name reads
     * the step before, so such reads go through a hidden "before" let placed above the array.
     * Returns those lets and changes the leaves to use them.
     */
    private List<Ast.Let> earlier(Token name, List<String> suffixes, List<Ast.Expr> leaves) {
        Map<String, Integer> index = new HashMap<>();
        for (int k = 0; k < suffixes.size(); k++) index.put(name.text() + suffixes.get(k), k);
        java.util.TreeSet<Integer> needed = new java.util.TreeSet<>();
        for (int k = 0; k < leaves.size(); k++) {
            int self = k;
            leaves.set(k, rename(leaves.get(k), v -> {
                Integer j = index.get(v);
                if (j == null || j >= self) return null;
                needed.add(j);
                return v + BEFORE;
            }));
        }
        List<Ast.Let> out = new ArrayList<>();
        for (int j : needed) {
            String v = name.text() + suffixes.get(j);
            out.add(new Ast.Let(tok(name, v + BEFORE), new Ast.Var(tok(name, v), v)));
            ast.delays.add(v + BEFORE);
        }
        return out;
    }

    static final String BEFORE = " before";

    /** Renames variables; f gives the new name or null to keep it. */
    private static Ast.Expr rename(Ast.Expr e, Function<String, String> f) {
        if (e instanceof Ast.Var v) {
            String n = f.apply(v.name());
            return n == null ? e : new Ast.Var(tok(v.at(), n), n);
        }
        if (e instanceof Ast.Call c) return new Ast.Call(c.at(), c.name(), c.args().stream().map(a -> rename(a, f)).toList());
        if (e instanceof Ast.NodeCall c) return new Ast.NodeCall(c.at(), c.name(), c.argNames(), c.args().stream().map(a -> rename(a, f)).toList());
        if (e instanceof Ast.Unary u) return new Ast.Unary(u.at(), u.op(), rename(u.arg(), f));
        if (e instanceof Ast.Binary b) return new Ast.Binary(b.at(), b.op(), rename(b.left(), f), rename(b.right(), f));
        if (e instanceof Ast.Cond c) return new Ast.Cond(c.at(), rename(c.test(), f), rename(c.yes(), f), rename(c.no(), f));
        return e;
    }

    /** The node or net a let makes, looking inside [ ... ]. */
    private Sig instance(Ast.Expr e) {
        if (e instanceof Ast.NodeCall c) return sigs.get(c.name());
        if (e instanceof Ast.Call c && c.args().isEmpty()) return sigs.get(c.name());
        if (e instanceof Ast.Comp c) return instance(c.body());
        if (e instanceof Ast.ArrayLit a && !a.items().isEmpty()) return instance(a.items().get(0));
        return null;
    }

    private void bindLets(Ast.NetDecl d, Map<String, int[]> shapes) {
        for (Ast.Let l : d.lets) scope.put(l.name().text(), grid(l.name(), l.name().text(), shapes.get(l.name().text()), 0));
    }

    /**
     * The size of every let. A let may use itself or a later one, so start by taking each
     * as one number and repeat until nothing changes.
     */
    private Map<String, int[]> letShapes(Ast.NetDecl d) {
        Map<String, int[]> shapes = new HashMap<>();
        for (Ast.Let l : d.lets) {
            try {
                shapes.put(l.name().text(), l.dims() == null ? new int[0] : sizes(l.dims()));
            } catch (Stop s) { return null; }
        }
        List<Diag> real = diags;
        diags = new ArrayList<>();
        guessing = true;
        Ast.Let moving = null;
        try {
            for (int round = 0; round <= d.lets.size() + 2; round++) {
                moving = null;
                bindLets(d, shapes);
                for (Ast.Let l : d.lets) {
                    if (l.dims() != null) continue;
                    try {
                        int[] s = shape(ex(l.value()));
                        if (!java.util.Arrays.equals(s, shapes.get(l.name().text()))) {
                            shapes.put(l.name().text(), s);
                            moving = l;
                        }
                    } catch (Stop s) { /* the real pass reports it */ }
                }
                if (moving == null) break;
            }
        } finally {
            guessing = false;
            diags = real;
        }
        if (moving != null) {
            error(moving.name(), "cannot work out the size of '" + moving.name().text() + "'; give it one, as in let "
                    + moving.name().text() + ": Num[3] = ...");
            return null;
        }
        return shapes;
    }

    // ---- values ----
    private static int[] shape(Val v) {
        List<Integer> s = new ArrayList<>();
        while (v instanceof Many m) {
            s.add(m.items().size());
            if (m.items().isEmpty()) break;
            v = m.items().get(0);
        }
        return s.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void leaves(Val v, List<Ast.Expr> out) {
        if (v instanceof One o) out.add(o.e());
        else for (Val x : ((Many) v).items()) leaves(x, out);
    }

    /** v must be one number. */
    private Ast.Expr one(Val v, Token at) {
        if (v instanceof One o) return o.e();
        throw error(at, "this is " + describe(shape(v)) + " where one number is needed; pick one with [i]");
    }

    /** Applies f element by element. Arrays must have the same size; one number goes with every element. */
    private Val map(Token at, List<Val> args, Function<List<Ast.Expr>, Ast.Expr> f) {
        int n = -1;
        for (Val a : args) {
            if (!(a instanceof Many m)) continue;
            if (n >= 0 && m.items().size() != n) throw error(at, "arrays of " + n + " and " + m.items().size() + " elements cannot be combined");
            n = m.items().size();
        }
        if (n < 0) return new One(f.apply(args.stream().map(a -> ((One) a).e()).toList()));
        List<Val> items = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int k = i;
            items.add(map(at, args.stream().map(a -> a instanceof Many m ? m.items().get(k) : a).toList(), f));
        }
        return new Many(items);
    }

    private Val ex(Ast.Expr e) {
        if (e instanceof Ast.Num || e instanceof Ast.UInt) return new One(e);
        if (e instanceof Ast.Var v) {
            Val b = scope.get(v.name());
            if (b != null) return b;
            Double c = consts.get(v.name());
            Ast.Expr k = c != null ? null : literals.get(v.name());
            if (k != null) return new One(k instanceof Ast.Str s ? new Ast.Str(v.at(), s.value()) : new Ast.UInt(v.at(), ((Ast.UInt) k).bits()));
            return new One(c != null ? new Ast.Num(v.at(), c) : e);
        }
        if (e instanceof Ast.ArrayLit a) {
            List<Val> items = new ArrayList<>();
            for (Ast.Expr x : a.items()) items.add(ex(x));
            for (Val x : items)
                if (!java.util.Arrays.equals(shape(x), shape(items.get(0))))
                    throw error(a.at(), "the elements of an array must all have the same size");
            return new Many(items);
        }
        if (e instanceof Ast.Comp c) {
            int lo = whole(ex(c.lo()), c.lo().at(), "the start of a range");
            int hi = whole(ex(c.hi()), c.hi().at(), "the end of a range");
            if (hi < lo) throw error(c.hi().at(), "the range " + lo + ".." + hi + " goes backwards");
            if ((long) hi - lo > LIMIT) throw error(c.at(), "a range has more than " + LIMIT + " elements");
            String name = c.var().text();
            Val saved = scope.get(name);
            List<Val> items = new ArrayList<>();
            try {
                for (int i = lo; i < hi; i++) {
                    scope.put(name, new One(new Ast.Num(c.var(), i)));
                    items.add(ex(c.body()));
                }
            } finally {
                if (saved == null) scope.remove(name); else scope.put(name, saved);
            }
            return new Many(items);
        }
        if (e instanceof Ast.Index x) return index(x);
        if (e instanceof Ast.Member m) return member(m);
        if (e instanceof Ast.NodeCall c) return nodeCall(c);
        if (e instanceof Ast.Call c) return call(c);
        if (e instanceof Ast.Unary u)
            return map(u.at(), List.of(ex(u.arg())), a -> new Ast.Unary(u.at(), u.op(), a.get(0)));
        if (e instanceof Ast.Binary b)
            return map(b.at(), List.of(ex(b.left()), ex(b.right())), a -> new Ast.Binary(b.at(), b.op(), a.get(0), a.get(1)));
        if (e instanceof Ast.Cond c) {
            // A test known before running picks one side, so the other may index outside an array.
            Val test = ex(c.test());
            Double known = test instanceof One o ? fold(o.e()) : null;
            if (known != null) return ex(known != 0 ? c.yes() : c.no());
        }
        if (e instanceof Ast.Cond c)
            return map(c.at(), List.of(ex(c.test()), ex(c.yes()), ex(c.no())), a -> new Ast.Cond(c.at(), a.get(0), a.get(1), a.get(2)));
        return new One(e);
    }

    private Val index(Ast.Index x) {
        Val base = ex(x.base());
        Ast.Expr i = one(ex(x.index()), x.index().at());
        if (base instanceof One) {
            if (guessing) return base;
            throw error(x.at(), "'" + x.base().at().text() + "' is not an array");
        }
        List<Val> items = ((Many) base).items();
        Double k = fold(i);
        if (k != null) {
            if (k != Math.rint(k)) throw error(x.index().at(), "an index must be a whole number, not " + num(k));
            if (k < 0 || k >= items.size()) throw error(x.index().at(), "index " + num(k) + " is outside 0.." + (items.size() - 1));
            return items.get(k.intValue());
        }
        if (makesNode(i)) throw error(x.index().at(), "an index that uses a node or net must be a let first");
        if (items.isEmpty()) throw error(x.at(), "the array is empty");
        return pick(x.at(), i, items);
    }

    /** a[i] with i known only while running: i == 0 ? a[0] : i == 1 ? a[1] : ... */
    private Val pick(Token at, Ast.Expr i, List<Val> items) {
        if (items.get(0) instanceof Many first) {
            List<Val> out = new ArrayList<>();
            for (int j = 0; j < first.items().size(); j++) {
                int k = j;
                out.add(pick(at, i, items.stream().map(v -> ((Many) v).items().get(k)).toList()));
            }
            return new Many(out);
        }
        Ast.Expr chain = new Ast.Num(at, Double.NaN);
        for (int k = items.size() - 1; k >= 0; k--)
            chain = new Ast.Cond(at, new Ast.Binary(at, "==", i, new Ast.Num(at, k)), ((One) items.get(k)).e(), chain);
        return new One(chain);
    }

    private boolean makesNode(Ast.Expr e) {
        if (e instanceof Ast.NodeCall || e instanceof Ast.Member) return true;
        if (e instanceof Ast.Var v) return instOf.containsKey(v.name());
        if (e instanceof Ast.Call c) return sigs.containsKey(c.name()) || c.args().stream().anyMatch(this::makesNode);
        if (e instanceof Ast.Unary u) return makesNode(u.arg());
        if (e instanceof Ast.Binary b) return makesNode(b.left()) || makesNode(b.right());
        if (e instanceof Ast.Cond c) return makesNode(c.test()) || makesNode(c.yes()) || makesNode(c.no());
        return false;
    }

    /** What a node or net expression is, so that its array outputs can be found. */
    private Sig sigOf(Ast.Expr e) {
        if (e instanceof Ast.Var v) return instOf.get(v.name());
        if (e instanceof Ast.Index x) return sigOf(x.base());
        if (e instanceof Ast.NodeCall c) return sigs.get(c.name());
        if (e instanceof Ast.Call c && c.args().isEmpty()) return sigs.get(c.name());
        return null;
    }

    private Val member(Ast.Member m) {
        Val base = ex(m.base());
        Sig s = sigOf(m.base());
        int[] dims = s == null ? null : s.outs().get(m.port().text());
        return memberOf(base, m, dims);
    }

    private Val memberOf(Val base, Ast.Member m, int[] dims) {
        if (base instanceof Many many) {
            List<Val> items = new ArrayList<>();
            for (Val v : many.items()) items.add(memberOf(v, m, dims));
            return new Many(items);
        }
        Ast.Expr b = ((One) base).e();
        if (dims == null || dims.length == 0) return new One(new Ast.Member(m.at(), b, m.port()));
        if (!(b instanceof Ast.Var)) throw error(m.port(), "to read the array output '" + m.port().text() + "', name the node with let first");
        return ports(m, b, m.port().text(), dims, 0);
    }

    private Val ports(Ast.Member m, Ast.Expr base, String name, int[] dims, int from) {
        if (from == dims.length) return new One(new Ast.Member(m.at(), base, tok(m.port(), name)));
        List<Val> items = new ArrayList<>();
        for (int i = 0; i < dims[from]; i++) items.add(ports(m, base, name + "[" + i + "]", dims, from + 1));
        return new Many(items);
    }

    private Val nodeCall(Ast.NodeCall c) {
        Sig s = sigs.get(c.name());
        List<Token> names = new ArrayList<>();
        List<Ast.Expr> args = new ArrayList<>();
        for (int k = 0; k < c.args().size(); k++) {
            Token t = c.argNames().get(k);
            Ast.Expr arg = c.args().get(k);
            int[] dims = s == null ? null : s.ins().get(t.text());
            Val v = ex(arg);
            if (dims == null || dims.length == 0) { names.add(t); args.add(one(v, arg.at())); continue; }
            List<Ast.Expr> leaves = fit(v, dims, t, arg.at());
            List<String> suffix = suffixes(dims);
            for (int j = 0; j < leaves.size(); j++) { names.add(tok(t, t.text() + suffix.get(j))); args.add(leaves.get(j)); }
        }
        return new One(new Ast.NodeCall(c.at(), c.name(), names, args));
    }

    private Val call(Ast.Call c) {
        String f = c.name();
        boolean user = funcs.containsKey(f) || sigs.containsKey(f) || ast.funcs.stream().anyMatch(x -> x.name().text().equals(f));
        if (!user && REDUCERS.contains(f) && (c.args().size() == 1 || f.equals("dot"))) return reduce(c);
        List<int[]> ps = funcs.get(f);
        if (ps != null && ps.stream().anyMatch(d -> d.length > 0)) {
            if (ps.size() != c.args().size())
                throw error(c.at(), "'" + f + "' needs " + ps.size() + " values but gets " + c.args().size());
            List<Ast.Expr> args = new ArrayList<>();
            for (int k = 0; k < ps.size(); k++) {
                Ast.Expr a = c.args().get(k);
                Val v = ex(a);
                if (ps.get(k).length == 0) args.add(one(v, a.at()));
                else args.addAll(fit(v, ps.get(k), tok(c.at(), "value " + (k + 1) + " of " + f), a.at()));
            }
            return new One(new Ast.Call(c.at(), f, args));
        }
        List<Val> vals = c.args().stream().map(this::ex).toList();
        return map(c.at(), vals, a -> new Ast.Call(c.at(), f, a));
    }

    /** sum, prod, min, max of every element; len of the first size; dot of two arrays. */
    private Val reduce(Ast.Call c) {
        String f = c.name();
        if (f.equals("dot")) {
            if (c.args().size() != 2) throw error(c.at(), "dot needs 2 arrays");
            Val a = ex(c.args().get(0)), b = ex(c.args().get(1));
            if (!(a instanceof Many) || !(b instanceof Many) || !java.util.Arrays.equals(shape(a), shape(b)))
                throw error(c.at(), "dot needs 2 arrays of the same size");
            Val prod = map(c.at(), List.of(a, b), x -> new Ast.Binary(c.at(), "*", x.get(0), x.get(1)));
            List<Ast.Expr> xs = new ArrayList<>();
            leaves(prod, xs);
            return new One(fold(c.at(), xs, "sum"));
        }
        Val v = ex(c.args().get(0));
        if (!(v instanceof Many m)) {
            if (f.equals("len")) return new One(new Ast.Call(c.at(), "len", List.of(((One) v).e())));   // a String's length, while running
            if (f.equals("min") || f.equals("max")) throw error(c.at(), "'" + f + "' needs 2 values or one array");
            throw error(c.args().get(0).at(), "'" + f + "' needs an array");
        }
        if (f.equals("len")) return new One(new Ast.Num(c.at(), m.items().size()));
        List<Ast.Expr> xs = new ArrayList<>();
        leaves(v, xs);
        if (xs.isEmpty() && (f.equals("min") || f.equals("max"))) throw error(c.at(), "'" + f + "' of an empty array");
        return new One(fold(c.at(), xs, f));
    }

    /** Joins the values as a balanced tree, so that long arrays do not nest deeply. */
    private static Ast.Expr fold(Token at, List<Ast.Expr> xs, String f) {
        if (xs.isEmpty()) return new Ast.Num(at, f.equals("prod") ? 1 : 0);
        if (xs.size() == 1) return xs.get(0);
        Ast.Expr l = fold(at, xs.subList(0, xs.size() / 2), f), r = fold(at, xs.subList(xs.size() / 2, xs.size()), f);
        return switch (f) {
            case "sum" -> new Ast.Binary(at, "+", l, r);
            case "prod" -> new Ast.Binary(at, "*", l, r);
            default -> new Ast.Call(at, f, List.of(l, r));
        };
    }

    // ---- numbers known before running ----
    private int whole(Val v, Token at, String what) {
        Double d = fold(one(v, at));
        if (d == null) throw error(at, what + " must be known before the program runs");
        if (d != Math.rint(d) || Math.abs(d) > LIMIT) throw error(at, what + " must be a whole number, not " + num(d));
        return d.intValue();
    }

    private static String num(double d) { return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d); }

    /** The value of an expression made only of numbers, or null. */
    private static Double fold(Ast.Expr e) {
        if (e instanceof Ast.Num n) return n.value();
        if (e instanceof Ast.Bool b) return b.value() ? 1.0 : 0.0;
        if (e instanceof Ast.Unary u) {
            Double a = fold(u.arg());
            return a == null ? null : u.op().equals("-") ? -a : a == 0 ? 1.0 : 0.0;
        }
        if (e instanceof Ast.Cond c) {
            Double t = fold(c.test());
            return t == null ? null : fold(t != 0 ? c.yes() : c.no());
        }
        if (e instanceof Ast.Call c) {
            Builtins.Fn f = Builtins.ALL.get(c.name());
            if (f == null || f.apply() == null || f.arity() != c.args().size()) return null;
            double[] a = new double[c.args().size()];
            for (int i = 0; i < a.length; i++) {
                Double x = fold(c.args().get(i));
                if (x == null) return null;
                a[i] = x;
            }
            return f.apply().applyAsDouble(a);
        }
        if (!(e instanceof Ast.Binary b)) return null;
        Double l = fold(b.left()), r = fold(b.right());
        if (l == null || r == null) return null;
        return switch (b.op()) {
            case "+" -> l + r;
            case "-" -> l - r;
            case "*" -> l * r;
            case "/" -> l / r;
            case "%" -> l % r;
            case "^" -> Math.pow(l, r);
            case "<" -> l < r ? 1.0 : 0.0;
            case "<=" -> l <= r ? 1.0 : 0.0;
            case ">" -> l > r ? 1.0 : 0.0;
            case ">=" -> l >= r ? 1.0 : 0.0;
            case "==" -> l.doubleValue() == r ? 1.0 : 0.0;
            case "!=" -> l.doubleValue() != r ? 1.0 : 0.0;
            case "&&" -> l != 0 && r != 0 ? 1.0 : 0.0;
            case "||" -> l != 0 || r != 0 ? 1.0 : 0.0;
            default -> null;
        };
    }
}
