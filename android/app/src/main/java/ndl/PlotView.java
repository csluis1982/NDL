package ndl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** Line chart of the network's outputs over time, like PlotPanel on the desktop. Keeps the newest points only. */
final class PlotView extends View {
    private static final int MAX = 5000;
    private static final int[] COLORS = {Ui.BLUE, Ui.LOOP, Ui.GREEN, Ui.PURPLE, Ui.AMBER};

    private List<String> names = List.of();
    /** Each row is {t, output 1, output 2, ...}. */
    private final List<double[]> rows = new ArrayList<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    PlotView(Context c) {
        super(c);
        setBackgroundColor(0xffffffff);
        setContentDescription("Chart of the outputs over time");
    }

    /** The rows drawn now; the scatter plot shows the same ones. */
    List<double[]> rows() { return rows; }

    void reset(List<String> names) { this.names = names; rows.clear(); invalidate(); }

    void add(List<double[]> more) {
        rows.addAll(more);
        if (rows.size() > MAX) rows.subList(0, rows.size() - MAX).clear();
        invalidate();
    }

    @Override protected void onDraw(Canvas g) {
        float d = getResources().getDisplayMetrics().density;
        g.save();
        g.scale(d, d);
        paint.setTextSize(11);
        paint.setStrokeWidth(1);
        int l = 62, r = (int) (getWidth() / d) - 10, top = 24, bot = (int) (getHeight() / d) - 20;
        if (r <= l || bot <= top) { g.restore(); return; }
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Ui.LINE);
        g.drawRect(l, top, r, bot, paint);
        paint.setStyle(Paint.Style.FILL);
        float lx = l;
        for (int s = 0; s < names.size() && lx < r; s++) {
            paint.setColor(COLORS[s % COLORS.length]);
            g.drawRect(lx, 9, lx + 12, 13, paint);
            g.drawText(names.get(s), lx + 17, 15, paint);
            lx += 35 + paint.measureText(names.get(s));
        }
        if (rows.isEmpty()) { g.restore(); return; }
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double[] row : rows) for (int i = 1; i < row.length; i++)
            if (Double.isFinite(row[i])) { lo = Math.min(lo, row[i]); hi = Math.max(hi, row[i]); }
        if (lo > hi) { lo = 0; hi = 1; }
        if (hi == lo) { double x = Math.max(1, Math.abs(hi) * 0.1); hi += x; lo -= x; }
        double t0 = rows.get(0)[0], t1 = rows.get(rows.size() - 1)[0], span = t1 > t0 ? t1 - t0 : 1;
        paint.setColor(0xff404040);
        g.drawText(Ui.fmt(hi), 4, top + 8, paint);
        g.drawText(Ui.fmt(lo), 4, bot, paint);
        g.drawText("t = " + Ui.fmt(t0), l, bot + 14, paint);
        String end = Ui.fmt(t1);
        g.drawText(end, r - paint.measureText(end), bot + 14, paint);
        paint.setStrokeWidth(1.6f);
        float[] lines = new float[4 * rows.size()];
        for (int s = 1; s <= names.size(); s++) {
            paint.setColor(COLORS[(s - 1) % COLORS.length]);
            float px = 0, py = 0;
            boolean pen = false;
            int n = 0;
            for (double[] row : rows) {
                if (!Double.isFinite(row[s])) { pen = false; continue; }
                float x = l + (float) ((row[0] - t0) / span * (r - l));
                float y = bot - (float) ((row[s] / 2 - lo / 2) / (hi / 2 - lo / 2) * (bot - top));
                if (pen) { lines[n++] = px; lines[n++] = py; lines[n++] = x; lines[n++] = y; } else g.drawCircle(x, y, 2, paint);
                px = x; py = y; pen = true;
            }
            g.drawLines(lines, 0, n, paint);
        }
        g.restore();
    }
}
