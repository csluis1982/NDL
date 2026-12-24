package ndl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * Draws the network, like GraphPanel on the desktop. A value is written once, in the box it comes from, and its wires
 * fan out from there. A box with several values has a small label for each. Dashed wires carry the value from the step before.
 */
final class GraphView extends View {
    private static final int W = 130, H = 44, EDGE = 24;

    /** A box, or the label of a value, or of an output of the network. */
    private static final class Item {
        Network.Node node;
        /** The values written on it. */
        final List<Network.Wire> values = new ArrayList<>();
        final List<Link> links = new ArrayList<>();
        boolean out;
        double w, h, x, y;
    }
    private record Link(Item from, Item to, boolean delayed, boolean arrow) {}

    /** The network ready to draw: nested nets as one box, and a place for every box and label. */
    static final class Picture {
        private final List<Item> items = new ArrayList<>();
        private final Set<Link> links = new LinkedHashSet<>();
        /** Where the layout put each item, before it is stretched over the screen. */
        private final double[][] places;
        private final double[] bounds;

        /** shape is width / height of the space to fill. Slow for big networks, so not for the UI thread. */
        Picture(Network n, double shape) {
            Map<String, Network.Node> boxes = new HashMap<>();
            Map<Network.Node, Network.Node> to = new HashMap<>();
            Map<Network.Node, Item> box = new HashMap<>();
            for (Network.Node x : n.order) {
                Network.Node b = x;
                if (x.group != null) {
                    b = boxes.computeIfAbsent(x.group, k -> {
                        Network.Node g = new Network.Node(k, 0);
                        g.type = x.groupType;
                        return g;
                    });
                }
                to.put(x, b);
                if (box.containsKey(b)) continue;
                Item i = new Item();
                i.node = b;
                i.w = b.entry ? 84 : W;
                i.h = H;
                box.put(b, i);
                items.add(i);
            }
            Map<Network.Node, Map<Integer, List<Network.Wire>>> leaving = new LinkedHashMap<>();
            for (Network.Wire w : n.wires) {
                Network.Node a = to.get(w.from()), b = w.to() == null ? null : to.get(w.to());
                if (a != b || w.from() == w.to() && w.from().group == null)
                    leaving.computeIfAbsent(a, k -> new LinkedHashMap<>()).computeIfAbsent(w.slot(), k -> new ArrayList<>())
                            .add(new Network.Wire(a, b, w.label(), w.slot(), w.delayed()));
            }
            leaving.forEach((node, slots) -> {
                Item from = box.get(node);
                // Values that go to the same places share a label.
                Map<Object, Item> labels = new HashMap<>();
                for (List<Network.Wire> wires : slots.values()) {
                    List<Network.Wire> inside = new ArrayList<>();
                    Set<Object> ends = new HashSet<>();
                    for (Network.Wire w : wires) if (w.to() != null) { inside.add(w); ends.add(Arrays.asList(w.to(), w.delayed())); }
                    Item source = from;
                    if (slots.size() == 1) from.values.add(inside.isEmpty() ? wires.get(0) : inside.get(0));
                    else if (!inside.isEmpty()) {
                        source = labels.computeIfAbsent(ends, k -> label(from, false));
                        source.values.add(inside.get(0));
                    }
                    for (Network.Wire w : inside) links.add(new Link(source, box.get(w.to()), w.delayed(), true));
                    for (Network.Wire w : wires) if (w.to() == null) label(from, true).values.add(w);
                }
            });
            Map<Item, Integer> number = new HashMap<>();
            double[] w = new double[items.size()], h = new double[items.size()];
            for (Item i : items) {
                if (i.node == null) {
                    // Room for the names, and for a number after each.
                    int letters = i.values.size() > 2 ? 10 : i.values.stream().mapToInt(v -> v.label().length() + 11).sum();
                    i.w = Math.min(260, 14 + 7 * (letters + (i.out ? 5 : 0)));
                }
                w[number.size()] = i.w;
                h[number.size()] = i.h;
                number.put(i, number.size());
            }
            List<int[]> ends = new ArrayList<>();
            for (Link l : links) {
                ends.add(new int[]{number.get(l.from), number.get(l.to)});
                l.from.links.add(l);
                if (l.to != l.from) l.to.links.add(l);
            }
            places = GraphLayout.place(w, h, ends, Math.max(0.5, Math.min(3, shape)));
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

        /** Spreads the items over a space of this size. The middle of the picture is (0, 0). */
        private void spread(double width, double height) {
            for (int axis = 0; axis < 2; axis++) {
                double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
                for (double[] p : places) { lo = Math.min(lo, p[axis]); hi = Math.max(hi, p[axis]); }
                double free = (axis == 0 ? width : height) - 2 * EDGE - (bounds[axis + 2] - bounds[axis]);
                double f = hi - lo < 1 ? 1 : Math.min(2.5, 1 + Math.max(0, free) / (hi - lo));
                double mid = (lo + hi) / 2, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
                for (int i = 0; i < places.length; i++) {
                    Item t = items.get(i);
                    double c = mid + (places[i][axis] - mid) * f, half = (axis == 0 ? t.w : t.h) / 2;
                    if (axis == 0) t.x = c; else t.y = c;
                    min = Math.min(min, c - half);
                    max = Math.max(max, c + half);
                }
                for (Item t : items) if (axis == 0) t.x -= (min + max) / 2; else t.y -= (min + max) / 2;
            }
        }
    }

