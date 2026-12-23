package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds a network from the new syntax. Every let makes one node. Lines run as written,
 * so a let that uses a later let reads the value from the step before.
 */
final class NetBuilder {
    private final Ast ast;
    private final List<Diag> diags;
    private final Linker links;
    private final Network net;
    private final Map<String, Ast.NodeDecl> types = new HashMap<>();
    private final Map<String, Ast.NetDecl> nets = new HashMap<>();
    /** A name in a net is one node (a Network.Node) or a nested net (a Nested). */
    private Map<String, Object> named = new LinkedHashMap<>();
    private final List<Ast.NetDecl> inside = new ArrayList<>();
    private final Set<Ast.NetDecl> reached = new HashSet<>();
    private final Set<Nested> usedNets = new HashSet<>();
    private final Ast.NetDecl top;
    private Nested group;
    private String prefix = "";

    /** A copy of a net inside another. Its inputs and outputs are nodes that pass a value along. */
    private static final class Nested {
        final Ast.NetDecl decl;
        final String name;
        final Token at;
        Nested outer;
        final Map<String, Object> scope = new LinkedHashMap<>();
        final Map<String, Network.Node> inputs = new HashMap<>(), outputs = new LinkedHashMap<>();
        Nested(Ast.NetDecl decl, String name, Token at) { this.decl = decl; this.name = name; this.at = at; }
    }
    private final Set<String> taken = new HashSet<>();
    private final Set<Network.Node> used = new HashSet<>();
    private final Map<Network.Node, Token> where = new HashMap<>();

    private NetBuilder(Ast ast, List<Diag> diags, Ast.NetDecl top) {
        this.top = top;
        this.ast = ast;
        this.diags = diags;
        links = new Linker(ast, diags);
        net = links.net;
    }

    static Network build(Ast ast, List<Diag> diags) {
        boolean none = ast.nets.isEmpty() || ast.noTop;
        NetBuilder b = new NetBuilder(ast, diags, none ? null : ast.nets.get(ast.nets.size() - 1));
        b.run();
        b.types();
        // Nets the last one never uses are still checked.
        Set<Ast.NetDecl> seen = new HashSet<>(b.reached);
        for (int i = ast.nets.size() - (none ? 1 : 2); i >= 0; i--) {
            if (seen.contains(ast.nets.get(i))) continue;
            NetBuilder other = new NetBuilder(ast, diags, ast.nets.get(i));
            other.run();
            other.types();
            seen.addAll(other.reached);
        }
        return b.net;
    }

    private void error(Token t, String m) { diags.add(Diag.error(t, m)); }

    /** Numbers, Bools and Strings, once the net is built without mistakes. */
    private void types() { if (top != null && !failed()) Types.check(net, ast, diags); }

    private Network.Type type(Token t) { return Types.resolve(ast, t); }
    private boolean failed() { return diags.stream().anyMatch(Diag::isError); }

