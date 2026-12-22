package ndl;

import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;

/** The lambdac terminal. The session itself is the desktop's LambdacTerminal.Session. */
final class LambdacView extends TerminalView {
    final LambdacTerminal.Session session = new LambdacTerminal.Session();
    private volatile Process process;
    private Thread running;
    private String before = "";
    private boolean own;

    LambdacView(Context c) {
        super(c, "λ>", 0xff1c1917, 0xfff5f5f4,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        input.setMaxLines(10);
        // The Enter of a touch keyboard arrives as a new line in the text.
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int n, int m) { before = s.toString(); }
            @Override public void onTextChanged(CharSequence s, int a, int n, int m) { }
            @Override public void afterTextChanged(Editable s) {
                if (own || s.length() != before.length() + 1) return;
                int at = input.getSelectionEnd() - 1;
                if (at < 0 || s.charAt(at) != '\n' || !before.contentEquals(s.subSequence(0, at).toString() + s.subSequence(at + 1, s.length()))) return;
                own = true;
                s.delete(at, at + 1);
                own = false;
                enterKey();
            }
        });
        say("lambdac terminal: definitions are kept, expressions are compiled with lambdac and run.");
        say(session.lambdac == null ? "  lambdac was not found: set it with  :lambdac /path/to/lambdac" : "  using " + session.lambdac);
        if (session.lambdac == null) say("  (lambdac is a separate program that needs a C compiler; Android has none, so here expressions cannot be run)");
        say("Type :help for help.  Try:  sq x = x * x   then   sq 12");
        say("An unfinished line goes on to the next one; Run runs what you typed.\n");
    }

    @Override boolean key(int code, KeyEvent e) {
        if (code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) return super.key(code, e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.isCtrlPressed()) enter(); else if (e.isShiftPressed()) newLine(); else enterKey();
        }
        return true;
    }

    /** Enter: runs a finished input; otherwise, or on an empty last line, decides between the two. */
    void enterKey() {
        String text = input.getText().toString();
        int caret = Math.max(0, input.getSelectionEnd());
        boolean atEnd = text.substring(caret).isBlank();
        boolean emptyLine = text.contains("\n") && atEnd && text.substring(text.lastIndexOf('\n', Math.max(0, caret - 1)) + 1).isBlank();
        if (emptyLine || atEnd && LambdacTerminal.Session.complete(text)) enter();
        else newLine();
    }

    /** A new line, indented like the one before, or by two spaces after a line that is not finished. */
    private void newLine() {
        String text = input.getText().toString();
        int a = Math.max(0, input.getSelectionStart()), caret = Math.max(0, input.getSelectionEnd());
        int start = caret == 0 ? 0 : text.lastIndexOf('\n', caret - 1) + 1;
        String cur = text.substring(start, caret);
        String indent = cur.substring(0, cur.length() - cur.stripLeading().length());
        if (indent.isEmpty() && !cur.isBlank()) indent = "  ";
        own = true;
        input.getText().replace(Math.min(a, caret), Math.max(a, caret), "\n" + indent);
        own = false;
    }

    @Override void halt() { Process p = process; if (p != null) p.destroyForcibly(); }

    @Override void enter() {
        String line = take(running != null);
        if (line == null) return;
        say("λ> " + line.replace("\n", "\n.. "));
        if (line.isEmpty()) return;
        remember(line);
        if (line.equals(":clear")) { clear(); return; }
        stop.setEnabled(true);
        running = new Thread(() -> {
            try {
                session.command(line, s -> Ui.MAIN.post(() -> say(s)), p -> process = p);
            } catch (RuntimeException e) {
                Ui.MAIN.post(() -> say("  " + e.getMessage()));
            } finally {
                process = null;
                Ui.MAIN.post(() -> { running = null; stop.setEnabled(false); });
            }
        }, "lambdac");
        running.setDaemon(true);
        running.start();
    }
}
