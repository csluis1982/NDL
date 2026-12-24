package ndl;

import java.util.ArrayList;
import java.util.List;

/** Recursive-descent parser. After a mistake it skips to the next block and carries on. */
final class Parser {
    private static final class Fail extends RuntimeException {
        Fail() { super(null, null, false, false); }
    }

    private final List<Token> toks = new ArrayList<>();
    private final List<Diag> diags;
    private final Ast ast = new Ast();
    private int p;
    private boolean expressionOnly;
    /** The names this file knows modules by (its imports and their "as" names) -> module name. */
    private final java.util.Map<String, String> modules = new java.util.HashMap<>();

    private Parser(String src, List<Diag> diags) { this(src, diags, 0); }

    /** offset moves every position, so that code from another file can be told apart (see Modules). */
    private Parser(String src, List<Diag> diags, int offset) {
        this.diags = diags;
        for (Token t0 : Lexer.scan(src)) {
            Token t = offset == 0 ? t0 : new Token(t0.kind(), t0.text(), t0.line(), t0.col(), t0.start() + offset, t0.end() + offset);
            if (t.kind() == Token.Kind.BAD) {
                diags.add(Diag.error(t, t.text().startsWith("/*") ? "this comment is never closed with */"
                        : t.text().startsWith("\"") ? "this string is never closed with \" on its line"
                        : Character.isDigit(t.text().charAt(0)) ? "number is too large"
                        : "unexpected character '" + t.text() + "'"));
            } else if (t.kind() != Token.Kind.COMMENT) toks.add(t);
        }
    }

    static Ast parse(String src, List<Diag> diags) { return new Parser(src, diags).program(); }

    static Ast parse(String src, List<Diag> diags, int offset) { return new Parser(src, diags, offset).program(); }

    /** Parses one expression on its own, such as a simulator input. Returns null on error. */
    static Ast.Expr parseExpr(String src, List<Diag> diags) {
        Parser x = new Parser(src, diags);
        x.expressionOnly = true;
        if (!diags.isEmpty()) return null;
        try {
            Ast.Expr e = x.expr();
            if (x.cur().kind() != Token.Kind.EOF) throw x.fail("unexpected '" + x.cur().text() + "'");
            return e;
        } catch (Fail f) {
            return null;
        }
    }

    // ---- helpers ----
    private Token cur() { return toks.get(p); }
    private Token peek(int n) { return toks.get(Math.min(p + n, toks.size() - 1)); }
    private Token next() { Token t = cur(); if (p < toks.size() - 1) p++; return t; }
    private boolean accept(String s) { if (cur().isSym(s)) { next(); return true; } return false; }
    private Fail fail(String msg) { diags.add(Diag.error(cur(), msg)); return new Fail(); }
    private String shown() { return cur().kind() == Token.Kind.EOF ? "end of file" : "'" + cur().text() + "'"; }
    private void expect(String s) { if (!accept(s)) throw fail("expected '" + s + "' but found " + shown()); }
    private Token ident(String what) {
        if (cur().kind() != Token.Kind.IDENT) throw fail("expected " + what + " but found " + shown());
        return next();
    }

    /** A name that may belong to an imported module: Shapes.Disc, or S.Disc after "import Shapes as S".
     *  The token it gives always says Shapes.Disc, and covers the whole of what was written. */
    private Token qualified(String what) {
        Token t = ident(what);
        String m = modules.get(t.text());
        if (m == null || !cur().isSym(".") || peek(1).kind() != Token.Kind.IDENT) return t;
        next();
        Token n = next();
        return new Token(Token.Kind.IDENT, m + "." + n.text(), t.line(), t.col(), t.start(), n.end());
    }

    /** Num, Tree or Ref Tree. A reference is one token, "Ref Tree", that covers both words. */
    private Token typeName() {
        if (!cur().is("Ref") || peek(1).kind() != Token.Kind.IDENT) return qualified("a type");
        Token kw = next(), t = qualified("a type");
        return new Token(Token.Kind.IDENT, "Ref " + t.text(), kw.line(), kw.col(), kw.start(), t.end());
    }

