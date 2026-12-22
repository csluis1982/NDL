package ndl;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Runs a network one step at a time. Time is step * dt and loop values start at 0. */
public final class Simulation {
    public final Network net;
    public final double dt;
    private final Evaluator eval;
    private final double[] values;
    private final Evaluator.Code[][] code;
    private final Map<Network.In, Evaluator.Code> inputs = new ConcurrentHashMap<>();
    private long step;

    public Simulation(Network net, double dt) {
        if (!(dt > 0) || Double.isInfinite(dt)) throw new SimulationException("dt must be greater than 0");
        this.net = net;
        this.dt = dt;
        eval = new Evaluator(net);
        values = new double[net.slots];
        code = new Evaluator.Code[net.nodes.size()][];
        for (Network.Node n : net.nodes)
            code[n.index] = n.outputs.stream().map(o -> eval.code(o.body, o.scope)).toArray(Evaluator.Code[]::new);
    }

    /** Sets an outside input by name, "Node.input", or "input" when only one node has it. */
    public void setInput(String name, String formula) {
        var exact = net.externals().stream().filter(x -> x.name().equals(name)).toList();
        var hits = exact.isEmpty() ? net.externals().stream().filter(x -> x.in().name.equals(name)).toList() : exact;
        if (hits.isEmpty()) throw new SimulationException("there is no outside input called '" + name + "'");
        if (hits.size() > 1) throw new SimulationException("several nodes have '" + name + "'; write Node." + name);
        Network.In in = hits.get(0).in();
        inputs.put(in, input(in.type(), formula));
    }

    /** A String input takes its text as it is; a Bool also takes true and false; a UInt takes only a whole number, 17 or 0xff. */
    private Evaluator.Code input(Network.Type type, String text) {
        if (type == Network.Type.STR) { double id = eval.strings.id(text); return env -> id; }
        String t = text.strip();
        if (type == Network.Type.UINT) {
            try { double v = UInts.box(UInts.parse(t)); return env -> v; }
            catch (NumberFormatException e) { throw new SimulationException("bad value '" + text + "': a UInt is a whole number from 0 to 18446744073709551615"); }
        }
        if (type == Network.Type.BOOL && (t.equals("true") || t.equals("false"))) { double v = t.equals("true") ? 1 : 0; return env -> v; }
        return eval.input(text);
    }

    public void step() {
        double t = time();
        double[] clock = {t};
        for (Network.Node n : net.order) {
            if (Thread.currentThread().isInterrupted()) throw new SimulationException("stopped");
            double[] env = new double[n.inputs.size()];
            for (int i = 0; i < env.length; i++) {
                Network.In in = n.inputs.get(i);
                env[i] = switch (in.source) {
                    case WIRE -> values[in.slot];
                    case TIME -> t;
                    case DT -> dt;
                    case CONSTANT -> in.value;
                    case EXTERNAL -> {
                        Evaluator.Code c = inputs.get(in);
                        yield c == null ? in.value : Evaluator.guard(c, clock);
                    }
                };
            }
            double[] fresh = new double[n.outputs.size()];
            for (int i = 0; i < fresh.length; i++) fresh[i] = Evaluator.guard(code[n.index][i], env);
            for (int i = 0; i < fresh.length; i++) values[n.outputs.get(i).slot] = fresh[i];
        }
        step++;
    }

    /** The time the next step will use. */
    public double time() { return step * dt; }
    public long steps() { return step; }
    public double value(int slot) { return values[slot]; }
    /** A value as text: 2.5, true, or the text of a String. */
    public String show(Network.Type type, double value) { return eval.strings.show(type, value); }
    public String show(Network.Terminal t) { return show(t.type(), values[t.slot()]); }
    public double[] snapshot() { return values.clone(); }
}
