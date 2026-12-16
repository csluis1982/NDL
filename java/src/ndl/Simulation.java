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
        inputs.put(hits.get(0).in(), eval.input(formula));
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
    public double[] snapshot() { return values.clone(); }
}
