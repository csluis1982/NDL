package ndl;

import java.awt.*;
import java.awt.event.KeyEvent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.*;

/**
 * A terminal for lambdac, the lambda calculus compiler (~/lambda/lambdac), as a tab of the editor.
 *
 * You type lambdac items, as in a .lmb file: definitions such as  sq x = x * x  and expressions
 * such as  sq 4 . Definitions are kept for the rest of the session; each expression is compiled,
 * together with all the definitions, run, and what it prints is shown. Several items can go on
 * one line, separated by ';'.
 *
 * Input can take several lines. Enter runs it when it is finished; while it is not (a bracket is
 * open, a line ends in =, +, \x. or then, a let has no in yet) Enter starts a new line instead.
 * Shift+Enter always starts a new line, Ctrl+Enter always runs, and so does Enter on an empty line.
 *
 * lambdac is looked for in $LAMBDAC, then ~/lambda/lambdac/lambdac, then on the PATH.
 */
final class LambdacTerminal extends JPanel {
    private static final Set<String> KEYWORDS = Set.of("let", "in", "if", "then", "else");
    private static final Pattern DEF = Pattern.compile("([A-Za-z_][A-Za-z0-9_']*)((?:\\s+[A-Za-z_][A-Za-z0-9_']*)*)\\s*=(?!=)");
    private static final Pattern ERROR = Pattern.compile("<stdin>: line (\\d+): (.*)");

    private final JTextArea screen = new JTextArea();
    private final JTextArea input = new JTextArea(1, 20);
    private final JScrollPane inputScroll = new JScrollPane(input);
    private final JButton stop = new JButton("Stop");
    private final JLabel prompt = new JLabel(" λ> ");
    private final List<String> history = new ArrayList<>();
    private int back;
    private volatile Process process;
    private Thread running;

    /** The session: everything but the window, so the tests can use it too. */
    final Session session = new Session();

