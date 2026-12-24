package ndl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Scatter plot, like ScatterPanel on the desktop: one output of the net against another, one point for each step,
 * with a curve through them. The curve is a fit (see Fit) or another output of the net. Touch a point to read it.
 */
final class ScatterView extends LinearLayout {
    private static final int SOFT = 0xff475569, GRID = 0xffe2e8f0;
    private static final String NONE = "No curve", OUTPUT = "Output ";

    /** A list to choose from. It keeps what the user has set when another program has the same name. */
    final class Choice extends Spinner {
        private final ArrayAdapter<Object> items;
        Object now;
        private boolean picked;

        Choice(Context c, String what) {
            super(c);
            setContentDescription(what);
            items = new ArrayAdapter<>(c, android.R.layout.simple_spinner_item);
            items.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            setAdapter(items);
            setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                    // Android also calls this, later, for what fill has set.
                    if (items.getItem(i).equals(now)) return;
                    now = items.getItem(i);
                    picked = true;
                    refresh();
                }
                @Override public void onNothingSelected(AdapterView<?> p) { }
            });
        }

        void fill(List<?> all, Object otherwise) {
            now = picked && all.contains(now) ? now : otherwise;
            items.clear();
            items.addAll(all);
            setSelection(all.indexOf(now));
        }
    }

    final Choice xs, ys, curves;
    /** The formula and how good it is. */
    final TextView result;
    private final Points canvas;
    /** Fitting waits a moment, so that a fast run fits a few times a second and not on every frame. */
    private final Runnable soon = this::refresh;
    private boolean waiting;

    private List<String> names = List.of();
    private List<double[]> rows = List.of();
    private double[] px = {}, py = {};
    private Fit fit;
    /** The points of an output used as the curve, in order of x; null when the curve is a fit. */
    private double[][] line;

    ScatterView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(0xffffffff);
        xs = new Choice(c, "Across, x");
        ys = new Choice(c, "Up, y");
        curves = new Choice(c, "Curve");
        LinearLayout bar = Ui.box(c, false);
        for (Choice s : new Choice[]{xs, ys, curves}) {
            LinearLayout one = Ui.box(c, true);
            TextView head = Ui.label(c, s == xs ? "Across (x)" : s == ys ? "Up (y)" : "Curve", 12, Ui.GREY);
            head.setPadding(Ui.dp(c, 8), Ui.dp(c, 2), 0, 0);
            one.addView(head);
            one.addView(s, Ui.at(Ui.FILL, Ui.dp(c, 36), 0));
            bar.addView(one, Ui.at(0, Ui.WRAP, s == curves ? 1.4f : 1));
        }
        addView(bar);
        canvas = new Points(c);
        addView(canvas, Ui.at(Ui.FILL, 0, 1));
        result = Ui.label(c, " ", 12, Ui.INK);
        result.setTextIsSelectable(true);
        addView(result);
    }

    /** A new run. names[i] is column i of the rows: the time and the outputs that are not text. */
    void reset(List<String> names, List<double[]> rows) {
        this.rows = rows;
        if (!names.equals(this.names)) {
            this.names = names;
            List<String> shown = new ArrayList<>(), outs = new ArrayList<>();
            for (String n : names) if (n != null) { shown.add(n); if (!n.equals("t")) outs.add(n); }
            List<Object> all = new ArrayList<>(List.of(NONE));
            all.addAll(List.of(Fit.Kind.values()));
            for (String n : outs) all.add(OUTPUT + n);
            // Outputs called x and y are meant for this; otherwise the first two, or the first over time.
            String across = outs.size() < 2 ? "t" : outs.contains("x") ? "x" : outs.get(0).equals("y") ? outs.get(1) : outs.get(0), up = "t";
            for (String n : outs) if (!n.equals(across)) { up = n; break; }
            xs.fill(shown, across);
            ys.fill(shown, outs.contains("y") ? "y" : up);
            curves.fill(all, Fit.Kind.LINE);
        }
        refresh();
    }

    /** The rows have changed. */
    void more() { if (!waiting) { waiting = true; Ui.MAIN.postDelayed(soon, 120); } }

    void refresh() {
        waiting = false;
        Ui.MAIN.removeCallbacks(soon);
        fit = null;
        line = null;
        px = py = new double[0];
        canvas.invalidate();
        if (getVisibility() != VISIBLE) return;            // setScatter calls this again
        int x = names.indexOf(xs.now), y = names.indexOf(ys.now);
        int other = curves.now instanceof String s && s.startsWith(OUTPUT) ? names.indexOf(s.substring(OUTPUT.length())) : -1;
        if (x < 0 || y < 0) { result.setText("Load a program first"); return; }
        List<double[]> ok = new ArrayList<>();
        for (double[] r : rows) if (Double.isFinite(r[x]) && Double.isFinite(r[y])) ok.add(r);
        px = column(ok, x);
        py = column(ok, y);
        String text = px.length + (px.length == 1 ? " point" : " points") + (ok.size() < rows.size() ? " (" + (rows.size() - ok.size()) + " left out: not a number)" : "");
        if (px.length == 0) text = "No points yet: tap Run";
        else if (other >= 0) {
            List<double[]> on = new ArrayList<>();
            for (double[] r : ok) if (Double.isFinite(r[other])) on.add(r);
            on.sort(Comparator.comparingDouble(r -> r[x]));
            line = new double[][]{column(on, x), column(on, other)};
            double[] real = column(on, y);
            text = "curve: " + names.get(other) + (real.length == 0 ? "   has no numbers" : quality(Fit.r2(line[1], real), Fit.error(line[1], real))) + "     " + text;
        } else if (curves.now instanceof Fit.Kind k) {
            fit = Fit.of(k, px, py);
            text = (fit.problem() != null ? k + " " + fit.problem() : fit.equation() + quality(fit.r2(), fit.error())) + "     " + text;
        }
        result.setText(text);
    }

    private static double[] column(List<double[]> rows, int k) {
        double[] c = new double[rows.size()];
        for (int i = 0; i < c.length; i++) c[i] = rows.get(i)[k];
        return c;
    }

    private static String quality(double r2, double error) {
        return (Double.isNaN(r2) ? "" : "     R² = " + String.format(Locale.ROOT, "%.4f", r2)) + "     typical error " + Fit.num(error);
    }

    /** From lo to hi with round numbers at every step. The same as ScatterPanel.Axis of the desktop. */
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
            return new Axis(mid - half, mid + half, (k <= 1 ? 1 : k <= 2 ? 2 : k <= 5 ? 5 : 10) * ten);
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
                return v == 0 ? "0" : String.format(Locale.ROOT, "%." + digits + "e", v);
            }
            int digits = (int) Math.max(0, Math.min(15, -Math.floor(Math.log10(step) + 1e-9)));
            return String.format(Locale.ROOT, "%." + digits + "f", v + 0.0);
        }
    }

    private final class Points extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density = getResources().getDisplayMetrics().density;
        /** Where the finger was last, or -1. */
        private float fx = -1, fy;

        Points(Context c) { super(c); setContentDescription("Scatter plot. Touch a point to read it."); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            fx = e.getX() / density;
            fy = e.getY() / density;
            invalidate();
            return true;
        }

        private void line(Canvas g, float x1, float y1, float x2, float y2) { g.drawLine(x1, y1, x2, y2, paint); }

        @Override protected void onDraw(Canvas g) {
            g.save();
            g.scale(density, density);
            paint.setTextSize(11);
            paint.setStrokeWidth(1);
            paint.setStyle(Paint.Style.FILL);
            Axis ax = Axis.of(px), ay = line == null ? Axis.of(py) : Axis.of(py, line[1]);
            float wide = 0, xw = 0;
            for (double v : ay.ticks()) wide = Math.max(wide, paint.measureText(ay.text(v)));
            for (double v : ax.ticks()) xw = Math.max(xw, paint.measureText(ax.text(v)));
            float w = getWidth() / density, l = wide + 14, r = w - 14, top = 34, bot = getHeight() / density - 32;
            if (r - l < 40 || bot - top < 40) { g.restore(); return; }

            // Grid and numbers, quieter than the data. On a narrow screen some numbers are left out.
            float end = -1e9f;
            for (double v : ax.ticks()) {
                float x = l + (float) ax.part(v) * (r - l);
                paint.setColor(GRID);
                line(g, x, top, x, bot);
                if (x - xw / 2 < end + 6) continue;
                paint.setColor(SOFT);
                String s = ax.text(v);
                g.drawText(s, x - paint.measureText(s) / 2, bot + 14, paint);
                end = x + xw / 2;
            }
            end = 1e9f;
            for (double v : ay.ticks()) {
                float y = bot - (float) ay.part(v) * (bot - top);
                paint.setColor(GRID);
                line(g, l, y, r, y);
                if (y > end - 13) continue;
                paint.setColor(SOFT);
                String s = ay.text(v);
                g.drawText(s, l - 6 - paint.measureText(s), y + 4, paint);
                end = y;
            }
            if (names.isEmpty() || px.length == 0) {
                String s = names.isEmpty() ? "Load a program, then tap Run" : "No points yet: tap Run";
                paint.setColor(SOFT);
                g.drawText(s, (l + r - paint.measureText(s)) / 2, (top + bot) / 2, paint);
                g.restore();
                return;
            }
            String xn = String.valueOf(xs.now), yn = String.valueOf(ys.now);
            paint.setColor(Ui.INK);
            g.drawText(xn, r - paint.measureText(xn), bot + 28, paint);
            g.drawText(yn, 8, top - 8, paint);
            legend(g, Math.max(l, 24 + paint.measureText(yn)));

            g.save();
            g.clipRect(l, top, r + 1, bot + 1);
            boolean few = px.length <= 300;
            float d = few ? 8 : px.length <= 1500 ? 6 : 4;
            for (int i = 0; i < px.length; i++) {
                float x = l + (float) ax.part(px[i]) * (r - l), y = bot - (float) ay.part(py[i]) * (bot - top);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(few ? Ui.BLUE : Ui.BLUE & 0xffffff | 110 << 24);
                g.drawCircle(x, y, d / 2, paint);
                if (!few) continue;
                paint.setStyle(Paint.Style.STROKE);            // keeps overlapping points apart
                paint.setColor(0xffffffff);
                g.drawCircle(x, y, d / 2, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            paint.setColor(Ui.LOOP);
            curve(g, ax, ay, l, r, top, bot);
            g.restore();
            if (fx >= 0) read(g, ax, ay, l, r, top, bot, w, xn, yn);
            g.restore();
        }

        private void legend(Canvas g, float l) {
            if (!(line != null && line[0].length > 0 || fit != null && fit.problem() == null)) return;
            paint.setColor(Ui.BLUE);
            g.drawCircle(l + 4, 13, 4, paint);
            paint.setColor(Ui.INK);
            g.drawText("one step", l + 14, 17, paint);
            float x = l + 34 + paint.measureText("one step");
            paint.setColor(Ui.LOOP);
            g.drawRect(x, 12, x + 18, 14, paint);
            paint.setColor(Ui.INK);
            g.drawText(line != null ? curves.now.toString().substring(OUTPUT.length()) : curves.now + " fit", x + 24, 17, paint);
        }

        private void curve(Canvas g, Axis ax, Axis ay, float l, float r, float top, float bot) {
            Path path = new Path();
            boolean pen = false;
            int n = line != null ? line[0].length : fit != null && fit.curve() != null ? (int) (r - l) + 1 : 0;
            for (int i = 0; i < n; i++) {
                double x = line != null ? l + ax.part(line[0][i]) * (r - l) : l + i;
                double v = line != null ? line[1][i] : fit.curve().applyAsDouble(ax.lo() + (ax.hi() - ax.lo()) * i / (r - l));
                if (!Double.isFinite(v)) { pen = false; continue; }
                // Far outside the picture is as good as just outside, and drawing stays exact.
                double y = Math.max(-1e4, Math.min(1e4, bot - ay.part(v) * (bot - top)));
                if (pen) path.lineTo((float) x, (float) y); else path.moveTo((float) x, (float) y);
                pen = true;
            }
            g.drawPath(path, paint);
        }

        /** Shows the numbers of the point nearest to the finger. */
        private void read(Canvas g, Axis ax, Axis ay, float l, float r, float top, float bot, float w, String xn, String yn) {
            int near = -1;
            float hx = 0, hy = 0;
            double least = 32 * 32;
            for (int i = 0; i < px.length; i++) {
                float x = l + (float) ax.part(px[i]) * (r - l), y = bot - (float) ay.part(py[i]) * (bot - top);
                double d = (x - fx) * (x - fx) + (y - fy) * (y - fy);
                if (d < least) { least = d; near = i; hx = x; hy = y; }
            }
            if (near < 0) return;
            List<String> text = new ArrayList<>(List.of(xn + " = " + Ui.fmt(px[near]), yn + " = " + Ui.fmt(py[near])));
            if (fit != null && fit.curve() != null) text.add("curve = " + Ui.fmt(fit.curve().applyAsDouble(px[near])));
            float bw = 0, bh = text.size() * 16 + 10;
            for (String s : text) bw = Math.max(bw, paint.measureText(s));
            bw += 16;
            float x = hx + 12, y = hy - bh - 8;
            if (x + bw > w - 4) x = Math.max(4, hx - bw - 12);
            if (y < 4) y = hy + 12;
            paint.setStrokeWidth(2);
            paint.setColor(Ui.INK);
            g.drawCircle(hx, hy, 6, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xffffffff);
            g.drawRoundRect(x, y, x + bw, y + bh, 4, 4, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1);
            paint.setColor(0xff94a3b8);
            g.drawRoundRect(x, y, x + bw, y + bh, 4, 4, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Ui.INK);
            for (int i = 0; i < text.size(); i++) g.drawText(text.get(i), x + 8, y + 17 + i * 16, paint);
        }
    }
}
