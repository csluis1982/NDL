package ndl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/** Draws the network, like GraphPanel on the desktop. Dashed wires carry the value from the step before. */
final class GraphView extends View {
    private static final int W = 130, H = 42, GAP_X = 80, GAP_Y = 75;

    /** The network ready to draw: nested nets as one box, and a place for every box. */
    static final class Picture {
        final List<Network.Node> nodes;
        final List<List<Network.Wire>> bundles;
        final Map<Network.Node, Point> at = new HashMap<>();
        int margin, width, height;

        /** Slow for big networks, so not for the UI thread. */
        Picture(Network n) {
            Map<String, Network.Node> boxes = new HashMap<>();
            Map<Network.Node, Network.Node> to = new HashMap<>();
            LinkedHashSet<Network.Node> order = new LinkedHashSet<>();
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
                order.add(box);
            }
            nodes = new ArrayList<>(order);
            List<Network.Wire> wires = new ArrayList<>();
            for (Network.Wire w : n.wires) {
                Network.Node a = to.get(w.from()), b = w.to() == null ? null : to.get(w.to());
                if (a != b || w.from() == w.to() && w.from().group == null)
                    wires.add(new Network.Wire(a, b, w.label(), w.slot(), w.delayed()));
            }
            place(wires);
            // Wires that join the same two boxes are drawn as one.
            Map<List<Object>, List<Network.Wire>> joined = new LinkedHashMap<>();
            for (Network.Wire w : wires) joined.computeIfAbsent(Arrays.asList(w.from(), w.to(), w.delayed()), k -> new ArrayList<>()).add(w);
            bundles = new ArrayList<>(joined.values());
        }

