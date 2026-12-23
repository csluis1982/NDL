package ndl;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import javax.swing.*;

/**
 * Scatter plot: one output of the net against another, one point for each step, with a curve
 * through them. The curve is a fit (see Fit) or another output of the net.
 */
final class ScatterPanel extends JPanel {
    private static final Color DOTS = new Color(0x0284c7), CURVE = new Color(0xc2410c), INK = new Color(0x1e293b),
            SOFT = new Color(0x475569), GRID = new Color(0xe2e8f0);
    private static final String NONE = "No curve", OUTPUT = "Output ";

    final JComboBox<String> xs = new JComboBox<>(), ys = new JComboBox<>();
    /** NONE, a Fit.Kind, or the text OUTPUT + name. */
    final JComboBox<Object> curves = new JComboBox<>();
    /** The formula and how good it is; a text field, so that it can be copied. */
    final JTextField result = new JTextField(" ");
    private final Canvas canvas = new Canvas();
    /** Fitting waits a moment, so that a fast run fits a few times a second and not on every frame. */
    private final Timer soon = new Timer(120, e -> refresh());

    private List<String> names = List.of();
    private List<double[]> rows = List.of();
    private boolean filling;
    /** The boxes the user has set; those keep their choice when another program has the same name. */
    private final java.util.Set<Object> picked = new java.util.HashSet<>();

    private double[] px = {}, py = {};
    private Fit fit;
    /** The points of an output used as the curve, in order of x; null when the curve is a fit. */
    private double[][] line;

    ScatterPanel() {
        super(new BorderLayout());
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.add(new JLabel(" Across (x) "));
        bar.add(xs);
        bar.add(new JLabel("   Up (y) "));
        bar.add(ys);
        bar.add(new JLabel("   Curve "));
        bar.add(curves);
        add(bar, BorderLayout.NORTH);
        add(canvas, BorderLayout.CENTER);
        result.setEditable(false);
        result.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        add(result, BorderLayout.SOUTH);
        soon.setRepeats(false);
        for (JComboBox<?> c : List.of(xs, ys, curves)) c.addActionListener(e -> { if (!filling) { picked.add(c); refresh(); } });
        setPreferredSize(new Dimension(720, 560));
    }

    /** A new run. names[i] is column i of the rows: the time and the outputs that are not text. */
    void reset(List<String> names, List<double[]> rows) {
        this.rows = rows;
        if (!names.equals(this.names)) {
            Object x = xs.getSelectedItem(), y = ys.getSelectedItem(), c = curves.getSelectedItem();
            this.names = names;
            List<String> shown = names.stream().filter(n -> n != null).toList();
            filling = true;
            for (JComboBox<String> b : List.of(xs, ys)) { b.removeAllItems(); shown.forEach(b::addItem); }
            curves.removeAllItems();
            curves.addItem(NONE);
            for (Fit.Kind k : Fit.Kind.values()) curves.addItem(k);
            for (String n : shown) if (!n.equals("t")) curves.addItem(OUTPUT + n);
            // Outputs called x and y are meant for this; otherwise the first two, or the first over time.
            List<String> outs = shown.stream().filter(n -> !n.equals("t")).toList();
            String across = outs.size() < 2 ? "t" : outs.contains("x") ? "x" : outs.get(0).equals("y") ? outs.get(1) : outs.get(0);
            choose(xs, x, across);
            choose(ys, y, outs.contains("y") ? "y" : outs.stream().filter(n -> !n.equals(across)).findFirst().orElse("t"));
            choose(curves, c, Fit.Kind.LINE);
            filling = false;
        }
        refresh();
    }

    private void choose(JComboBox<?> box, Object before, Object otherwise) {
        for (Object want : Arrays.asList(otherwise, picked.contains(box) ? before : otherwise))
            for (int i = 0; i < box.getItemCount(); i++) if (box.getItemAt(i).equals(want)) box.setSelectedIndex(i);
    }

    /** The rows have changed. */
    void more() { if (!soon.isRunning()) soon.start(); }

    void refresh() {
        soon.stop();
        int x = xs.getSelectedItem() == null ? -1 : names.indexOf(xs.getSelectedItem()), y = ys.getSelectedItem() == null ? -1 : names.indexOf(ys.getSelectedItem());
        Object c = curves.getSelectedItem();
        int other = c instanceof String s && s.startsWith(OUTPUT) ? names.indexOf(s.substring(OUTPUT.length())) : -1;
        fit = null;
        line = null;
        px = py = new double[0];
        if (x < 0 || y < 0) { result.setText("Load a program with F5 first"); canvas.repaint(); return; }
        List<double[]> ok = rows.stream().filter(r -> Double.isFinite(r[x]) && Double.isFinite(r[y])).toList();
        px = ok.stream().mapToDouble(r -> r[x]).toArray();
        py = ok.stream().mapToDouble(r -> r[y]).toArray();
        String text = px.length + (px.length == 1 ? " point" : " points") + (ok.size() < rows.size() ? " (" + (rows.size() - ok.size()) + " left out: not a number)" : "");
        if (px.length == 0) text = "No points yet: run the program with F6";
        else if (other >= 0) {
            List<double[]> on = ok.stream().filter(r -> Double.isFinite(r[other])).sorted(Comparator.comparingDouble(r -> r[x])).toList();
            line = new double[][] {on.stream().mapToDouble(r -> r[x]).toArray(), on.stream().mapToDouble(r -> r[other]).toArray()};
            double[] real = on.stream().mapToDouble(r -> r[y]).toArray();
            text = "curve: " + names.get(other) + (real.length == 0 ? "   has no numbers" : quality(Fit.r2(line[1], real), Fit.error(line[1], real))) + "     " + text;
        } else if (c instanceof Fit.Kind k) {
            fit = Fit.of(k, px, py);
            text = (fit.problem() != null ? k + " " + fit.problem() : fit.equation() + quality(fit.r2(), fit.error())) + "     " + text;
        }
        result.setText(text);
        result.setCaretPosition(0);
        canvas.repaint();
    }