    private boolean moduleLine() { return cur().is("module") && peek(1).kind() == Token.Kind.IDENT && peek(2).isSym(";"); }
    private boolean importLine() { return cur().is("import") && peek(1).kind() == Token.Kind.IDENT && (peek(2).isSym(";") || peek(2).is("as")); }

    /** net X = compare( */
    private boolean netOp() {
        return cur().is("net") && peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("=");
    }

    /** net A Sort4( */
    private boolean labelledNet() {
        return cur().is("net") && peek(1).kind() == Token.Kind.IDENT && peek(2).kind() == Token.Kind.IDENT && peek(3).isSym("(");
    }

    private static boolean isLambda(Token t) { return t.isSym("\\") || t.isSym("λ"); }

    /** square = \x. x * x;  or  inc = add(1);  (no other line of the new syntax starts "name =") */
    private boolean lambdaLine() { return cur().kind() == Token.Kind.IDENT && peek(1).isSym("=") && !cur().isWord("net"); }

    private boolean startsBlock() {
        Token t = cur();
        if (lambdaLine()) return true;
        if (t.is("type") || t.is("const")) return peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("=");
        if (t.is("node") || t.is("func") || t.is("net")) {
            if (peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("(")) return true;
        }
        if (labelledNet() || netOp() || moduleLine() || importLine()) return true;
        if (t.isWord("node")) return peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("{");
        if (t.isWord("func")) return peek(1).isSym("{");
        if (t.isWord("net")) return peek(1).isSym("{") || peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("{");
        return false;
    }

    // ---- blocks ----
    /** True once something other than module and import lines has been read. */
    private boolean started;

    private Ast program() {
        while (cur().kind() != Token.Kind.EOF) {
            try {
                boolean signature = peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("(");
                boolean header = moduleLine() || importLine();
                if (!header) started = true;
                if (moduleLine()) { mode(true); moduleName(); }
                else if (importLine()) { mode(true); importModule(); }
                else if (lambdaLine()) { mode(true); lambdaDef(); }
                else if (cur().is("type")) { mode(true); alias(); }
                else if (cur().is("const") && peek(1).kind() == Token.Kind.IDENT && peek(2).isSym("=")) { mode(true); constant(); }
                else if (signature && cur().is("node")) { mode(true); newNode(); }
                else if (signature && cur().is("func")) { mode(true); newFunc(); }
                else if ((signature || labelledNet()) && cur().is("net")) { mode(true); newNet(); }
                else if (netOp()) { mode(true); netOperation(); }
                else if (cur().isWord("node")) { mode(false); node(); }
                else if (cur().isWord("func")) { mode(false); func(); }
                else if (cur().isWord("net")) { mode(false); net(); }
                else throw fail("expected type, const, node, func, net or a lambda (name = \\x. ...) but found " + shown());
            } catch (Fail f) {
                next();
                while (cur().kind() != Token.Kind.EOF && !startsBlock()) next();
            }
        }
        return ast;
    }

    private void mode(boolean modern) {
        if (modern ? ast.old : ast.modern) diags.add(Diag.error(cur(), "a file cannot mix the old and new syntax"));
        if (modern) ast.modern = true; else ast.old = true;
    }

    // ---- new syntax ----
    /** module Shapes; */
    private void moduleName() {
        Token kw = next();
        Token name = next();
        next();
        if (started || !ast.imports.isEmpty() || ast.module != null)
            diags.add(Diag.error(kw, "'module " + name.text() + ";' must be the first line of the file, before any import"));
        else if (name.text().contains("$")) diags.add(Diag.error(name, "a module name cannot contain '$'"));
        else ast.module = name;
    }

