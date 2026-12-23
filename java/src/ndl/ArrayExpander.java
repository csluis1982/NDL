package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Removes arrays, objects and references before the net is built. An array is only a row of numbered names:
 * "x: Num[3]" becomes the inputs x[0], x[1] and x[2], and "let h = [... for i in 0..3]"
 * becomes three lets. Sizes, indexes and ranges must be known before the program runs.
 * An index that is only known while running picks its element with a ?: chain.
 *
 * An object is a row of names too: "p: Point" becomes p.x and p.y, and an array of objects
 * nodes[0].key, nodes[0].left and so on. A reference is the position of an object in its
 * array, a plain number with -1 for none; that it never mixes with other numbers is checked
 * here, so nothing after this pass knows about objects or references.
 */
final class ArrayExpander {
    /** A value while expanding: one expression, an array of values, or an object. */
    sealed interface Val permits One, Many, Obj {}
    /** ref is null for an ordinary value; for a reference it is the type it points to, or ANY for none and ref(n). */
    record One(Ast.Expr e, String ref) implements Val { One(Ast.Expr e) { this(e, null); } }
    record Many(List<Val> items) implements Val {}
    /** The fields are in the order of the type. */
    record Obj(String type, Map<String, Val> fields) implements Val {}
    private static final String ANY = "";

    /** What a value looks like: one cell, an array of n, or an object. */
    sealed interface Shape permits Cell, Row, Box {}
    /** ref as in One. type is the type as written, or null when it is not declared. */
    record Cell(String ref, Token type) implements Shape {}
    record Row(int n, Shape of) implements Shape {}
    record Box(String type, Map<String, Shape> fields) implements Shape {}
    private static final Shape PLAIN = new Cell(null, null);

    /** One cell of a shape, and what to add to a name to get it: [0].left */
    private record Leaf(String suffix, Cell cell) {}

    /** The shapes of the inputs and outputs of a node or net, and of a func. */
    private record Sig(Map<String, Shape> ins, Map<String, Shape> outs) {}
    private record FuncSig(List<Shape> ins, Shape out) {}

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
    private final Map<String, FuncSig> funcs = new HashMap<>();
    private final Map<String, Box> boxes = new HashMap<>();
    /** The object types being worked out, to find one that contains itself. */
    private final java.util.Deque<String> open = new java.util.ArrayDeque<>();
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
        if (!records()) return;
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
        boxes.clear();       // a const may have asked for one before every const was known
        try {
            for (Ast.Record x : ast.records) box(x.name().text(), x.name());
            for (Ast.NodeDecl d : ast.nodes) {
                Map<String, Shape> ins = new HashMap<>(), outs = new HashMap<>();
                for (Ast.Input i : d.inputs) ins.put(i.name().text(), declared(i.type(), i.dims()));
                for (Ast.Output o : d.outputs) outs.put(o.name.text(), declared(o.type, o.dims));
                sigs.putIfAbsent(d.name.text(), new Sig(ins, outs));
            }
            for (Ast.NetDecl d : ast.nets) {
                Map<String, Shape> ins = new HashMap<>(), outs = new HashMap<>();
                for (Ast.Input i : d.inputs) if (!d.netInputs.containsKey(i.name().text())) ins.put(i.name().text(), declared(i.type(), i.dims()));
                for (Token o : d.outputs) outs.put(o.text(), outShape(d, o));
                Sig s = new Sig(ins, outs);
                sigs.putIfAbsent(d.name.text(), s);
                if (d.label != null) sigs.putIfAbsent(d.label.text(), s);
            }
            for (Ast.Func f : ast.funcs) {
                if (f.inputs() == null) continue;
                List<Shape> ps = new ArrayList<>();
                for (Ast.Input i : f.inputs()) ps.add(declared(i.type(), i.dims()));
                funcs.putIfAbsent(f.name().text(), new FuncSig(ps, declared(f.result(), List.of())));
            }
        } catch (Stop s) { return; }

