package ndl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.SubMenu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/** The NDL editor on Android: the same tools as the desktop window, one tab at a time, or side by side on a wide screen. */
public final class MainActivity extends Activity {
    private static final String STARTER = """
            type Num = Float;

            node Add(x: Num, y: Num) -> (h: Num) { h = x + y; }

            net Example(p: Num, q: Num) -> (out: Num) {
                let sum = Add(x: p, y: q);
                out = sum;
            }
            """;
    private static final String[] TABS = {"Editor", "Simulator", "C code", "SKI", "lambdac"};
    private static final int EDITOR = 0, SIMULATOR = 1, C_CODE = 2, SKI = 3, LAMBDAC = 4;
    private static final int OPEN = 1, EXPORT = 2;

    Workspace files;
    CodeEdit text;
    SimulatorView simulator;
    SkiView ski;
    LambdacView lambdac;
    CodeLines cCode;
    final List<Object> problems = new ArrayList<>();

    private final ExecutorService checker = Executors.newSingleThreadExecutor(r -> Ui.deep(r, "ndl-check"));
    private final Runnable recheck = () -> check(null);
    private LinearLayout root, header, tabBar, body, editorPane, findBar;
    private FrameLayout side;
    private View[] pages;
    private final Button[] tabs = new Button[TABS.length];
    private HorizontalScrollView symbols;
    private TextView title, position, cNote;
    private EditText find, replace;
    private ArrayAdapter<Object> problemRows;
    private ListView problemList;

    private Path file;
    private String saved = "", shownC = "", cFrom;
    private int tab = EDITOR, lastSide = SIMULATOR;
    /** Goes up with every check, so that only the newest one is done. */
    private volatile int asked;
    private float textSize = 14;
    private boolean wide, keyboard;
    /** What to write once the user has chosen where: makes the bytes. */
    private Writer pending;
    private String pendingKind;