    /** import Shapes;   import Shapes as S; */
    private void importModule() {
        Token kw = next();
        Token name = next();
        Token as = null;
        if (cur().is("as")) { next(); as = ident("a short name for the module"); }
        expect(";");
        if (started) { diags.add(Diag.error(kw, "imports go at the top of the file, before any type, const, node, func or net")); return; }
        for (Ast.Import i : ast.imports)
            if (i.name().text().equals(name.text())) { diags.add(Diag.error(name, "module '" + name.text() + "' is imported twice")); return; }
        String called = (as == null ? name : as).text();
        if (modules.containsKey(called)) { diags.add(Diag.error(as == null ? name : as, "'" + called + "' already names a module")); return; }
        modules.put(called, name.text());
        ast.imports.add(new Ast.Import(name, as));
    }

    private void alias() {
        next();
        Token name = ident("a type name");
        expect("=");
        if (cur().isSym("{")) ast.records.add(new Ast.Record(name, recordFields()));
        else ast.aliases.add(new Ast.Alias(name, typeName()));
        expect(";");
    }

    /** { key: Num, left: Ref Tree } */
    private List<Ast.Field> recordFields() {
        expect("{");
        List<Ast.Field> fs = new ArrayList<>();
        while (!cur().isSym("}")) {
            Token name = ident("a field name");
            expect(":");
            Token type = typeName();
            ast.typesUsed.add(type);
            fs.add(new Ast.Field(name, type, dims()));
            if (!accept(",")) break;
        }
        expect("}");
        return fs;
    }

    /** { key: 8, left: none } after the name of a type or after "with"; the values go to args. */
    private List<Token> values(List<Ast.Expr> args) {
        expect("{");
        List<Token> names = new ArrayList<>();
        while (!cur().isSym("}")) {
            names.add(ident("a field name"));
            expect(":");
            args.add(expr());
            if (!accept(",")) break;
        }
        expect("}");
        return names;
    }

    /** square = \x. x * x; */
    private void lambdaDef() {
        Token name = next();
        next();
        ast.lambdas.add(new Ast.Let(name, expr()));
        expect(";");
    }

    /** const N = 3; */
    private void constant() {
        next();
        Token name = ident("a name");
        expect("=");
        ast.consts.add(new Ast.Let(name, expr()));
        expect(";");
    }

    /** The sizes after a type, as in Num[2][3]. */
    private List<Ast.Expr> dims() {
        List<Ast.Expr> ds = new ArrayList<>();
        while (accept("[")) { ds.add(expr()); expect("]"); }
        return ds;
    }

    /** (a: Num, b: Num = 2) */
    private List<Ast.Input> signature(boolean defaults) { return signature(defaults, null); }

    /** nets collects inputs written "a: net A"; null forbids them. */
    private List<Ast.Input> signature(boolean defaults, java.util.Map<String, Token> nets) {
        expect("(");
        List<Ast.Input> xs = new ArrayList<>();
        if (!cur().isSym(")")) do {
            Token name = ident("a name");
            expect(":");
            if (cur().is("net") && peek(1).kind() == Token.Kind.IDENT) {
                if (nets == null) throw fail("only the inputs of a net can be nets");
                next();
                nets.put(name.text(), qualified("a net name"));
                if (cur().isSym("[")) throw fail("an input cannot be an array of nets");
                xs.add(new Ast.Input(name, 1.0, false));
                continue;
            }
            Token type = typeName();
            ast.typesUsed.add(type);
            List<Ast.Expr> ds = dims();
            boolean has = defaults && accept("=");
            double v = 1.0;
            String text = null;
            Long uint = null;
            if (has && cur().kind() == Token.Kind.UINT) { uint = UInts.parse(next().text()); v = UInts.toFloat(UInts.box(uint)); }
            else if (has && cur().kind() == Token.Kind.STRING) { text = unquote(next()); v = 0; }
            else if (has && (cur().is("true") || cur().is("false"))) v = next().is("true") ? 1 : 0;
            else if (has && cur().is("none")) { next(); v = Ast.Input.NONE; }
            else if (has) v = number();
            xs.add(new Ast.Input(name, v, has, ds, type, text, uint));
        } while (accept(","));
        expect(")");
        return xs;
    }

