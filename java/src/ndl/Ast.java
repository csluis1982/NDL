package ndl;

import java.util.ArrayList;
import java.util.List;

/** The syntax tree, exactly as written in the source. */
final class Ast {
    interface Expr { Token at(); }
    record Num(Token at, double value) implements Expr {}
    /** 17u or 0xff: a whole number of 64 bits, with no sign. */
    record UInt(Token at, long bits) implements Expr {}
    /** "text", already unescaped. Types turns it into the number of the string in a table. */
    record Str(Token at, String value) implements Expr {}
    /** true or false */
    record Bool(Token at, boolean value) implements Expr {}
    record Var(Token at, String name) implements Expr {}
    record Call(Token at, String name, List<Expr> args) implements Expr {}
    record Unary(Token at, String op, Expr arg) implements Expr {}
    record Binary(Token at, String op, Expr left, Expr right) implements Expr {}
    record Cond(Token at, Expr test, Expr yes, Expr no) implements Expr {}

    /** Sum(x: a, y: b) */
    record NodeCall(Token at, String name, List<Token> argNames, List<Expr> args) implements Expr {}
    /** inst.port */
    record Member(Token at, Expr base, Token port) implements Expr {}
    /** [a, b, c] */
    record ArrayLit(Token at, List<Expr> items) implements Expr {}
    /** [body for name in lo..hi], hi not included */
    record Comp(Token at, Expr body, Token var, Expr lo, Expr hi) implements Expr {}
    /** base[index] */
    record Index(Token at, Expr base, Expr index) implements Expr {}

    /** Tree { key: 8, left: none }, an object of a type declared with { ... } */
    record Obj(Token at, String type, List<Token> names, List<Expr> args) implements Expr {}
    /** base with { left: 2 }: a copy of an object in which some fields are different */
    record With(Token at, Expr base, List<Token> names, List<Expr> args) implements Expr {}

    /** \x y. body, a lambda (an abstract function); Lambdas expands it away before the net is built. */
    record Fn(Token at, List<Token> params, Expr body) implements Expr {}
    /** fn(args) where fn is not a plain name, as in (\x. x + 1)(2) or twice(sq)(3) */
    record Apply(Token at, Expr fn, List<Expr> args) implements Expr {}

    /** params is null when the body is a plain expression instead of "(a,b) => ...". */
    record Lambda(List<Token> params, Expr body) {}
    /** inputs is null in the old syntax. */
    /** result is the type of the output, or null in the old syntax. */
    record Func(Token name, Lambda lambda, List<Input> inputs, Token result) {
        Func(Token name, Lambda lambda) { this(name, lambda, null, null); }
        Func(Token name, Lambda lambda, List<Input> inputs) { this(name, lambda, inputs, null); }
    }
    /**
     * dims holds the sizes of an array, as in Num[2][3]; it is empty for one number.
     * type is the type as written (null in the old syntax); text is the default of a String input,
     * uint that of a UInt input when it was written as 17u or 0xff. The default none is NONE.
     */
    record Input(Token name, double initial, boolean hasDefault, List<Expr> dims, Token type, String text, Long uint) {
        static final double NONE = Double.NEGATIVE_INFINITY;
        Input(Token name, double initial, boolean hasDefault) { this(name, initial, hasDefault, List.of(), null, null, null); }
        Input(Token name, double initial, boolean hasDefault, List<Expr> dims) { this(name, initial, hasDefault, dims, null, null, null); }
        Input named(Token n) { return new Input(n, initial, hasDefault, List.of(), type, text, uint); }
    }
    /** dims is null when the let gives no type. */
    record Let(Token name, Expr value, List<Expr> dims) {
        Let(Token name, Expr value) { this(name, value, null); }
    }
    /** The text of target is "Ref Tree" for a reference; so it is for every type as written. */
    record Alias(Token name, Token target) {}
    /** type Tree = { key: Num, left: Ref Tree }; */
    record Record(Token name, List<Field> fields) {}
    record Field(Token name, Token type, List<Expr> dims) {}
    static final class Output {
        final Token name;
        Lambda lambda;
        List<Expr> dims = List.of();
        /** The type as written, or null. */
        Token type;
        Output(Token name) { this.name = name; }
    }
    static final class NodeDecl {
        final Token name;
        final List<Input> inputs = new ArrayList<>();
        final List<Output> outputs = new ArrayList<>();
        NodeDecl(Token name) { this.name = name; }
    }
    static final class NetDecl {
        final Token keyword, label, name;
        final List<Input> inputs = new ArrayList<>();
        /** Input name -> net, for inputs written "a: net A". */
        final java.util.Map<String, Token> netInputs = new java.util.HashMap<>();
        final List<Token> outputs = new ArrayList<>();
        /** Output name -> array sizes, for outputs that are arrays. */
        final java.util.Map<String, List<Expr>> outputDims = new java.util.HashMap<>();
        /** Output name -> its type as written. Outputs NetOps makes may have none. */
        final java.util.Map<String, Token> outputTypes = new java.util.HashMap<>();
        /** Let name -> its type, for lets written "let x: String = ...". */
        final java.util.Map<String, Token> letTypes = new java.util.HashMap<>();
        final List<Let> lets = new ArrayList<>();
        final List<Let> results = new ArrayList<>();
        /** label may be null. */
        NetDecl(Token keyword, Token label, Token name) { this.keyword = keyword; this.label = label; this.name = name; }
    }
    /** port and cast may be null. */
    record Link(Token port, Token source, Token cast, Token target) {}

    final List<NodeDecl> nodes = new ArrayList<>();
    final List<Func> funcs = new ArrayList<>();
    /** square = \x. x * x;  at the top of a file. Each value is an Fn. */
    final List<Let> lambdas = new ArrayList<>();
    final List<Link> links = new ArrayList<>();
    final List<Token> mentioned = new ArrayList<>();
    final List<Expr> returns = new ArrayList<>();
    Token net;

    // ---- new syntax only ----
    boolean modern, old;
    final List<Alias> aliases = new ArrayList<>();
    final List<Record> records = new ArrayList<>();
    final List<Token> typesUsed = new ArrayList<>();
    /** const N = 3; in source order. */
    final List<Let> consts = new ArrayList<>();
    /** Hidden lets that hold an array element from the step before; they never warn. */
    final java.util.Set<String> delays = new java.util.HashSet<>();
    /** In source order; the last one is the one that runs. */
    final List<NetDecl> nets = new ArrayList<>();
    /** net X = compare(A, B); and the like. args are net names, then output names for split. */
    record NetOp(Token keyword, Token name, Token op, List<Token> args) {}
    /** module Shapes; at the top of the file, or null. */
    Token module;
    /** import Shapes;  or  import Shapes as S;  alias is null in the first. */
    record Import(Token name, Token alias) {}
    final List<Import> imports = new ArrayList<>();
    /** True when the file itself has no net, so none of the imported nets runs. */
    boolean noTop;
    /** Where the code of each imported module came from; see Modules. */
    final List<Modules.Origin> origins = new ArrayList<>();
    /** The empty nets in "nets" that NetOps fills in, each with the operation that makes it. */
    final java.util.Map<NetDecl, NetOp> netOps = new java.util.LinkedHashMap<>();
}
