package ndl;

import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JPanel;

/** Draws the network. Dashed wires carry the value from the step before. */
final class GraphPanel extends JPanel {
    private static final Color INK = new Color(0x1e293b), BLUE = new Color(0x0284c7), LOOP = new Color(0xc2410c);
    private static final int W = 130, H = 42, GAP_X = 80, GAP_Y = 75;

    private Network net;
    private double[] values;
    private final Map<Network.Node, Point> at = new HashMap<>();
    private int margin;
    private Dimension size = new Dimension(1, 1);

    /** Zoom on top of the size that fits, and how far the picture was dragged. */
    private double zoom = 1, panX, panY;
    private Point grab;

    GraphPanel() {
        setBackground(new Color(0xf8fafc));
        setPreferredSize(new Dimension(520, 400));
        setMinimumSize(new Dimension(100, 100));
        setToolTipText("Wheel: zoom. Drag: move. Double-click: fit.");
        MouseAdapter m = new MouseAdapter() {
            @Override public void mouseWheelMoved(MouseWheelEvent e) { zoomAt(Math.pow(1.15, -e.getPreciseWheelRotation()), e.getX(), e.getY()); }
            @Override public void mousePressed(MouseEvent e) { grab = e.getPoint(); }
            @Override public void mouseDragged(MouseEvent e) {
                panX += e.getX() - grab.x;
                panY += e.getY() - grab.y;
                grab = e.getPoint();
                repaint();
            }
            @Override public void mouseClicked(MouseEvent e) { if (e.getClickCount() == 2) fit(); }
        };
        addMouseListener(m);
        addMouseMotionListener(m);
        addMouseWheelListener(m);
    }

    void zoomBy(double f) { zoomAt(f, getWidth() / 2.0, getHeight() / 2.0); }

    /** Zooms while the point under (x, y) stays still. */
    private void zoomAt(double f, double x, double y) {
        double z = Math.max(0.2, Math.min(20, zoom * f));
        f = z / zoom;
        panX = (x - getWidth() / 2.0) * (1 - f) + panX * f;
        panY = (y - getHeight() / 2.0) * (1 - f) + panY * f;
        zoom = z;
        repaint();
    }

    void fit() { zoom = 1; panX = panY = 0; repaint(); }

    void setNetwork(Network n) {
        net = collapse(n);
        values = null;
        layoutNodes();
        fit();
    }

    /** A copy for drawing, with each nested net as a single box. */
    private static Network collapse(Network n) {
        Network c = new Network();
        Map<String, Network.Node> boxes = new HashMap<>();
        Map<Network.Node, Network.Node> to = new HashMap<>();
        for (Network.Node x : n.order) {
            Network.Node box = x;
            if (x.group != null) {
                box = boxes.computeIfAbsent(x.group, k -> {
                    Network.Node b = new Network.Node(k, 0);
                    b.type = x.groupType;
                    return b;
                });
            }
            to.put(x, box);
            if (!c.order.contains(box)) c.order.add(box);
        }
        c.nodes.addAll(c.order);
        for (Network.Wire w : n.wires) {
            Network.Node a = to.get(w.from()), b = w.to() == null ? null : to.get(w.to());
            if (a != b || w.from() == w.to() && w.from().group == null)
                c.wires.add(new Network.Wire(a, b, w.label(), w.slot(), w.delayed()));
        }
        return c;
    }

    void setValues(double[] v) { setValues(v, k -> fmt(v[k])); }

    /** text gives what to show for the value of a slot. */
    void setValues(double[] v, java.util.function.IntFunction<String> text) { values = v; shown = text; repaint(); }

    private java.util.function.IntFunction<String> shown;

    /** Each node sits one row below the lowest node that feeds it. */
    private void layoutNodes() {
        at.clear();
        Map<Network.Node, Integer> row = new HashMap<>();
        for (Network.Node n : net.order) {
            int r = row.getOrDefault(n, 0);
            row.put(n, r);
            for (Network.Wire w : net.wires)
                if (w.from() == n && w.to() != null && !w.delayed()) row.merge(w.to(), r + 1, Math::max);
        }
        // An input sits just above the first node that uses it.
        for (Network.Node n : net.nodes) {
            if (!n.entry) continue;
            net.wires.stream().filter(w -> w.from() == n && w.to() != null).mapToInt(w -> row.get(w.to())).min()
               .ifPresent(r -> row.put(n, Math.max(0, r - 1)));
        }
        List<List<Network.Node>> rows = new ArrayList<>();
        for (Network.Node n : net.nodes) {
            while (rows.size() <= row.get(n)) rows.add(new ArrayList<>());
            rows.get(row.get(n)).add(n);
        }
        int total = 1;
        for (List<Network.Node> r : rows) total = Math.max(total, r.stream().mapToInt(n -> width(n) + GAP_X).sum());
        for (int r = 0; r < rows.size(); r++) {
            int x = (total - rows.get(r).stream().mapToInt(n -> width(n) + GAP_X).sum()) / 2 + GAP_X / 2;
            for (Network.Node n : rows.get(r)) {
                at.put(n, new Point(x + width(n) / 2, 30 + r * (H + GAP_Y) + H / 2));
                x += width(n) + GAP_X;
            }
        }
        margin = net.wires.stream().anyMatch(Network.Wire::delayed) ? 140 : 10;
        size = new Dimension(total + 2 * margin, rows.size() * (H + GAP_Y) + 75);
    }

    private static int width(Network.Node n) { return n.entry ? 64 : W; }

