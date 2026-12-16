package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks names, joins wires to inputs and works out the running order. */
final class Linker {
    private record Pending(Network.Node from, Network.Out out, String label, Token cast, Token at) {}

    private final Ast ast;
    private final List<Diag> diags;
    final Network net = new Network();
    private final Map<String, Network.Node> byName = new HashMap<>();
    private final Map<Network.Node, Token> where = new HashMap<>();

    Linker(Ast ast, List<Diag> diags) { this.ast = ast; this.diags = diags; }

    static Network link(Ast ast, List<Diag> diags) { return new Linker(ast, diags).run(); }

    void error(Token t, String m) { diags.add(Diag.error(t, m)); }
    void warn(Token t, String m) { diags.add(Diag.warn(t, m)); }

    private Network run() {
        declareFuncs();
        declareNodes();
        for (Ast.Func f : ast.funcs) {
            Network.Func nf = net.funcs.get(f.name().text());
            check(nf.body(), new HashSet<>(nf.params()));
        }
        for (Network.Node n : net.nodes)
            for (Network.Out o : n.outputs) if (o.body != null) check(o.body, o.scope.keySet());
        connect();
        schedule();
        checkConnected();
        return net;
    }

    void declareFuncs() {
        for (Ast.Func f : ast.funcs) {
            List<String> ps = names(f.lambda().params());
            if (net.funcs.putIfAbsent(f.name().text(), new Network.Func(f.name().text(), ps, f.lambda().body())) != null)
                error(f.name(), "function '" + f.name().text() + "' is defined twice");
        }
    }

    private List<String> names(List<Token> params) {
        List<String> ps = new ArrayList<>();
        if (params != null) for (Token t : params) {
            if (ps.contains(t.text())) error(t, "parameter '" + t.text() + "' is repeated");
            ps.add(t.text());
        }
        return ps;
    }

    private void declareNodes() {
        for (Ast.NodeDecl d : ast.nodes) {
            if (byName.containsKey(d.name.text())) { error(d.name, "node '" + d.name.text() + "' is defined twice"); continue; }
            Network.Node n = new Network.Node(d.name.text(), net.nodes.size());
            net.nodes.add(n);
            byName.put(n.name, n);
            where.put(n, d.name);
            for (Ast.Input i : d.inputs) {
                if (n.inputs.stream().anyMatch(x -> x.name.equals(i.name().text()))) error(i.name(), "input '" + i.name().text() + "' is repeated");
                else n.inputs.add(new Network.In(i.name().text(), i.initial()));
            }
            if (d.outputs.isEmpty()) warn(d.name, "node '" + n.name + "' has no output");
            for (Ast.Output o : d.outputs) declareOutput(n, o);
        }
    }

    private void declareOutput(Network.Node n, Ast.Output o) {
        if (n.outputs.stream().anyMatch(x -> x.name.equals(o.name.text()))) { error(o.name, "output '" + o.name.text() + "' is repeated"); return; }
        Network.Out out = new Network.Out(o.name.text(), net.slots++);
        n.outputs.add(out);
        out.scope = new LinkedHashMap<>();
        for (int i = 0; i < n.inputs.size(); i++) out.scope.put(n.inputs.get(i).name, i);
        if (o.lambda == null) {
            // "out: g;" takes its formula from FUNC, fed with the node inputs.
            Network.Func f = net.funcs.get(out.name);
            if (f == null) { error(o.name, "output '" + out.name + "' has no formula"); return; }
            List<Ast.Expr> args = new ArrayList<>();
            for (Network.In i : n.inputs) args.add(new Ast.Var(o.name, i.name));
            out.body = new Ast.Call(o.name, out.name, args);
            return;
        }
        out.body = o.lambda.body();
        if (o.lambda.params() == null) return;
        List<String> ps = names(o.lambda.params());
        if (out.scope.keySet().containsAll(ps)) return;
        // Names differ from the inputs, so match them by position.
        if (ps.size() > n.inputs.size()) {
            error(o.name, "'" + out.name + "' takes " + ps.size() + " values but node '" + n.name + "' has " + n.inputs.size() + " inputs");
        }
        for (int i = 0; i < ps.size(); i++) out.scope.put(ps.get(i), Math.min(i, Math.max(0, n.inputs.size() - 1)));
    }

    /** Reports unknown names and wrong argument counts. */
    void check(Ast.Expr e, Set<String> scope) {
        if (e instanceof Ast.NodeCall || e instanceof Ast.Member) error(e.at(), "nodes can only be used inside net");
        else if (e instanceof Ast.Var v) {
            if (scope.contains(v.name()) || v.name().equals("PI")) return;
            Network.Func f = net.funcs.get(v.name());
            if (f == null) error(v.at(), "unknown name '" + v.name() + "'");
            else if (!f.params().isEmpty()) error(v.at(), "'" + v.name() + "' is a function; call it with (...)");
        } else if (e instanceof Ast.Call c) {
            Network.Func f = net.funcs.get(c.name());
            Builtins.Fn b = Builtins.ALL.get(c.name());
            if (f == null && b == null) error(c.at(), "unknown function '" + c.name() + "'");
            else {
                int want = f != null ? f.params().size() : b.arity();
                if (want != c.args().size()) error(c.at(), "'" + c.name() + "' needs " + want + " values but got " + c.args().size());
            }
            for (Ast.Expr a : c.args()) check(a, scope);
        } else if (e instanceof Ast.Unary u) check(u.arg(), scope);
        else if (e instanceof Ast.Binary b) { check(b.left(), scope); check(b.right(), scope); }
        else if (e instanceof Ast.Cond c) { check(c.test(), scope); check(c.yes(), scope); check(c.no(), scope); }
    }