    private double number() {
        boolean neg = accept("-");
        if (cur().kind() != Token.Kind.NUMBER) throw fail("expected a number but found " + shown());
        double v = Double.parseDouble(next().text());
        return neg ? -v : v;
    }

    /** Fills in the formula of each declared output. */
    private void body(List<Ast.Output> outs) {
        expect("{");
        while (!accept("}")) {
            Token name = ident("an output name");
            expect("=");
            Ast.Expr e = expr();
            expect(";");
            Ast.Output o = outs.stream().filter(x -> x.name.text().equals(name.text())).findFirst().orElse(null);
            if (o == null) diags.add(Diag.error(name, "'" + name.text() + "' is not an output"));
            else if (o.lambda != null) diags.add(Diag.error(name, "'" + name.text() + "' is set twice"));
            else o.lambda = new Ast.Lambda(null, e);
        }
        for (Ast.Output o : outs) if (o.lambda == null) diags.add(Diag.error(o.name, "output '" + o.name.text() + "' is never set"));
    }

    private void newNode() {
        next();
        Ast.NodeDecl n = new Ast.NodeDecl(next());
        n.inputs.addAll(signature(true));
        expect("->");
        for (Ast.Input o : signature(false)) {
            Ast.Output out = new Ast.Output(o.name());
            out.dims = o.dims();
            out.type = o.type();
            n.outputs.add(out);
        }
        body(n.outputs);
        ast.nodes.add(n);
    }

    private void newFunc() {
        next();
        Token name = next();
        List<Ast.Input> ins = signature(false);
        List<Token> ps = ins.stream().map(Ast.Input::name).toList();
        expect("->");
        List<Ast.Output> outs = new ArrayList<>();
        Token arrow = cur();
        Token result = null;
        for (Ast.Input o : signature(false)) {
            if (!o.dims().isEmpty()) diags.add(Diag.error(o.name(), "a func gives one value, not an array; use a node"));
            outs.add(new Ast.Output(o.name()));
            result = o.type();
        }
        if (outs.size() != 1) { diags.add(Diag.error(arrow, "a func has exactly one output")); throw new Fail(); }
        body(outs);
        if (outs.get(0).lambda != null) ast.funcs.add(new Ast.Func(name, new Ast.Lambda(ps, outs.get(0).lambda.body()), ins, result));
    }

    private void newNet() {
        Token kw = next();
        Token label = peek(1).isSym("(") ? null : next();
        Ast.NetDecl d = new Ast.NetDecl(kw, label, next());
        ast.net = kw;
        d.inputs.addAll(signature(true, d.netInputs));
        expect("->");
        for (Ast.Input o : signature(false)) {
            d.outputs.add(o.name());
            d.outputTypes.put(o.name().text(), o.type());
            if (!o.dims().isEmpty()) d.outputDims.put(o.name().text(), o.dims());
        }
        expect("{");
        while (!accept("}")) {
            boolean let = cur().is("let") && peek(1).kind() == Token.Kind.IDENT;
            if (let) next();
            Token name = ident("let or an output name");
            List<Ast.Expr> ds = null;
            if (let && accept(":")) {
                Token type = typeName();
                ast.typesUsed.add(type);
                d.letTypes.put(name.text(), type);
                ds = dims();
            }
            expect("=");
            (let ? d.lets : d.results).add(new Ast.Let(name, expr(), ds));
            expect(";");
        }
        ast.nets.add(d);
    }

    /** net Check = compare(A, B);   net Both = merge(A, B);   net Half = split(Both, out1, out2); */
    private void netOperation() {
        Token kw = next();
        Token name = ident("a net name");
        expect("=");
        Token op = ident("compare, merge or split");
        if (!op.is("compare") && !op.is("merge") && !op.is("split")) {
            diags.add(Diag.error(op, "expected compare, merge or split but found '" + op.text() + "'"));
            throw new Fail();
        }
        expect("(");
        List<Token> args = new ArrayList<>();
        if (!cur().isSym(")")) do args.add(args.isEmpty() || !op.is("split") ? qualified("a net name") : ident("an output name")); while (accept(","));
        expect(")");
        expect(";");
        Ast.NetDecl d = new Ast.NetDecl(kw, null, name);
        ast.net = kw;
        ast.nets.add(d);
        ast.netOps.put(d, new Ast.NetOp(kw, name, op, args));
    }