    private static String quality(double r2, double error) {
        return (Double.isNaN(r2) ? "" : "     R² = " + String.format(java.util.Locale.ROOT, "%.4f", r2)) + "     typical error " + Fit.num(error);
    }

    /** The name of what is drawn, for the legend. */
    private String curveName() {
        return line != null ? String.valueOf(curves.getSelectedItem()).substring(OUTPUT.length()) : curves.getSelectedItem() + " fit";
    }

    // ---- axes ----
    /** From lo to hi with round numbers at every step. */
    record Axis(double lo, double hi, double step) {
        static Axis of(double[]... values) {
            double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            for (double[] vs : values) for (double v : vs) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
            if (lo > hi) { lo = 0; hi = 1; }
            // Halves, because hi - lo can be too big for a number.
            double half = hi / 2 - lo / 2, size = Math.max(Math.abs(lo), Math.abs(hi));
            if (half <= size * 1e-12) half = size == 0 ? 1 : size * 0.1;
            double mid = lo / 2 + hi / 2;
            half = Math.min(half * 1.06, Double.MAX_VALUE / 4);
            mid = Math.max(-Double.MAX_VALUE / 4, Math.min(Double.MAX_VALUE / 4, mid));
            double rough = half / 3, ten = Math.pow(10, Math.floor(Math.log10(rough))), k = rough / ten;
            double step = (k <= 1 ? 1 : k <= 2 ? 2 : k <= 5 ? 5 : 10) * ten;
            return new Axis(mid - half, mid + half, step);
        }

        /** 0 at lo and 1 at hi. */
        double part(double v) { return (v / 2 - lo / 2) / (hi / 2 - lo / 2); }

        List<Double> ticks() {
            List<Double> out = new ArrayList<>();
            double first = Math.ceil(lo / step);
            for (int i = 0; i < 20 && (first + i) * step <= hi; i++) out.add((first + i) * step);
            return out;
        }

        /** Enough digits to tell one tick from the next. */
        String text(double v) {
            double size = Math.max(Math.abs(lo), Math.abs(hi));
            if (size >= 1e7 || size < 1e-4) {
                int digits = (int) Math.max(0, Math.min(15, Math.floor(Math.log10(size)) - Math.floor(Math.log10(step))));
                return v == 0 ? "0" : String.format(java.util.Locale.ROOT, "%." + digits + "e", v);
            }
            int digits = (int) Math.max(0, Math.min(15, -Math.floor(Math.log10(step) + 1e-9)));
            return String.format(java.util.Locale.ROOT, "%." + digits + "f", v + 0.0);
        }
    }

    private final class Canvas extends JPanel {
        private Point mouse;

