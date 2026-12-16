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

    public static final class In {
        public final String name;
        public Source source = Source.EXTERNAL;
        public int slot = -1;
        public double value;
        In(String name, double value) { this.name = name; this.value = value; }
    }

    public static final class Out {
        public final String name;
        public final int slot;
        Ast.Expr body;
        Map<String, Integer> scope;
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
    public record Terminal(String label, int slot) {}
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

    public List<External> externals() {
        List<External> xs = new ArrayList<>();
        for (Node n : nodes) for (In i : n.inputs) if (i.source == Source.EXTERNAL) xs.add(new External(n, i));
        return xs;
    }
}
