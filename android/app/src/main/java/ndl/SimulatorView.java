package ndl;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** Runs a network with buttons, a picture, a chart and tables, like SimulatorPanel. Steps happen off the UI thread. */
final class SimulatorView extends LinearLayout {
    private Network net;
    private Simulation sim;
    private Thread worker, last;
    /** Goes up on every reset, so late results from an old run are ignored. */
    private int run;
    private volatile int steps = 1;

    final GraphView graph;
    final PlotView plot;
    final ScatterView scatter;
    final Button play, step, reset, big, points;
    private final Button[] zooms;
    final TextView status;
    final EditText dt, speed;
    private final LinearLayout low, tables, inputs, tools;
    private final Signals signals = new Signals();
    private final List<EditText> fields = new ArrayList<>();
    private final List<String> applied = new ArrayList<>();
    private boolean full, scattered, typing;
    private String usedDt = "";
    java.util.function.Consumer<Boolean> onFull = b -> { };

    SimulatorView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        play = Ui.button(c, "Run", this::playOrPause);
        step = Ui.button(c, "Step", () -> start(true));
        reset = Ui.button(c, "Reset", this::restart);
        big = Ui.button(c, "Full graph", () -> setFull(!full));
        points = Ui.button(c, "Scatter", () -> setScatter(!scattered));
        points.setContentDescription("Scatter plot");
        LinearLayout one = Ui.box(c, false);
        for (Button b : new Button[]{play, step, reset, big, points}) {
            b.setSingleLine(true);
            b.setPadding(0, 0, 0, 0);
            one.addView(b, Ui.at(0, Ui.WRAP, 1));
        }
        addView(one, Ui.at(Ui.FILL, Ui.WRAP, 0));

        tools = Ui.box(c, false);
        tools.setGravity(android.view.Gravity.CENTER_VERTICAL);
        dt = Ui.field(c, "dt", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        // Any text, so that 1e-3 can be typed as on the desktop.
        dt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        dt.setText("0.001");
        dt.setContentDescription("Time step dt");
        speed = Ui.field(c, "1", InputType.TYPE_CLASS_NUMBER);
        speed.setText("1");
        speed.setContentDescription("Steps per frame");
        TextView a = Ui.label(c, "dt", 13, Ui.GREY), b = Ui.label(c, "Steps", 13, Ui.GREY);
        tools.addView(a);
        tools.addView(dt, Ui.at(0, Ui.WRAP, 1.7f));
        tools.addView(b);
        tools.addView(speed, Ui.at(0, Ui.WRAP, 1));
        Button in = Ui.button(c, "+", () -> graph().zoomBy(1.25)), out = Ui.button(c, "−", () -> graph().zoomBy(0.8));
        in.setContentDescription("Zoom in");
        out.setContentDescription("Zoom out");
        zooms = new Button[]{in, out, Ui.button(c, "Fit", () -> graph().fit())};
        for (Button z : zooms) tools.addView(z);
        addView(tools, Ui.at(Ui.FILL, Ui.WRAP, 0));
        whenDone(dt, this::restart);
        whenDone(speed, this::readSpeed);

        graph = new GraphView(c);
        addView(graph, Ui.at(Ui.FILL, 0, 6));
        scatter = new ScatterView(c);
        scatter.setVisibility(GONE);
        addView(scatter, Ui.at(Ui.FILL, 0, 6));
        low = Ui.box(c, true);
        low.addView(Ui.line(c));
        plot = new PlotView(c);
        low.addView(plot, Ui.at(Ui.FILL, 0, 1));
        low.addView(Ui.line(c));
        tables = Ui.box(c, false);
        inputs = Ui.box(c, true);
        LinearLayout left = Ui.box(c, true), right = Ui.box(c, true);
        left.addView(head("Input: value or formula of t"));
        ScrollView sc = new ScrollView(c);
        sc.addView(inputs);
        left.addView(sc, Ui.at(Ui.FILL, 0, 1));
        right.addView(head("Signal: value"));
        ListView list = new ListView(c);
        list.setAdapter(signals);
        list.setDividerHeight(0);
        right.addView(list, Ui.at(Ui.FILL, 0, 1));
        tables.addView(left, Ui.at(0, Ui.FILL, 1));
        View line = Ui.line(c);
        line.setLayoutParams(Ui.at(Math.max(1, Ui.dp(c, 1)), Ui.FILL, 0));
        tables.addView(line);
        tables.addView(right, Ui.at(0, Ui.FILL, 1));
        low.addView(tables, Ui.at(Ui.FILL, 0, 1));
        addView(low, Ui.at(Ui.FILL, 0, 7));
        status = Ui.label(c, "Tap Load to simulate the program", 13, Ui.INK);
        addView(status, Ui.at(Ui.FILL, Ui.WRAP, 0));
        enableButtons();
    }

    private GraphView graph() { return graph; }

    private TextView head(String s) {
        TextView t = Ui.label(getContext(), s, 12, Ui.GREY);
        t.setBackgroundColor(0xfff1f5f9);
        t.setSingleLine(true);
        return t;
    }

