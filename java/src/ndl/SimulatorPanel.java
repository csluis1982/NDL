package ndl;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;

/** Runs a network with buttons, a picture, a chart and tables. Steps happen off the UI thread. */
final class SimulatorPanel extends JPanel {
    private Network net;
    private Simulation sim;
    private Thread worker;
    /** Goes up on every reset, so late results from an old run are ignored. */
    private int run;

    final GraphPanel graph = new GraphPanel();
    final PlotPanel plot = new PlotPanel();
    final ScatterPanel scatter = new ScatterPanel();
    private JFrame scatterWindow;
    final JButton points = new JButton("Scatter plot");
    final JButton play = new JButton("Run"), step = new JButton("Step"), reset = new JButton("Reset");
    final JToggleButton big = new JToggleButton("Full graph");
    private final JTextField dt = new JTextField("0.001", 6);
    private final JSpinner speed = new JSpinner(new SpinnerNumberModel(1, 1, 100000, 10));
    final JLabel status = new JLabel("Press F5 to simulate the program");
    private final DefaultTableModel inputs = new DefaultTableModel(new Object[]{"Input", "Value or formula of t"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return c == 1; }
    };
    final DefaultTableModel signals = new DefaultTableModel(new Object[]{"Signal", "Value"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JTable inputTable = new JTable(inputs);

    SimulatorPanel() {
        super(new BorderLayout());
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        for (JButton b : List.of(play, step, reset)) bar.add(b);
        bar.addSeparator();
        bar.add(new JLabel("Time step dt "));
        bar.add(dt);
        bar.add(new JLabel("  Steps per frame "));
        bar.add(speed);
        speed.setMaximumSize(new Dimension(90, 30));
        dt.setMaximumSize(new Dimension(90, 30));
        bar.addSeparator();
        JButton in1 = new JButton("Zoom +"), out1 = new JButton("Zoom -"), fit = new JButton("Fit");
        for (JButton b : List.of(in1, out1, fit)) bar.add(b);
        bar.add(big);
        bar.add(points);
        points.addActionListener(e -> showScatter());
        in1.addActionListener(e -> graph.zoomBy(1.25));
        out1.addActionListener(e -> graph.zoomBy(0.8));
        fit.addActionListener(e -> graph.fit());
        add(bar, BorderLayout.NORTH);

        inputTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        JScrollPane in = new JScrollPane(inputTable), sig = new JScrollPane(new JTable(signals));
        in.setPreferredSize(new Dimension(250, 130));
        sig.setPreferredSize(new Dimension(250, 130));
        JSplitPane tables = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, in, sig);
        tables.setResizeWeight(0.5);
        JSplitPane low = new JSplitPane(JSplitPane.VERTICAL_SPLIT, plot, tables);
        low.setResizeWeight(0.6);
        JSplitPane all = new JSplitPane(JSplitPane.VERTICAL_SPLIT, graph, low);
        all.setResizeWeight(0.6);
        add(all, BorderLayout.CENTER);
        big.addActionListener(e -> {
            low.setVisible(!big.isSelected());
            if (!big.isSelected()) all.resetToPreferredSizes();
            revalidate();
        });
        status.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
        add(status, BorderLayout.SOUTH);

        play.addActionListener(e -> { if (worker != null) pause(); else start(false); });
        step.addActionListener(e -> start(true));
        reset.addActionListener(e -> restart());
        speed.addChangeListener(e -> steps = (Integer) speed.getValue());
        dt.addActionListener(e -> restart());
        inputs.addTableModelListener(e -> {
            if (e.getType() == javax.swing.event.TableModelEvent.UPDATE && e.getFirstRow() >= 0 && sim != null) applyInput(e.getFirstRow());
        });
        enableButtons();
    }

    /** Opens the scatter plot in a window of its own, or brings it to the front. */
    void showScatter() {
        if (scatterWindow == null) {
            scatterWindow = new JFrame("Scatter plot - NDL");
            scatterWindow.add(scatter);
            scatterWindow.pack();
            scatterWindow.setLocationRelativeTo(this);
        }
        scatter.refresh();
        scatterWindow.setVisible(true);
        scatterWindow.toFront();
    }

    /** Loads a network. Input values the user typed are kept when the names still match. */
    void load(Network n) {
        java.util.Map<Object, Object> typed = new java.util.HashMap<>();
        for (int i = 0; i < inputs.getRowCount(); i++) typed.put(inputs.getValueAt(i, 0), inputs.getValueAt(i, 1));
        net = n;
        inputs.setRowCount(0);
        for (Network.External x : n.externals())
            inputs.addRow(new Object[]{x.name(), typed.getOrDefault(x.name(), switch (x.in().type()) {
                case NUM -> GraphPanel.fmt(x.in().value);
                case BOOL -> x.in().value != 0 ? "true" : "false";
                case STR -> x.in().text == null ? "" : x.in().text;
                case UINT -> UInts.text(x.in().value);
            })});
        graph.setNetwork(n);
        restart();
    }

    private boolean applyInput(int row) {
        try {
            sim.setInput((String) inputs.getValueAt(row, 0), String.valueOf(inputs.getValueAt(row, 1)));
            status.setText("Ready");
            return true;
        } catch (SimulationException e) {
            status.setText(e.getMessage());
            return false;
        }
    }

    void restart() {
        pause();
        run++;
        sim = null;
        if (net != null) {
            try {
                sim = new Simulation(net, Double.parseDouble(dt.getText().trim()));
                status.setText("Ready");
                for (int i = 0; i < inputs.getRowCount(); i++) if (!applyInput(i)) { sim = null; break; }
            } catch (NumberFormatException e) {
                status.setText("dt must be a number");
            } catch (SimulationException e) {
                status.setText(e.getMessage());
            }
            plot.reset(net.terminals.stream().map(Network.Terminal::label).toList());
            List<String> columns = new ArrayList<>(List.of("t"));
            for (Network.Terminal o : net.terminals) columns.add(o.type() == Network.Type.STR ? null : o.label());
            scatter.reset(columns, plot.rows());
            graph.setValues(null);
            signals.setRowCount(0);
            for (Network.Terminal o : net.terminals) signals.addRow(new Object[]{"OUT " + o.label(), ""});
            for (Network.Node n : net.nodes) for (Network.Out o : n.outputs) signals.addRow(new Object[]{n.signal(o), ""});
        }
        enableButtons();
    }

    private void enableButtons() {
        play.setText(worker != null ? "Pause" : "Run");
        play.setEnabled(sim != null);
        step.setEnabled(sim != null && worker == null);
        reset.setEnabled(net != null);
    }

    void pause() {
        if (worker != null) worker.interrupt();
        worker = null;
        enableButtons();
    }

    private record Frame(Simulation sim, double[] values, List<double[]> rows, long steps, double time) {}

    /** A value as the panel shows it: a short number, true or false, or the text of a String. */
    private static String text(Simulation s, Network.Type type, double v) {
        return type == Network.Type.NUM ? GraphPanel.fmt(v) : s.show(type, v);
    }

    private void start(boolean once) {
        if (inputTable.isEditing()) inputTable.getCellEditor().stopCellEditing();
        if (sim == null || worker != null) return;
        Simulation s = sim;
        int id = run;
        Thread before = last;
        AtomicReference<Frame> pending = new AtomicReference<>();
        Thread t = new Thread(null, () -> {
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
                        if (rows.size() > 5000) rows.remove(0);
                    }
                    pending.set(new Frame(s, s.snapshot(), rows, s.steps(), s.time() - s.dt));
                    SwingUtilities.invokeAndWait(() -> { Frame f = pending.getAndSet(null); if (f != null && id == run) show(f); });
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
            SwingUtilities.invokeLater(() -> {
                if (worker == me) worker = null;
                if (msg != null && id == run) status.setText(msg);
                enableButtons();
            });
        }, "ndl-sim", 256L << 20);
        t.setDaemon(true);
        worker = last = t;
        enableButtons();
        t.start();
    }

    private volatile int steps = 1;
    private Thread last;

    private void show(Frame f) {
        Network.Type[] types = net.types();
        graph.setValues(f.values, k -> text(f.sim, types[k], f.values[k]));
        plot.add(f.rows);
        if (scatterWindow != null && scatterWindow.isVisible()) scatter.more();
        int r = 0;
        for (Network.Terminal o : net.terminals) signals.setValueAt(text(f.sim, o.type(), f.values[o.slot()]), r++, 1);
        for (Network.Node n : net.nodes) for (Network.Out o : n.outputs) signals.setValueAt(text(f.sim, o.type, f.values[o.slot]), r++, 1);
        boolean odd = false;
        for (int k = 0; k < f.values.length; k++) odd |= types[k] == Network.Type.NUM && !Double.isFinite(f.values[k]);
        status.setText("Step " + f.steps + "   t = " + GraphPanel.fmt(f.time) + (odd ? "   Warning: a value is infinite or not a number" : ""));
    }
}