    LambdacTerminal() {
        super(new BorderLayout());
        screen.setEditable(false);
        screen.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
        screen.setBackground(new Color(0x1c1917));
        screen.setForeground(new Color(0xf5f5f4));
        screen.setCaretColor(Color.WHITE);
        screen.setMargin(new Insets(6, 8, 6, 8));
        input.setFont(screen.getFont());
        prompt.setFont(screen.getFont());
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(prompt, BorderLayout.WEST);
        input.setLineWrap(false);
        input.setTabSize(4);
        input.setMargin(new Insets(3, 4, 3, 4));
        inputScroll.setBorder(BorderFactory.createLineBorder(new Color(0x94a3b8)));
        input.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { fit(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { fit(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { }
        });
        bottom.add(inputScroll, BorderLayout.CENTER);
        bottom.add(stop, BorderLayout.EAST);
        stop.setEnabled(false);
        stop.addActionListener(e -> halt());
        add(new JScrollPane(screen), BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        // Up and Down move between the lines of the input, and past its first or last line
        // they bring back earlier inputs.
        Action up = input.getActionMap().get(javax.swing.text.DefaultEditorKit.upAction);
        Action down = input.getActionMap().get(javax.swing.text.DefaultEditorKit.downAction);
        InputMap keys = input.getInputMap();
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "enter");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK), "newline");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK), "run");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "older");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "newer");
        keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "stop");
        input.getActionMap().put("enter", action(this::enterKey));
        input.getActionMap().put("newline", action(this::newLine));
        input.getActionMap().put("run", action(this::enter));
        input.getActionMap().put("older", action(() -> {
            if (line(input.getCaretPosition()) == 0) recall(1); else up.actionPerformed(null);
        }));
        input.getActionMap().put("newer", action(() -> {
            if (line(input.getCaretPosition()) == input.getLineCount() - 1) recall(-1); else down.actionPerformed(null);
        }));
        input.getActionMap().put("stop", action(this::halt));
        say("lambdac terminal: definitions are kept, expressions are compiled with lambdac and run.");
        say(session.lambdac == null ? "  lambdac was not found: set it with  :lambdac /path/to/lambdac"
                : "  using " + session.lambdac);
        say("Type :help for help.  Try:  sq x = x * x   then   sq 12");
        say("An unfinished line goes on to the next one; Shift+Enter starts a new line, Ctrl+Enter runs.\n");
    }

    private static Action action(Runnable r) {
        return new AbstractAction() { public void actionPerformed(java.awt.event.ActionEvent e) { r.run(); } };
    }

    void focus() { input.requestFocusInWindow(); }

    void zoom(Font f) { screen.setFont(f); input.setFont(f); prompt.setFont(f); fit(); }

    /** The input box grows with its text, up to 10 lines; after that it scrolls. */
    private void fit() {
        int rows = Math.max(1, Math.min(10, input.getLineCount()));
        if (input.getRows() == rows) return;
        input.setRows(rows);
        revalidate();
    }

    private int line(int offset) {
        try { return input.getLineOfOffset(offset); } catch (javax.swing.text.BadLocationException e) { return 0; }
    }

    /** Enter: runs a finished input; otherwise, or on an empty last line, decides between the two. */
    private void enterKey() {
        String text = input.getText();
        int caret = input.getCaretPosition();
        boolean atEnd = text.substring(caret).isBlank();
        boolean emptyLine = text.contains("\n") && atEnd && text.substring(text.lastIndexOf('\n', Math.max(0, caret - 1)) + 1).isBlank();
        if (emptyLine || atEnd && Session.complete(text)) enter();
        else newLine();
    }

    /** A new line, indented like the one before, or by two spaces after a line that is not finished. */
    private void newLine() {
        String text = input.getText();
        int caret = input.getCaretPosition();
        int start = text.lastIndexOf('\n', Math.max(0, caret - 1)) + 1;
        if (caret == 0) start = 0;
        String cur = text.substring(start, caret);
        String indent = cur.substring(0, cur.length() - cur.stripLeading().length());
        if (indent.isEmpty() && !cur.isBlank()) indent = "  ";
        input.replaceSelection("\n" + indent);
    }

    private void recall(int by) {
        if (history.isEmpty()) return;
        back = Math.max(0, Math.min(history.size(), back + by));
        input.setText(back == 0 ? "" : history.get(history.size() - back));
        input.setCaretPosition(back == 0 ? 0 : input.getText().length());
    }

    private void say(String s) {
        screen.append(s + "\n");
        screen.setCaretPosition(screen.getDocument().getLength());
    }

    private void halt() {
        Process p = process;
        if (p == null) return;
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    private void enter() {
        if (running != null) { say("  still running; press Esc or Stop first"); return; }
        String line = input.getText().strip();
        input.setText("");
        back = 0;
        say("λ> " + line.replace("\n", "\n.. "));
        if (line.isEmpty()) return;
        if (history.isEmpty() || !history.get(history.size() - 1).equals(line)) history.add(line);
        if (line.equals(":clear")) { screen.setText(""); return; }
        // lambdac runs on its own thread, so the window stays usable and Stop works.
        stop.setEnabled(true);
        running = new Thread(() -> {
            try {
                session.command(line, s -> SwingUtilities.invokeLater(() -> say(s)), p -> process = p);
            } finally {
                process = null;
                SwingUtilities.invokeLater(() -> { running = null; stop.setEnabled(false); });
            }
        }, "lambdac");
        running.setDaemon(true);
        running.start();
    }

    // ---- the session ----
    static final class Session {
        /** Name -> its definition, as typed. The order is kept: a value may need one above it. */
        final Map<String, String> defs = new LinkedHashMap<>();
        Path lambdac = find();
        String target = "c";
        int timeout = 10;

        static Path find() {
            String env = System.getenv("LAMBDAC");
            if (env != null && Files.isExecutable(Path.of(env))) return Path.of(env);
            Path home = Path.of(System.getProperty("user.home"), "lambda", "lambdac", "lambdac");
            if (Files.isExecutable(home)) return home;
            for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
                if (dir.isEmpty()) continue;
                Path p = Path.of(dir, "lambdac");
                if (Files.isExecutable(p)) return p;
            }
            return null;
        }

        /** Does one line; out gets each line to show; started gets the lambdac process, to stop it. */
        void command(String line, Consumer<String> out, Consumer<Process> started) {
            try {
                if (line.startsWith(":")) meta(line, out, started);
                else items(line, out, started);
            } catch (Mistake m) {
                out.accept("  " + m.getMessage());
            } catch (IOException e) {
                out.accept("  cannot run lambdac: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void meta(String line, Consumer<String> out, Consumer<Process> started) throws IOException, InterruptedException {
            String cmd = line.split("\\s+", 2)[0], arg = line.length() > cmd.length() ? line.substring(cmd.length()).strip() : "";
            switch (cmd) {
                case ":help", ":h" -> out.accept(HELP);
                case ":defs" -> out.accept(defs.isEmpty() ? "  nothing defined yet" : "  " + String.join("  ", defs.keySet()));
                case ":show" -> {
                    if (arg.isEmpty()) defs.values().forEach(d -> out.accept("  " + d));
                    else if (defs.containsKey(arg)) out.accept("  " + defs.get(arg));
                    else out.accept("  '" + arg + "' is not defined");
                }
                case ":forget" -> out.accept(defs.remove(arg) != null ? "  forgot " + arg : "  '" + arg + "' is not defined");
                case ":reset" -> { defs.clear(); out.accept("  all definitions forgotten"); }
                case ":target" -> {
                    if (arg.equals("c") || arg.equals("nasm")) target = arg;
                    else if (!arg.isEmpty()) throw new Mistake("the target is c or nasm");
                    out.accept("  programs run " + (target.equals("c") ? "as C" : "as NASM x86-64 assembly"));
                }
                case ":timeout" -> {
                    if (!arg.isEmpty()) {
                        try { int n = Integer.parseInt(arg); if (n < 1 || n > 3600) throw new NumberFormatException(); timeout = n; }
                        catch (NumberFormatException e) { throw new Mistake("give a number of seconds from 1 to 3600"); }
                    }
                    out.accept("  a run stops after " + timeout + " s");
                }
                case ":lambdac" -> {
                    if (!arg.isEmpty()) {
                        Path p = Path.of(arg.replaceFirst("^~", System.getProperty("user.home")));
                        if (!Files.isExecutable(p)) throw new Mistake(p + " is not a program that can be run");
                        lambdac = p;
                    }
                    out.accept(lambdac == null ? "  lambdac was not found" : "  using " + lambdac);
                }
                case ":c", ":asm", ":ir", ":ast" -> code(cmd, arg, out, started);
                case ":load" -> {
                    if (arg.isEmpty()) throw new Mistake("say which file: :load examples/church.lmb");
                    Path p = Path.of(arg.replaceFirst("^~", System.getProperty("user.home")));
                    String src;
                    try { src = Files.readString(p); } catch (IOException e) { throw new Mistake("cannot read " + p); }
                    items(src, out, started);
                }
                case ":save" -> {
                    if (arg.isEmpty()) throw new Mistake("say which file: :save mine.lmb");
                    StringBuilder s = new StringBuilder("-- Saved from the lambdac terminal of the NDL editor.\n");
                    for (String d : defs.values()) s.append(d).append(";\n");
                    Files.writeString(Path.of(arg.replaceFirst("^~", System.getProperty("user.home"))), s);
                    out.accept("  saved " + defs.size() + " definitions to " + arg);
                }
                default -> throw new Mistake("unknown command " + cmd + "; :help lists them");
            }
        }

        /** Definitions are kept once lambdac accepts them; expressions are run with all of them. */
        void items(String text, Consumer<String> out, Consumer<Process> started) throws IOException, InterruptedException {
            Map<String, String> next = new LinkedHashMap<>(defs);
            List<Item> exprs = new ArrayList<>();
            List<String> added = new ArrayList<>();
            Map<String, Integer> typed = new LinkedHashMap<>();
            for (Item item : itemsOf(text)) {
                String name = definition(item.text());
                if (name == null) { exprs.add(item); continue; }
                next.put(name, item.text());
                typed.put(name, item.line());
                added.add(name);
            }
            if (added.isEmpty() && exprs.isEmpty()) return;
            Program prog = program(next, exprs, typed, text.strip().contains("\n"));
            Run r = run(prog, List.of("-r", "--timeout", "" + timeout, "-T", target), out, started);
            if (r.compileError) return;   // nothing is kept: fix it and type it again
            defs.clear();
            defs.putAll(next);
            for (String a : added) out.accept("  " + a + " defined");
        }

        /** :c sq 4  shows the C made for the definitions and sq 4; :asm the assembly; :ir and :ast lambdac's insides. */
        private void code(String cmd, String expr, Consumer<String> out, Consumer<Process> started) throws IOException, InterruptedException {
            List<String> exprs = new ArrayList<>();
            for (String item : split(expr)) {
                if (definition(item) != null) throw new Mistake("give an expression, not a definition");
                exprs.add(item);
            }
            Program prog = program(defs, exprs.stream().map(e -> new Item(e, 0)).toList(), Map.of(), false);
            if (cmd.equals(":ir") || cmd.equals(":ast")) {
                run(prog, List.of(cmd.equals(":ir") ? "--ir" : "--ast"), out, started);
                return;
            }
            Path dir = Files.createTempDirectory("lambdac-term");
            try {
                boolean c = cmd.equals(":c");
                Run r = run(prog, List.of("-T", c ? "c" : "nasm", "-o", dir.resolve("prog").toString()), line -> {
                    if (!line.startsWith("wrote ") && !line.startsWith("lambdac: " + dir)) out.accept(line);
                }, started);
                Path f = dir.resolve(c ? "prog.c" : "prog.asm");
                if (!r.compileError && Files.exists(f)) for (String l : Files.readAllLines(f)) out.accept(l);
            } finally {
                try (var fs = Files.list(dir)) { for (Path p : fs.toList()) Files.deleteIfExists(p); }
                Files.deleteIfExists(dir);
            }
        }

        /** The program sent to lambdac, and which lines of it came from where, to explain its messages. */
        /** lines: for each part of the source, {first line, last line, the line it starts on in what was
         *  just typed (0 for a definition from before)}; from: which definition it is, or null. */
        record Program(String source, List<int[]> lines, List<String> from, boolean longInput) {}

        /** An item and the line of the input it starts on. */
        record Item(String text, int line) {}

        static Program program(Map<String, String> defs, List<String> exprs) {
            return program(defs, exprs.stream().map(e -> new Item(e, 1)).toList(), Map.of(), false);
        }

        /** typed: the definitions in what was just typed, and their lines; longInput: it had several lines. */
        static Program program(Map<String, String> defs, List<Item> exprs, Map<String, Integer> typed, boolean longInput) {
            StringBuilder s = new StringBuilder();
            List<int[]> lines = new ArrayList<>();
            List<String> from = new ArrayList<>();
            int line = 1;
            for (var d : defs.entrySet()) {
                int n = (int) d.getValue().chars().filter(ch -> ch == '\n').count() + 1;
                lines.add(new int[]{line, line + n - 1, typed.getOrDefault(d.getKey(), 0)});
                from.add("the definition of " + d.getKey());
                s.append(d.getValue()).append(";\n");
                line += n;
            }
            for (Item e : exprs) {
                int n = (int) e.text().chars().filter(ch -> ch == '\n').count() + 1;
                lines.add(new int[]{line, line + n - 1, Math.max(1, e.line())});
                from.add(null);
                s.append(e.text()).append(";\n");
                line += n;
            }
            return new Program(s.toString(), lines, from, longInput);
        }

        record Run(int exit, boolean compileError) {}

        private Run run(Program prog, List<String> options, Consumer<String> out, Consumer<Process> started) throws IOException, InterruptedException {
            if (lambdac == null) throw new Mistake("lambdac was not found: set it with  :lambdac /path/to/lambdac");
            List<String> cmd = new ArrayList<>();
            cmd.add(lambdac.toString());
            cmd.addAll(options);
            cmd.add("-");
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            started.accept(p);
            try (OutputStream in = p.getOutputStream()) { in.write(prog.source().getBytes(StandardCharsets.UTF_8)); }
            catch (IOException e) { /* it stopped early; its output says why */ }
            boolean compileError = false;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) {
                    Matcher m = ERROR.matcher(l);
                    if (m.matches()) { compileError = true; out.accept("  " + explain(prog, Integer.parseInt(m.group(1)), m.group(2))); }
                    else out.accept(l);
                }
            }
            if (!p.waitFor(timeout + 30L, TimeUnit.SECONDS)) p.destroyForcibly();
            int exit = p.isAlive() ? -1 : p.exitValue();
            if (exit == 137 || exit == 143 || exit < 0) out.accept("  stopped");
            else if (exit != 0 && !compileError && exit != 1 && exit != 124) out.accept("  the program ended with code " + exit + (exit == 139 ? " (too deep a recursion?)" : ""));
            return new Run(exit, compileError);
        }

        static String explain(Program prog, int line, String msg) {
            for (int i = 0; i < prog.lines().size(); i++) {
                int[] r = prog.lines().get(i);
                if (line < r[0] || line > r[1]) continue;
                boolean input = prog.from().get(i) == null;
                String where = r[2] > 0 ? (prog.longInput() ? " (line " + (r[2] + line - r[0]) + ")" : "")   // typed just now
                        : r[1] == r[0] ? "" : " (its line " + (line - r[0] + 1) + ")";                     // from before
                return input ? "error" + where + ": " + msg : "error in " + prog.from().get(i) + where + ": " + msg;
            }
            return "error: " + msg;
        }

        private static final Set<String> GOES_ON = Set.of("=", "==", "!=", "<", ">", "<=", ">=", "+", "-", "++", "*", "/", "%",
                "\\", "λ", ".", "->", "let", "in", "if", "then", "else");

        /** False while the text is clearly not finished: an open bracket, a last word that needs more
         *  (=, +, \x., then ...), or a let without its in, or an if without its else. Commands are always finished. */
        static boolean complete(String text) {
            if (text.strip().startsWith(":")) return true;
            int depth = 0, lets = 0, ifs = 0;
            String last = null;
            for (int i = 0; i < text.length(); ) {
                char ch = text.charAt(i);
                if (ch == '"') {
                    int j = i + 1;
                    while (j < text.length() && text.charAt(j) != '"' && text.charAt(j) != '\n') j += text.charAt(j) == '\\' ? 2 : 1;
                    i = Math.min(j + 1, text.length());
                    last = "\"";
                } else if (ch == '#' || ch == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-') {
                    while (i < text.length() && text.charAt(i) != '\n') i++;
                } else if (Character.isWhitespace(ch)) {
                    i++;
                } else if (Character.isLetter(ch) && ch != 'λ' || ch == '_') {
                    int j = i;
                    while (j < text.length() && (Character.isLetterOrDigit(text.charAt(j)) && text.charAt(j) != 'λ' || text.charAt(j) == '_' || text.charAt(j) == '\'')) j++;
                    last = text.substring(i, j);
                    if (last.equals("let")) lets++;
                    if (last.equals("in")) lets--;
                    if (last.equals("if")) ifs++;
                    if (last.equals("else")) ifs--;
                    i = j;
                } else if (Character.isDigit(ch)) {
                    int j = i;
                    while (j < text.length() && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '.'
                            || (text.charAt(j) == '-' || text.charAt(j) == '+') && Character.toLowerCase(text.charAt(j - 1)) == 'e')) j++;
                    last = "0";
                    i = j;
                } else if (ch == '(' || ch == ')' || ch == ';') {
                    if (ch == '(') depth++;
                    if (ch == ')') depth--;
                    if (ch == ';' && depth <= 0) { lets = 0; ifs = 0; depth = 0; }
                    last = String.valueOf(ch);
                    i++;
                } else {
                    int j = i;
                    while (j < text.length() && "=!<>+-*/%.\\λ".indexOf(text.charAt(j)) >= 0
                            && !(text.charAt(j) == '-' && j + 1 < text.length() && text.charAt(j + 1) == '-')) j++;
                    if (j == i) j++;
                    last = text.substring(i, j);
                    i = j;
                }
            }
            if (last == null) return true;
            return depth <= 0 && lets <= 0 && ifs <= 0 && !GOES_ON.contains(last);
        }

        /** The name a definition gives, or null for an expression:  sq x = ...  gives sq. */
        static String definition(String item) {
            Matcher m = DEF.matcher(item.strip());
            if (!m.lookingAt() || KEYWORDS.contains(m.group(1))) return null;
            for (String w : m.group(2).strip().split("\\s+")) if (KEYWORDS.contains(w)) return null;
            return m.group(1);
        }

        /** The items of a line or file: split at ';', but not inside strings, and without comments. */
        static List<String> split(String text) { return itemsOf(text).stream().map(Item::text).toList(); }

        /** The same, with the line each item starts on. */
        static List<Item> itemsOf(String text) {
            List<Item> items = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            int line = 1, start = 1;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '"') {
                    if (cur.toString().isBlank()) start = line;
                    int j = i + 1;
                    while (j < text.length() && text.charAt(j) != '"' && text.charAt(j) != '\n') j += text.charAt(j) == '\\' ? 2 : 1;
                    j = Math.min(j + 1, text.length());
                    for (int k = i; k < j; k++) if (text.charAt(k) == '\n') line++;
                    cur.append(text, i, j);
                    i = j - 1;
                } else if (ch == '#' || ch == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-') {
                    while (i < text.length() && text.charAt(i) != '\n') i++;
                    if (i < text.length()) line++;
                    cur.append('\n');
                } else if (ch == ';') {
                    add(items, cur, start);
                } else {
                    if (!Character.isWhitespace(ch) && cur.toString().isBlank()) start = line;
                    if (ch == '\n') line++;
                    cur.append(ch);
                }
            }
            add(items, cur, start);
            return items;
        }

        private static void add(List<Item> items, StringBuilder cur, int start) {
            String s = cur.toString().strip();
            if (!s.isEmpty()) items.add(new Item(s, start));
            cur.setLength(0);
        }
    }

    private static final class Mistake extends RuntimeException {
        Mistake(String m) { super(m, null, false, false); }
    }

    static final String HELP = """
              sq x = x * x        define something; it is kept for the whole session
              sq 12               an expression: compiled with every definition, run, printed
              a = 2; a * a        several items on one line, separated by ';'
              :defs               the names defined so far      :show [name]   their text
              :forget name        forget one definition          :reset         forget them all
              :c expr             the C lambdac makes for the definitions and expr
              :asm expr           the same as NASM x86-64 assembly
              :ir expr  :ast expr lambdac's inside view of the program
              :target c|nasm      run as C (the default) or as assembly
              :timeout N          stop a run after N seconds (10 at first)
              :load file.lmb      run a lambdac file here; its definitions are kept
              :save file.lmb      write the definitions to a file
              :lambdac path       which lambdac to use
              :clear              clear the screen
              Enter runs what you typed once it is finished; until then it starts a new line.
              Shift+Enter: a new line.  Ctrl+Enter, or Enter on an empty line: run it anyway.
              Pasting several lines works too.  Up/Down: earlier inputs.  Esc or Stop: stop a run.
              The language: ~/lambda/lambdac/MANUAL.md""";
}
