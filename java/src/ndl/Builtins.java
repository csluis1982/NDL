package ndl;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;

/** Maths functions every NDL program can use. %s in the template is one argument. */
public final class Builtins {
    record Fn(int arity, String template, ToDoubleFunction<double[]> apply) {}

    static final Map<String, Fn> ALL = new TreeMap<>();

    private static void one(String name, java.util.function.DoubleUnaryOperator f, String java) {
        ALL.put(name, new Fn(1, "Math." + java + "(%s)", a -> f.applyAsDouble(a[0])));
    }

    private static void two(String name, java.util.function.DoubleBinaryOperator f) {
        ALL.put(name, new Fn(2, "Math." + name + "(%s, %s)", a -> f.applyAsDouble(a[0], a[1])));
    }

    static {
        one("sin", Math::sin, "sin"); one("cos", Math::cos, "cos"); one("tan", Math::tan, "tan");
        one("asin", Math::asin, "asin"); one("acos", Math::acos, "acos"); one("atan", Math::atan, "atan");
        one("tanh", Math::tanh, "tanh"); one("exp", Math::exp, "exp"); one("log", Math::log, "log");
        one("sqrt", Math::sqrt, "sqrt"); one("abs", Math::abs, "abs"); one("floor", Math::floor, "floor");
        one("ceil", Math::ceil, "ceil"); one("round", Math::rint, "rint"); one("sign", Math::signum, "signum");
        two("min", Math::min); two("max", Math::max); two("pow", Math::pow);
    }

    /** Functions on Strings and UInts. Types turns each call into one of its $ forms, by the types it is given. */
    static final java.util.Set<String> TYPED = java.util.Set.of("str", "num", "len", "sub", "find",
            "uint", "bitand", "bitor", "bitxor", "bitnot", "shl", "shr");
    private static final java.util.Set<String> TWO = java.util.Set.of("find", "bitand", "bitor", "bitxor", "shl", "shr");

    static {
        for (String t : TYPED) ALL.put(t, new Fn(t.equals("sub") ? 3 : TWO.contains(t) ? 2 : 1, null, null));
    }

    public static boolean has(String name) { return ALL.containsKey(name); }

    private Builtins() {}
}