        Canvas() {
            setBackground(Color.WHITE);
            MouseAdapter m = new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) { mouse = e.getPoint(); repaint(); }
                @Override public void mouseExited(MouseEvent e) { mouse = null; repaint(); }
            };
            addMouseMotionListener(m);
            addMouseListener(m);
        }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            FontMetrics fm = g.getFontMetrics();
            Axis ax = Axis.of(px), ay = line == null ? Axis.of(py) : Axis.of(py, line[1]);
            int wide = ay.ticks().stream().mapToInt(v -> fm.stringWidth(ay.text(v))).max().orElse(30);
            int l = wide + 22, r = getWidth() - 20, top = 50, bot = getHeight() - 46;
            if (r - l < 40 || bot - top < 40) { g.dispose(); return; }

            // Grid and numbers, quieter than the data.
            for (double v : ax.ticks()) {
                int x = (int) Math.round(l + ax.part(v) * (r - l));
                g.setColor(GRID);
                g.drawLine(x, top, x, bot);
                g.setColor(SOFT);
                String s = ax.text(v);
                g.drawString(s, x - fm.stringWidth(s) / 2, bot + 17);
            }
            for (double v : ay.ticks()) {
                int y = (int) Math.round(bot - ay.part(v) * (bot - top));
                g.setColor(GRID);
                g.drawLine(l, y, r, y);
                g.setColor(SOFT);
                String s = ay.text(v);
                g.drawString(s, l - 8 - fm.stringWidth(s), y + 4);
            }
            g.setColor(INK);
            String xn = String.valueOf(xs.getSelectedItem()), yn = String.valueOf(ys.getSelectedItem());
            if (names.size() > 0) {
                g.drawString(xn, r - fm.stringWidth(xn), bot + 36);
                g.drawString(yn, 10, top - 10);
            }
            if (px.length == 0) {
                String s = names.isEmpty() ? "Load a program with F5, then run it with F6" : "No points yet: run the program with F6";
                g.setColor(SOFT);
                g.drawString(s, (l + r - fm.stringWidth(s)) / 2, (top + bot) / 2);
                g.dispose();
                return;
            }
            legend(g, l, r);

            Shape all = g.getClip();
            g.clipRect(l, top, r - l + 1, bot - top + 1);
            boolean few = px.length <= 300;
            double d = few ? 8 : px.length <= 1500 ? 6 : 4;
            Color dots = few ? DOTS : new Color(DOTS.getRed(), DOTS.getGreen(), DOTS.getBlue(), 110);
            for (int i = 0; i < px.length; i++) {
                var dot = new java.awt.geom.Ellipse2D.Double(l + ax.part(px[i]) * (r - l) - d / 2, bot - ay.part(py[i]) * (bot - top) - d / 2, d, d);
                g.setColor(dots);
                g.fill(dot);
                if (few) { g.setColor(Color.WHITE); g.draw(dot); }      // keeps overlapping points apart
            }
            g.setColor(CURVE);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            curve(g, ax, ay, l, r, top, bot);
            g.setClip(all);
            if (mouse != null) hover(g, ax, ay, l, r, top, bot, xn, yn);
            g.dispose();
        }

        private void legend(Graphics2D g, int l, int r) {
            boolean drawn = line != null && line[0].length > 0 || fit != null && fit.problem() == null;
            if (!drawn) return;
            FontMetrics fm = g.getFontMetrics();
            g.setColor(DOTS);
            g.fillOval(l, 9, 8, 8);
            g.setColor(INK);
            g.drawString("one step", l + 14, 17);
            int x = l + 34 + fm.stringWidth("one step");
            g.setColor(CURVE);
            g.fillRect(x, 12, 18, 2);
            g.setColor(INK);
            g.drawString(curveName(), x + 24, 17);
        }

        private void curve(Graphics2D g, Axis ax, Axis ay, int l, int r, int top, int bot) {
            var path = new java.awt.geom.Path2D.Double();
            boolean pen = false;
            int n = line != null ? line[0].length : fit != null && fit.curve() != null ? r - l + 1 : 0;
            for (int i = 0; i < n; i++) {
                double x = line != null ? l + ax.part(line[0][i]) * (r - l) : l + i;
                double v = line != null ? line[1][i] : fit.curve().applyAsDouble(ax.lo() + (ax.hi() - ax.lo()) * i / (r - l));
                if (!Double.isFinite(v)) { pen = false; continue; }
                // Far outside the picture is as good as just outside, and drawing stays exact.
                double y = Math.max(-1e4, Math.min(1e4, bot - ay.part(v) * (bot - top)));
                if (pen) path.lineTo(x, y); else path.moveTo(x, y);
                pen = true;
            }
            g.draw(path);
        }

        /** Shows the numbers of the point nearest to the mouse. */
        private void hover(Graphics2D g, Axis ax, Axis ay, int l, int r, int top, int bot, String xn, String yn) {
            int near = -1;
            double least = 20 * 20, hx = 0, hy = 0;
            for (int i = 0; i < px.length; i++) {
                double x = l + ax.part(px[i]) * (r - l), y = bot - ay.part(py[i]) * (bot - top), d = mouse.distanceSq(x, y);
                if (d < least) { least = d; near = i; hx = x; hy = y; }
            }
            if (near < 0) return;
            List<String> text = new ArrayList<>(List.of(xn + " = " + GraphPanel.fmt(px[near]), yn + " = " + GraphPanel.fmt(py[near])));
            if (fit != null && fit.curve() != null) text.add("curve = " + GraphPanel.fmt(fit.curve().applyAsDouble(px[near])));
            FontMetrics fm = g.getFontMetrics();
            int w = text.stream().mapToInt(fm::stringWidth).max().orElse(0) + 16, h = text.size() * 17 + 10;
            int x = (int) hx + 12, y = (int) hy - h - 8;
            if (x + w > getWidth() - 4) x = (int) hx - w - 12;
            if (y < 4) y = (int) hy + 12;
            g.setStroke(new BasicStroke(2f));
            g.setColor(INK);
            g.draw(new java.awt.geom.Ellipse2D.Double(hx - 6, hy - 6, 12, 12));
            g.setColor(Color.WHITE);
            g.fillRoundRect(x, y, w, h, 8, 8);
            g.setStroke(new BasicStroke(1f));
            g.setColor(new Color(0x94a3b8));
            g.drawRoundRect(x, y, w, h, 8, 8);
            g.setColor(INK);
            for (int i = 0; i < text.size(); i++) g.drawString(text.get(i), x + 8, y + 18 + i * 17);
        }

        /** For the tests: the mouse at p. */
        void point(Point p) { mouse = p; }
    }

    void point(Point p) { canvas.point(p); }
}