    private void run() {
        checkTypes();
        links.declareFuncs();
        for (Network.Func f : net.funcs.values()) links.check(f.body(), new HashSet<>(f.params()));
        for (Ast.NodeDecl d : ast.nodes) checkNode(d);
        for (Ast.NetDecl d : ast.nets) checkNet(d);
        if (top == null) {
            if (ast.module != null) return;   // a module of nodes and funcs only: checked, nothing to run
            Token t = ast.nodes.isEmpty() ? new Token(Token.Kind.EOF, "", 1, 1, 0, 0) : ast.nodes.get(0).name;
            error(t, "the program has no net");
        }
        if (failed()) return;

        reached.add(top);
        inside.add(top);
        for (Ast.Input i : top.inputs) {
            String name = i.name().text();
            Token kind = top.netInputs.get(name);
            if (kind != null) {
                Nested n = nest(nets.get(kind.text()), name, i.name());
                if (n == null) return;
                named.put(name, n);
                fillNested(n, openInputs(n));
            } else named.put(name, entry(i, name, i.name()));
        }
        makeLets(top);
        if (failed()) return;
        fillLets(top);
        for (Ast.Let r : results(top)) {
            Ref ref = ref(r.value(), r.name().text());
            if (ref == null) continue;
            use(ref.node);
            links.terminal(ref.node, ref.out, r.name().text());
            int k = net.terminals.size() - 1;
            Network.Terminal t = net.terminals.get(k);
            net.terminals.set(k, new Network.Terminal(t.label(), t.slot(), type(top.outputTypes.get(r.name().text()))));
            net.terminalAt.put(k, r.name());
        }
        if (failed()) return;
        if (net.terminals.isEmpty()) links.warn(ast.net, "the network has no output");
        markDelays();
        // An array gets one warning, and only when none of its elements is used.
        Map<String, List<Network.Node>> arrays = new LinkedHashMap<>();
        for (Network.Node n : net.nodes) {
            if (!where.containsKey(n)) continue;
            String name = where.get(n).text(), base = name.split("[\\[.]", 2)[0];
            arrays.computeIfAbsent(where.get(n).start() + " " + base, k -> new ArrayList<>()).add(n);
        }
        arrays.forEach((key, ns) -> {
            boolean none = ns.stream().noneMatch(used::contains);
            if (none) links.warn(where.get(ns.get(0)), "'" + key.substring(key.indexOf(' ') + 1) + "' is never used");
        });
        for (Object o : named.values())
            if (o instanceof Nested n && !usedNets.contains(n)) links.warn(n.at, "'" + n.name + "' is never used");
    }

    private void use(Network.Node n) {
        used.add(n);
        Nested g = owner.get(n);
        if (g != null) usedNets.add(g);
    }

    private final Map<Network.Node, Nested> owner = new HashMap<>();

    /** A value that comes from outside the program. */
    private Network.Node entry(Ast.Input i, String name, Token at) {
        Network.Node n = create(name, at, i.name().text(), new Ast.Var(i.name(), i.name().text()));
        n.entry = true;
        Network.In in = new Network.In(i.name().text(), i.initial());
        in.want = type(i.type());
        in.text = i.text();
        in.uint = i.uint();
        n.outputs.get(0).want = in.want;
        if (in.name.equals("t")) in.source = Network.Source.TIME;
        if (in.name.equals("dt")) in.source = Network.Source.DT;
        n.inputs.add(in);
        n.outputs.get(0).scope = Map.of(in.name, 0);
        net.order.add(n);
        return n;
    }

    /** For "a: net A" in the net that runs: the inputs of that A come from outside, named a.x. */
    private Map<String, Object> openInputs(Nested n) {
        Map<String, Object> given = new HashMap<>();
        for (Ast.Input i : n.decl.inputs) {
            String x = i.name().text(), full = n.name + "." + x;
            Token kind = n.decl.netInputs.get(x);
            if (kind != null) {
                Nested m = nest(nets.get(kind.text()), full, i.name());
                if (m == null) return given;
                fillNested(m, openInputs(m));
                given.put(x, m);
            } else given.put(x, new Ref(entry(i, full, null), null));
        }
        return given;
    }

    /** Makes every let first, so that a line can refer to a later one. */
    private void makeLets(Ast.NetDecl d) {
        for (Ast.Let l : d.lets) {
            String name = l.name().text();
            if (named.containsKey(name) || d.netInputs.containsKey(name)) { error(l.name(), "'" + name + "' is already used"); continue; }
            Ast.NetDecl t = netType(l.value());
            Object made = t != null ? nest(t, prefix + name, l.name()) : shell(prefix + name, l.name(), l.value());
            if (made == null) return;
            if (made instanceof Network.Node x && x.type.isEmpty() && d.letTypes.containsKey(name)) {
                Token ty = d.letTypes.get(name);
                x.outputs.get(0).want = type(ty);
            }
            named.put(name, made);
        }
    }

