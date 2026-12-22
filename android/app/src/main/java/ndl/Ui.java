package ndl;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small helpers to build the screens. */
final class Ui {
    static final int INK = 0xff1e293b, GREY = 0xff64748b, PALE = 0xfff8fafc, LINE = 0xffcbd5e1, BLUE = 0xff0284c7, RED = 0xffb91c1c,
            GREEN = 0xff15803d, PURPLE = 0xff7e22ce, AMBER = 0xffb45309, LOOP = 0xffc2410c;
    static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Letters of one width. Some phones (Samsung) put the user's own font in place of Typeface.MONOSPACE, so the file comes first. */
    static final Typeface CODE = code();

    private static Typeface code() {
        java.io.File f = new java.io.File("/system/fonts/DroidSansMono.ttf");
        if (f.canRead()) try { return Typeface.createFromFile(f); } catch (RuntimeException e) { /* use the usual one */ }
        return Typeface.MONOSPACE;
    }

    static int dp(Context c, float x) { return Math.round(x * c.getResources().getDisplayMetrics().density); }

    static LinearLayout box(Context c, boolean vertical) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        l.setBaselineAligned(false);
        return l;
    }

    static LinearLayout.LayoutParams at(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    static Button button(Context c, String text, Runnable run) {
        Button b = new Button(c, null, android.R.attr.borderlessButtonStyle);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{0xff94a3b8, BLUE}));
        b.setMinWidth(0);
        b.setMinimumWidth(dp(c, 44));
        b.setMinHeight(0);
        b.setMinimumHeight(dp(c, 44));
        b.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        b.setOnClickListener(v -> run.run());
        return b;
    }

    static TextView label(Context c, String text, float size, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        return t;
    }

    static EditText field(Context c, String hint, int inputType) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTypeface(CODE);
        return e;
    }

    static View line(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(at(FILL, Math.max(1, dp(c, 1)), 0));
        return v;
    }

    /** A thread with a large stack, so recursive functions go as deep as on a computer. */
    static Thread deep(Runnable r, String name) {
        Thread t = new Thread(null, r, name, (android.os.Process.is64Bit() ? 256L : 32L) << 20);
        t.setDaemon(true);
        return t;
    }

    /** What changed between two texts: {where, how much went, how much came}. */
    static int[] change(CharSequence a, CharSequence b) {
        int n = Math.min(a.length(), b.length()), i = 0, k = 0;
        while (i < n && a.charAt(i) == b.charAt(i)) i++;
        while (k < n - i && a.charAt(a.length() - 1 - k) == b.charAt(b.length() - 1 - k)) k++;
        return new int[]{i, a.length() - i - k, b.length() - i - k};
    }

    /** The same as GraphPanel.fmt of the desktop editor, but always with a point: NDL cannot read "0,5" back. */
    static String fmt(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return Double.toString(d);
        return d == Math.rint(d) && Math.abs(d) < 1e7 ? Long.toString((long) d) : String.format(java.util.Locale.ROOT, "%.4g", d);
    }

    private Ui() {}
}
