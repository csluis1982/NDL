package ndl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.OverScroller;
import java.util.List;

/** Read-only code with line numbers. Draws only the lines on the screen, since the C of a big network is megabytes long. */
final class CodeLines extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller fling;
    private final GestureDetector touch;
    private String text = "";
    private int[] starts = {0};
    private List<Colours.Part> parts = List.of();
    private int longest;
    private float charW, lineH;

    CodeLines(Context c) {
        super(c);
        setBackgroundColor(Ui.PALE);
        setContentDescription("C code");
        paint.setTypeface(Ui.CODE);
        fling = new OverScroller(c);
        touch = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { fling.forceFinished(true); return true; }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) { move(getScrollX() + dx, getScrollY() + dy); return true; }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                fling.fling(getScrollX(), getScrollY(), (int) -vx, (int) -vy, 0, maxX(), 0, maxY());
                postInvalidateOnAnimation();
                return true;
            }
        });
        setSize(14);
    }

    void setSize(float sp) {
        paint.setTextSize(sp * getResources().getDisplayMetrics().scaledDensity);
        charW = paint.measureText("0");
        lineH = paint.getFontSpacing();
        move(getScrollX(), getScrollY());
        invalidate();
    }

    void show(String s, List<Colours.Part> p) {
        text = s;
        parts = p;
        int n = 1;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') n++;
        starts = new int[n];
        longest = 0;
        for (int i = 0, k = 1; i < s.length(); i++) if (s.charAt(i) == '\n') starts[k++] = i + 1;
        for (int k = 0; k < n; k++) longest = Math.max(longest, end(k) - starts[k]);
        move(getScrollX(), getScrollY());
        invalidate();
    }

    private int end(int k) { return k + 1 < starts.length ? starts[k + 1] - 1 : text.length(); }
    private float gutter() { return charW * Math.max(3, String.valueOf(starts.length).length()) + Ui.dp(getContext(), 14); }
    private int maxX() { return (int) Math.max(0, gutter() + (longest + 2) * charW - getWidth()); }
    private int maxY() { return (int) Math.max(0, (starts.length + 1) * lineH - getHeight()); }
    private void move(float x, float y) { scrollTo((int) Math.max(0, Math.min(maxX(), x)), (int) Math.max(0, Math.min(maxY(), y))); }

    @Override public boolean onTouchEvent(MotionEvent e) { return touch.onTouchEvent(e) || super.onTouchEvent(e); }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(e);
        move(getScrollX() + 3 * lineH * e.getAxisValue(MotionEvent.AXIS_HSCROLL), getScrollY() - 3 * lineH * e.getAxisValue(MotionEvent.AXIS_VSCROLL));
        return true;
    }

    @Override public void computeScroll() {
        if (fling.computeScrollOffset()) { move(fling.getCurrX(), fling.getCurrY()); postInvalidateOnAnimation(); }
    }

    /** The first part that ends after offset. */
    private int partAfter(int offset) {
        int lo = 0, hi = parts.size();
        while (lo < hi) { int m = (lo + hi) / 2; if (parts.get(m).end() > offset) hi = m; else lo = m + 1; }
        return lo;
    }

    @Override protected void onDraw(Canvas g) {
        float left = getScrollX() + gutter(), up = -paint.ascent();
        int from = (int) (getScrollY() / lineH), to = Math.min(starts.length - 1, (int) ((getScrollY() + getHeight()) / lineH));
        int first = (int) (getScrollX() / charW), many = (int) (getWidth() / charW) + 2;
        paint.setTextAlign(Paint.Align.LEFT);
        for (int k = from; k <= to; k++) {
            int a = Math.min(end(k), starts[k] + first), b = Math.min(end(k), a + many);
            for (int p = partAfter(a), at = a; at < b; ) {
                Colours.Part x = p < parts.size() ? parts.get(p) : null;
                int stop;
                if (x == null || x.start() > at) {
                    stop = x == null ? b : Math.min(b, x.start());
                    paint.setColor(Ui.INK);
                    paint.setFakeBoldText(false);
                } else {
                    stop = Math.min(b, x.end());
                    paint.setColor(x.color());
                    paint.setFakeBoldText(x.bold());
                    p++;
                }
                g.drawText(text, at, stop, gutter() + (at - starts[k]) * charW, k * lineH + up, paint);
                at = stop;
            }
        }
        paint.setFakeBoldText(false);
        paint.setColor(0xfff1f5f9);
        g.drawRect(getScrollX(), getScrollY(), left - Ui.dp(getContext(), 5), getScrollY() + getHeight(), paint);
        paint.setColor(0xff94a3b8);
        paint.setTextAlign(Paint.Align.RIGHT);
        for (int k = from; k <= to; k++) g.drawText(String.valueOf(k + 1), left - Ui.dp(getContext(), 9), k * lineH + up, paint);
    }
}