    // ---- old syntax ----
    private void node() {
        next();
        Ast.NodeDecl n = new Ast.NodeDecl(ident("a node name"));
        expect("{");
        while (!accept("}")) {
            if (cur().isWord("in") && peek(1).isSym(":")) {
                next(); next();
                if (cur().kind() == Token.Kind.IDENT) {
                    do {
                        Token name = ident("an input name");
                        double v = 0;
                        boolean set = accept("=");
                        if (set) {
                            boolean neg = accept("-");
                            if (cur().kind() != Token.Kind.NUMBER) throw fail("a starting value must be a number");
                            v = Double.parseDouble(next().text());
                            if (neg) v = -v;
                        }
                        n.inputs.add(new Ast.Input(name, set ? v : 1.0, set));
                    } while (accept(","));
                }
                expect(";");
            } else if (cur().isWord("out") && peek(1).isSym(":")) {
                next(); next();
                do {
                    Ast.Output o = new Ast.Output(ident("an output name"));
                    if (accept("=")) o.lambda = lambda();
                    n.outputs.add(o);
                } while (accept(","));
                expect(";");
            } else if (cur().kind() == Token.Kind.IDENT && peek(1).isSym("(")) {
                Token name = next();
                Ast.Lambda l = new Ast.Lambda(params(), arrowBody());
                Ast.Output o = n.outputs.stream().filter(x -> x.name.text().equals(name.text())).findFirst().orElse(null);
                if (o == null) n.outputs.add(o = new Ast.Output(name));
                o.lambda = l;
                expect(";");
            } else throw fail("expected 'in:', 'out:' or '}' but found " + shown());
        }
        ast.nodes.add(n);
    }

    private void func() {
        next();
        expect("{");
        while (!accept("}")) {
            if (cur().isWord("def") && peek(1).kind() == Token.Kind.IDENT) {
                next();
                do ident("a symbol name"); while (accept(","));
            } else {
                Token name = ident("a function name");
                if (cur().isSym("(")) ast.funcs.add(new Ast.Func(name, new Ast.Lambda(params(), arrowBody())));
                else { expect("="); ast.funcs.add(new Ast.Func(name, lambda())); }
            }
            if (!accept(";") && !cur().isSym("}")) throw fail("expected ';' but found " + shown());
        }
    }

    private void net() {
        Token kw = next();
        if (ast.net != null) diags.add(Diag.error(kw, "only one NET block is allowed"));
        ast.net = kw;
        if (cur().kind() == Token.Kind.IDENT) next();
        expect("{");
        while (!accept("}")) {
            if (cur().isWord("return")) {
                next();
                ast.returns.add(expr());
            } else if (cur().isWord("node") && peek(1).kind() == Token.Kind.IDENT) {
                next();
                do ast.mentioned.add(ident("a node name")); while (accept(","));
            } else {
                Token port = null, source = ident("a connection");
                if (accept(":")) { port = source; source = ident("a node name"); }
                if (!accept("=>") && !accept("->")) throw fail("expected '=>' or '->' but found " + shown());
                Token cast = null;
                if (accept("(")) { cast = ident("an input name"); expect(")"); }
                ast.links.add(new Ast.Link(port, source, cast, ident("a node name or END")));
            }
            accept(";");
        }
    }

    // ---- lambdas and expressions ----
    private List<Token> params() {
        expect("(");
        List<Token> ps = new ArrayList<>();
        if (!cur().isSym(")")) do ps.add(ident("a parameter name")); while (accept(","));
        expect(")");
        return ps;
    }

    private Ast.Expr arrowBody() {
        expect("=>");
        return expr();
    }