    private void fillLets(Ast.NetDecl d) {
        for (Ast.Let l : d.lets) {
            Object o = named.get(l.name().text());
            if (o instanceof Nested n) fillNested(n, arguments(n, l.value()));
            else if (o != null) fill((Network.Node) o, l.value());
        }
    }

    /** One line for each output, in order. */
    private List<Ast.Let> results(Ast.NetDecl d) {
        Map<String, Ast.Let> found = new HashMap<>();
        for (Ast.Let r : d.results) {
            if (d.outputs.stream().noneMatch(o -> o.text().equals(r.name().text()))) error(r.name(), "'" + r.name().text() + "' is not an output; write let to name a value");
            else if (found.putIfAbsent(r.name().text(), r) != null) error(r.name(), "'" + r.name().text() + "' is set twice");
        }
        List<Ast.Let> list = new ArrayList<>();
        for (Token o : d.outputs) {
            if (found.containsKey(o.text())) list.add(found.get(o.text()));
            else error(o, "output '" + o.text() + "' is never set");
        }
        return list;
    }

    // ---- nested nets ----
    private static final int LIMIT = 100_000;

    /** Makes the nodes of a nested net, not yet joined. Returns null after an error. */
    private Nested nest(Ast.NetDecl d, String name, Token at) {
        if (inside.contains(d)) { error(at, "net '" + d.name.text() + "' contains itself"); return null; }
        if (net.nodes.size() > LIMIT) { error(at, "the nested nets make more than " + LIMIT + " nodes"); return null; }
        reached.add(d);
        Nested n = new Nested(d, name, at);
        n.outer = group;
        Map<String, Object> saved = enter(n);
        for (Ast.Input i : d.inputs) {
            String x = i.name().text();
            if (d.netInputs.containsKey(x)) continue;
            Network.Node pass = create(prefix + "in." + x, null, "value", null);
            pass.outputs.get(0).want = type(i.type());
            n.inputs.put(x, pass);
            named.put(x, pass);
        }
        makeLets(d);
        for (Token o : d.outputs) {
            Network.Node out = create(prefix + o.text(), null, "value", null);
            out.outputs.get(0).want = type(d.outputTypes.get(o.text()));
            owner.put(out, n);
            n.outputs.put(o.text(), out);
        }
        leave(n, saved);
        return n;
    }

    private final List<String> prefixes = new ArrayList<>();

    private Map<String, Object> enter(Nested n) {
        Map<String, Object> saved = named;
        prefixes.add(prefix);
        prefix = n.name + ".";
        named = n.scope;
        group = n;
        inside.add(n.decl);
        return saved;
    }

    private void leave(Nested n, Map<String, Object> saved) {
        inside.remove(inside.size() - 1);
        group = n.outer;
        named = saved;
        prefix = prefixes.remove(prefixes.size() - 1);
    }

    /** Works out, in the outer net, what feeds each input of a nested net. */
    private Map<String, Object> arguments(Nested n, Ast.Expr e) {
        Map<String, Object> given = new HashMap<>();
        Ast.NodeCall c = e instanceof Ast.NodeCall x ? x : new Ast.NodeCall(e.at(), n.decl.name.text(), List.of(), List.of());
        for (int k = 0; k < c.argNames().size(); k++) {
            Token t = c.argNames().get(k);
            String x = t.text();
            Ast.Expr arg = c.args().get(k);
            if (n.decl.inputs.stream().noneMatch(i -> i.name().text().equals(x))) { error(t, "net '" + n.decl.name.text() + "' has no input '" + x + "'"); continue; }
            if (given.containsKey(x)) { error(t, "input '" + x + "' is given twice"); continue; }
            Token kind = n.decl.netInputs.get(x);
            if (kind == null) {
                Object v = constant(arg) ? arg : ref(arg, n.name + "_" + x);
                given.put(x, v == null ? Boolean.FALSE : v);
                continue;
            }
            Ast.NetDecl want = nets.get(kind.text());
            Object v = arg instanceof Ast.Var var ? named.get(var.name()) : null;
            if (v == null && netType(arg) == want) {
                Nested m = nest(want, n.name + "_" + x, arg.at());
                if (m != null) fillNested(m, arguments(m, arg));
                v = m;
            }
            if (v instanceof Nested m && m.decl == want) { usedNets.add(m); given.put(x, m); }
            else { if (!failed()) error(arg.at(), "input '" + x + "' needs a net '" + want.name.text() + "'"); given.put(x, Boolean.FALSE); }
        }
        for (Ast.Input i : n.decl.inputs) {
            if (given.containsKey(i.name().text())) continue;
            if (i.hasDefault()) given.put(i.name().text(), i.text() != null ? new Ast.Str(i.name(), i.text())
                    : i.uint() != null ? new Ast.UInt(i.name(), i.uint()) : new Ast.Num(i.name(), i.initial()));
            else error(e.at(), "'" + n.decl.name.text() + "' is missing input '" + i.name().text() + "'");
        }
        return given;
    }