        /** Each node sits one row below the lowest node that feeds it. */
        private void place(List<Network.Wire> wires) {
            Map<Network.Node, List<Network.Wire>> from = new HashMap<>();
            for (Network.Wire w : wires) if (w.to() != null) from.computeIfAbsent(w.from(), k -> new ArrayList<>()).add(w);
            Map<Network.Node, Integer> row = new HashMap<>();
            for (Network.Node n : nodes) {
                int r = row.getOrDefault(n, 0);
                row.put(n, r);
                for (Network.Wire w : from.getOrDefault(n, List.of())) if (!w.delayed()) row.merge(w.to(), r + 1, Math::max);
            }
            // An input sits just above the first node that uses it.
            for (Network.Node n : nodes)
                if (n.entry) from.getOrDefault(n, List.of()).stream().mapToInt(w -> row.get(w.to())).min()
                        .ifPresent(r -> row.put(n, Math.max(0, r - 1)));
            List<List<Network.Node>> rows = new ArrayList<>();
            for (Network.Node n : nodes) {
                while (rows.size() <= row.get(n)) rows.add(new ArrayList<>());
                rows.get(row.get(n)).add(n);
            }
            int total = 1;
            for (List<Network.Node> r : rows) total = Math.max(total, r.stream().mapToInt(n -> wide(n) + GAP_X).sum());
            for (int r = 0; r < rows.size(); r++) {
                int x = (total - rows.get(r).stream().mapToInt(n -> wide(n) + GAP_X).sum()) / 2 + GAP_X / 2;
                for (Network.Node n : rows.get(r)) {
                    at.put(n, new Point(x + wide(n) / 2, 30 + r * (H + GAP_Y) + H / 2));
                    x += wide(n) + GAP_X;
                }
            }
            margin = wires.stream().anyMatch(Network.Wire::delayed) ? 140 : 10;
            width = total + 2 * margin;
            height = rows.size() * (H + GAP_Y) + 75;
        }
    }

    private static int wide(Network.Node n) { return n.entry ? 64 : W; }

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

    private double fitScale() {
        return Math.min(1.4 * getResources().getDisplayMetrics().density, Math.min(getWidth() / (double) pic.width, getHeight() / (double) pic.height));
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
        g.save();
        double k = fitScale() * zoom, x0 = (getWidth() - pic.width * k) / 2 + panX, y0 = (getHeight() - pic.height * k) / 2 + panY;
        g.translate((float) x0, (float) y0);
        g.scale((float) k, (float) k);
        g.translate(pic.margin, 0);
        seeL = (float) (-x0 / k) - pic.margin; seeR = (float) ((getWidth() - x0) / k) - pic.margin;
        seeT = (float) (-y0 / k); seeB = (float) ((getHeight() - y0) / k);
        boolean read = 12 * k > 3;          // smaller text cannot be read, so it is not drawn
        paint.setTextSize(12);
        List<Runnable> labels = new ArrayList<>();
        Map<Network.Node, Integer> exits = new HashMap<>();
        for (List<Network.Wire> b : pic.bundles) drawWire(g, b, labels, exits, read);
        for (Network.Node n : pic.nodes) {
            Point p = pic.at.get(n);
            int w = wide(n);
            if (unseen(p.x - w / 2.0, p.y - H / 2.0, p.x + w / 2.0, p.y + H / 2.0)) continue;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xffffffff);
            g.drawRoundRect(p.x - w / 2f, p.y - H / 2f, p.x + w / 2f, p.y + H / 2f, 8, 8, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            paint.setColor(n.entry ? Ui.BLUE : Ui.INK);
            g.drawRoundRect(p.x - w / 2f, p.y - H / 2f, p.x + w / 2f, p.y + H / 2f, 8, 8, paint);
            if (!read) continue;
            paint.setStyle(Paint.Style.FILL);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            String s = n.title();
            while (s.length() > 2 && paint.measureText(s) > w - 12) s = s.substring(0, s.length() - 2) + "…";
            g.drawText(s, p.x - paint.measureText(s) / 2, p.y + 4, paint);
            paint.setTypeface(Typeface.DEFAULT);
        }
        for (Runnable r : labels) r.run();
        g.restore();
    }

    private void drawWire(Canvas g, List<Network.Wire> bundle, List<Runnable> labels, Map<Network.Node, Integer> exits, boolean read) {
        Network.Wire w = bundle.get(0);
        Point a = pic.at.get(w.from());
        double lx, ly;
        int color = w.delayed() ? Ui.LOOP : Ui.INK;
        String text = read ? text(bundle) : "";
        paint.setColor(color);
        paint.setStrokeWidth(1.8f);
        if (w.delayed()) {
            // Loops leave from the side and swing back up to the target's side.
            Point b = pic.at.get(w.to());
            boolean self = w.to() == w.from();
            int side = a.x >= b.x ? 1 : -1;
            double far = side * (self ? 45 : 170);
            double x1 = a.x + side * wide(w.from()) / 2.0, x2 = b.x + side * wide(w.to()) / 2.0;
            double y1 = self ? a.y - 10 : a.y, y2 = b.y + (self ? 10 : 0);
            double out = side > 0 ? Math.max(x1, x2) + far : Math.min(x1, x2) + far;
            if (unseen(Math.min(Math.min(x1, x2), out) - 200, Math.min(y1, y2) - 20, Math.max(Math.max(x1, x2), out) + 200, Math.max(y1, y2) + 20)) return;
            Path path = new Path();
            path.moveTo((float) x1, (float) y1);
            path.cubicTo((float) out, (float) y1, (float) out, (float) y2, (float) x2, (float) y2);
            paint.setStyle(Paint.Style.STROKE);
            paint.setPathEffect(dashes);
            g.drawPath(path, paint);
            paint.setPathEffect(null);
            arrow(g, x2, y2, out - x2, 0);
            lx = self ? x2 + side * (38 + paint.measureText(text) / 2.0) : (x1 + x2) / 8 + out * 0.75;
            ly = (y1 + y2) / 2;
        } else {
            double x1 = a.x, y1 = a.y + H / 2.0, x2, y2;
            if (w.to() == null) {
                int n = exits.merge(w.from(), 1, Integer::sum) - 1;
                x1 = x2 = a.x + n * 30;
                y2 = y1 + 48;
                text = "OUT  " + text;
            } else {
                Point b = pic.at.get(w.to());
                x2 = b.x + Math.max(-W / 3.0, Math.min(W / 3.0, (a.x - b.x) / 6.0));
                y2 = b.y - H / 2.0;
            }
            if (unseen(Math.min(x1, x2) - 200, Math.min(y1, y2) - 30, Math.max(x1, x2) + 200, Math.max(y1, y2) + 30)) return;
            paint.setStyle(Paint.Style.STROKE);
            g.drawLine((int) x1, (int) y1, (int) x2, (int) y2, paint);
            arrow(g, x2, y2, x1 - x2, y1 - y2);
            double f = w.to() == null ? 1.25 : 0.6;
            lx = x1 + (x2 - x1) * f;
            ly = y1 + (y2 - y1) * f;
        }
        if (!read) return;
        String s = text;
        int cx = (int) lx, cy = (int) ly;
        labels.add(() -> {
            float tw = paint.measureText(s);
            if (unseen(cx - tw / 2, cy - 9, cx + tw / 2, cy + 9)) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xe1f8fafc);
            g.drawRect(cx - tw / 2 - 3, cy - 9, cx + tw / 2 + 3, cy + 9, paint);
            paint.setColor(color == Ui.LOOP ? Ui.LOOP : Ui.BLUE);
            g.drawText(s, cx - tw / 2, cy + 4, paint);
        });
    }

    private String text(List<Network.Wire> bundle) {
        if (bundle.size() > 2) return bundle.size() + " values";
        StringBuilder s = new StringBuilder();
        for (Network.Wire x : bundle)
            s.append(s.length() == 0 ? "" : ", ").append(x.label()).append(shown == null ? "" : " = " + shown.apply(x.slot()));
        return s.toString();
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