    // ---- wiring ----
    private final Map<Network.Node, List<Pending>> incoming = new LinkedHashMap<>();

    private Network.Node find(Token t) {
        Network.Node n = byName.get(t.text());
        if (n == null) error(t, "there is no node called '" + t.text() + "'");
        return n;
    }

    private Network.Out only(Network.Node n, Token at) {
        if (n.outputs.size() == 1) return n.outputs.get(0);
        error(at, "node '" + n.name + "' has " + n.outputs.size() + " outputs; write output:" + n.name);
        return null;
    }

    private void connect() {
        if (ast.net == null) {
            Token end = ast.nodes.isEmpty() ? new Token(Token.Kind.EOF, "", 1, 1, 0, 0) : ast.nodes.get(0).name;
            error(end, "the program has no NET block");
            return;
        }
        for (Token t : ast.mentioned) find(t);
        for (Ast.Link l : ast.links) {
            Network.Node from = find(l.source());
            boolean leaving = l.target().isTerminal() && !byName.containsKey(l.target().text());
            Network.Node to = leaving ? null : find(l.target());
            if (from == null || to == null && !leaving) continue;
            Network.Out out = null;
            if (l.port() != null) for (Network.Out o : from.outputs) if (o.name.equals(l.port().text())) out = o;
            if (out == null) {
                out = only(from, l.port() != null ? l.port() : l.source());
                if (out == null) continue;
                if (l.port() != null) warn(l.port(), "node '" + from.name + "' has no output '" + l.port().text() + "'; using its only output '" + out.name + "'");
            }
            String label = l.port() != null ? l.port().text() : out.name;
            if (leaving) terminal(from, out, label);
            else incoming.computeIfAbsent(to, k -> new ArrayList<>()).add(new Pending(from, out, label, l.cast(), l.target()));
        }
        for (Ast.Expr e : ast.returns) {
            if (!(e instanceof Ast.Call c) || !byName.containsKey(c.name())) { error(e.at(), "return must call a node, as in: return Sum(1, 2)"); continue; }
            Network.Out o = callNode(c);
            if (o != null) terminal(byName.get(c.name()), o, o.name);
        }
        for (Network.Node n : net.nodes) bind(n, incoming.getOrDefault(n, List.of()));
        if (net.terminals.isEmpty() && diags.stream().noneMatch(Diag::isError)) warn(ast.net, "the network has no output; add a line such as  port:Node => END");
    }

    private final Set<Network.Node> called = new HashSet<>();

    private Network.Out callNode(Ast.Call c) {
        Network.Node n = byName.get(c.name());
        if (!called.add(n)) { error(c.at(), "node '" + n.name + "' is already called; a node exists only once"); return null; }
        if (c.args().size() != n.inputs.size()) { error(c.at(), "node '" + n.name + "' needs " + n.inputs.size() + " values but got " + c.args().size()); return null; }
        for (int i = 0; i < c.args().size(); i++) {
            Ast.Expr a = c.args().get(i);
            Network.In in = n.inputs.get(i);
            if (a instanceof Ast.Call k && byName.containsKey(k.name())) {
                Network.Out o = callNode(k);
                if (o != null) wire(byName.get(k.name()), o, o.name, n, in, k.at());
                continue;
            }
            int before = diags.size();
            check(a, Set.of());
            if (diags.size() > before) continue;
            try {
                in.value = new Evaluator(net).constant(a);
            } catch (SimulationException x) {
                error(a.at(), x.getMessage());
            }
            in.source = Network.Source.CONSTANT;
        }
        return only(n, c.at());
    }

    void terminal(Network.Node from, Network.Out out, String wanted) {
        String label = wanted;
        if (net.terminals.stream().anyMatch(t -> t.label().equals(wanted))) {
            if (net.terminals.stream().anyMatch(t -> t.slot() == out.slot)) return;
            label = from.name + "." + wanted;
        }
        net.terminals.add(new Network.Terminal(label, out.slot));
        net.wires.add(new Network.Wire(from, null, label, out.slot, false));
    }

    void wire(Network.Node from, Network.Out o, String label, Network.Node to, Network.In in, Token at) {
        if (in.source != Network.Source.EXTERNAL) {
            error(at, "input '" + to.name + "." + in.name + "' already has a source");
            return;
        }
        in.source = Network.Source.WIRE;
        in.slot = o.slot;
        net.wires.add(new Network.Wire(from, to, label, o.slot, false));
    }

    private static String stem(String s, String suffix) {
        return s.endsWith(suffix) ? s.substring(0, s.length() - suffix.length()) : s;
    }