    /** Joins a nested net and puts its nodes next in the running order. */
    private void fillNested(Nested n, Map<String, Object> given) {
        if (failed()) return;
        for (Ast.Input i : n.decl.inputs) {
            String x = i.name().text();
            Object v = given.get(x);
            if (v instanceof Nested m) { n.scope.put(x, m); continue; }
            Network.Node pass = n.inputs.get(x);
            Network.Out o = pass.outputs.get(0);
            Network.In in = new Network.In("value", 0);
            in.want = type(i.type());
            pass.inputs.add(in);
            o.body = new Ast.Var(i.name(), "#0");
            o.scope.put("#0", 0);
            if (v instanceof Ref r) join(r.out == null ? new Ref(r.node, r.node.outputs.get(0)) : r, pass, in, i.name());
            else feed(pass, in, (Ast.Expr) v);
            net.order.add(pass);
        }
        Map<String, Object> saved = enter(n);
        fillLets(n.decl);
        for (Ast.Let r : results(n.decl)) fill(n.outputs.get(r.name().text()), r.value(), true);
        leave(n, saved);
    }

    private Ast.NetDecl netType(Ast.Expr e) {
        if (e instanceof Ast.NodeCall c) return nets.get(c.name());
        return e instanceof Ast.Call c && c.args().isEmpty() ? nets.get(c.name()) : null;
    }

    private static boolean constant(Ast.Expr e) {
        return e instanceof Ast.Num || e instanceof Ast.UInt || e instanceof Ast.Unary u && u.op().equals("-") && u.arg() instanceof Ast.Num;
    }

    private void checkNet(Ast.NetDecl d) {
        for (Token t : d.label == null ? List.of(d.name) : List.of(d.label, d.name)) {
            if (t != d.label && d.label != null && t.text().equals(d.label.text())) continue;
            if (nets.putIfAbsent(t.text(), d) != null) error(t, "net '" + t.text() + "' is defined twice");
            if (types.containsKey(t.text()) || net.funcs.containsKey(t.text())) error(t, "'" + t.text() + "' is already a node or func");
        }
        unique(d.inputs.stream().map(Ast.Input::name).toList(), "input");
        unique(d.outputs, "output");
        for (Token k : d.netInputs.values())
            if (ast.nets.stream().noneMatch(x -> x.name.text().equals(k.text()) || x.label != null && x.label.text().equals(k.text())))
                error(k, "there is no net called '" + k.text() + "'");
    }

