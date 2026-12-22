package ndl;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The program text: line numbers, colours, wavy lines under mistakes, and undo. */
final class CodeEdit extends EditText {
    private static final int MOST_UNDO = 2000;

    /** A colour that never changes the width of the text, so the layout stays as it is. */
    private static final class Tint extends CharacterStyle implements UpdateAppearance {
        final int color;
        final boolean bold;
        Tint(int color, boolean bold) { this.color = color; this.bold = bold; }
        @Override public void updateDrawState(TextPaint p) { p.setColor(color); p.setFakeBoldText(bold); }
    }

    private record Edit(int at, String gone, String come, int caret) {}

    private final Paint gutter = new Paint(Paint.ANTI_ALIAS_FLAG), wave = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Deque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private List<Diag> diags = List.of();
    private String before = "";
    private boolean loading, undoing;
    private int digits;
    Runnable onEdit = () -> { }, onCaret = () -> { };

    CodeEdit(Context c) {
        super(c);
        setTypeface(Ui.CODE);
        setTextColor(Ui.INK);
        setBackgroundColor(0xffffffff);
        setGravity(Gravity.TOP | Gravity.START);
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        setImeOptions(EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        setHorizontallyScrolling(true);
        setTypeface(Ui.CODE);
        setContentDescription("Program text");
        wave.setStyle(Paint.Style.STROKE);
        wave.setStrokeWidth(Ui.dp(c, 1.3f));
        setTextSize(14);
        addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int n, int m) { before = s.toString(); }
            @Override public void onTextChanged(CharSequence s, int a, int n, int m) { }
            @Override public void afterTextChanged(Editable s) { changed(s); }
        });
    }

    private void changed(Editable s) {
        fitGutter();
        if (loading) return;
        int[] d = Ui.change(before, s);
        if (d[1] == 0 && d[2] == 0) return;
        moveDiags(d);
        if (!undoing) {
            redo.clear();
            undo.push(new Edit(d[0], before.substring(d[0], d[0] + d[1]), s.subSequence(d[0], d[0] + d[2]).toString(), getSelectionStart()));
            if (undo.size() > MOST_UNDO) undo.removeLast();
        }
        onEdit.run();
    }

    /** Until the next check, marks after the change move along with their text. */
    private void moveDiags(int[] d) {
        int by = d[2] - d[1];
        if (by == 0 || diags.isEmpty()) return;
        List<Diag> moved = new ArrayList<>();
        for (Diag x : diags) moved.add(x.start() < d[0] ? x : new Diag(x.level(), x.message(), x.line(), x.col(), x.start() + by, x.end() + by));
        diags = moved;
    }

    void load(String s) {
        loading = true;
        diags = List.of();
        setText(s);
        loading = false;
        undo.clear();
        redo.clear();
        setSelection(0);
        scrollTo(0, 0);
    }

    void undo() { swap(undo, redo); }
    void redo() { swap(redo, undo); }

    private void swap(Deque<Edit> from, Deque<Edit> to) {
        if (from.isEmpty()) return;
        Edit e = from.pop();
        undoing = true;
        getText().replace(e.at, e.at + e.come.length(), e.gone);
        undoing = false;
        to.push(new Edit(e.at, e.come, e.gone, 0));
        setSelection(e.at + e.gone.length());
    }

    /** Puts text in place of the selection. */
    void insert(String s) {
        int a = Math.min(getSelectionStart(), getSelectionEnd()), b = Math.max(getSelectionStart(), getSelectionEnd());
        getText().replace(Math.max(0, a), Math.max(0, b), s);
    }

    /** Colours the text. Only what differs is touched, so typing stays quick. */
    void paint(List<Colours.Part> parts, List<Diag> ds) {
        Editable s = getText();
        Set<Colours.Part> want = new HashSet<>(parts);
        for (Tint t : s.getSpans(0, s.length(), Tint.class))
            if (!want.remove(new Colours.Part(s.getSpanStart(t), s.getSpanEnd(t), t.color, t.bold))) s.removeSpan(t);
        for (Colours.Part p : parts)
            if (p.end() <= s.length() && want.contains(p)) s.setSpan(new Tint(p.color(), p.bold()), p.start(), p.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        diags = ds;
        invalidate();
    }

    void show(Diag d) {
        if (d.end() > length()) return;
        requestFocus();
        setSelection(d.start(), d.end());
    }

    @Override protected void onSelectionChanged(int a, int b) {
        super.onSelectionChanged(a, b);
        if (onCaret != null) onCaret.run();
    }

    /** {line, column}, both from 1. */
    int[] position() {
        String s = getText().toString();
        int caret = Math.max(0, getSelectionEnd()), line = 1, start = 0;
        for (int i = 0; i < caret; i++) if (s.charAt(i) == '\n') { line++; start = i + 1; }
        return new int[]{line, caret - start + 1};
    }

    @Override public void setTextSize(int unit, float size) {
        super.setTextSize(unit, size);
        digits = 0;
        if (gutter != null) fitGutter();
    }

    private void fitGutter() {
        int n = Math.max(3, String.valueOf(Math.max(1, getLineCount())).length());
        if (n == digits) return;
        digits = n;
        setPadding((int) (getPaint().measureText("0") * n) + Ui.dp(getContext(), 14), Ui.dp(getContext(), 4), Ui.dp(getContext(), 8), Ui.dp(getContext(), 4));
    }

    @Override protected void onDraw(Canvas g) {
        fitGutter();
        super.onDraw(g);
        Layout l = getLayout();
        if (l == null) return;
        int left = getScrollX(), wide = getPaddingLeft() - Ui.dp(getContext(), 5), top = getExtendedPaddingTop();
        int from = l.getLineForVertical(getScrollY() - top), to = l.getLineForVertical(getScrollY() + getHeight() - top);
        g.save();
        g.clipRect(left + getPaddingLeft(), getScrollY(), left + getWidth(), getScrollY() + getHeight());
        for (Diag d : diags) drawWave(g, l, d, from, to, top);
        g.restore();
        gutter.setColor(0xfff1f5f9);
        g.drawRect(left, getScrollY(), left + wide, getScrollY() + getHeight(), gutter);
        gutter.setColor(0xff94a3b8);
        gutter.setTypeface(getTypeface());
        gutter.setTextSize(getTextSize());
        gutter.setTextAlign(Paint.Align.RIGHT);
        for (int i = from; i <= to; i++)
            g.drawText(String.valueOf(i + 1), left + wide - Ui.dp(getContext(), 4), top + l.getLineBaseline(i), gutter);
    }

    private void drawWave(Canvas g, Layout l, Diag d, int from, int to, int top) {
        int n = length(), end = Math.min(n, Math.max(d.end(), d.start() + 1)), start = Math.max(0, Math.min(d.start(), end - 1));
        if (end <= 0) return;
        wave.setColor(d.isError() ? 0xffff0000 : 0xffd97706);
        float u = Ui.dp(getContext(), 2);
        for (int i = Math.max(from, l.getLineForOffset(start)); i <= Math.min(to, l.getLineForOffset(end)); i++) {
            float x1 = i == l.getLineForOffset(start) ? l.getPrimaryHorizontal(start) : 0;
            float x2 = i == l.getLineForOffset(end) ? l.getPrimaryHorizontal(end) : l.getLineRight(i);
            float y = top + l.getLineBaseline(i) + 2 * u;
            for (float x = x1; x < Math.max(x1 + 2 * u, x2); x += 2 * u) {
                g.drawLine(getPaddingLeft() + x, y, getPaddingLeft() + x + u, y - u, wave);
                g.drawLine(getPaddingLeft() + x + u, y - u, getPaddingLeft() + x + 2 * u, y, wave);
            }
        }
    }
}