    private void bind(Network.Node n, List<Pending> todo) {
        List<Pending> left = new ArrayList<>();
        for (Pending w : todo) {
            if (w.cast == null) { left.add(w); continue; }
            Network.In in = n.inputs.stream().filter(i -> i.name.equals(w.cast.text())).findFirst().orElse(null);
            if (in == null) error(w.cast, "node '" + n.name + "' has no input '" + w.cast.text() + "'");
            else wire(w.from, w.out, w.label, n, in, w.cast);
        }
        // Names first: exact, then ignoring case, then x_next feeding x.
        for (int rule = 0; rule < 3; rule++) {
            List<Pending> rest = new ArrayList<>();
            for (Pending w : left) {
                Network.In hit = null;
                for (Network.In i : n.inputs) {
                    boolean same = rule == 0 ? i.name.equals(w.label) : rule == 1 ? i.name.equalsIgnoreCase(w.label)
                            : w.label.endsWith("_next") && i.name.equals(stem(w.label, "_next"));
                    if (same && (hit == null) && (rule == 0 || i.source == Network.Source.EXTERNAL)) hit = i;
                }
                if (hit == null) rest.add(w);
                else wire(w.from, w.out, w.label, n, hit, w.at);
            }
            left = rest;
        }
        // x_prev remembers this node's own x_next.
        for (Network.In i : n.inputs) {
            if (i.source != Network.Source.EXTERNAL || !i.name.endsWith("_prev")) continue;
            for (Network.Out o : n.outputs)
                if (o.name.equals(stem(i.name, "_prev") + "_next") && i.source == Network.Source.EXTERNAL) wire(n, o, o.name, n, i, where.get(n));
        }
        // t and dt come from the simulator clock.
        for (Network.In i : n.inputs) {
            if (i.source != Network.Source.EXTERNAL) continue;
            if (i.name.equals("t")) i.source = Network.Source.TIME;
            if (i.name.equals("dt")) i.source = Network.Source.DT;
        }
        // Whatever remains is matched in written order.
        List<Network.In> free = n.inputs.stream().filter(i -> i.source == Network.Source.EXTERNAL).toList();
        for (int k = 0; k < left.size(); k++) {
            Pending w = left.get(k);
            if (k >= free.size()) { error(w.at, "no free input on '" + n.name + "' for '" + w.label + "'"); continue; }
            if (free.size() > left.size())
                warn(w.at, "'" + w.label + "' matches no input name, so it feeds '" + free.get(k).name + "'; write => (input) " + n.name + " to choose");
            wire(w.from, w.out, w.label, n, free.get(k), w.at);
        }
    }

    // ---- order ----
    private void schedule() {
        Map<Network.Node, List<Network.Node>> next = new HashMap<>();
        Set<Network.Node> fed = new HashSet<>();
        for (Network.Wire w : net.wires) {
            if (w.to() == null) continue;
            next.computeIfAbsent(w.from(), k -> new ArrayList<>()).add(w.to());
            if (w.to() != w.from()) fed.add(w.to());
        }
        Set<Network.Node> seen = new HashSet<>();
        List<Network.Node> post = new ArrayList<>();
        for (Network.Node n : net.nodes) if (!fed.contains(n)) visit(n, next, seen, post);
        for (Network.Node n : net.nodes) visit(n, next, seen, post);
        java.util.Collections.reverse(post);
        net.order.addAll(post);
        Map<Network.Node, Integer> rank = new HashMap<>();
        for (int i = 0; i < post.size(); i++) rank.put(post.get(i), i);
        net.wires.replaceAll(w -> w.to() != null && rank.get(w.from()) >= rank.get(w.to())
                ? new Network.Wire(w.from(), w.to(), w.label(), w.slot(), true) : w);
    }

    /** Depth-first search with its own stack, so long chains are safe. */
    private static void visit(Network.Node root, Map<Network.Node, List<Network.Node>> next, Set<Network.Node> seen, List<Network.Node> post) {
        if (!seen.add(root)) return;
        List<Network.Node> path = new ArrayList<>(List.of(root));
        List<Integer> at = new ArrayList<>(List.of(0));
        while (!path.isEmpty()) {
            int top = path.size() - 1;
            List<Network.Node> kids = next.getOrDefault(path.get(top), List.of());
            if (at.get(top) < kids.size()) {
                Network.Node k = kids.get(at.set(top, at.get(top) + 1));
                if (seen.add(k)) { path.add(k); at.add(0); }
            } else {
                post.add(path.remove(top));
                at.remove(top);
            }
        }
    }

    void checkConnected() {
        if (net.nodes.size() < 2 || ast.net == null) return;
        int[] parent = new int[net.nodes.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        int groups = parent.length;
        for (Network.Wire w : net.wires) {
            if (w.to() == null) continue;
            int a = root(parent, w.from().index), b = root(parent, w.to().index);
            if (a != b) { parent[a] = b; groups--; }
        }
        if (groups > 1) warn(ast.net, "the network is in " + groups + " separate parts");
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) i = parent[i] = parent[parent[i]];
        return i;
    }
}
