package ndl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A checked network, ready to run. Every output has a slot in one array of values.
 * Nodes run in "order". A wire that closes a loop is "delayed": its source has not run
 * yet in this step, so the array still holds the value from the step before.
 */
public final class Network {
    public enum Source { WIRE, CONSTANT, EXTERNAL, TIME, DT }

    /** What a value is. A Bool is 1 or 0; a String is the number of its text in the string table; for a UInt see UInts. */
    public enum Type {
        NUM("a number"), BOOL("a Bool"), STR("a String"), UINT("a UInt");
        final String said;
        Type(String said) { this.said = said; }
        /** Numbers and Bools mix freely; a String or a UInt only goes with its own kind. */
        boolean mixes() { return this == NUM || this == BOOL; }
    }

    public static final class In {
        public final String name;
        public Source source = Source.EXTERNAL;
        public int slot = -1;
        public double value;
        /** The type it was declared with, or null; text is the default of a String input. */
        Type want;
        String text;
        /** Its value when that was written as a UInt, such as 17u; or null. */
        Long uint;
        /** Where the wire into it was written, for messages. */
        Token at;
        In(String name, double value) { this.name = name; this.value = value; }
        public Type type() { return want == null ? Type.NUM : want; }
    }

    public static final class Out {
        public final String name;
        public final int slot;
        Ast.Expr body;
        Map<String, Integer> scope;
        /** want is the type it was declared with, or null; type is what Types worked out. */
        Type want, type = Type.NUM;
        Out(String name, int slot) { this.name = name; this.slot = slot; }
    }

    public static final class Node {
        public final String name;
        public final int index;
        public final List<In> inputs = new ArrayList<>();
        public final List<Out> outputs = new ArrayList<>();
        /** The node it was made from, or "" when the node is used directly. */
        public String type = "";
        /** True for a value that enters the network from outside. */
        public boolean entry;
        /** The nested net it belongs to, or null. Nested nets are drawn as one box. */
        public String group, groupType;
        Node(String name, int index) { this.name = name; this.index = index; }
        public String title() { return type.isEmpty() ? name : name + ": " + type; }
        public String signal(Out o) { return entry ? name : name + "." + o.name; }
    }

    /** to is null when the wire leaves the network. */
    public record Wire(Node from, Node to, String label, int slot, boolean delayed) {}
    public record Terminal(String label, int slot, Type type) {
        public Terminal(String label, int slot) { this(label, slot, Type.NUM); }
    }
    /** A value the user can choose, named Node.input. */
    public record External(Node node, In in) {
        public String name() { return node.entry ? node.name : node.name + "." + in.name; }
    }
    record Func(String name, List<String> params, Ast.Expr body) {}

    public final List<Node> nodes = new ArrayList<>();
    public final List<Node> order = new ArrayList<>();
    public final List<Wire> wires = new ArrayList<>();
    public final List<Terminal> terminals = new ArrayList<>();
    final Map<String, Func> funcs = new LinkedHashMap<>();
    int slots;
    /** True when some value is a UInt, so the Java and C outputs need the maths of UInts. */
    boolean uints;
    /** The strings written in the program; a string's number is its place here. "" is always 0. */
    public final List<String> strings = new ArrayList<>(List.of(""));
    /** Where each terminal's line was written, by its place in terminals; for messages. */
    final Map<Integer, Token> terminalAt = new java.util.HashMap<>();

    /** The type of every slot. */
    public Type[] types() {
        Type[] t = new Type[slots];
        java.util.Arrays.fill(t, Type.NUM);
        for (Node n : nodes) for (Out o : n.outputs) t[o.slot] = o.type;
        return t;
    }

    public List<External> externals() {
        List<External> xs = new ArrayList<>();
        for (Node n : nodes) for (In i : n.inputs) if (i.source == Source.EXTERNAL) xs.add(new External(n, i));
        return xs;
    }
}