    /** Runs when the user finishes a field: Done, Enter, or going to another one. */
    private static void whenDone(EditText e, Runnable r) {
        String[] last = {e.getText().toString()};
        Runnable changed = () -> { String s = e.getText().toString(); if (!s.equals(last[0])) { last[0] = s; r.run(); } };
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        e.setOnEditorActionListener((v, id, k) -> { changed.run(); return false; });
        e.setOnFocusChangeListener((v, on) -> { if (!on) changed.run(); });
    }

    private void readSpeed() {
        try { steps = Math.max(1, Math.min(100000, Integer.parseInt(speed.getText().toString().trim()))); }
        catch (NumberFormatException e) { /* keep the last number */ }
        if (!speed.getText().toString().equals("" + steps)) speed.setText("" + steps);
    }

    boolean isFull() { return full; }

    void setFull(boolean on) {
        full = on;
        low.setVisibility(on ? GONE : VISIBLE);
        nameButtons();
        onFull.accept(on);
    }

    boolean isScatter() { return scattered; }

    /** Shows the scatter plot in the place of the graph. The desktop has a window for it. */
    void setScatter(boolean on) {
        scattered = on;
        for (Button z : zooms) z.setVisibility(on ? GONE : VISIBLE);
        nameButtons();
        showPicture();
        if (on) scatter.refresh();
    }

    private void nameButtons() {
        big.setText(full ? "Show all" : scattered ? "Full plot" : "Full graph");
        points.setText(scattered ? "Graph" : "Scatter");
        points.setContentDescription(scattered ? "Network graph" : "Scatter plot");
    }

    private void showPicture() {
        boolean room = !typing || full;
        graph.setVisibility(room && !scattered ? VISIBLE : GONE);
        scatter.setVisibility(room && scattered ? VISIBLE : GONE);
    }

    /** With the keyboard up there is little room; the tables, where the user types, get it. */
    void keyboard(boolean up) {
        typing = up;
        showPicture();
        plot.setVisibility(up ? GONE : VISIBLE);
    }