    // ---- checks ----
    private void checkTypes() {
        Map<String, String> alias = new HashMap<>();
        for (Ast.Alias a : ast.aliases)
            if (Types.isBasic(a.name().text()) || alias.putIfAbsent(a.name().text(), a.target().text()) != null)
                error(a.name(), "type '" + a.name().text() + "' is defined twice");
        List<Token> uses = new ArrayList<>(ast.typesUsed);
        for (Ast.Alias a : ast.aliases) uses.add(a.target());
        for (Token t : uses) {
            String s = t.text();
            if (Types.object(ast, s) != null) continue;      // ArrayExpander has checked those
            for (int i = 0; i <= alias.size() && s != null && !Types.isBasic(s); i++) s = alias.get(s);
            if (s == null) error(t, "unknown type '" + t.text() + "'" + (ast.nets.stream().anyMatch(d -> d.name.text().equals(t.text()) || d.label != null && d.label.text().equals(t.text())) ? "; write net " + t.text() : "; the basic types are Float, Bool, String and UInt"));
            else if (!Types.isBasic(s)) error(t, "type '" + t.text() + "' is defined by itself");
        }
    }

    private void unique(List<Token> names, String what) {
        Set<String> seen = new HashSet<>();
        for (Token t : names) if (!seen.add(t.text())) error(t, what + " '" + t.text() + "' is repeated");
    }

    private void checkNode(Ast.NodeDecl d) {
        if (types.putIfAbsent(d.name.text(), d) != null) error(d.name, "node '" + d.name.text() + "' is defined twice");
        if (net.funcs.containsKey(d.name.text())) error(d.name, "'" + d.name.text() + "' is both a node and a func");
        unique(d.inputs.stream().map(Ast.Input::name).toList(), "input");
        unique(d.outputs.stream().map(o -> o.name).toList(), "output");
        Set<String> scope = new HashSet<>();
        for (Ast.Input i : d.inputs) scope.add(i.name().text());
        for (Ast.Output o : d.outputs) if (o.lambda != null) links.check(o.lambda.body(), scope);
    }

    // ---- making nodes ----
    private record Ref(Network.Node node, Network.Out out) {}

    /** A node with one formula. */
    private Network.Node create(String name, Token at, String out, Ast.Expr body) {
        Network.Node n = blank(name, at);
        Network.Out o = new Network.Out(out, net.slots++);
        o.body = body;
        o.scope = new LinkedHashMap<>();
        n.outputs.add(o);
        return n;
    }

    private Network.Node blank(String name, Token at) {
        String free = name;
        for (int i = 2; !taken.add(free); i++) free = name + "_" + i;
        Network.Node n = new Network.Node(free, net.nodes.size());
        net.nodes.add(n);
        if (at != null) where.put(n, at);
        Nested g = group;
        while (g != null && g.outer != null) g = g.outer;
        if (g != null) { n.group = g.name; n.groupType = g.decl.name.text(); }
        return n;
    }

    /** The node declaration an expression calls, or null when it is ordinary maths. */
    private Ast.NodeDecl type(Ast.Expr e) {
        if (e instanceof Ast.NodeCall c) return types.get(c.name());
        return e instanceof Ast.Call c && c.args().isEmpty() ? types.get(c.name()) : null;
    }

    private Network.Node shell(String name, Token at, Ast.Expr e) {
        Ast.NodeDecl d = type(e);
        if (d == null) return create(name, at, "value", e);
        Network.Node n = blank(name, at);
        n.type = d.name.text();
        Map<String, Integer> scope = new LinkedHashMap<>();
        for (Ast.Input i : d.inputs) {
            scope.put(i.name().text(), n.inputs.size());
            Network.In in = new Network.In(i.name().text(), i.initial());
            in.want = type(i.type());
            in.text = i.text();
            in.uint = i.uint();
            n.inputs.add(in);
        }
        for (Ast.Output o : d.outputs) {
            Network.Out out = new Network.Out(o.name.text(), net.slots++);
            out.want = type(o.type);
            out.body = o.lambda.body();
            out.scope = scope;
            n.outputs.add(out);
        }
        return n;
    }

    /** Wires the inputs of a shell and puts it next in the running order. */
    private void fill(Network.Node n, Ast.Expr e) { fill(n, e, false); }

