package ndl;

import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JPanel;

/**
 * Draws the network. A value is written once, in the box it comes from, and its wires fan out from there.
 * A box with several values has a small label for each. Dashed wires carry the value from the step before.
 */
final class GraphPanel extends JPanel {
    private static final Color INK = new Color(0x1e293b), BLUE = new Color(0x0284c7), LOOP = new Color(0xc2410c);
    private static final int W = 130, H = 44, EDGE = 24;

    private Network net;
    private double[] values;
    /** A box, or the label of a value, or of an output of the network. */
    private static final class Item {
        Network.Node node;
        /** The values written on it. */
        final List<Network.Wire> values = new ArrayList<>();
        boolean out;
        double w, h, x, y;
    }
    private record Link(Item from, Item to, boolean delayed, boolean arrow) {}

    private final List<Item> items = new ArrayList<>();
    private final java.util.Set<Link> links = new java.util.LinkedHashSet<>();
    /** Where the layout put each item, before it is stretched over the panel. */
    private double[][] places = {};
    private double[] bounds = {0, 0, 1, 1};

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

    /** Turns the network into boxes, labels and the links between them, and finds a place for each. */
    private void layoutNodes() {
        items.clear();
        links.clear();
        Map<Network.Node, Item> box = new HashMap<>();
        for (Network.Node n : net.nodes) {
            Item i = new Item();
            i.node = n;
            i.w = n.entry ? 84 : W;
            i.h = H;
            box.put(n, i);
            items.add(i);
        }
        Map<Network.Node, Map<Integer, List<Network.Wire>>> leaving = new java.util.LinkedHashMap<>();
        for (Network.Wire w : net.wires)
            leaving.computeIfAbsent(w.from(), k -> new java.util.LinkedHashMap<>()).computeIfAbsent(w.slot(), k -> new ArrayList<>()).add(w);
        leaving.forEach((n, slots) -> {
            Item from = box.get(n);
            // Values that go to the same places share a label.
            Map<Object, Item> labels = new HashMap<>();
            for (List<Network.Wire> wires : slots.values()) {
                List<Network.Wire> inside = wires.stream().filter(w -> w.to() != null).toList();
                Item source = from;
                if (slots.size() == 1) from.values.add(inside.isEmpty() ? wires.get(0) : inside.get(0));
                else if (!inside.isEmpty()) {
                    Object places = inside.stream().map(w -> List.of(w.to(), w.delayed())).collect(java.util.stream.Collectors.toSet());
                    source = labels.computeIfAbsent(places, k -> label(from, false));
                    source.values.add(inside.get(0));
                }
                for (Network.Wire w : inside) links.add(new Link(source, box.get(w.to()), w.delayed(), true));
                for (Network.Wire w : wires) if (w.to() == null) label(from, true).values.add(w);
            }
        });
        for (Item i : items) if (i.node == null) {
            // Room for the names, and for a number after each.
            int letters = i.values.size() > 2 ? 10 : i.values.stream().mapToInt(w -> w.label().length() + 11).sum();
            i.w = Math.min(260, 14 + 7 * (letters + (i.out ? 5 : 0)));
        }
        double[] w = items.stream().mapToDouble(i -> i.w).toArray(), h = items.stream().mapToDouble(i -> i.h).toArray();
        List<int[]> ends = new ArrayList<>();
        Map<Item, Integer> number = new HashMap<>();
        for (Item i : items) number.put(i, number.size());
        for (Link l : links) ends.add(new int[]{number.get(l.from), number.get(l.to)});
        Dimension d = getWidth() > 0 && getHeight() > 0 ? getSize() : getPreferredSize();
        places = GraphLayout.place(w, h, ends, Math.max(0.5, Math.min(3, d.width / (double) d.height)));
        bounds = items.isEmpty() ? new double[]{0, 0, 1, 1} : GraphLayout.bounds(places, w, h);
    }

    /** A new label, joined to the box its value comes from. */
    private Item label(Item from, boolean out) {
        Item i = new Item();
        i.out = out;
        i.h = 22;
        items.add(i);
        links.add(new Link(from, i, false, out));
        return i;
    }

    /** The scale at which the whole picture fits in the panel. */
    private double scale() {
        return Math.min(1.4, Math.min(getWidth() / (bounds[2] - bounds[0] + 2 * EDGE), getHeight() / (bounds[3] - bounds[1] + 2 * EDGE)));
    }

    /** Where each box and label is drawn before any zoom, in pixels; for the tests. */
    List<java.awt.geom.Rectangle2D> boxes() {
        double k = scale();
        spread(k);
        List<java.awt.geom.Rectangle2D> r = new ArrayList<>();
        for (Item i : items)
            r.add(new java.awt.geom.Rectangle2D.Double(getWidth() / 2.0 + (i.x - i.w / 2) * k, getHeight() / 2.0 + (i.y - i.h / 2) * k, i.w * k, i.h * k));
        return r;
    }

