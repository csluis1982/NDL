package ndl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Modules: one file each, so a larger project can be built from several files.
 *
 *   // shapes.ndl                          // main.ndl
 *   module Shapes;                         import Shapes;
 *   type Num = Float;                      type Num = Float;
 *   const SIDES = 4;                       net Main(r: Num = 2) -> (a: Num) {
 *   net Disc(r: Num) -> (area: Num) {          a = Shapes.Disc(r: r) + Shapes.SIDES;
 *       area = PI * r * r;                 }
 *   }
 *
 * "import Shapes;" reads Shapes.ndl from the importing file's folder (the name's case does not
 * matter there). Everything the module declares (types, consts, nodes, funcs and nets) is then
 * known by its full name, Shapes.Disc, or S.Disc after "import Shapes as S;". A module may
 * import other modules; each is read once, and modules may not import each other in a circle.
 *
 * How it works: each module is parsed on its own and its declarations are copied into the
 * importing program with their names, and every use of them inside the module, renamed from
 * Disc to Shapes.Disc. After that the rest of the compiler sees one ordinary program.
 *
 * The positions in a module's tokens are moved by k * BASE for the k-th module read, so that
 * Compiler can tell its messages apart from the main file's: a mistake in a module is reported
 * at the import line, as "in shapes.ndl line 3: ...". Warnings in modules are left out; they
 * show when the module itself is open.
 */
final class Modules {
    static final int BASE = 1 << 24;

    /** The k-th module read (k from 1) came from file, through the import at "at" in the main file. */
    record Origin(String file, Token at) {}

    private static final class Mod {
        final String name;
        final Ast ast;
        /** The names it declares, without "Shapes." in front. */
        final Set<String> names = new HashSet<>(), types = new HashSet<>();
        Mod(String name, Ast ast) {
            this.name = name;
            this.ast = ast;
            for (Ast.NodeDecl d : ast.nodes) names.add(d.name.text());
            for (Ast.Func f : ast.funcs) names.add(f.name().text());
            for (Ast.NetDecl d : ast.nets) { names.add(d.name.text()); if (d.label != null) names.add(d.label.text()); }
            for (Ast.Let c : ast.consts) names.add(c.name().text());
            for (Ast.Let l : ast.lambdas) names.add(l.name().text());
            for (Ast.Alias a : ast.aliases) types.add(a.name().text());
            for (Ast.Record a : ast.records) types.add(a.name().text());
        }
    }

    private final Ast root;
    private final List<Diag> diags;
    private final Map<Path, Mod> byPath = new HashMap<>();
    private final Map<String, Mod> byName = new LinkedHashMap<>();
    private final Map<String, Path> fileOf = new HashMap<>();
    /** Dependencies first. */
    private final List<Mod> order = new ArrayList<>();
    private boolean failed;

    private Modules(Ast root, List<Diag> diags) { this.root = root; this.diags = diags; }

    /** file is the main file, used to find the modules next to it; null means the current folder. */
    static void link(Ast root, List<Diag> diags, Path file) {
        root.noTop = root.nets.isEmpty();
        new Modules(root, diags).run(file);
    }

    private void error(Token at, String msg) { diags.add(Diag.error(at, msg)); failed = true; }