    /** plain: n holds a formula, even when e is a single call. */
    private void fill(Network.Node n, Ast.Expr e, boolean plain) {
        Ast.NodeDecl d = plain ? null : type(e);
        if (d != null) {
            List<Token> names = e instanceof Ast.NodeCall c ? c.argNames() : List.of();
            List<Ast.Expr> args = e instanceof Ast.NodeCall c ? c.args() : List.of();
            Set<String> given = new HashSet<>();
            for (int k = 0; k < names.size(); k++) {
                Token t = names.get(k);
                Network.In in = n.inputs.stream().filter(i -> i.name.equals(t.text())).findFirst().orElse(null);
                if (in == null) error(t, "node '" + n.type + "' has no input '" + t.text() + "'");
                else if (!given.add(in.name)) error(t, "input '" + t.text() + "' is given twice");
                else { feed(n, in, args.get(k)); in.at = t; }
            }
            for (Ast.Input i : d.inputs) {
                if (given.contains(i.name().text())) continue;
                if (!i.hasDefault()) error(e.at(), "'" + n.type + "' is missing input '" + i.name().text() + "'");
                else for (Network.In in : n.inputs) if (in.name.equals(i.name().text())) in.source = Network.Source.CONSTANT;
            }
        } else {
            Network.Out o = n.outputs.get(0);
            o.body = rewrite(e, n, o.scope, new HashMap<>());
            if (!failed()) links.check(o.body, o.scope.keySet());
        }
        net.order.add(n);
    }

    private void feed(Network.Node n, Network.In in, Ast.Expr e) {
        if (constant(e)) {
            in.uint = e instanceof Ast.UInt x ? (Long) x.bits() : null;
            if (in.uint == null) in.value = e instanceof Ast.Num x ? x.value() : -((Ast.Num) ((Ast.Unary) e).arg()).value();
            in.source = Network.Source.CONSTANT;
            in.text = null;
            in.at = e.at();
            return;
        }
        Ref r = ref(e, n.name + "_" + in.name);
        if (r != null) join(r, n, in, e.at());
    }

    private void join(Ref r, Network.Node n, Network.In in, Token at) {
        use(r.node);
        in.at = at;
        links.wire(r.node, r.out, label(r), n, in, at);
    }

    private static String label(Ref r) { return r.node.outputs.size() == 1 ? r.node.name : r.node.name + "." + r.out.name; }

    /** Where a value comes from. Maths and nested calls get a node of their own. */
    private Ref ref(Ast.Expr e, String name) {
        if (e instanceof Ast.Var v && named.containsKey(v.name())) return sole(named.get(v.name()), e.at());
        if (e instanceof Ast.Member m) {
            Object n = m.base() instanceof Ast.Var v ? named.get(v.name()) : made(m.base(), name);
            if (n == null) { if (!failed()) error(m.base().at(), "only a let can be followed by '.'"); return null; }
            if (n instanceof Nested x && x.outputs.containsKey(m.port().text())) return first(x.outputs.get(m.port().text()));
            if (n instanceof Network.Node x) for (Network.Out o : x.outputs) if (o.name.equals(m.port().text())) return new Ref(x, o);
            error(m.port(), "'" + m.base().at().text() + "' has no output '" + m.port().text() + "'");
            return null;
        }
        Object n = made(e, name);
        if (n == null && netType(e) != null) return null;
        if (n == null) { Network.Node f = shell(name, null, e); fill(f, e); n = f; }
        return sole(n, e.at());
    }

    private static Ref first(Network.Node n) { return new Ref(n, n.outputs.get(0)); }

    /** Makes the node or net an expression calls; null when it is ordinary maths. */
    private Object made(Ast.Expr e, String name) {
        if (netType(e) != null) {
            Nested n = nest(netType(e), name, e.at());
            if (n != null) fillNested(n, arguments(n, e));
            return n;
        }
        if (type(e) == null) return null;
        Network.Node n = shell(name, null, e);
        fill(n, e);
        return n;
    }