    /** Spreads the items over the whole panel, at scale k. */
    private void spread(double k) {
        for (int axis = 0; axis < 2; axis++) {
            double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            for (double[] p : places) { lo = Math.min(lo, p[axis]); hi = Math.max(hi, p[axis]); }
            double free = (axis == 0 ? getWidth() : getHeight()) / k - 2 * EDGE - (bounds[axis + 2] - bounds[axis]);
            double f = hi - lo < 1 ? 1 : Math.min(2.5, 1 + Math.max(0, free) / (hi - lo));
            double mid = (lo + hi) / 2, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < places.length; i++) {
                Item t = items.get(i);
                double c = mid + (places[i][axis] - mid) * f, half = (axis == 0 ? t.w : t.h) / 2;
                if (axis == 0) t.x = c; else t.y = c;
                min = Math.min(min, c - half);
                max = Math.max(max, c + half);
            }
            // The middle of the picture is (0, 0).
            for (Item t : items) if (axis == 0) t.x -= (min + max) / 2; else t.y -= (min + max) / 2;
        }
    }

    static String fmt(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return Double.toString(d);
        return d == Math.rint(d) && Math.abs(d) < 1e7 ? Long.toString((long) d) : String.format(java.util.Locale.ROOT, "%.4g", d);
    }

    @Override protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        if (net == null) return;
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        double k = scale();
        spread(k);
        g.translate(getWidth() / 2.0 + panX, getHeight() / 2.0 + panY);
        g.scale(k * zoom, k * zoom);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        // In a crowded picture the plain wires are paler, and the loops go on top.
        Color wire = new Color(INK.getRed(), INK.getGreen(), INK.getBlue(), (int) Math.max(40, Math.min(255, 255 * Math.sqrt(40.0 / Math.max(1, links.size())))));
        for (boolean loops : new boolean[]{false, true})
            for (Link l : links) if (l.delayed == loops) drawLink(g, l, loops ? LOOP : wire);
        for (Item i : items) drawItem(g, i);
        g.dispose();
    }

    private void drawItem(Graphics2D g, Item i) {
        java.awt.geom.RoundRectangle2D shape = new java.awt.geom.RoundRectangle2D.Double(i.x - i.w / 2, i.y - i.h / 2, i.w, i.h, 16, 16);
        g.setColor(i.out ? BLUE : Color.WHITE);
        g.fill(shape);
        g.setColor(i.node != null && !i.node.entry ? INK : BLUE);
        g.setStroke(new BasicStroke(i.node == null ? 1.2f : 2));
        g.draw(shape);
        String text = i.values.size() > 2 ? i.values.size() + " values" : String.join(", ", i.values.stream().map(w -> {
            boolean known = i.node != null && w.label().equals(i.node.name);
            return values == null ? known ? "" : w.label() : (known ? "" : w.label() + " = ") + shown.apply(w.slot());
        }).toList());
        if (i.node == null) {
            g.setColor(i.out ? Color.WHITE : BLUE);
            write(g, i, i.out ? "OUT  " + text : text, 0);
            return;
        }
        Font plain = g.getFont();
        g.setFont(plain.deriveFont(Font.BOLD));
        write(g, i, i.node.title(), text.isEmpty() ? 0 : -9);
        g.setFont(plain);
        g.setColor(BLUE);
        write(g, i, text, 10);
    }

    /** Writes text in the middle of an item, cut short when it is too long. */
    private static void write(Graphics2D g, Item i, String s, int down) {
        FontMetrics m = g.getFontMetrics();
        while (s.length() > 2 && m.stringWidth(s) > i.w - 10) s = s.substring(0, s.length() - 2) + "…";
        g.drawString(s, (float) (i.x - m.stringWidth(s) / 2.0), (float) (i.y + down + (m.getAscent() - m.getDescent()) / 2.0));
    }

    private void drawLink(Graphics2D g, Link l, Color c) {
        Item a = l.from, b = l.to;
        g.setColor(c);
        g.setStroke(l.delayed ? new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[]{6, 5}, 0) : new BasicStroke(1.5f));
        Path2D path = new Path2D.Double();
        if (a == b) {
            // Out of the top or bottom and back in at the side, around the corner with the most room.
            int[] corner = freeCorner(a);
            int sx = corner[0], sy = corner[1];
            double x = a.x + sx * a.w / 2, y = a.y + sy * a.h / 2;
            path.moveTo(x - sx * 22, y);
            path.curveTo(x - sx * 22, y + sy * 30, x + sx * 30, y + sy * 24, x + sx * 26, y - sy * 6);
            path.quadTo(x + sx * 24, y - sy * 16, x + sx * 9, y - sy * 16);
            g.draw(path);
            arrow(g, x, y - sy * 16, sx, 0);
            return;
        }
        // Dashed wires bend, so a wire there and a wire back stay apart.
        double bend = l.delayed ? 0.18 : 0;
        double cx = (a.x + b.x) / 2 - (b.y - a.y) * bend, cy = (a.y + b.y) / 2 + (b.x - a.x) * bend;
        double[] p = border(a, cx, cy), q = border(b, cx, cy);
        path.moveTo(p[0], p[1]);
        path.quadTo(cx, cy, q[0], q[1]);
        g.draw(path);
        if (l.arrow) arrow(g, q[0], q[1], cx - q[0], cy - q[1]);
    }

    /** The corner of an item, as {left or right, up or down}, that is farthest from its other wires. */
    private int[] freeCorner(Item a) {
        int[] best = null;
        double most = -1;
        for (int[] c : new int[][]{{1, -1}, {1, 1}, {-1, -1}, {-1, 1}}) {
            double room = 10;
            for (Link l : links) {
                if (l.from == l.to || l.from != a && l.to != a) continue;
                Item b = l.from == a ? l.to : l.from;
                double[] p = border(a, b.x, b.y);
                room = Math.min(room, Math.hypot((p[0] - a.x) / a.w * 2 - c[0], (p[1] - a.y) / a.h * 2 - c[1]));
            }
            if (room > most + 1e-9) { most = room; best = c; }
        }
        return best;
    }

    /** Where the line from the middle of an item to (x, y) leaves the item. */
    private static double[] border(Item i, double x, double y) {
        double dx = x - i.x, dy = y - i.y;
        double f = Math.min(1, Math.min(i.w / 2 / Math.max(1e-9, Math.abs(dx)), i.h / 2 / Math.max(1e-9, Math.abs(dy))));
        return new double[]{i.x + dx * f, i.y + dy * f};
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