        for (Ast.NodeDecl d : ast.nodes) node(d);
        List<Ast.Func> fs = new ArrayList<>();
        for (Ast.Func f : ast.funcs) if (f.inputs() != null) fs.addAll(func(f)); else fs.add(f);
        ast.funcs.clear();
        ast.funcs.addAll(fs);
        for (Ast.NetDecl d : ast.nets) net(d);
    }

    /** Checks the object types themselves, and that every Ref points to one. */
    private boolean records() {
        int before = diags.size();
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Ast.Alias a : ast.aliases) names.add(a.name().text());
        for (Ast.Record x : ast.records) {
            String n = x.name().text();
            if (Types.isBasic(n) || !names.add(n)) error(x.name(), "type '" + n + "' is defined twice");
            if (x.fields().isEmpty()) error(x.name(), "type '" + n + "' has no fields");
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Ast.Field f : x.fields()) {
                if (!seen.add(f.name().text())) error(f.name(), "field '" + f.name().text() + "' is repeated");
                if (!f.type().text().startsWith(Types.REF) && Types.object(ast, f.type().text()) == null && Types.resolve(ast, f.type()) == null)
                    error(f.type(), "unknown type '" + f.type().text() + "'");
            }
        }
        List<Token> uses = new ArrayList<>(ast.typesUsed);
        for (Ast.Alias a : ast.aliases) uses.add(a.target());
        for (Token t : uses)
            if (t.text().startsWith(Types.REF) && Types.object(ast, t.text()) == null)
                error(t, "'" + t.text().substring(Types.REF.length()) + "' is not an object type, so there is no Ref to it; an object type is written type Name = { field: Num };");
        return diags.size() == before;
    }

    private Box box(String type, Token at) {
        Box b = boxes.get(type);
        if (b != null) return b;
        if (open.contains(type)) throw error(at, "an object cannot contain another '" + type + "', which would never end; use Ref " + type);
        Ast.Record x = ast.records.stream().filter(r -> r.name().text().equals(type)).findFirst().orElseThrow();
        open.push(type);
        try {
            Map<String, Shape> fields = new LinkedHashMap<>();
            for (Ast.Field f : x.fields()) fields.put(f.name().text(), declared(f.type(), f.dims()));
            b = new Box(type, fields);
            if (count(b) > LIMIT) throw error(x.name(), "an object has more than " + LIMIT + " values");
        } finally { open.pop(); }
        boxes.put(type, b);
        return b;
    }

    /** The shape of a type as written, such as Num[2][3], Point or Ref Tree[4]. type may be null. */
    private Shape declared(Token type, List<Ast.Expr> dims) {
        int[] d = sizes(dims);
        String o = type == null ? null : Types.object(ast, type.text());
        Shape s = o == null ? new Cell(null, type)
                : o.startsWith(Types.REF) ? new Cell(o.substring(Types.REF.length()), tok(type, "Float")) : box(o, type);
        for (int k = d.length - 1; k >= 0; k--) s = new Row(d[k], s);
        if (count(s) > LIMIT) throw error(type, "an array has more than " + LIMIT + " elements");
        return s;
    }

    private Shape outShape(Ast.NetDecl d, Token o) {
        return declared(d.outputTypes.get(o.text()), d.outputDims.getOrDefault(o.text(), List.of()));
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

    // ---- shapes ----
    /** How many cells there are; never far above LIMIT, however deep the shape. */
    private static long count(Shape s) {
        if (s instanceof Row r) return Math.min(r.n() * count(r.of()), Integer.MAX_VALUE);
        if (!(s instanceof Box b)) return 1;
        long n = 0;
        for (Shape f : b.fields().values()) n += count(f);
        return Math.min(n, Integer.MAX_VALUE);
    }

    /** Every cell in order: [0].key, [0].left, [1].key, ... */
    private static List<Leaf> leaves(Shape s) {
        List<Leaf> out = new ArrayList<>();
        build(s, "", (suffix, cell) -> { out.add(new Leaf(suffix, cell)); return new One(null); });
        return out;
    }

    /** A value of shape s, whose cells f makes from their suffixes. */
    private static Val build(Shape s, String suffix, java.util.function.BiFunction<String, Cell, Val> f) {
        if (s instanceof Cell c) return f.apply(suffix, c);
        if (s instanceof Row r) {
            List<Val> items = new ArrayList<>();
            for (int i = 0; i < r.n(); i++) items.add(build(r.of(), suffix + "[" + i + "]", f));
            return new Many(items);
        }
        Box b = (Box) s;
        Map<String, Val> fields = new LinkedHashMap<>();
        b.fields().forEach((k, x) -> fields.put(k, build(x, suffix + "." + k, f)));
        return new Obj(b.type(), fields);
    }

    /** The value of a name of shape s: x[0], x[1], ... as variables. */
    private static Val grid(Token at, String name, Shape s) {
        return build(s, "", (suffix, cell) -> new One(new Ast.Var(tok(at, name + suffix), name + suffix), cell.ref()));
    }

    private Shape shape(Val v) {
        if (v instanceof One o) return o.ref() == null ? PLAIN : new Cell(o.ref(), null);
        if (v instanceof Obj o) return box(o.type(), null);
        List<Val> items = ((Many) v).items();
        return new Row(items.size(), items.isEmpty() ? PLAIN : shape(items.get(0)));
    }

    private static boolean same(Shape a, Shape b) {
        if (a instanceof Cell x && b instanceof Cell y) return java.util.Objects.equals(x.ref(), y.ref());
        if (a instanceof Row x && b instanceof Row y) return x.n() == y.n() && (x.n() == 0 || same(x.of(), y.of()));
        return a instanceof Box x && b instanceof Box y && x.type().equals(y.type());
    }

    /** The shape both can take (none and a Ref Tree make a Ref Tree), or null. */
    private static Shape join(Shape a, Shape b) {
        if (a instanceof Cell x && b instanceof Cell y) {
            if (x.ref() == null || ANY.equals(x.ref()) && y.ref() != null) return b;
            return y.ref() == null || ANY.equals(y.ref()) || x.ref().equals(y.ref()) ? a : null;
        }
        if (a instanceof Row x && b instanceof Row y) {
            if (x.n() != y.n()) return null;
            Shape of = x.n() == 0 ? x.of() : join(x.of(), y.of());
            return of == null ? null : new Row(x.n(), of);
        }
        return same(a, b) ? a : null;
    }

    private static String describe(Shape s) {
        StringBuilder dims = new StringBuilder();
        while (s instanceof Row r) { dims.append('[').append(r.n()).append(']'); s = r.of(); }
        String of = s instanceof Box b ? b.type() : s instanceof Cell c && c.ref() != null ? c.ref().equals(ANY) ? "reference" : Types.REF + c.ref() : null;
        if (dims.length() > 0) return "an array" + dims + (of == null ? "" : " of " + of + (of.equals("reference") ? "s" : ""));
        return of == null ? "one number" : (s instanceof Box && "AEIOU".indexOf(of.charAt(0)) >= 0 ? "an " : "a ") + of;
    }

    /** What to do when a number meets a reference. */
    private static String hint(Shape got, Shape want) {
        while (got instanceof Row a && want instanceof Row b) { got = a.of(); want = b.of(); }
        if (!(got instanceof Cell g) || !(want instanceof Cell w)) return "";
        if (g.ref() != null && w.ref() == null) return "; num(...) turns a reference into its position";
        return g.ref() == null && w.ref() != null ? "; a reference is none, a position known before running such as 0, or ref(...) of a number" : "";
    }

    /** v as a value of shape want, or null when it is something else. */
    private Val adapt(Val v, Shape want) {
        if (!same(want, PLAIN)) v = sole(v);
        if (want instanceof Row r) {
            if (!(v instanceof Many m) || m.items().size() != r.n()) return null;
            List<Val> items = new ArrayList<>();
            for (Val x : m.items()) { Val y = adapt(x, r.of()); if (y == null) return null; items.add(y); }
            return new Many(items);
        }
        if (want instanceof Box b) return v instanceof Obj o && o.type().equals(b.type()) ? v : null;
        Cell c = (Cell) want;
        if (!(v instanceof One o)) return null;
        if (c.ref() == null) return o.ref() == null ? v : null;
        if (o.ref() != null) {
            if (c.ref().equals(ANY)) return v;
            return o.ref().equals(ANY) || o.ref().equals(c.ref()) ? new One(o.e(), c.ref()) : null;
        }
        Double k = fold(o.e());
        if (k != null) return k >= 0 && k == Math.rint(k) ? new One(new Ast.Num(o.e().at(), k), c.ref()) : null;
        return guessing ? new One(o.e(), c.ref()) : null;
    }

    /** A node or net with one output stands for that output, also when it is an object, array or reference. */
    private Val sole(Val v) {
        if (!(v instanceof One o) || o.ref() != null) return v;
        Sig s = o.e() instanceof Ast.Var x ? instOf.get(x.name().split("\\[", 2)[0]) : instance(o.e());
        if (s == null || s.outs().size() != 1) return v;
        var out = s.outs().entrySet().iterator().next();
        if (out.getValue() instanceof Cell c) return new One(o.e(), c.ref());
        if (!(o.e() instanceof Ast.Var)) return v;
        return ports(o.e(), tok(o.e().at(), out.getKey()), out.getValue());
    }

    /** Makes the elements of an array alike, so that none and 0 become references next to one. */
    private List<Val> alike(List<Val> items, Token at, boolean strict) {
        if (items.isEmpty()) return items;
        List<Shape> shapes = items.stream().map(this::shape).toList();
        if (!strict && shapes.stream().noneMatch(ArrayExpander::special)) return items;
        Shape s = shapes.get(0);
        for (Shape x : shapes) {
            Shape j = join(s, x);
            if (j != null) { s = j; continue; }
            if (!special(s) && !special(x)) throw error(at, "the elements of an array must all have the same size");
            throw error(at, "the elements of an array must all be of one kind; here one is " + describe(s) + " and another " + describe(x));
        }
        List<Val> out = new ArrayList<>();
        for (int k = 0; k < items.size(); k++) {
            Val v = adapt(items.get(k), s);
            if (v == null) throw error(at, "the elements of an array must all be of one kind; here one is " + describe(s) + " and another "
                    + describe(shapes.get(k)) + hint(shapes.get(k), s));
            out.add(v);
        }
        return out;
    }

    /** True when there are objects or references in it. */
    private static boolean special(Shape s) {
        while (s instanceof Row r) s = r.of();
        return s instanceof Box || ((Cell) s).ref() != null;
    }

    // ---- nodes, funcs and nets ----
    private List<Ast.Input> inputs(List<Ast.Input> ins, Set<String> nets) {
        List<Ast.Input> out = new ArrayList<>();
        for (Ast.Input i : ins) {
            String name = i.name().text();
            if (nets.contains(name)) { out.add(i); scope.put(name, new One(new Ast.Var(i.name(), name))); continue; }
            Shape s = declared(i.type(), i.dims());
            List<Leaf> cells = leaves(s);
            boolean none = i.initial() == Ast.Input.NONE;
            if (i.hasDefault() && of(s) instanceof Box) throw error(i.name(), "'" + name + "' is " + describe(s) + ", so it cannot have a default");
            if (none && !special(s)) throw error(i.name(), "'" + name + "' is not a reference, so it cannot start at none");
            for (Leaf l : cells) {
                double v = i.initial();
                if (l.cell().ref() != null) {
                    if (!i.hasDefault() || none) v = -1;
                    else if (i.text() != null || i.uint() != null || v < 0 || v != Math.rint(v))
                        throw error(i.name(), "'" + name + "' is " + describe(s) + ", so its default must be none or a position such as 0");
                }
                out.add(new Ast.Input(tok(i.name(), name + l.suffix()), v, i.hasDefault(), List.of(), l.cell().type(), i.text(), i.uint()));
            }
            scope.put(name, grid(i.name(), name, s));
        }
        return out;
    }

    /** What an array is made of. */
    private static Shape of(Shape s) { while (s instanceof Row r) s = r.of(); return s; }

    private void node(Ast.NodeDecl d) {
        scope = new HashMap<>();
        try {
            List<Ast.Input> ins = inputs(d.inputs, Set.of());
            List<Ast.Output> outs = new ArrayList<>();
            for (Ast.Output o : d.outputs) {
                if (o.lambda == null) { outs.add(o); continue; }
                Shape s = declared(o.type, o.dims);
                List<Ast.Expr> values = fit(ex(o.lambda.body()), s, o.name, o.lambda.body().at());
                List<Leaf> cells = leaves(s);
                for (int k = 0; k < cells.size(); k++) {
                    Ast.Output x = new Ast.Output(tok(o.name, o.name.text() + cells.get(k).suffix()));
                    x.lambda = new Ast.Lambda(null, values.get(k));
                    x.type = cells.get(k).cell().type();
                    outs.add(x);
                }
            }
            d.inputs.clear(); d.inputs.addAll(ins);
            d.outputs.clear(); d.outputs.addAll(outs);
        } catch (Stop s) { /* reported */ }
    }

    /** A func that gives an object becomes one func for each value in it. */
    private List<Ast.Func> func(Ast.Func f) {
        scope = new HashMap<>();
        try {
            List<Ast.Input> ins = inputs(f.inputs(), Set.of());
            List<Token> ps = ins.stream().map(Ast.Input::name).toList();
            Shape s = declared(f.result(), List.of());
            Ast.Expr body = f.lambda().body();
            Val v = ex(body);
            List<Ast.Expr> values = same(s, PLAIN) ? List.of(one(v, body.at())) : fit(v, s, tok(f.name(), "the result of " + f.name().text()), body.at());
            List<Leaf> cells = leaves(s);
            List<Ast.Func> out = new ArrayList<>();
            for (int k = 0; k < cells.size(); k++)
                out.add(new Ast.Func(tok(f.name(), part(f.name().text(), cells.get(k).suffix())), new Ast.Lambda(ps, values.get(k)), ins, cells.get(k).cell().type()));
            return out;
        } catch (Stop s) { return List.of(f); }
    }

    /** The func that works out one value of an object: move$$x. */
    private static String part(String func, String suffix) {
        return suffix.isEmpty() ? func : func + "$" + suffix.replaceAll("[\\[.]", "\\$").replace("]", "");
    }

    /** The cells of v in order, after checking that v has the shape the name was given. */
    private List<Ast.Expr> fit(Val v, Shape want, Token name, Token at) {
        Val x = adapt(v, want);
        if (x == null) {
            Shape got = shape(sole(v));
            throw error(at, "'" + name.text() + "' is " + describe(want) + " but gets " + (same(got, want) ? "something else" : describe(got)) + hint(got, want));
        }
        return cells(x);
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
            Map<String, Shape> shapes = letShapes(d);
            if (shapes == null) return;
            bindLets(d, shapes);
            List<Ast.Let> lets = new ArrayList<>();
            for (Ast.Let l : d.lets) {
                try {
                    Shape s = shapes.get(l.name().text());
                    List<Ast.Expr> values = fit(ex(l.value()), s, l.name(), l.value().at());
                    List<Leaf> cells = leaves(s);
                    lets.addAll(earlier(l.name(), cells.stream().map(Leaf::suffix).toList(), values));
                    for (int k = 0; k < cells.size(); k++) {
                        String name = l.name().text() + cells.get(k).suffix();
                        lets.add(new Ast.Let(tok(l.name(), name), values.get(k)));
                        if (cells.get(k).cell().type() != null) letTypes.put(name, cells.get(k).cell().type());
                    }
                } catch (Stop s) { /* reported */ }
            }
            List<Ast.Let> results = new ArrayList<>();
            for (Ast.Let r : d.results) {
                try {
                    Shape s = outShape(d, r.name());
                    List<Ast.Expr> values = fit(ex(r.value()), s, r.name(), r.value().at());
                    List<Leaf> cells = leaves(s);
                    for (int k = 0; k < cells.size(); k++)
                        results.add(new Ast.Let(tok(r.name(), r.name().text() + cells.get(k).suffix()), values.get(k)));
                } catch (Stop s) { /* reported */ }
            }
            List<Token> outs = new ArrayList<>();
            Map<String, Token> outTypes = new HashMap<>();
            for (Token o : d.outputs)
                for (Leaf l : leaves(outShape(d, o))) {
                    outs.add(tok(o, o.text() + l.suffix()));
                    if (l.cell().type() != null) outTypes.put(o.text() + l.suffix(), l.cell().type());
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

    private void bindLets(Ast.NetDecl d, Map<String, Shape> shapes) {
        for (Ast.Let l : d.lets) scope.put(l.name().text(), grid(l.name(), l.name().text(), shapes.get(l.name().text())));
    }

    /**
     * The shape of every let. A let may use itself or a later one, so start by taking each
     * as one number and repeat until nothing changes.
     */
    private Map<String, Shape> letShapes(Ast.NetDecl d) {
        Map<String, Shape> shapes = new HashMap<>();
        for (Ast.Let l : d.lets) {
            try {
                shapes.put(l.name().text(), l.dims() == null ? PLAIN : declared(d.letTypes.get(l.name().text()), l.dims()));
            } catch (Stop s) { return null; }
        }
        List<Diag> real = diags;
        diags = new ArrayList<>();
        guessing = true;
        Ast.Let moving = null;
        try {
            // A let can change more than once: to an array, then to an array of references.
            rounds:
            for (int round = 0; round <= 3 * d.lets.size() + 6; round++) {
                moving = null;
                bindLets(d, shapes);
                for (Ast.Let l : d.lets) {
                    if (l.dims() != null) continue;
                    try {
                        Shape s = shape(ex(l.value()));
                        if (!same(s, shapes.get(l.name().text()))) {
                            shapes.put(l.name().text(), s);
                            moving = l;
                            if (count(s) > LIMIT) break rounds;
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
    private static List<Ast.Expr> cells(Val v) {
        List<Ast.Expr> out = new ArrayList<>();
        cells(v, out);
        return out;
    }

    private static void cells(Val v, List<Ast.Expr> out) {
        if (v instanceof One o) out.add(o.e());
        else if (v instanceof Many m) for (Val x : m.items()) cells(x, out);
        else for (Val x : ((Obj) v).fields().values()) cells(x, out);
    }

    /** v must be one number. */
    private Ast.Expr one(Val v, Token at) {
        if (v instanceof One o && o.ref() == null) return o.e();
        throw error(at, "this is " + describe(shape(v)) + " where one number is needed; "
                + (v instanceof Many ? "pick one with [i]" : v instanceof Obj o ? "read one of its fields, as in ." + o.fields().keySet().iterator().next()
                : "num(...) turns a reference into its position"));
    }

    /** Applies f element by element. Arrays must have the same size; one number goes with every element. */
    private Val map(Token at, List<Val> args, Function<List<Ast.Expr>, Ast.Expr> f) {
        return each(at, args, xs -> {
            for (One x : xs) if (x.ref() != null)
                throw error(at, "this works on numbers, not on a reference; compare it with == or !=, or use num(...) to get its position");
            return new One(f.apply(xs.stream().map(One::e).toList()));
        });
    }

    private Val each(Token at, List<Val> args, Function<List<One>, Val> f) {
        int n = -1;
        for (Val a : args) {
            if (a instanceof Obj o) throw error(at, "this works on numbers, not on " + describe(shape(o)) + "; use its fields, as in ." + o.fields().keySet().iterator().next());
            if (!(a instanceof Many m)) continue;
            if (n >= 0 && m.items().size() != n) throw error(at, "arrays of " + n + " and " + m.items().size() + " elements cannot be combined");
            n = m.items().size();
        }
        if (n < 0) return f.apply(args.stream().map(a -> (One) a).toList());
        List<Val> items = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int k = i;
            items.add(each(at, args.stream().map(a -> a instanceof Many m ? m.items().get(k) : a).toList(), f));
        }
        return new Many(items);
    }

    /** a == b and a != b: objects are equal when every value in them is. */
    private Val equal(Ast.Binary b, Val l, Val r) {
        l = sole(l);
        r = sole(r);
        if (l instanceof Obj x && r instanceof Obj y && x.type().equals(y.type())) {
            List<Ast.Expr> ls = cells(x), rs = cells(y);
            Ast.Expr all = null;
            for (int k = 0; k < ls.size(); k++) {
                Ast.Expr eq = new Ast.Binary(b.at(), "==", ls.get(k), rs.get(k));
                all = all == null ? eq : new Ast.Binary(b.at(), "&&", all, eq);
            }
            if (all == null) all = new Ast.Bool(b.at(), true);
            return new One(b.op().equals("==") ? all : new Ast.Unary(b.at(), "!", all));
        }
        if (l instanceof Many x && r instanceof Many y ? x.items().size() == y.items().size() : l instanceof Many || r instanceof Many) {
            List<Val> items = new ArrayList<>();
            int n = (l instanceof Many m ? m : (Many) r).items().size();
            for (int k = 0; k < n; k++) items.add(equal(b, l instanceof Many m ? m.items().get(k) : l, r instanceof Many m ? m.items().get(k) : r));
            return new Many(items);
        }
        if ((l instanceof Obj || r instanceof Obj) && !guessing)
            throw error(b.at(), "'" + b.op() + "' cannot compare " + describe(shape(l)) + " and " + describe(shape(r)));
        if (l instanceof One x && r instanceof One y && (x.ref() != null || y.ref() != null)) {
            Shape s = join(shape(l), shape(r));
            Val p = s == null ? null : adapt(l, s), q = s == null ? null : adapt(r, s);
            if (p == null || q == null) throw error(b.at(), "'" + b.op() + "' cannot compare " + describe(shape(l)) + " and " + describe(shape(r))
                    + (x.ref() == null || y.ref() == null ? "; use num(...) or ref(...) to make them the same" : ""));
            return new One(new Ast.Binary(b.at(), b.op(), ((One) p).e(), ((One) q).e()));
        }
        return map(b.at(), List.of(l, r), a -> new Ast.Binary(b.at(), b.op(), a.get(0), a.get(1)));
    }

    /** test ? yes : no, for numbers, references, objects and arrays of them. */
    private Val cond(Token at, Val test, Val yes, Val no) {
        if (test instanceof Many || yes instanceof Many || no instanceof Many) {
            int n = -1;
            for (Val v : List.of(test, yes, no)) {
                if (!(v instanceof Many m)) continue;
                if (n >= 0 && m.items().size() != n) throw error(at, "arrays of " + n + " and " + m.items().size() + " elements cannot be combined");
                n = m.items().size();
            }
            List<Val> items = new ArrayList<>();
            for (int k = 0; k < n; k++)
                items.add(cond(at, test instanceof Many m ? m.items().get(k) : test, yes instanceof Many m ? m.items().get(k) : yes, no instanceof Many m ? m.items().get(k) : no));
            return new Many(items);
        }
        if (test instanceof Obj || ((One) test).ref() != null)
            throw error(at, "the test before ? is " + describe(shape(test)) + (test instanceof Obj ? "; use one of its fields" : "; compare it, as in r != none"));
        if (yes instanceof Obj || no instanceof Obj) {
            Obj o = yes instanceof Obj x ? x : (Obj) no;
            Val other = o == yes ? no : yes;
            if (!guessing && !(other instanceof Obj y && y.type().equals(o.type()))) throw sides(at, yes, no);
            Map<String, Val> fields = new LinkedHashMap<>();
            o.fields().forEach((k, v) -> fields.put(k, cond(at, test, yes instanceof Obj x ? x.fields().getOrDefault(k, v) : yes, no instanceof Obj x ? x.fields().getOrDefault(k, v) : no)));
            return new Obj(o.type(), fields);
        }
        One y = (One) yes, n = (One) no;
        if (y.ref() != null || n.ref() != null) {
            Shape s = join(shape(y), shape(n));
            Val p = s == null ? null : adapt(y, s), q = s == null ? null : adapt(n, s);
            if (p == null || q == null) throw sides(at, yes, no);
            y = (One) p;
            n = (One) q;
        }
        return new One(new Ast.Cond(at, ((One) test).e(), y.e(), n.e()), y.ref());
    }

    private Stop sides(Token at, Val yes, Val no) {
        Shape y = shape(yes), n = shape(no);
        String hint = y instanceof Cell c && c.ref() == null ? hint(y, n) : hint(n, y);     // say what to do with the number
        return error(at, "the two sides of ? : must be of one kind; here one is " + describe(y) + " and the other " + describe(n) + hint);
    }

    /** The value given for each field, checked against the type. */
    private Map<String, Val> given(Box b, List<Token> names, List<Ast.Expr> args) {
        Map<String, Val> out = new HashMap<>();
        for (int k = 0; k < names.size(); k++) {
            Token t = names.get(k);
            Shape want = b.fields().get(t.text());
            if (want == null) throw error(t, noField(b.type(), b.fields().keySet(), t.text()));
            if (out.containsKey(t.text())) throw error(t, "field '" + t.text() + "' is given twice");
            Val v = ex(args.get(k)), x = adapt(v, want);
            if (x == null && guessing) x = grid(t, t.text(), want);       // not settled yet
            if (x == null) fit(v, want, t, args.get(k).at());             // reports it
            out.put(t.text(), x);
        }
        return out;
    }

    private static String noField(String type, Set<String> fields, String name) {
        return "'" + type + "' has no field '" + name + "'; it has " + String.join(", ", fields);
    }

    private Val object(Ast.Obj o) {
        String type = Types.object(ast, o.type());
        if (type == null || type.startsWith(Types.REF))
            throw error(o.at(), "'" + o.type() + "' is not an object type; declare one with type " + o.type() + " = { field: Num };");
        Box b = box(type, o.at());
        Map<String, Val> got = given(b, o.names(), o.args()), fields = new LinkedHashMap<>();
        List<String> missing = b.fields().keySet().stream().filter(k -> !got.containsKey(k)).toList();
        if (!missing.isEmpty()) throw error(o.at(), "this " + type + " is missing " + (missing.size() == 1 ? "field " : "fields ") + String.join(", ", missing));
        for (String k : b.fields().keySet()) fields.put(k, got.get(k));
        return new Obj(type, fields);
    }

    private Val with(Ast.With w) {
        Val base = sole(ex(w.base()));
        if (!(base instanceof Obj o)) {
            if (guessing) return base;
            throw error(w.at(), "'with' changes the fields of an object, but this is " + describe(shape(base)) + (base instanceof Many ? "; pick one with [i]" : ""));
        }
        Map<String, Val> fields = new LinkedHashMap<>(o.fields());
        fields.putAll(given(box(o.type(), w.at()), w.names(), w.args()));
        return new Obj(o.type(), fields);
    }

    private Val ex(Ast.Expr e) {
        if (e instanceof Ast.Num || e instanceof Ast.UInt) return new One(e);
        if (e instanceof Ast.Var v) {
            Val b = scope.get(v.name());
            if (b != null) return b;
            Double c = consts.get(v.name());
            Ast.Expr k = c != null ? null : literals.get(v.name());
            if (k != null) return new One(k instanceof Ast.Str s ? new Ast.Str(v.at(), s.value()) : new Ast.UInt(v.at(), ((Ast.UInt) k).bits()));
            if (c == null && v.name().equals("none") && !funcs.containsKey("none")) return new One(new Ast.Num(v.at(), -1), ANY);
            return new One(c != null ? new Ast.Num(v.at(), c) : e);
        }
        if (e instanceof Ast.ArrayLit a) {
            List<Val> items = new ArrayList<>();
            for (Ast.Expr x : a.items()) items.add(ex(x));
            return new Many(alike(items, a.at(), true));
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
            return new Many(alike(items, c.at(), false));
        }
        if (e instanceof Ast.Obj o) return object(o);
        if (e instanceof Ast.With w) return with(w);
        if (e instanceof Ast.Index x) return index(x);
        if (e instanceof Ast.Member m) return member(m);
        if (e instanceof Ast.NodeCall c) return nodeCall(c);
        if (e instanceof Ast.Call c) return call(c);
        if (e instanceof Ast.Unary u)
            return map(u.at(), List.of(ex(u.arg())), a -> new Ast.Unary(u.at(), u.op(), a.get(0)));
        if (e instanceof Ast.Binary b && (b.op().equals("==") || b.op().equals("!="))) return equal(b, ex(b.left()), ex(b.right()));
        if (e instanceof Ast.Binary b)
            return map(b.at(), List.of(ex(b.left()), ex(b.right())), a -> new Ast.Binary(b.at(), b.op(), a.get(0), a.get(1)));
        if (e instanceof Ast.Cond c) {
            // A test known before running picks one side, so the other may index outside an array.
            Val test = ex(c.test());
            Double known = test instanceof One o && o.ref() == null ? fold(o.e()) : null;
            if (known != null) return ex(known != 0 ? c.yes() : c.no());
            Val yes = ex(c.yes()), no = ex(c.no());
            if (special(shape(sole(yes))) || special(shape(sole(no)))) { yes = sole(yes); no = sole(no); }
            return cond(c.at(), test, yes, no);
        }
        return new One(e);
    }

    private Val index(Ast.Index x) {
        Val base = ex(x.base());
        if (base instanceof One && sole(base) instanceof Many m) base = m;
        Val at = sole(ex(x.index()));
        if (guessing && base instanceof One) return base;
        // A reference may pick from any array of plain values, but not from objects of another type.
        String to = at instanceof One o ? o.ref() : null;
        if (to != null && !to.equals(ANY) && base instanceof Many m && !m.items().isEmpty() && m.items().get(0) instanceof Obj o && !o.type().equals(to))
            throw error(x.index().at(), "a Ref " + to + " cannot pick from " + describe(shape(base)));
        Ast.Expr i = to != null ? ((One) at).e() : one(at, x.index().at());
        if (!(base instanceof Many)) {
            throw error(x.at(), "'" + x.base().at().text() + "' is not an array");
        }
        List<Val> items = ((Many) base).items();
        Double k = fold(i);
        if (k != null) {
            if (to != null && k == -1) throw error(x.index().at(), "none points to nothing, so there is nothing to read");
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
        if (items.get(0) instanceof Obj first) {
            Map<String, Val> fields = new LinkedHashMap<>();
            for (String f : first.fields().keySet()) fields.put(f, pick(at, i, items.stream().map(v -> ((Obj) v).fields().get(f)).toList()));
            return new Obj(first.type(), fields);
        }
        String ref = ((One) items.get(0)).ref();
        Ast.Expr chain = new Ast.Num(at, ref != null ? -1 : Double.NaN);     // a reference read through none is none
        for (int k = items.size() - 1; k >= 0; k--)
            chain = new Ast.Cond(at, new Ast.Binary(at, "==", i, new Ast.Num(at, k)), ((One) items.get(k)).e(), chain);
        return new One(chain, ref);
    }

    private boolean makesNode(Ast.Expr e) {
        if (e instanceof Ast.NodeCall) return true;
        if (e instanceof Ast.Member m) return !(m.base() instanceof Ast.Var);     // reading a let makes nothing new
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
        Sig s = sigOf(m.base());
        // acc[k].balance with k known only while running: choose among the values, not among the nets.
        if (s != null && m.base() instanceof Ast.Index x && ex(x.index()) instanceof One i && fold(i.e()) == null)
            return index(new Ast.Index(x.at(), new Ast.Member(m.at(), x.base(), m.port()), x.index()));
        Val base = ex(m.base());
        return memberOf(base, m, s == null ? null : s.outs().get(m.port().text()));
    }

    private Val memberOf(Val base, Ast.Member m, Shape out) {
        String f = m.port().text();
        if (base instanceof Many many) {
            List<Val> items = new ArrayList<>();
            for (Val v : many.items()) items.add(memberOf(v, m, out));
            return new Many(items);
        }
        if (out == null && base instanceof One && sole(base) instanceof Obj o) base = o;      // a node whose only output is an object
        if (base instanceof Obj o) {
            Val v = o.fields().get(f);
            if (v == null) throw error(m.port(), noField(o.type(), o.fields().keySet(), f));
            return v;
        }
        One b = (One) base;
        if (b.ref() != null) {
            String to = b.ref().equals(ANY) ? "" : "Ref " + b.ref() + " ";
            throw error(m.port(), "a " + (to.isEmpty() ? "reference " : to) + "is only a position; read the object from its array, as in nodes[r]." + f);
        }
        if (out == null) return new One(new Ast.Member(m.at(), b.e(), m.port()));
        if (out instanceof Cell c) return new One(new Ast.Member(m.at(), b.e(), m.port()), c.ref());
        if (!(b.e() instanceof Ast.Var)) throw error(m.port(), "to read the " + (out instanceof Row ? "array " : "") + "output '" + f + "', name the node with let first");
        return ports(b.e(), m.port(), out);
    }

    private static Val ports(Ast.Expr base, Token port, Shape s) {
        return build(s, "", (suffix, cell) -> new One(new Ast.Member(port, base, tok(port, port.text() + suffix)), cell.ref()));
    }

    private Val nodeCall(Ast.NodeCall c) {
        Sig s = sigs.get(c.name());
        List<Token> names = new ArrayList<>();
        List<Ast.Expr> args = new ArrayList<>();
        for (int k = 0; k < c.args().size(); k++) {
            Token t = c.argNames().get(k);
            Ast.Expr arg = c.args().get(k);
            Shape want = s == null ? null : s.ins().get(t.text());
            Val v = ex(arg);
            if (want == null || same(want, PLAIN)) { names.add(t); args.add(one(v, arg.at())); continue; }
            List<Ast.Expr> values = fit(v, want, t, arg.at());
            List<Leaf> cells = leaves(want);
            for (int j = 0; j < cells.size(); j++) { names.add(tok(t, t.text() + cells.get(j).suffix())); args.add(values.get(j)); }
        }
        return new One(new Ast.NodeCall(c.at(), c.name(), names, args));
    }

    private Val call(Ast.Call c) {
        String f = c.name();
        boolean user = funcs.containsKey(f) || sigs.containsKey(f) || ast.funcs.stream().anyMatch(x -> x.name().text().equals(f));
        if (!user && c.args().size() == 1 && (f.equals("num") || f.equals("ref"))) {
            Val v = sole(ex(c.args().get(0)));
            return each(c.at(), List.of(v), xs -> position(c, xs.get(0)));
        }
        if (!user && REDUCERS.contains(f) && (c.args().size() == 1 || f.equals("dot"))) return reduce(c);
        FuncSig fs = funcs.get(f);
        if (fs != null && (!same(fs.out(), PLAIN) || fs.ins().stream().anyMatch(p -> !same(p, PLAIN)))) {
            List<Shape> ps = fs.ins();
            if (ps.size() != c.args().size())
                throw error(c.at(), "'" + f + "' needs " + ps.size() + " values but gets " + c.args().size());
            List<Ast.Expr> args = new ArrayList<>();
            for (int k = 0; k < ps.size(); k++) {
                Ast.Expr a = c.args().get(k);
                Val v = ex(a);
                if (same(ps.get(k), PLAIN)) args.add(one(v, a.at()));
                else args.addAll(fit(v, ps.get(k), tok(c.at(), "value " + (k + 1) + " of " + f), a.at()));
            }
            return build(fs.out(), "", (suffix, cell) -> new One(new Ast.Call(c.at(), part(f, suffix), args), cell.ref()));
        }
        List<Val> vals = c.args().stream().map(this::ex).toList();
        return map(c.at(), vals, a -> new Ast.Call(c.at(), f, a));
    }

    /** num(r), the position a reference holds, and ref(n), a reference to position n (none when n is below 0). */
    private One position(Ast.Call c, One x) {
        if (c.name().equals("num")) return x.ref() != null ? new One(x.e()) : new One(new Ast.Call(c.at(), "num", List.of(x.e())));
        if (x.ref() != null) return x;
        Ast.Expr whole = new Ast.Call(c.at(), "floor", List.of(x.e()));
        Ast.Expr e = new Ast.Call(c.at(), "max", List.of(whole, new Ast.Num(c.at(), -1)));
        Double k = fold(e);
        return new One(k == null ? e : new Ast.Num(c.at(), k), ANY);
    }

    /** sum, prod, min, max of every element; len of the first size; dot of two arrays. */
    private Val reduce(Ast.Call c) {
        String f = c.name();
        if (f.equals("dot")) {
            if (c.args().size() != 2) throw error(c.at(), "dot needs 2 arrays");
            Val a = ex(c.args().get(0)), b = ex(c.args().get(1));
            if (!(a instanceof Many) || !(b instanceof Many) || !same(shape(a), shape(b)))
                throw error(c.at(), "dot needs 2 arrays of the same size");
            Val prod = map(c.at(), List.of(a, b), x -> new Ast.Binary(c.at(), "*", x.get(0), x.get(1)));
            return new One(fold(c.at(), cells(prod), "sum"));
        }
        Val v = ex(c.args().get(0));
        if (f.equals("len") && sole(v) instanceof Many m) v = m;
        if (!(v instanceof Many m)) {
            if (v instanceof Obj || ((One) v).ref() != null) one(v, c.args().get(0).at());      // reports it
            if (f.equals("len")) return new One(new Ast.Call(c.at(), "len", List.of(((One) v).e())));   // a String's length, while running
            if (f.equals("min") || f.equals("max")) throw error(c.at(), "'" + f + "' needs 2 values or one array");
            throw error(c.args().get(0).at(), "'" + f + "' needs an array");
        }
        if (f.equals("len")) return new One(new Ast.Num(c.at(), m.items().size()));
        if (special(shape(v))) throw error(c.args().get(0).at(), "'" + f + "' works on numbers, but this is " + describe(shape(v)));
        List<Ast.Expr> xs = cells(v);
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