    /** Loads a network. Input values the user typed are kept when the names still match. */
    void load(Network n, GraphView.Picture picture) {
        Map<String, String> typed = new HashMap<>();
        if (net != null) {
            List<Network.External> old = net.externals();
            for (int i = 0; i < fields.size(); i++) typed.put(old.get(i).name(), fields.get(i).getText().toString());
        }
        pause();
        net = n;
        inputs.removeAllViews();
        fields.clear();
        applied.clear();
        for (Network.External x : n.externals()) {
            String was = typed.getOrDefault(x.name(), switch (x.in().type()) {
                case NUM -> Ui.fmt(x.in().value);
                case BOOL -> x.in().value != 0 ? "true" : "false";
                case STR -> x.in().text == null ? "" : x.in().text;
                case UINT -> UInts.text(x.in().value);
            });
            int row = fields.size();
            LinearLayout l = Ui.box(getContext(), false);
            l.setGravity(android.view.Gravity.CENTER_VERTICAL);
            TextView name = Ui.label(getContext(), x.name(), 13, Ui.INK);
            EditText e = Ui.field(getContext(), "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            e.setText(was);
            e.setContentDescription("Input " + x.name());
            e.setSaveEnabled(false);
            l.addView(name, Ui.at(0, Ui.WRAP, 1));
            l.addView(e, Ui.at(0, Ui.WRAP, 1));
            inputs.addView(l);
            fields.add(e);
            applied.add(null);
            whenDone(e, () -> { if (sim != null) applyInput(row); else restart(); });
        }
        graph.setPicture(picture);
        restart();
    }

    String signal(int row) { return (String) signals.getItem(row); }
    EditText inputField(int row) { return fields.get(row); }

    private boolean applyInput(int row) {
        String text = fields.get(row).getText().toString();
        try {
            sim.setInput(net.externals().get(row).name(), text);
            applied.set(row, text);
            status.setText("Ready");
            return true;
        } catch (SimulationException e) {
            applied.set(row, null);
            status.setText(e.getMessage());
            return false;
        }
    }

    void restart() {
        pause();
        run++;
        sim = null;
        usedDt = dt.getText().toString();
        if (net != null) {
            try {
                sim = new Simulation(net, Double.parseDouble(dt.getText().toString().trim()));
                status.setText("Ready");
                for (int i = 0; i < fields.size(); i++) if (!applyInput(i)) { sim = null; break; }
            } catch (NumberFormatException e) {
                status.setText("dt must be a number");
            } catch (SimulationException e) {
                status.setText(e.getMessage());
            }
            List<String> outs = new ArrayList<>();
            for (Network.Terminal o : net.terminals) outs.add(o.label());
            plot.reset(outs);
            List<String> columns = new ArrayList<>(List.of("t"));
            for (Network.Terminal o : net.terminals) columns.add(o.type() == Network.Type.STR ? null : o.label());
            scatter.reset(columns, plot.rows());
            graph.setValues(null);
            signals.load(net);
        }
        enableButtons();
    }

    private void enableButtons() {
        play.setText(worker != null ? "Pause" : "Run");
        play.setEnabled(sim != null);
        step.setEnabled(sim != null && worker == null);
        reset.setEnabled(net != null);
    }

    void playOrPause() { if (worker != null) pause(); else start(false); }

    void pause() {
        if (worker != null) worker.interrupt();
        worker = null;
        enableButtons();
    }

    boolean running() { return worker != null; }

    private record Frame(Simulation sim, double[] values, List<double[]> rows, long steps, double time) {}

    /** A value as the panel shows it: a short number, true or false, or the text of a String. */
    private static String text(Simulation s, Network.Type type, double v) {
        return type == Network.Type.NUM ? Ui.fmt(v) : s.show(type, v);
    }

    void start(boolean once) {
        if (sim == null || worker != null) return;
        readSpeed();
        if (!dt.getText().toString().equals(usedDt)) restart();
        if (sim == null) return;
        // A value that was typed but not finished counts too.
        for (int i = 0; i < fields.size(); i++)
            if (!fields.get(i).getText().toString().equals(applied.get(i)) && !applyInput(i)) return;
        Simulation s = sim;
        int id = run;
        Thread before = last;
        Thread t = Ui.deep(() -> {
            String problem = null;
            try {
                // Let a paused run finish its step, so two threads never share one simulation.
                if (before != null) before.join();
                do {
                    int n = once ? 1 : steps;
                    List<double[]> rows = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        double time = s.time();
                        s.step();
                        if (n - i > 5000) continue;             // the chart keeps no more than 5000
                        double[] row = new double[s.net.terminals.size() + 1];
                        row[0] = time;
                        for (int k = 1; k < row.length; k++) {
                            Network.Terminal o = s.net.terminals.get(k - 1);
                            double v = s.value(o.slot());
                            row[k] = switch (o.type()) {
                                case STR -> Double.NaN;             // text is not plotted
                                case UINT -> UInts.toFloat(v);
                                default -> v;
                            };
                        }
                        rows.add(row);
                    }
                    Frame f = new Frame(s, s.snapshot(), rows, s.steps(), s.time() - s.dt);
                    CountDownLatch seen = new CountDownLatch(1);
                    Ui.MAIN.post(() -> { try { if (id == run) show(f); } finally { seen.countDown(); } });
                    seen.await();
                    if (!once) Thread.sleep(33);
                } while (!once);
            } catch (InterruptedException e) {
                // paused
            } catch (SimulationException e) {
                problem = Thread.currentThread().isInterrupted() || "stopped".equals(e.getMessage()) ? null : e.getMessage();
            } catch (Throwable e) {
                problem = "The simulation failed: " + e;
            }
            String msg = problem;
            Thread me = Thread.currentThread();
            Ui.MAIN.post(() -> {
                if (worker == me) worker = null;
                if (msg != null && id == run) status.setText(msg);
                enableButtons();
            });
        }, "ndl-sim");
        worker = last = t;
        enableButtons();
        t.start();
    }

    private void show(Frame f) {
        Network.Type[] types = net.types();
        graph.setValues(k -> text(f.sim, types[k], f.values[k]));
        plot.add(f.rows);
        if (scattered) scatter.more();
        signals.show(f);
        boolean odd = false;
        for (int k = 0; k < f.values.length; k++) odd |= types[k] == Network.Type.NUM && !Double.isFinite(f.values[k]);
        status.setText("Step " + f.steps + "   t = " + Ui.fmt(f.time) + (odd ? "   Warning: a value is infinite or not a number" : ""));
    }

    /** The table of signals. Only the rows on the screen are turned into text. */
    private final class Signals extends BaseAdapter {
        private final List<String> names = new ArrayList<>();
        private final List<Network.Type> types = new ArrayList<>();
        private final List<Integer> slots = new ArrayList<>();
        private Frame frame;

        void load(Network n) {
            names.clear(); types.clear(); slots.clear();
            frame = null;
            for (Network.Terminal o : n.terminals) { names.add("OUT " + o.label()); types.add(o.type()); slots.add(o.slot()); }
            for (Network.Node x : n.nodes) for (Network.Out o : x.outputs) { names.add(x.signal(o)); types.add(o.type); slots.add(o.slot); }
            notifyDataSetChanged();
        }

        void show(Frame f) { frame = f; notifyDataSetChanged(); }

        @Override public int getCount() { return names.size(); }
        @Override public Object getItem(int i) { return names.get(i) + (frame == null ? "" : " = " + text(frame.sim, types.get(i), frame.values[slots.get(i)])); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean isEnabled(int i) { return false; }
        @Override public View getView(int i, View old, ViewGroup parent) {
            TextView t = old != null ? (TextView) old : Ui.label(getContext(), "", 13, Ui.INK);
            t.setText((String) getItem(i));
            return t;
        }
    }
}