    private Ref sole(Object o, Token at) {
        if (o instanceof Nested x) {
            if (x.outputs.size() == 1) return first(x.outputs.values().iterator().next());
            error(at, "'" + x.name + "' has " + x.outputs.size() + " outputs; write " + x.name + ".output");
            return null;
        }
        Network.Node n = (Network.Node) o;
        if (n.outputs.size() == 1) return new Ref(n, n.outputs.get(0));
        error(at, "'" + n.name + "' has " + n.outputs.size() + " outputs; write " + n.name + ".output");
        return null;
    }

    /** Replaces references inside maths with inputs of node n. */
    private Ast.Expr rewrite(Ast.Expr e, Network.Node n, Map<String, Integer> scope, Map<Integer, Integer> have) {
        boolean local = e instanceof Ast.Var v && named.containsKey(v.name());
        if (local || e instanceof Ast.Member || type(e) != null || netType(e) != null) {
            Ref r = ref(e, n.name + "_part");
            if (r == null) return e;
            Integer k = have.get(r.out.slot);
            if (k == null) {
                have.put(r.out.slot, k = n.inputs.size());
                Network.In in = new Network.In(label(r), 0);
                n.inputs.add(in);
                scope.put("#" + k, k);
                join(r, n, in, e.at());
            }
            return new Ast.Var(e.at(), "#" + k);
        }
        if (e instanceof Ast.NodeCall c) { error(c.at(), "there is no node or net called '" + c.name() + "'"); return e; }
        if (e instanceof Ast.Call c) {
            if (nets.containsKey(c.name())) { error(c.at(), "name the inputs, as in " + c.name() + "(x: ...)"); return e; }
            if (types.containsKey(c.name())) { error(c.at(), "name the inputs, as in " + c.name() + "(" + types.get(c.name()).inputs.stream().map(i -> i.name().text() + ": ...").reduce((a, b) -> a + ", " + b).orElse("") + ")"); return e; }
            return new Ast.Call(c.at(), c.name(), c.args().stream().map(a -> rewrite(a, n, scope, have)).toList());
        }
        if (e instanceof Ast.Unary u) return new Ast.Unary(u.at(), u.op(), rewrite(u.arg(), n, scope, have));
        if (e instanceof Ast.Binary b) return new Ast.Binary(b.at(), b.op(), rewrite(b.left(), n, scope, have), rewrite(b.right(), n, scope, have));
        if (e instanceof Ast.Cond c) return new Ast.Cond(c.at(), rewrite(c.test(), n, scope, have), rewrite(c.yes(), n, scope, have), rewrite(c.no(), n, scope, have));
        return e;
    }

    // ---- order ----
    private void markDelays() {
        Map<Network.Node, Integer> rank = new HashMap<>();
        for (int i = 0; i < net.order.size(); i++) rank.put(net.order.get(i), i);
        for (int i = 0; i < net.wires.size(); i++) {
            Network.Wire w = net.wires.get(i);
            if (w.to() == null || rank.get(w.from()) < rank.get(w.to())) continue;
            net.wires.set(i, new Network.Wire(w.from(), w.to(), w.label(), w.slot(), true));
            Token to = where.get(w.to());
            if (!reaches(w.to(), w.from()) && (to == null || !ast.delays.contains(to.text())))
                links.warn(where.getOrDefault(w.from(), ast.net), "'" + w.from().name + "' is used before this line, so the value from the step before is read; move this line up to avoid that");
        }
    }

    private boolean reaches(Network.Node a, Network.Node b) {
        Set<Network.Node> seen = new HashSet<>(Set.of(a));
        List<Network.Node> todo = new ArrayList<>(List.of(a));
        while (!todo.isEmpty()) {
            Network.Node n = todo.remove(todo.size() - 1);
            if (n == b) return true;
            for (Network.Wire w : net.wires) if (w.from() == n && w.to() != null && seen.add(w.to())) todo.add(w.to());
        }
        return false;
    }
}