    private Ast.Lambda lambda() {
        if (cur().kind() == Token.Kind.IDENT && peek(1).isSym("=>")) {
            List<Token> one = List.of(next());
            return new Ast.Lambda(one, arrowBody());
        }
        if (cur().isSym("(")) {
            int i = 1;
            while (peek(i).kind() == Token.Kind.IDENT || peek(i).isSym(",")) i++;
            if (peek(i).isSym(")") && peek(i + 1).isSym("=>")) return new Ast.Lambda(params(), arrowBody());
        }
        return new Ast.Lambda(null, expr());
    }

    private static final String[][] LEVELS = {
        {"||"}, {"&&"}, {"==", "!="}, {"<", "<=", ">", ">="}, {"+", "-"}, {"*", "/", "%"}
    };

    Ast.Expr expr() {
        Ast.Expr test = binary(0);
        if (!cur().isSym("?")) return test;
        Token at = next();
        Ast.Expr yes = expr();
        expect(":");
        return new Ast.Cond(at, test, yes, expr());
    }

    private Ast.Expr binary(int level) {
        if (level == LEVELS.length) return unary();
        Ast.Expr left = binary(level + 1);
        while (true) {
            boolean hit = false;
            for (String op : LEVELS[level]) {
                if (!cur().isSym(op)) continue;
                Token at = next();
                left = new Ast.Binary(at, op, left, binary(level + 1));
                hit = true;
                break;
            }
            if (!hit) return left;
        }
    }

    private Ast.Expr unary() {
        if (cur().isSym("-") || cur().isSym("!")) {
            Token at = next();
            return new Ast.Unary(at, at.text(), unary());
        }
        Ast.Expr base = primary();
        while (cur().isSym(".") || cur().isSym("[") || cur().isSym("(") || cur().is("with") && peek(1).isSym("{")) {
            if (cur().is("with")) {
                if (!ast.modern) throw fail(expressionOnly ? "objects cannot be used here" : "objects need the new syntax");
                Token at = next();
                List<Ast.Expr> args = new ArrayList<>();
                List<Token> names = values(args);
                base = new Ast.With(at, base, names, args);
                continue;
            }
            if (accept(".")) { Token port = ident("an output name"); base = new Ast.Member(port, base, port); continue; }
            if (cur().isSym("(")) {
                Token at = next();
                List<Ast.Expr> args = new ArrayList<>();
                if (!cur().isSym(")")) do args.add(expr()); while (accept(","));
                expect(")");
                base = new Ast.Apply(at, base, args);
                continue;
            }
            Token at = arrays();
            Ast.Expr i = expr();
            expect("]");
            base = new Ast.Index(at, base, i);
        }
        if (!cur().isSym("^")) return base;
        Token at = next();
        return new Ast.Binary(at, "^", base, unary());
    }

    private Ast.Expr primary() {
        Token t = cur();
        if (t.kind() == Token.Kind.NUMBER) { next(); return new Ast.Num(t, Double.parseDouble(t.text())); }
        if (t.kind() == Token.Kind.UINT) {
            if (expressionOnly) throw fail("a UInt such as " + t.text() + " cannot be used here");
            if (!ast.modern) throw fail("a UInt such as " + t.text() + " needs the new syntax");
            return new Ast.UInt(next(), UInts.parse(t.text()));
        }
        if (t.kind() == Token.Kind.STRING) {
            if (expressionOnly) throw fail("strings cannot be used here");
            if (!ast.modern) throw fail("strings need the new syntax");
            return new Ast.Str(next(), unquote(t));
        }
        if ((t.is("true") || t.is("false")) && (ast.modern || expressionOnly)) { next(); return new Ast.Bool(t, t.is("true")); }
        if (accept("(")) { Ast.Expr e = expr(); expect(")"); return e; }
        if (t.isSym("[")) return array();
        if (isLambda(t)) return fn();
        if (t.kind() != Token.Kind.IDENT) throw fail("expected a value but found " + shown());
        t = qualified("a value");
        if (cur().isSym("{") && ast.modern && !expressionOnly) {
            List<Ast.Expr> args = new ArrayList<>();
            List<Token> names = values(args);
            return new Ast.Obj(t, t.text(), names, args);
        }
        if (!accept("(")) return new Ast.Var(t, t.text());
        List<Ast.Expr> args = new ArrayList<>();
        if (cur().kind() == Token.Kind.IDENT && peek(1).isSym(":")) {
            List<Token> names = new ArrayList<>();
            do { names.add(ident("an input name")); expect(":"); args.add(expr()); } while (accept(","));
            expect(")");
            return new Ast.NodeCall(t, t.text(), names, args);
        }
        if (!cur().isSym(")")) do {
            Ast.Expr a = expr();
            if (args.isEmpty() && startsFor()) { Token at = arrays(); args.add(comprehension(at, a)); break; }
            args.add(a);
        } while (accept(","));
        expect(")");
        return new Ast.Call(t, t.text(), args);
    }