    interface Writer { void to(OutputStream out) throws IOException; }

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        files = new Workspace(this);
        build();
        // The app keeps clear of the bars and the keyboard by itself (see fitScreen), the same way on every Android.
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        setContentView(root);
        arrange();
        restore();
    }

    // ---- the screen ----
    private void build() {
        root = Ui.box(this, true);
        root.setBackgroundColor(Ui.INK);         // seen behind the system bars
        header = Ui.box(this, false);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Ui.INK);
        title = Ui.label(this, "", 17, 0xffffffff);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.START);
        title.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 4), 0);
        header.addView(title, Ui.at(0, Ui.WRAP, 1));
        Button save = Ui.button(this, "Save", this::save), load = Ui.button(this, "Load ▶", this::simulate), more = Ui.button(this, "⋮", () -> { });
        load.setContentDescription("Load into simulator");
        more.setContentDescription("Menu");
        more.setTextSize(20);
        for (Button b : new Button[]{save, load, more}) { b.setTextColor(0xffffffff); header.addView(b, Ui.at(Ui.WRAP, Ui.dp(this, 52), 0)); }
        more.setOnClickListener(this::showMenu);
        root.addView(header);

        tabBar = Ui.box(this, false);
        tabBar.setBackgroundColor(0xfff1f5f9);
        for (int i = 0; i < TABS.length; i++) {
            int k = i;
            tabs[i] = Ui.button(this, TABS[i], () -> select(k));
            tabs[i].setTextSize(13);
            tabs[i].setSingleLine(true);
            tabs[i].setPadding(0, 0, 0, 0);
            tabs[i].setMinimumWidth(0);
            tabBar.addView(tabs[i], Ui.at(0, Ui.dp(this, 46), 1));
        }
        root.addView(tabBar);

        text = new CodeEdit(this);
        text.setSaveEnabled(false);
        text.onEdit = () -> { Ui.MAIN.removeCallbacks(recheck); Ui.MAIN.postDelayed(recheck, 300); showTitle(); };
        editorPane = Ui.box(this, true);
        buildFindBar();
        editorPane.addView(findBar);
        editorPane.addView(text, Ui.at(Ui.FILL, 0, 1));
        position = Ui.label(this, "", 12, Ui.GREY);
        position.setBackgroundColor(0xfff1f5f9);
        text.onCaret = () -> { if (position != null) showPosition(); };
        editorPane.addView(position);
        problemRows = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, problems) {
            @Override public View getView(int i, View old, ViewGroup parent) {
                TextView t = old != null ? (TextView) old : Ui.label(MainActivity.this, "", 13, Ui.INK);
                Object o = getItem(i);
                t.setText(o.toString());
                t.setTextColor(!(o instanceof Diag d) ? Ui.INK : d.isError() ? Ui.RED : Ui.AMBER);
                return t;
            }
        };
        problemList = new ListView(this);
        problemList.setDividerHeight(0);
        problemList.setContentDescription("Problems and messages");
        problemList.setAdapter(problemRows);
        problemList.setOnItemClickListener((p, v, i, id) -> { if (problems.get(i) instanceof Diag d) text.show(d); });
        editorPane.addView(problemList, Ui.at(Ui.FILL, Ui.dp(this, 92), 0));

        simulator = new SimulatorView(this);
        simulator.onFull = on -> arrange();
        ski = new SkiView(this, () -> { String s = contents(); Path p = place(); return () -> Compiler.check(s, p); });
        lambdac = new LambdacView(this);
        pages = new View[]{editorPane, simulator, buildCView(), ski, lambdac};
        side = new FrameLayout(this);
        for (int i = 1; i < pages.length; i++) side.addView(pages[i], new FrameLayout.LayoutParams(Ui.FILL, Ui.FILL));
        body = Ui.box(this, false);
        body.setBackgroundColor(0xffffffff);
        body.addView(editorPane, Ui.at(0, Ui.FILL, 1));
        body.addView(side, Ui.at(0, Ui.FILL, 1));
        root.addView(body, Ui.at(Ui.FILL, 0, 1));
        buildSymbols();
        root.addView(symbols);
        root.setOnApplyWindowInsetsListener((v, in) -> { fitScreen(in); return in; });
    }

    /** Keeps clear of the system bars, the camera and the keyboard. */
    @SuppressWarnings("deprecation")
    private void fitScreen(WindowInsets in) {
        int l, t, r, b;
        boolean up;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            l = i.left; t = i.top; r = i.right; b = i.bottom;
            up = in.isVisible(WindowInsets.Type.ime());
        } else {
            l = in.getSystemWindowInsetLeft(); t = in.getSystemWindowInsetTop(); r = in.getSystemWindowInsetRight(); b = in.getSystemWindowInsetBottom();
            up = b > Ui.dp(this, 120);
        }
        root.setPadding(l, t, r, b);
        if (up == keyboard) return;
        keyboard = up;
        root.post(() -> { simulator.keyboard(keyboard); problemList.setVisibility(keyboard && !wide ? View.GONE : View.VISIBLE); showSymbols(); });
    }

    private void arrange() {
        wide = getResources().getConfiguration().screenWidthDp >= 840;
        boolean full = simulator.isFull();
        header.setVisibility(full ? View.GONE : View.VISIBLE);
        tabBar.setVisibility(full ? View.GONE : View.VISIBLE);
        tabs[EDITOR].setVisibility(wide ? View.GONE : View.VISIBLE);
        select(full ? SIMULATOR : wide && tab == EDITOR ? lastSide : tab);
        if (full) editorPane.setVisibility(View.GONE);
        root.requestApplyInsets();
    }

    int tab() { return tab; }
    String titleText() { return title.getText().toString(); }

    void select(int k) {
        if (k == EDITOR && wide) { text.requestFocus(); k = lastSide; }
        boolean changed = k != tab;
        tab = k;
        if (k != EDITOR) lastSide = k;
        editorPane.setVisibility(wide || k == EDITOR ? View.VISIBLE : View.GONE);
        side.setVisibility(wide || k != EDITOR ? View.VISIBLE : View.GONE);
        for (int i = 1; i < pages.length; i++) pages[i].setVisibility(i == lastSide ? View.VISIBLE : View.GONE);
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setTextColor(i == k ? Ui.BLUE : Ui.GREY);
            tabs[i].setTypeface(null, i == k ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            tabs[i].setSelected(i == k);
        }
        if (changed && (k == SIMULATOR || k == C_CODE)) hideKeyboard();
        if (k == C_CODE) check(null);
        if (changed && k == SKI) ski.input.requestFocus();
        if (changed && k == LAMBDAC) lambdac.input.requestFocus();
        showSymbols();
    }

    private void toggleScatter() {
        simulator.setScatter(tab != SIMULATOR || !simulator.isScatter());
        select(SIMULATOR);
    }

    private void toggle(int k) { select(tab == k ? (wide ? SIMULATOR : EDITOR) : k); }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        View f = getCurrentFocus();
        if (f != null) f.clearFocus();
    }

    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); arrange(); }

    /** Signs that take several taps on a touch keyboard. They go to the text that has the focus. */
    private void buildSymbols() {
        symbols = new HorizontalScrollView(this);
        symbols.setHorizontalScrollBarEnabled(false);
        symbols.setBackgroundColor(0xfff1f5f9);
        LinearLayout row = Ui.box(this, false);
        for (String s : "{ } ( ) [ ] ; : = , . -> \\ λ + - * / % ^ < > ! & | ? \" _".split(" ")) {
            Button b = Ui.button(this, s, () -> type(s));
            b.setTypeface(Ui.CODE);
            b.setTextColor(Ui.INK);
            b.setFocusable(false);
            row.addView(b, Ui.at(Ui.WRAP, Ui.dp(this, 42), 0));
        }
        symbols.addView(row);
    }

    private void showSymbols() {
        boolean typing = tab == EDITOR || tab == SKI || tab == LAMBDAC || wide;
        symbols.setVisibility(typing && keyboard ? View.VISIBLE : View.GONE);
    }

    private void type(String s) {
        if (!(getCurrentFocus() instanceof EditText e)) return;
        int a = Math.max(0, Math.min(e.getSelectionStart(), e.getSelectionEnd())), b = Math.max(0, Math.max(e.getSelectionStart(), e.getSelectionEnd()));
        e.getText().replace(a, b, s);
    }

    // ---- menus: the ones of the desktop ----
    private void showMenu(View at) {
        PopupMenu p = new PopupMenu(this, at);
        fill(p.getMenu());
        p.show();
    }

    void fill(Menu m) {
        SubMenu f = m.addSubMenu("File");
        item(f, "New", () -> mayDiscard(() -> setContents("", null)));
        item(f, "Open...", () -> mayDiscard(() -> openDialog(file == null || file.getParent() == null ? files.root : file.getParent().toFile())));
        item(f, "Open from this device...", () -> mayDiscard(this::openFromDevice));
        item(f, "Save", this::save);
        item(f, "Save As...", () -> saveAs(null));
        item(f, "Save a copy to this device...", () -> { String s = contents(); export("ndl", o -> o.write(s.getBytes(StandardCharsets.UTF_8))); });
        SubMenu e = m.addSubMenu("Edit");
        item(e, "Undo", text::undo);
        item(e, "Redo", text::redo);
        item(e, "Cut", () -> text.onTextContextMenuItem(android.R.id.cut));
        item(e, "Copy", () -> text.onTextContextMenuItem(android.R.id.copy));
        item(e, "Paste", () -> text.onTextContextMenuItem(android.R.id.paste));
        item(e, "Select All", () -> { select(EDITOR); text.requestFocus(); text.selectAll(); });
        item(e, "Find and Replace", this::openFind);
        SubMenu v = m.addSubMenu("View");
        item(v, "Bigger Text", () -> zoom(2));
        item(v, "Smaller Text", () -> zoom(-2));
        item(v, "Full Graph On or Off", () -> simulator.setFull(!simulator.isFull()));
        item(v, "Zoom Graph In", () -> simulator.graph.zoomBy(1.25));
        item(v, "Zoom Graph Out", () -> simulator.graph.zoomBy(0.8));
        item(v, "Fit Graph", simulator.graph::fit);
        if (tab == SKI || tab == LAMBDAC) item(v, "Copy All Terminal Text", tab == SKI ? ski::copyAll : lambdac::copyAll);
        SubMenu c = m.addSubMenu("Compile");
        item(c, "Check Program", this::checkProgram);
        item(c, "Compile to Runnable Jar...", () -> compileTo("jar"));
        item(c, "Compile to Java Source...", () -> compileTo("java"));
        item(c, "Compile to C Source...", () -> compileTo("c"));
        item(c, "Show C Code", () -> toggle(C_CODE));
        SubMenu s = m.addSubMenu("Simulate");
        item(s, "Load into Simulator", this::simulate);
        item(s, "Run or Pause", () -> press(simulator.play));
        item(s, "One Step", () -> press(simulator.step));
        item(s, "Reset", () -> press(simulator.reset));
        item(s, "Scatter Plot On or Off", this::toggleScatter);
        item(s, "SKI Terminal", () -> toggle(SKI));
        item(s, "lambdac Terminal", () -> toggle(LAMBDAC));
    }

    private static void press(Button b) { if (b.isEnabled()) b.performClick(); }

    private static void item(Menu m, String name, Runnable run) {
        m.add(name).setOnMenuItemClickListener(i -> { run.run(); return true; });
    }

    /** The keys of the desktop, for a real keyboard. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        Runnable r = shortcut(e.getKeyCode(), e.isCtrlPressed(), e.isShiftPressed());
        if (r == null || e.isAltPressed()) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN && (e.getRepeatCount() == 0 || r == undoKey || r == redoKey)) r.run();
        return true;
    }

    private final Runnable undoKey = () -> text.undo(), redoKey = () -> text.redo();

    private Runnable shortcut(int k, boolean ctrl, boolean shift) {
        if (!ctrl) return switch (k) {
            case KeyEvent.KEYCODE_F5 -> shift ? () -> press(simulator.reset) : this::simulate;
            case KeyEvent.KEYCODE_F6 -> () -> press(simulator.play);
            case KeyEvent.KEYCODE_F7 -> this::checkProgram;
            case KeyEvent.KEYCODE_F8 -> () -> press(simulator.step);
            case KeyEvent.KEYCODE_F9 -> () -> compileTo(shift ? "java" : "jar");
            case KeyEvent.KEYCODE_F11 -> () -> simulator.setFull(!simulator.isFull());
            case KeyEvent.KEYCODE_F12 -> () -> toggle(C_CODE);
            default -> null;
        };
        return switch (k) {
            case KeyEvent.KEYCODE_N -> () -> mayDiscard(() -> setContents("", null));
            case KeyEvent.KEYCODE_O -> () -> mayDiscard(() -> openDialog(files.root));
            case KeyEvent.KEYCODE_S -> shift ? () -> saveAs(null) : this::save;
            case KeyEvent.KEYCODE_Z -> text.hasFocus() ? undoKey : null;
            case KeyEvent.KEYCODE_Y -> text.hasFocus() ? redoKey : null;
            case KeyEvent.KEYCODE_F -> this::openFind;
            case KeyEvent.KEYCODE_EQUALS -> shift ? () -> simulator.graph.zoomBy(1.25) : () -> zoom(2);
            case KeyEvent.KEYCODE_MINUS -> shift ? () -> simulator.graph.zoomBy(0.8) : () -> zoom(-2);
            case KeyEvent.KEYCODE_0 -> simulator.graph::fit;
            case KeyEvent.KEYCODE_F9 -> () -> compileTo("c");
            case KeyEvent.KEYCODE_P -> this::toggleScatter;
            case KeyEvent.KEYCODE_T -> () -> toggle(SKI);
            case KeyEvent.KEYCODE_L -> () -> toggle(LAMBDAC);
            default -> null;
        };
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (simulator.isFull()) simulator.setFull(false);
        else if (findBar.getVisibility() == View.VISIBLE) findBar.setVisibility(View.GONE);
        else if (!wide && tab != EDITOR) select(EDITOR);
        else super.onBackPressed();       // unsaved text is kept for the next time
    }

    private void zoom(int by) {
        textSize = Math.max(8, Math.min(48, textSize + by));
        text.setTextSize(textSize);
        cCode.setSize(textSize);
        ski.zoom(textSize);
        lambdac.zoom(textSize);
    }

    // ---- files ----
    void setContents(String s, Path p) {
        s = s.replace("\r\n", "\n");
        text.load(s);
        file = p;
        saved = s;
        check(null);
        showTitle();
    }

    String contents() { return text.getText().toString(); }

    /** Where the program is, or would be: modules are looked for next to it. */
    private Path place() { return file != null ? file : files.root.toPath().resolve("(not saved yet)"); }

    private void showTitle() {
        title.setText((contents().equals(saved) ? "" : "* ") + (file == null ? "Untitled" : files.shortName(file)));
    }

    void open(Path p) {
        try {
            setContents(Compat.readString(p), p);
            if (!wide) select(EDITOR);
        } catch (IOException e) {
            complain("Cannot open " + p.getFileName() + "\n" + e.getMessage());
        }
    }

    private void openDialog(File dir) {
        File[] in = Workspace.list(dir);
        boolean top = dir.equals(files.root);
        List<String> names = new ArrayList<>();
        if (!top) names.add("⬑ Back");
        for (File f : in) names.add(f.isDirectory() ? "📁 " + f.getName() : f.getName());
        int skip = top ? 0 : 1;
        AlertDialog d = new AlertDialog.Builder(this).setTitle(top ? "Open" : "Open: " + files.shortName(dir.toPath()))
                .setItems(names.toArray(new String[0]), (x, i) -> {
                    if (i < skip) openDialog(dir.getParentFile());
                    else if (in[i - skip].isDirectory()) openDialog(in[i - skip]);
                    else open(in[i - skip].toPath());
                })
                .setNeutralButton("From this device...", (x, i) -> openFromDevice())
                .setNegativeButton("Cancel", null).show();
        d.getListView().setOnItemLongClickListener((p, v, i, id) -> {
            if (i < skip || in[i - skip].isDirectory()) return false;
            d.dismiss();
            File f = in[i - skip];
            ask("Delete " + f.getName() + "? This cannot be undone.", "Delete", () -> {
                if (!f.delete()) complain("Cannot delete " + f.getName());
                else if (file != null && file.equals(f.toPath())) { saved = null; showTitle(); }
                openDialog(dir);
            });
            return true;
        });
    }

    private void openFromDevice() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        ask(i, OPEN);
    }

    private void ask(Intent i, int code) {
        try { startActivityForResult(i, code); }
        catch (ActivityNotFoundException e) { complain("This device has no app to choose files with."); }
    }

    void save() { save(null); }

    private void save(Runnable then) {
        if (file == null) saveAs(then);
        else if (write(file) && then != null) then.run();
    }

    private void saveAs(Runnable then) {
        File dir = file == null ? files.root : file.getParent().toFile();
        askName("Save as", file == null ? "network.ndl" : file.getFileName().toString(), name -> {
            Path p = new File(dir, name.contains(".") ? name : name + ".ndl").toPath();
            Runnable go = () -> { if (write(p) && then != null) then.run(); };
            if (Files.exists(p) && !p.equals(file)) ask("Replace " + p.getFileName() + "?", "Replace", go); else go.run();
        });
    }

    boolean write(Path p) {
        try {
            String s = contents();
            Workspace.write(p, s);
            boolean moved = !p.equals(file);
            file = p;
            saved = s;
            showTitle();
            if (moved) check(null);
            Toast.makeText(this, "Saved " + files.shortName(p), Toast.LENGTH_SHORT).show();
            return true;
        } catch (IOException e) {
            complain("Cannot save " + p.getFileName() + "\n" + e.getMessage());
            return false;
        }
    }

    private void mayDiscard(Runnable then) {
        if (contents().equals(saved)) { then.run(); return; }
        new AlertDialog.Builder(this).setMessage("Save your changes first?")
                .setPositiveButton("Yes", (d, i) -> save(then)).setNegativeButton("No", (d, i) -> then.run())
                .setNeutralButton("Cancel", null).show();
    }

    private void askName(String what, String first, Consumer<String> then) {
        EditText e = Ui.field(this, "name.ndl", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setText(first);
        int dot = first.lastIndexOf('.');
        e.setSelection(0, dot > 0 ? dot : first.length());
        FrameLayout f = new FrameLayout(this);
        f.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        f.addView(e);
        new AlertDialog.Builder(this).setTitle(what).setView(f).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, i) -> {
                    String n = e.getText().toString().strip();
                    if (n.isEmpty() || n.contains("/") || n.startsWith(".")) complain("'" + n + "' cannot be the name of a file.");
                    else then.accept(n);
                }).show();
    }

    private void ask(String question, String yes, Runnable then) {
        new AlertDialog.Builder(this).setMessage(question).setPositiveButton(yes, (d, i) -> then.run()).setNegativeButton("Cancel", null).show();
    }

    private void complain(String msg) { new AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show(); }

    void say(String msg) {
        problems.add(msg);
        problemRows.notifyDataSetChanged();
        problemList.setSelection(problems.size() - 1);
        if (!wide && tab != EDITOR || keyboard) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ---- files elsewhere on the device ----
    private void export(String kind, Writer w) {
        String base = file == null ? "network" : file.getFileName().toString().replaceFirst("\\.ndl$", "");
        pending = w;
        pendingKind = kind;
        String type = kind.equals("jar") ? "application/java-archive" : "application/octet-stream";
        ask(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
                .putExtra(Intent.EXTRA_TITLE, base + "." + kind), EXPORT);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Uri at = result == RESULT_OK && data != null ? data.getData() : null;
        if (code == OPEN && at != null) bringIn(at);
        if (code != EXPORT) return;
        Writer w = pending;
        String kind = pendingKind;
        pending = null;
        if (at == null) return;
        // Android may close the app while the user chooses. The program is still here, but it has to be asked for again.
        if (w == null) { complain("NDL was closed while you chose a place, so nothing was written. Please do it again."); return; }
        String name = nameOf(at);
        say("Writing " + name + "...");
        checker.execute(() -> {
            String bad = null;
            try {
                // All of it first, so a mistake never leaves half a file.
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                w.to(all);
                try (OutputStream o = getContentResolver().openOutputStream(at, "wt")) {
                    if (o == null) throw new IOException("the place cannot be written to");
                    all.writeTo(o);
                }
            } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
                bad = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String problem = bad;
            Ui.MAIN.post(() -> {
                if (isDestroyed()) return;
                if (problem != null) { say("Not written: " + name); complain("Compiling failed\n" + problem); }
                else if (kind.equals("ndl")) say("Saved a copy as " + name);
                else say("Compiled to " + name + (kind.equals("jar") ? "   (run it on a computer with: java -jar " + name + ")"
                        : kind.equals("c") ? "   (build it with: cc -O2 -ffp-contract=off -o prog " + name + " -lm -lpthread)" : ""));
            });
        });
    }

    /** Copies a file from elsewhere into the app's folder, where its modules can be next to it, and opens it. */
    private void bringIn(Uri from) {
        String name = nameOf(from).replace('/', '_');
        checker.execute(() -> {
            String s = null, bad = null;
            try (InputStream i = getContentResolver().openInputStream(from)) {
                if (i == null) throw new IOException("it cannot be read");
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] b = new byte[65536];
                for (int n; (n = i.read(b)) >= 0; ) {
                    all.write(b, 0, n);
                    if (all.size() > 8 << 20) throw new IOException("it is too big to be a program");
                }
                s = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(all.toByteArray())).toString();
            } catch (java.nio.charset.CharacterCodingException e) {
                bad = "it is not a text file";
            } catch (IOException | RuntimeException e) {
                bad = e.getMessage();
            }
            String got = s, problem = bad;
            Ui.MAIN.post(() -> {
                if (isDestroyed()) return;
                if (got == null) { complain("Cannot open " + name + "\n" + problem); return; }
                Path p = new File(files.root, name.contains(".") ? name : name + ".ndl").toPath();
                Runnable go = () -> {
                    try { Workspace.write(p, got); open(p); }
                    catch (IOException e) { complain("Cannot open " + name + "\n" + e.getMessage()); }
                };
                if (Files.exists(p)) ask("The app already has a file " + p.getFileName() + ". Replace it?", "Replace", go); else go.run();
            });
        });
    }

    private String nameOf(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException e) { /* use the address */ }
        return u.getLastPathSegment() == null ? "program.ndl" : u.getLastPathSegment();
    }

    // ---- compile and simulate ----
    /** Colours the text, checks it off the UI thread and lists the problems; then goes on with the result. */
    void check(Consumer<Compiler.Result> then) {
        Ui.MAIN.removeCallbacks(recheck);
        String src = contents();
        Path at = place();
        boolean c = tab == C_CODE || wide && lastSide == C_CODE;
        if (c && !src.equals(cFrom)) { cNote.setText("Making the C code..."); cNote.setTextColor(Ui.GREY); }
        int id = asked + 1;
        asked = id;
        checker.execute(() -> {
            if (id != asked && then == null) return;       // a newer check waits behind this one
            List<Colours.Part> colours = Colours.ndl(src);
            Compiler.Result r = Compiler.check(src, at);
            String code = null;
            List<Colours.Part> codeColours = null;
            if (c && r.ok()) {
                code = CCompiler.toC(r.network());
                codeColours = Colours.c(code);
            }
            String cText = code;
            List<Colours.Part> cColours = codeColours;
            Ui.MAIN.post(() -> {
                if (isDestroyed()) return;
                if (src.equals(contents())) {
                    text.paint(colours, r.diags());
                    problems.clear();
                    problems.addAll(r.diags());
                    problemRows.notifyDataSetChanged();
                    if (c) showC(r, cText, cColours);
                }
                if (then != null) then.accept(r);
            });
        });
    }

    private void compile(Consumer<Network> then) {
        check(r -> {
            if (r.ok()) { then.accept(r.network()); return; }
            select(EDITOR);
            say("Fix the errors above first");
        });
    }

    private void checkProgram() { compile(n -> say("No errors found")); }

    private void compileTo(String kind) {
        compile(n -> export(kind, out -> {
            if (kind.equals("jar")) JarMaker.toJar(n, files.stubs(), new File(getCacheDir(), "jar"), out);
            else out.write((kind.equals("c") ? CCompiler.toC(n) : Compiler.toJava(n)).getBytes(StandardCharsets.UTF_8));
        }));
    }

    void simulate() {
        compile(n -> { double shape = simulator.graph.shape(); checker.execute(() -> {
            GraphView.Picture p = new GraphView.Picture(n, shape);
            Ui.MAIN.post(() -> {
                if (isDestroyed()) return;
                simulator.load(n, p);
                select(SIMULATOR);
                say("Loaded into the simulator");
            });
        }); });
    }

    // ---- the C code tab ----
    private View buildCView() {
        LinearLayout l = Ui.box(this, true), top = Ui.box(this, false);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        cNote = Ui.label(this, " ", 13, Ui.GREY);
        top.addView(cNote, Ui.at(0, Ui.WRAP, 1));
        top.addView(Ui.button(this, "Copy", () -> {
            if (shownC.length() > 200_000) { complain("This C code is too long to copy. Use Compile > Compile to C Source."); return; }
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("NDL", shownC));
            Toast.makeText(this, "C code copied", Toast.LENGTH_SHORT).show();
        }));
        cCode = new CodeLines(this);
        l.addView(top);
        l.addView(cCode, Ui.at(Ui.FILL, 0, 1));
        return l;
    }

    /** Shows the program as C. With errors, keeps the last C that worked and says so. */
    private void showC(Compiler.Result r, String c, List<Colours.Part> colours) {
        cFrom = contents();
        if (!r.ok()) {
            cNote.setText(shownC.isEmpty() ? "Fix the errors to see the C code." : "Fix the errors to update the C code. This is the last version without errors.");
            cNote.setTextColor(Ui.RED);
            return;
        }
        cNote.setText("This program as C (read only). Save it with Compile > Compile to C Source.");
        cNote.setTextColor(Ui.GREY);
        if (c.equals(shownC)) return;
        shownC = c;
        cCode.show(c, colours);
    }

    String shownC() { return shownC; }

    private void showPosition() {
        int[] p = text.position();
        position.setText("Line " + p[0] + ", column " + p[1]);
    }

    // ---- find and replace ----
    private void buildFindBar() {
        findBar = Ui.box(this, true);
        findBar.setBackgroundColor(0xfff1f5f9);
        findBar.setVisibility(View.GONE);
        int type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        find = Ui.field(this, "Find", type);
        replace = Ui.field(this, "Replace", type);
        find.setOnEditorActionListener((v, id, e) -> { if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) findNext(); return true; });
        LinearLayout a = Ui.box(this, false), b = Ui.box(this, false);
        a.addView(find, Ui.at(0, Ui.WRAP, 1));
        a.addView(Ui.button(this, "Next", this::findNext));
        a.addView(Ui.button(this, "Close", () -> { findBar.setVisibility(View.GONE); text.requestFocus(); }));
        b.addView(replace, Ui.at(0, Ui.WRAP, 1));
        b.addView(Ui.button(this, "Replace", () -> {
            int s = Math.max(0, text.getSelectionStart()), t = Math.max(0, text.getSelectionEnd());
            if (s < t && contents().substring(s, t).equals(find.getText().toString())) text.insert(replace.getText().toString());
            findNext();
        }));
        b.addView(Ui.button(this, "All", () -> replaceAll(find.getText().toString(), replace.getText().toString())));
        findBar.addView(a);
        findBar.addView(b);
    }

    private void openFind() {
        select(EDITOR);
        findBar.setVisibility(View.VISIBLE);
        find.requestFocus();
        find.selectAll();
    }

    private void findNext() {
        String want = find.getText().toString(), all = contents();
        if (want.isEmpty()) return;
        int i = all.indexOf(want, Math.max(0, text.getSelectionEnd()));
        if (i < 0) i = all.indexOf(want);
        if (i < 0) { position.setText("'" + want + "' was not found"); return; }
        text.requestFocus();
        text.setSelection(i, i + want.length());
    }

    void replaceAll(String want, String with) {
        String all = contents();
        if (want.isEmpty() || !all.contains(want)) return;
        text.getText().replace(0, all.length(), all.replace(want, with));
    }

    // ---- what is kept when Android closes the app ----
    /** The file's place, its text when it was saved and the text now. All in one file, so they always belong together. */
    private File draft() { return new File(getFilesDir(), "draft.json"); }

    @Override protected void onPause() {
        super.onPause();
        try {
            // put leaves out what is null.
            Workspace.write(draft().toPath(), new JSONObject().put("file", file == null ? null : file.toString())
                    .put("saved", saved).put("text", contents()).toString());
            getPreferences(MODE_PRIVATE).edit().putFloat("size", textSize).apply();
        } catch (IOException | JSONException e) {
            Toast.makeText(this, "Your text could not be kept: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onStop() { super.onStop(); simulator.pause(); }

    @Override protected void onDestroy() {
        super.onDestroy();
        Ui.MAIN.removeCallbacks(recheck);
        simulator.pause();
        ski.halt();
        lambdac.halt();
        checker.shutdown();
    }

    private void restore() {
        SharedPreferences p = getPreferences(Context.MODE_PRIVATE);
        try {
            long version = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            if (p.getLong("examples", -1) != version) {
                files.addExamples();
                p.edit().putLong("examples", version).apply();
            }
        } catch (IOException | android.content.pm.PackageManager.NameNotFoundException e) {
            complain("The examples could not be unpacked\n" + e.getMessage());
        }
        zoom(Math.round(p.getFloat("size", 14)) - 14);
        if (!draft().exists()) { setContents(STARTER, null); return; }
        try {
            JSONObject d = new JSONObject(Compat.readString(draft().toPath()));
            setContents(d.getString("text"), d.has("file") ? new File(d.getString("file")).toPath() : null);
            saved = d.has("saved") ? d.getString("saved") : null;
            showTitle();
        } catch (IOException | JSONException e) {
            setContents(STARTER, null);
        }
    }
}