    private Picture pic;
    private IntFunction<String> shown;
    private double zoom = 1, panX, panY;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DashPathEffect dashes = new DashPathEffect(new float[]{6, 5}, 0);
    private final ScaleGestureDetector pinch;
    private final GestureDetector touch;

    GraphView(Context c) {
        super(c);
        setBackgroundColor(Ui.PALE);
        setContentDescription("Network graph. Pinch to zoom, drag to move, double tap to fit.");
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) { zoomAt(d.getScaleFactor(), d.getFocusX(), d.getFocusY()); return true; }
        });
        pinch.setQuickScaleEnabled(false);
        touch = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { panX -= dx; panY -= dy; invalidate(); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { fit(); return true; }
        });
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        touch.onTouchEvent(e);
        return true;
    }

    /** The wheel of a mouse. */
    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(e);
        zoomAt(Math.pow(1.15, e.getAxisValue(MotionEvent.AXIS_VSCROLL)), e.getX(), e.getY());
        return true;
    }

    void zoomBy(double f) { zoomAt(f, getWidth() / 2.0, getHeight() / 2.0); }

    /** Zooms while the point under (x, y) stays still. */
    private void zoomAt(double f, double x, double y) {
        double z = Math.max(0.2, Math.min(most(), zoom * f));
        f = z / zoom;
        panX = (x - getWidth() / 2.0) * (1 - f) + panX * f;
        panY = (y - getHeight() / 2.0) * (1 - f) + panY * f;
        zoom = z;
        invalidate();
    }

    /** A big network on a small screen needs more than the 20 times of the desktop before its names can be read. */
    private double most() { return pic == null ? 20 : Math.max(20, 3 * getResources().getDisplayMetrics().density / fitScale()); }

    /** The scale at which the whole picture fits. */
    private double fitScale() {
        double[] b = pic.bounds;
        return Math.min(1.4 * getResources().getDisplayMetrics().density,
                Math.min(getWidth() / (b[2] - b[0] + 2 * EDGE), getHeight() / (b[3] - b[1] + 2 * EDGE)));
    }

    /** Width / height of the space for the picture, or a guess before the simulator is first shown. */
    double shape() { return getWidth() > 0 && getHeight() > 0 ? getWidth() / (double) getHeight() : 1.3; }

    /** Where each box and label is drawn before any zoom, in pixels; for the tests. */
    List<RectF> boxes() {
        double k = fitScale();
        pic.spread(getWidth() / k, getHeight() / k);
        List<RectF> r = new ArrayList<>();
        for (Item i : pic.items) r.add(new RectF((float) (getWidth() / 2.0 + (i.x - i.w / 2) * k), (float) (getHeight() / 2.0 + (i.y - i.h / 2) * k),
                (float) (getWidth() / 2.0 + (i.x + i.w / 2) * k), (float) (getHeight() / 2.0 + (i.y + i.h / 2) * k)));
        return r;
    }

    void fit() { zoom = 1; panX = panY = 0; invalidate(); }
    void setPicture(Picture p) { pic = p; shown = null; fit(); }
    /** text gives what to show for the value of a slot, or is null when there are no values. */
    void setValues(IntFunction<String> text) { shown = text; invalidate(); }

    // What is on the screen, in the coordinates of the picture.
    private float seeL, seeT, seeR, seeB;
    private boolean unseen(double x1, double y1, double x2, double y2) { return x2 < seeL || x1 > seeR || y2 < seeT || y1 > seeB; }

    @Override protected void onDraw(Canvas g) {
        if (pic == null || getWidth() == 0 || getHeight() == 0) return;
        double fit = fitScale(), k = fit * zoom, x0 = getWidth() / 2.0 + panX, y0 = getHeight() / 2.0 + panY;
        pic.spread(getWidth() / fit, getHeight() / fit);
        g.save();
        g.translate((float) x0, (float) y0);
        g.scale((float) k, (float) k);
        seeL = (float) (-x0 / k); seeR = (float) ((getWidth() - x0) / k);
        seeT = (float) (-y0 / k); seeB = (float) ((getHeight() - y0) / k);
        boolean read = 12 * k > 3;          // smaller text cannot be read, so it is not drawn
        paint.setTextSize(12);
        // In a crowded picture the plain wires are paler, and the loops go on top.
        int pale = (int) Math.max(40, Math.min(255, 255 * Math.sqrt(40.0 / Math.max(1, pic.links.size()))));
        for (boolean loops : new boolean[]{false, true})
            for (Link l : pic.links) if (l.delayed == loops) drawLink(g, l, loops ? Ui.LOOP : Ui.INK & 0xffffff | pale << 24);
        for (Item i : pic.items) if (!unseen(i.x - i.w / 2, i.y - i.h / 2, i.x + i.w / 2, i.y + i.h / 2)) drawItem(g, i, read);
        g.restore();
    }

    private void drawItem(Canvas g, Item i, boolean read) {
        float l = (float) (i.x - i.w / 2), t = (float) (i.y - i.h / 2), r = (float) (i.x + i.w / 2), b = (float) (i.y + i.h / 2);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(i.out ? Ui.BLUE : 0xffffffff);
        g.drawRoundRect(l, t, r, b, 8, 8, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(i.node == null ? 1.2f : 2);
        paint.setColor(i.node != null && !i.node.entry ? Ui.INK : Ui.BLUE);
        g.drawRoundRect(l, t, r, b, 8, 8, paint);
        if (!read) return;
        paint.setStyle(Paint.Style.FILL);
        String text = text(i);
        if (i.node == null) {
            paint.setColor(i.out ? 0xffffffff : Ui.BLUE);
            write(g, i, i.out ? "OUT  " + text : text, 0);
            return;
        }
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        write(g, i, i.node.title(), text.isEmpty() ? 0 : -9);
        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(Ui.BLUE);
        write(g, i, text, 10);
    }

    private String text(Item i) {
        if (i.values.size() > 2) return i.values.size() + " values";
        StringBuilder s = new StringBuilder();
        for (Network.Wire w : i.values) {
            boolean known = i.node != null && w.label().equals(i.node.name);
            if (s.length() > 0) s.append(", ");
            if (shown == null) s.append(known ? "" : w.label());
            else s.append(known ? "" : w.label() + " = ").append(shown.apply(w.slot()));
        }
        return s.toString();
    }

    /** Writes text in the middle of an item, cut short when it is too long. */
    private void write(Canvas g, Item i, String s, int down) {
        while (s.length() > 2 && paint.measureText(s) > i.w - 10) s = s.substring(0, s.length() - 2) + "…";
        g.drawText(s, (float) i.x - paint.measureText(s) / 2, (float) i.y + down + 4, paint);
    }

    private void drawLink(Canvas g, Link l, int color) {
        Item a = l.from, b = l.to;
        // A wire stays near the box around its two ends.
        double room = 40 + (l.delayed ? 0.18 * (Math.abs(a.x - b.x) + Math.abs(a.y - b.y)) : 0);
        if (unseen(Math.min(a.x - a.w / 2, b.x - b.w / 2) - room, Math.min(a.y - a.h / 2, b.y - b.h / 2) - room,
                Math.max(a.x + a.w / 2, b.x + b.w / 2) + room, Math.max(a.y + a.h / 2, b.y + b.h / 2) + room)) return;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(l.delayed ? 1.8f : 1.5f);
        paint.setPathEffect(l.delayed ? dashes : null);
        Path path = new Path();
        if (a == b) {
            // Out of the top or bottom and back in at the side, around the corner with the most room.
            int[] corner = freeCorner(a);
            int sx = corner[0], sy = corner[1];
            float x = (float) (a.x + sx * a.w / 2), y = (float) (a.y + sy * a.h / 2);
            path.moveTo(x - sx * 22, y);
            path.cubicTo(x - sx * 22, y + sy * 30, x + sx * 30, y + sy * 24, x + sx * 26, y - sy * 6);
            path.quadTo(x + sx * 24, y - sy * 16, x + sx * 9, y - sy * 16);
            g.drawPath(path, paint);
            paint.setPathEffect(null);
            arrow(g, x, y - sy * 16, sx, 0);
            return;
        }
        // Dashed wires bend, so a wire there and a wire back stay apart.
        double bend = l.delayed ? 0.18 : 0;
        double cx = (a.x + b.x) / 2 - (b.y - a.y) * bend, cy = (a.y + b.y) / 2 + (b.x - a.x) * bend;
        double[] p = border(a, cx, cy), q = border(b, cx, cy);
        path.moveTo((float) p[0], (float) p[1]);
        path.quadTo((float) cx, (float) cy, (float) q[0], (float) q[1]);
        g.drawPath(path, paint);
        paint.setPathEffect(null);
        if (l.arrow) arrow(g, q[0], q[1], cx - q[0], cy - q[1]);
    }

    /** The corner of an item, as {left or right, up or down}, that is farthest from its other wires. */
    private static int[] freeCorner(Item a) {
        int[] best = null;
        double most = -1;
        for (int[] c : new int[][]{{1, -1}, {1, 1}, {-1, -1}, {-1, 1}}) {
            double room = 10;
            for (Link l : a.links) {
                if (l.from == l.to) continue;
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

    private void arrow(Canvas g, double x, double y, double dx, double dy) {
        double len = Math.max(1, Math.hypot(dx, dy));
        dx /= len; dy /= len;
        Path p = new Path();
        p.moveTo((float) x, (float) y);
        p.lineTo((float) (x + dx * 11 - dy * 5), (float) (y + dy * 11 + dx * 5));
        p.lineTo((float) (x + dx * 11 + dy * 5), (float) (y + dy * 11 - dx * 5));
        p.close();
        paint.setStyle(Paint.Style.FILL);
        g.drawPath(p, paint);
    }
}