    private void run(Path file) {
        Path dir = folder(file);
        Deque<String> chain = new ArrayDeque<>();
        chain.add(root.module != null ? root.module.text() : file == null ? "this file" : file.getFileName().toString());
        Set<Path> inChain = new HashSet<>();
        if (file != null) try { inChain.add(file.toRealPath()); } catch (IOException e) { /* not saved yet */ }
        for (Ast.Import i : root.imports) load(i, dir, i.name(), chain, inChain);

        // Names in the main file that would hide a module.
        Set<String> called = new HashSet<>();
        for (Ast.Import i : root.imports) called.add((i.alias() == null ? i.name() : i.alias()).text());
        for (Ast.NetDecl d : root.nets) {
            for (Ast.Input i : d.inputs) if (called.contains(i.name().text())) error(i.name(), "'" + i.name().text() + "' is the name of an imported module; choose another name");
            for (Ast.Let l : d.lets) if (called.contains(l.name().text())) error(l.name(), "'" + l.name().text() + "' is the name of an imported module; choose another name");
        }
        if (failed) return;
        if (root.noTop && root.module == null && !root.imports.isEmpty()) {
            error(root.imports.get(0).name(), "the program has no net of its own; an imported module's nets do not run by themselves, so add a net that uses them");
            return;
        }

        Ast all = new Ast();
        for (Mod m : order) copy(m, all);
        // The main file keeps its names; only its uses of modules are checked.
        new Renamer(null, Set.of(), Set.of(), new Mod("", root).names, root.imports).check(root);
        root.nodes.addAll(0, all.nodes);
        root.funcs.addAll(0, all.funcs);
        root.nets.addAll(0, all.nets);
        root.consts.addAll(0, all.consts);
        root.lambdas.addAll(0, all.lambdas);
        root.aliases.addAll(0, all.aliases);
        root.records.addAll(0, all.records);
        root.typesUsed.addAll(0, all.typesUsed);
        Map<Ast.NetDecl, Ast.NetOp> ops = new LinkedHashMap<>(all.netOps);
        ops.putAll(root.netOps);
        root.netOps.clear();
        root.netOps.putAll(ops);
    }

    private static Path folder(Path file) {
        if (file == null) return Path.of("").toAbsolutePath();
        Path p = file.toAbsolutePath().getParent();
        return p == null ? Path.of("").toAbsolutePath() : p;
    }

