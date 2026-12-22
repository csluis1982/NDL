package ndl;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** What the two terminals share: a screen, a line to type on, and the lines typed before. */
abstract class TerminalView extends LinearLayout {
    final EditText input;
    final Button stop;
    final TextView prompt;
    final List<String> lines = new ArrayList<>();
    private final ListView screen;
    private final List<String> history = new ArrayList<>();
    private int back;            // how far back in history the input is
    private float size = 14;
    private final int ink;

    private final BaseAdapter rows = new BaseAdapter() {
        @Override public int getCount() { return lines.size(); }
        @Override public Object getItem(int i) { return lines.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View old, ViewGroup parent) {
            TextView t = (TextView) old;
            if (t == null) {
                t = new TextView(getContext());
                t.setTypeface(Ui.CODE);
                t.setTextColor(ink);
                t.setPadding(Ui.dp(getContext(), 8), 0, Ui.dp(getContext(), 8), 0);
            }
            t.setTextSize(size);
            t.setText(lines.get(i));
            return t;
        }
    };

    TerminalView(Context c, String sign, int paper, int ink, int inputType) {
        super(c);
        this.ink = ink;
        setOrientation(VERTICAL);
        screen = new ListView(c);
        screen.setBackgroundColor(paper);
        screen.setCacheColorHint(paper);
        screen.setDividerHeight(0);
        screen.setTranscriptMode(ListView.TRANSCRIPT_MODE_ALWAYS_SCROLL);
        screen.setAdapter(rows);
        screen.setOnItemLongClickListener((p, v, i, id) -> { copy(lines.get(i), "Line copied"); return true; });
        addView(screen, Ui.at(Ui.FILL, 0, 1));
        LinearLayout bottom = Ui.box(c, false);
        bottom.setGravity(android.view.Gravity.CENTER_VERTICAL);
        prompt = Ui.label(c, sign, 14, Ui.INK);
        prompt.setTypeface(Ui.CODE);
        input = new EditText(c);
        input.setInputType(inputType);
        input.setTypeface(Ui.CODE);
        input.setTextSize(14);
        input.setContentDescription("Terminal input");
        stop = Ui.button(c, "Stop", this::halt);
        stop.setEnabled(false);
        Button older = Ui.button(c, "↑", () -> recall(1)), newer = Ui.button(c, "↓", () -> recall(-1));
        older.setContentDescription("Earlier line");
        newer.setContentDescription("Later line");
        bottom.addView(prompt);
        bottom.addView(input, Ui.at(0, Ui.WRAP, 1));
        bottom.addView(older);
        bottom.addView(newer);
        bottom.addView(Ui.button(c, "Run", this::enter));
        bottom.addView(stop);
        addView(bottom, Ui.at(Ui.FILL, Ui.WRAP, 0));
        input.setOnKeyListener((v, code, e) -> key(code, e));
    }

    /** Keys of a real keyboard. Returns true when the key was used. */
    boolean key(int code, KeyEvent e) {
        if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN && code != KeyEvent.KEYCODE_ESCAPE) return false;
        if (code != KeyEvent.KEYCODE_ESCAPE && input.getLayout() != null) {
            int line = input.getLayout().getLineForOffset(Math.max(0, input.getSelectionEnd()));
            if (line != (code == KeyEvent.KEYCODE_DPAD_UP ? 0 : input.getLineCount() - 1)) return false;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (code == KeyEvent.KEYCODE_ESCAPE) halt(); else recall(code == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
        return true;
    }

    abstract void enter();
    abstract void halt();

    void zoom(float sp) {
        size = sp;
        input.setTextSize(sp);
        prompt.setTextSize(sp);
        rows.notifyDataSetChanged();
    }

    void recall(int by) {
        if (history.isEmpty()) return;
        back = Math.max(0, Math.min(history.size(), back + by));
        input.setText(back == 0 ? "" : history.get(history.size() - back));
        input.setSelection(input.length());
    }

    /** Takes the line that was typed, or null while the last one still runs. */
    String take(boolean busy) {
        if (busy) { say("  still running; tap Stop first"); return null; }
        String line = input.getText().toString().strip();
        input.setText("");
        back = 0;
        return line;
    }

    void remember(String line) { if (history.isEmpty() || !history.get(history.size() - 1).equals(line)) history.add(line); }

    void say(String s) {
        for (String l : s.split("\n", -1)) lines.add(l);
        rows.notifyDataSetChanged();
        screen.setSelection(lines.size() - 1);
    }

    void clear() { lines.clear(); rows.notifyDataSetChanged(); }

    void copyAll() { copy(String.join("\n", lines), "Terminal text copied"); }

    private void copy(String s, String said) {
        getContext().getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("NDL", s));
        Toast.makeText(getContext(), said, Toast.LENGTH_SHORT).show();
    }
}