    /** \x. body,  \x y. body  or  λx. body: the body goes as far to the right as it can. */
    private Ast.Expr fn() {
        if (expressionOnly) throw fail("lambdas cannot be used here");
        if (!ast.modern) throw fail("lambdas need the new syntax");
        Token at = next();
        List<Token> ps = new ArrayList<>();
        do {
            Token x = ident("a parameter name");
            if (ps.stream().anyMatch(q -> q.text().equals(x.text()))) diags.add(Diag.error(x, "'" + x.text() + "' is a parameter twice"));
            ps.add(x);
        } while (cur().kind() == Token.Kind.IDENT);
        if (!accept(".")) throw fail("expected '.' after the parameters of a lambda, as in \\x. x * x, but found " + shown());
        return new Ast.Fn(at, ps, expr());
    }

    /** The text between the quotes, with \" \\ \n and \t turned into the characters they stand for. */
    private String unquote(Token t) {
        String q = t.text();
        StringBuilder b = new StringBuilder();
        for (int i = 1; i < q.length() - 1; i++) {
            char c = q.charAt(i);
            if (c != '\\') { b.append(c); continue; }
            char d = q.charAt(++i);
            switch (d) {
                case 'n' -> b.append('\n');
                case 't' -> b.append('\t');
                case '"', '\\' -> b.append(d);
                default -> diags.add(Diag.error(t, "unknown escape '\\" + d + "' in a string; use \\n, \\t, \\\" or \\\\"));
            }
        }
        return b.toString();
    }

    /** Arrays belong to the new syntax. Returns the '[' or 'for' token, already read. */
    private Token arrays() {
        if (!ast.modern) throw fail(expressionOnly ? "arrays cannot be used here" : "arrays need the new syntax");
        return next();
    }

    private boolean startsFor() { return cur().is("for") && peek(1).kind() == Token.Kind.IDENT && peek(2).is("in"); }

    /** [a, b] or [x * 2 for i in 0..n] or [0..n], which is short for [i for i in 0..n] */
    private Ast.Expr array() {
        Token at = arrays();
        List<Ast.Expr> items = new ArrayList<>();
        if (accept("]")) return new Ast.ArrayLit(at, items);
        Ast.Expr first = expr();
        if (startsFor()) {
            next();
            Ast.Expr c = comprehension(at, first);
            expect("]");
            return c;
        }
        if (accept("..")) {
            Token var = new Token(Token.Kind.IDENT, "[..]", at.line(), at.col(), at.start(), at.end());   // no program can use this name
            Ast.Expr c = new Ast.Comp(at, new Ast.Var(var, var.text()), var, first, expr());
            expect("]");
            return c;
        }
        items.add(first);
        while (accept(",")) items.add(expr());
        expect("]");
        return new Ast.ArrayLit(at, items);
    }

    /** The part after "for": i in lo..hi */
    private Ast.Expr comprehension(Token at, Ast.Expr body) {
        Token var = ident("a name");
        if (!cur().is("in")) throw fail("expected 'in' but found " + shown());
        next();
        Ast.Expr lo = expr();
        expect("..");
        return new Ast.Comp(at, body, var, lo, expr());
    }
}