    /** Shapes.ndl in dir, ignoring case; null when there is none. */
    private static Path find(Path dir, String name) {
        Path exact = dir.resolve(name + ".ndl");
        if (Files.isRegularFile(exact)) return exact;
        try (var files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().equalsIgnoreCase(name + ".ndl") && Files.isRegularFile(f))
                    .sorted().findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private Mod load(Ast.Import imp, Path dir, Token top, Deque<String> chain, Set<Path> inChain) {
        String want = imp.name().text();
        Path file = find(dir, want);
        if (file == null) { error(imp.name(), "cannot find module '" + want + "': there is no " + want + ".ndl in " + dir); return null; }
        Path real;
        try { real = file.toRealPath(); } catch (IOException e) { error(imp.name(), "cannot read " + file + ": " + e.getMessage()); return null; }
        if (inChain.contains(real)) {
            error(imp.name(), "modules cannot import each other in a circle: " + String.join(" -> ", chain) + " -> " + want);
            return null;
        }
        Mod known = byPath.get(real);
        if (known != null) return known;
        String src;
        try { src = Files.readString(real); } catch (IOException e) { error(imp.name(), "cannot read " + file + ": " + e.getMessage()); return null; }

        int k = root.origins.size() + 1;
        if ((long) k * BASE + src.length() > Integer.MAX_VALUE) { error(imp.name(), "too many modules"); return null; }
        root.origins.add(new Origin(file.getFileName().toString(), top));
        List<Diag> parsed = new ArrayList<>();
        Ast a = Parser.parse(src, parsed, k * BASE);
        diags.addAll(parsed);
        if (parsed.stream().anyMatch(Diag::isError)) { failed = true; return null; }
        String shown = file.getFileName().toString();
        if (a.old) { error(imp.name(), shown + " uses the old syntax; a module must use the new one"); return null; }
        if (a.module == null) { error(imp.name(), shown + " is not a module: add the line  module " + want + ";  at its top"); return null; }
        if (!a.module.text().equals(want)) { error(imp.name(), shown + " is module '" + a.module.text() + "', not '" + want + "'"); return null; }
        Path other = fileOf.putIfAbsent(want, real);
        if (other != null && !other.equals(real)) { error(imp.name(), "two different files are module '" + want + "'"); return null; }

        Mod m = new Mod(want, a);
        byPath.put(real, m);
        byName.put(want, m);
        chain.addLast(want);
        inChain.add(real);
        for (Ast.Import i : a.imports) load(i, real.getParent(), top, chain, inChain);
        chain.removeLast();
        inChain.remove(real);
        order.add(m);
        return m;
    }

    // ---- copying a module in, with its names made full ----
    private void copy(Mod m, Ast into) {
        Ast a = m.ast;
        Renamer r = new Renamer(m.name, m.names, m.types, m.names, a.imports);
        r.check(a);
        for (Ast.Let c : a.consts) into.consts.add(new Ast.Let(r.decl(c.name()), r.expr(c.value(), Set.of()), null));
        for (Ast.Let l : a.lambdas) into.lambdas.add(new Ast.Let(r.decl(l.name()), r.expr(l.value(), Set.of())));
        for (Ast.Alias x : a.aliases) into.aliases.add(new Ast.Alias(r.decl(x.name()), r.type(x.target())));
        for (Ast.Record x : a.records) into.records.add(new Ast.Record(r.decl(x.name()), x.fields().stream()
                .map(f -> new Ast.Field(f.name(), r.type(f.type()), r.exprs(f.dims(), Set.of()))).toList()));
        for (Token t : a.typesUsed) into.typesUsed.add(r.type(t));
        for (Ast.NodeDecl d : a.nodes) {
            Ast.NodeDecl n = new Ast.NodeDecl(r.decl(d.name));
            Set<String> local = new HashSet<>();
            for (Ast.Input i : d.inputs) local.add(i.name().text());
            for (Ast.Output o : d.outputs) local.add(o.name.text());
            for (Ast.Input i : d.inputs) n.inputs.add(r.input(i));
            for (Ast.Output o : d.outputs) {
                Ast.Output c = new Ast.Output(o.name);
                c.dims = r.exprs(o.dims, Set.of());
                c.type = o.type == null ? null : r.type(o.type);
                if (o.lambda != null) {
                    Set<String> in = new HashSet<>(local);
                    if (o.lambda.params() != null) o.lambda.params().forEach(p -> in.add(p.text()));
                    c.lambda = new Ast.Lambda(o.lambda.params(), r.expr(o.lambda.body(), in));
                }
                n.outputs.add(c);
            }
            into.nodes.add(n);
        }
        for (Ast.Func f : a.funcs) {
            Set<String> local = new HashSet<>();
            if (f.lambda().params() != null) f.lambda().params().forEach(p -> local.add(p.text()));
            if (f.inputs() != null) f.inputs().forEach(i -> local.add(i.name().text()));
            into.funcs.add(new Ast.Func(r.decl(f.name()), new Ast.Lambda(f.lambda().params(), r.expr(f.lambda().body(), local)),
                    f.inputs() == null ? null : f.inputs().stream().map(r::input).toList(), f.result() == null ? null : r.type(f.result())));
        }
        for (Ast.NetDecl d : a.nets) {
            Ast.NetDecl n = new Ast.NetDecl(d.keyword, d.label == null ? null : r.decl(d.label), r.decl(d.name));
            Set<String> local = new HashSet<>();
            d.inputs.forEach(i -> local.add(i.name().text()));
            d.lets.forEach(l -> local.add(l.name().text()));
            d.outputs.forEach(o -> local.add(o.text()));
            for (Ast.Input i : d.inputs) n.inputs.add(r.input(i));
            d.netInputs.forEach((k, v) -> n.netInputs.put(k, r.use(v)));
            n.outputs.addAll(d.outputs);
            d.outputTypes.forEach((k, v) -> n.outputTypes.put(k, v == null ? null : r.type(v)));
            d.letTypes.forEach((k, v) -> n.letTypes.put(k, r.type(v)));
            d.outputDims.forEach((k, v) -> n.outputDims.put(k, r.exprs(v, Set.of())));
            for (Ast.Let l : d.lets) n.lets.add(new Ast.Let(l.name(), r.expr(l.value(), local), l.dims() == null ? null : r.exprs(l.dims(), Set.of())));
            for (Ast.Let l : d.results) n.results.add(new Ast.Let(l.name(), r.expr(l.value(), local), l.dims()));
            into.nets.add(n);
            Ast.NetOp op = a.netOps.get(d);
            if (op != null) {
                List<Token> args = new ArrayList<>(op.args());
                int nets = op.op().is("split") ? 1 : args.size();
                for (int i = 0; i < Math.min(nets, args.size()); i++) args.set(i, r.use(args.get(i)));
                into.netOps.put(n, new Ast.NetOp(op.keyword(), n.name, op.op(), args));
            }
        }
    }

    /** Renames the names a module declares, and checks the uses of other modules' names. */
    private final class Renamer {
        final String prefix;
        final Set<String> names, types, own;
        final List<Ast.Import> imports;

        /** names and types are renamed; own is what the file declares; imports are what it may use. */
        Renamer(String prefix, Set<String> names, Set<String> types, Set<String> own, List<Ast.Import> imports) {
            this.prefix = prefix; this.names = names; this.types = types; this.own = own; this.imports = imports;
        }

        Token decl(Token t) { return Modules.tok(t, prefix + "." + t.text()); }

        /** A use of a node, func, net or const name outside any local scope. */
        Token use(Token t) {
            if (names.contains(t.text())) return Modules.tok(t, prefix + "." + t.text());
            known(t, t.text(), false);
            return t;
        }

        Token type(Token t) {
            if (t.text().startsWith(Types.REF)) return Modules.tok(t, Types.REF + type(Modules.tok(t, t.text().substring(Types.REF.length()))).text());
            if (types.contains(t.text())) return Modules.tok(t, prefix + "." + t.text());
            known(t, t.text(), true);
            return t;
        }

        /** Shapes.Nope: says which module lacks it, instead of a plain "unknown name". */
        void known(Token at, String name, boolean type) {
            int dot = name.indexOf('.');
            if (dot < 0) {
                // Disc, when only Shapes.Disc exists: say how to write it.
                if (type || own.contains(name)) return;
                for (Ast.Import i : imports) {
                    Mod m = byName.get(i.name().text());
                    if (m != null && m.names.contains(name)) {
                        error(at, "'" + name + "' is in module " + m.name + ": write " + (i.alias() == null ? i.name() : i.alias()).text() + "." + name);
                        return;
                    }
                }
                return;
            }
            Mod m = byName.get(name.substring(0, dot));
            if (m == null) return;
            String rest = name.substring(dot + 1);
            if (type ? !m.types.contains(rest) : !m.names.contains(rest))
                error(at, "module '" + m.name + "' has no " + (type ? "type" : "node, net, func, const or lambda") + " called '" + rest + "'");
        }

        Ast.Input input(Ast.Input i) {
            return new Ast.Input(i.name(), i.initial(), i.hasDefault(), exprs(i.dims(), Set.of()), i.type() == null ? null : type(i.type()), i.text(), i.uint());
        }

        List<Ast.Expr> exprs(List<Ast.Expr> es, Set<String> local) {
            List<Ast.Expr> out = new ArrayList<>();
            for (Ast.Expr e : es) out.add(expr(e, local));
            return out;
        }

        /** local: names bound inside, such as inputs and lets, which are never renamed. */
        Ast.Expr expr(Ast.Expr e, Set<String> local) {
            UnaryOperator<Ast.Expr> in = x -> expr(x, local);
            if (e instanceof Ast.Var v) {
                if (local.contains(v.name())) return v;
                if (names.contains(v.name())) return new Ast.Var(v.at(), prefix + "." + v.name());
                known(v.at(), v.name(), false);
                return v;
            }
            if (e instanceof Ast.Fn f) {
                Set<String> inner = new HashSet<>(local);
                f.params().forEach(p -> inner.add(p.text()));
                return new Ast.Fn(f.at(), f.params(), expr(f.body(), inner));
            }
            if (e instanceof Ast.Apply a) return new Ast.Apply(a.at(), in.apply(a.fn()), a.args().stream().map(in).toList());
            if (e instanceof Ast.Call c) {
                String name = c.name();
                if (names.contains(name)) name = prefix + "." + name;   // a func, net or lambda of the module, even if a local has its name
                else if (!local.contains(name)) known(c.at(), name, false);   // a local may be a lambda
                return new Ast.Call(c.at(), name, c.args().stream().map(in).toList());
            }
            if (e instanceof Ast.NodeCall c) {
                String name = c.name();
                if (names.contains(name)) name = prefix + "." + name;
                else known(c.at(), name, false);
                return new Ast.NodeCall(c.at(), name, c.argNames(), c.args().stream().map(in).toList());
            }
            if (e instanceof Ast.Obj o) return new Ast.Obj(o.at(), type(Modules.tok(o.at(), o.type())).text(), o.names(), o.args().stream().map(in).toList());
            if (e instanceof Ast.With w) return new Ast.With(w.at(), in.apply(w.base()), w.names(), w.args().stream().map(in).toList());
            if (e instanceof Ast.Unary u) return new Ast.Unary(u.at(), u.op(), in.apply(u.arg()));
            if (e instanceof Ast.Binary b) return new Ast.Binary(b.at(), b.op(), in.apply(b.left()), in.apply(b.right()));
            if (e instanceof Ast.Cond c) return new Ast.Cond(c.at(), in.apply(c.test()), in.apply(c.yes()), in.apply(c.no()));
            if (e instanceof Ast.Member m) return new Ast.Member(m.at(), in.apply(m.base()), m.port());
            if (e instanceof Ast.ArrayLit a) return new Ast.ArrayLit(a.at(), a.items().stream().map(in).toList());
            if (e instanceof Ast.Index i) return new Ast.Index(i.at(), in.apply(i.base()), in.apply(i.index()));
            if (e instanceof Ast.Comp c) {
                Set<String> inner = new HashSet<>(local);
                inner.add(c.var().text());
                return new Ast.Comp(c.at(), expr(c.body(), inner), c.var(), in.apply(c.lo()), in.apply(c.hi()));
            }
            return e;
        }

        /** For the main file: no renaming, only "module X has no Y" checks. */
        void check(Ast a) {
            if (prefix != null) return;
            for (Token t : a.typesUsed) type(t);
            for (Ast.Alias x : a.aliases) type(x.target());
            for (Ast.Let c : a.consts) expr(c.value(), Set.of());
            for (Ast.Let l : a.lambdas) expr(l.value(), Set.of());
            for (Ast.NodeDecl d : a.nodes) {
                Set<String> local = new HashSet<>();
                d.inputs.forEach(i -> local.add(i.name().text()));
                for (Ast.Output o : d.outputs) if (o.lambda != null) expr(o.lambda.body(), local);
            }
            for (Ast.Func f : a.funcs) expr(f.lambda().body(), Set.of());
            for (Ast.NetDecl d : a.nets) {
                d.netInputs.values().forEach(this::use);
                Set<String> local = new HashSet<>();
                d.inputs.forEach(i -> local.add(i.name().text()));
                d.lets.forEach(l -> local.add(l.name().text()));
                for (Ast.Let l : d.lets) expr(l.value(), local);
                for (Ast.Let l : d.results) expr(l.value(), local);
            }
            for (Ast.NetOp op : a.netOps.values()) {
                int nets = op.op().is("split") ? 1 : op.args().size();
                for (int i = 0; i < Math.min(nets, op.args().size()); i++) use(op.args().get(i));
            }
        }
    }

    private static Token tok(Token at, String text) {
        return new Token(Token.Kind.IDENT, text, at.line(), at.col(), at.start(), at.end());
    }

    /** A message from code that came from a module, moved to the import line in the main file. */
    static Diag place(Ast root, Diag d) {
        if (d.start() < BASE) return d;
        int k = d.start() / BASE;
        if (k < 1 || k > root.origins.size() || !d.isError()) return null;
        Origin o = root.origins.get(k - 1);
        return Diag.error(o.at(), "in " + o.file() + " line " + d.line() + ": " + d.message());
    }
}