    static String fmt(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return Double.toString(d);
        return d == Math.rint(d) && Math.abs(d) < 1e7 ? Long.toString((long) d) : String.format(java.util.Locale.ROOT, "%.4g", d);
    }

    @Override protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        if (net == null) return;
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        double k = Math.min(1.4, Math.min(getWidth() / (double) size.width, getHeight() / (double) size.height)) * zoom;
        g.translate((getWidth() - size.width * k) / 2 + panX, (getHeight() - size.height * k) / 2 + panY);
        g.scale(k, k);
        g.translate(margin, 0);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        List<Runnable> labels = new ArrayList<>();
        Map<Network.Node, Integer> exits = new HashMap<>();
        // Wires that join the same two boxes are drawn as one.
        Map<List<Object>, List<Network.Wire>> bundles = new java.util.LinkedHashMap<>();
        for (Network.Wire w : net.wires)
            bundles.computeIfAbsent(java.util.Arrays.asList(w.from(), w.to(), w.delayed()), key -> new ArrayList<>()).add(w);
        for (List<Network.Wire> b : bundles.values()) drawWire(g, b, labels, exits);
        for (Network.Node n : net.nodes) {
            Point p = at.get(n);
            g.setColor(Color.WHITE);
            g.fillRoundRect(p.x - width(n) / 2, p.y - H / 2, width(n), H, 16, 16);
            g.setColor(n.entry ? BLUE : INK);
            g.setStroke(new BasicStroke(2));
            g.drawRoundRect(p.x - width(n) / 2, p.y - H / 2, width(n), H, 16, 16);
            g.setFont(g.getFont().deriveFont(Font.BOLD));
            String s = n.title();
            FontMetrics m = g.getFontMetrics();
            while (s.length() > 2 && m.stringWidth(s) > width(n) - 12) s = s.substring(0, s.length() - 2) + "…";
            g.drawString(s, p.x - m.stringWidth(s) / 2, p.y + m.getAscent() / 2 - 2);
            g.setFont(g.getFont().deriveFont(Font.PLAIN));
        }
        labels.forEach(Runnable::run);
        g.dispose();
    }

    private void drawWire(Graphics2D g, List<Network.Wire> bundle, List<Runnable> labels, Map<Network.Node, Integer> exits) {
        Network.Wire w = bundle.get(0);
        Point a = at.get(w.from());
        String text = bundle.size() > 2 ? bundle.size() + " values" : String.join(", ", bundle.stream()
                .map(x -> x.label() + (values == null ? "" : " = " + shown.apply(x.slot()))).toList());
        Path2D path = new Path2D.Double();
        double x2, y2, lx, ly;
        if (w.delayed()) {
            // Loops leave from the side and swing back up to the target's side.
            Point b = at.get(w.to());
            int side = a.x >= b.x ? 1 : -1;
            double far = side * (w.to() == w.from() ? 45 : 170);
            double x1 = a.x + side * width(w.from()) / 2.0;
            x2 = b.x + side * width(w.to()) / 2.0;
            y2 = b.y + (w.to() == w.from() ? 10 : 0);
            double y1 = w.to() == w.from() ? a.y - 10 : a.y;
            double out = side > 0 ? Math.max(x1, x2) + far : Math.min(x1, x2) + far;
            path.moveTo(x1, y1);
            path.curveTo(out, y1, out, y2, x2, y2);
            lx = (x1 + x2) / 8 + out * 0.75;
            if (w.to() == w.from()) lx = x2 + side * (38 + g.getFontMetrics().stringWidth(text) / 2.0);
            ly = (y1 + y2) / 2;
            g.setColor(LOOP);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{6, 5}, 0));
            g.draw(path);
            arrow(g, x2, y2, out - x2, 0);
        } else {
            double x1 = a.x, y1 = a.y + H / 2.0;
            if (w.to() == null) {
                int n = exits.merge(w.from(), 1, Integer::sum) - 1;
                x1 = x2 = a.x + n * 30;
                y2 = y1 + 48;
                text = "OUT  " + text;
            } else {
                Point b = at.get(w.to());
                x2 = b.x + Math.max(-W / 3.0, Math.min(W / 3.0, (a.x - b.x) / 6.0));
                y2 = b.y - H / 2.0;
            }
            g.setColor(INK);
            g.setStroke(new BasicStroke(1.8f));
            g.drawLine((int) x1, (int) y1, (int) x2, (int) y2);
            arrow(g, x2, y2, x1 - x2, y1 - y2);
            double f = w.to() == null ? 1.25 : 0.6;
            lx = x1 + (x2 - x1) * f;
            ly = y1 + (y2 - y1) * f;
        }
        String shown = text;
        int cx = (int) lx, cy = (int) ly;
        labels.add(() -> {
            FontMetrics m = g.getFontMetrics();
            int tw = m.stringWidth(shown);
            g.setColor(new Color(0xf8, 0xfa, 0xfc, 225));
            g.fillRect(cx - tw / 2 - 3, cy - 9, tw + 6, 18);
            g.setColor(w.delayed() ? LOOP : BLUE);
            g.drawString(shown, cx - tw / 2, cy + 4);
        });
    }

    private static void arrow(Graphics2D g, double x, double y, double dx, double dy) {
        double len = Math.max(1, Math.hypot(dx, dy));
        dx /= len; dy /= len;
        Path2D p = new Path2D.Double();
        p.moveTo(x, y);
        p.lineTo(x + dx * 11 - dy * 5, y + dy * 11 + dx * 5);
        p.lineTo(x + dx * 11 + dy * 5, y + dy * 11 - dx * 5);
        p.closePath();
        g.fill(p);
    }
}
