package ndl;

import java.awt.*;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.swing.*;

/**
 * A terminal for the SKI machine (examples/ski.ndl), as a tab of the editor. You type a lambda
 * term; it is turned into the machine's codes and run on the program open in the editor, and
 * every step is printed. The same as examples/ski_term.c, but with the simulator instead of C.
 */
final class SkiTerminal extends JPanel {
    // The codes ski.ndl uses.
    static final int APP = 1, LAM = 2, S = 3, K = 4, I = 5, V0 = 10, LETTER = 20;

    private final Supplier<Compiler.Result> program;
    private final JTextArea screen = new JTextArea();
    private final JTextField input = new JTextField();
    private final JButton stop = new JButton("Stop");
    private final List<String> history = new ArrayList<>();
    private final Map<String, List<Integer>> defs = new LinkedHashMap<>();
    private int back;            // how far back in history the input is
    private int maxSteps = 1000;
    private boolean quiet;
    private volatile boolean stopping;
    private Thread running;

    SkiTerminal(Supplier<Compiler.Result> program) {
        super(new BorderLayout());
        this.program = program;
        screen.setEditable(false);
        screen.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
        screen.setBackground(new Color(0x0f172a));
        screen.setForeground(new Color(0xe2e8f0));
        screen.setCaretColor(Color.WHITE);
        screen.setMargin(new Insets(6, 8, 6, 8));
        input.setFont(screen.getFont());
        JLabel prompt = new JLabel(" ski> ");
        prompt.setFont(screen.getFont());
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(prompt, BorderLayout.WEST);
        bottom.add(input, BorderLayout.CENTER);
        bottom.add(stop, BorderLayout.EAST);
        stop.setEnabled(false);
        stop.addActionListener(e -> stopping = true);
        add(new JScrollPane(screen), BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        input.addActionListener(e -> enter());
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "older");
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "newer");
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "stop");
        input.getActionMap().put("older", action(() -> recall(1)));
        input.getActionMap().put("newer", action(() -> recall(-1)));
        input.getActionMap().put("stop", action(() -> stopping = true));
        say("SKI terminal: lambda terms run on the SKI machine open in the editor (examples/ski.ndl).");
        say("Type :help for help.  Try:  two = \\f x. f (f x)   then   two g y\n");
    }

    private static Action action(Runnable r) {
        return new AbstractAction() { public void actionPerformed(java.awt.event.ActionEvent e) { r.run(); } };
    }

    void focus() { input.requestFocusInWindow(); }

    void zoom(Font f) { screen.setFont(f); input.setFont(f); }

    private void recall(int by) {
        if (history.isEmpty()) return;
        back = Math.max(0, Math.min(history.size(), back + by));
        input.setText(back == 0 ? "" : history.get(history.size() - back));
    }

    private void say(String s) {
        screen.append(s + "\n");
        screen.setCaretPosition(screen.getDocument().getLength());
    }

    private void enter() {
        if (running != null) { say("  still running; press Esc or Stop first"); return; }
        String line = input.getText().strip();
        input.setText("");
        back = 0;
        say("ski> " + line);
        if (line.isEmpty() || line.startsWith("--")) return;
        if (history.isEmpty() || !history.get(history.size() - 1).equals(line)) history.add(line);
        String out = command(line);
        if (out != null) say(out);
    }

    /** Does one line. Returns what to print, or null when a run was started. */
    String command(String line) {
        switch (line) {
            case ":help", ":h" -> { return HELP; }
            case ":quiet" -> { quiet = !quiet; return quiet ? "  only answers" : "  every step"; }
            case ":clear" -> { screen.setText(""); return "  cleared"; }
            case ":defs" -> { return defs.isEmpty() ? "  nothing defined yet" : "  " + String.join("  ", defs.keySet()); }
            default -> { }
        }
        if (line.startsWith(":steps")) {
            try { int n = Integer.parseInt(line.substring(6).strip()); if (n > 0 && n <= 1_000_000) maxSteps = n; }
            catch (NumberFormatException e) { /* show the current limit */ }
            return "  at most " + maxSteps + " steps";
        }
        if (line.startsWith(":")) return "  unknown command; :help lists them";

        Machine m = machine();
        if (m.problem != null) return "  " + m.problem;
        try {
            Parser p = new Parser(line);
            String def = p.definition();
            Term t = p.whole();
            if (def != null && (def.equals("S") || def.equals("K") || def.equals("I"))) throw new Mistake("S, K and I cannot be redefined");
            if (def != null && def.length() == 1 && Character.isLowerCase(def.charAt(0)))
                throw new Mistake("one-letter names are free letters; use a longer name");
            List<Integer> codes = new ArrayList<>();
            encode(t, new ArrayList<>(), codes, m.room - 8);
            if (def != null) {
                defs.remove(def);
                defs.put(def, codes);
                return "  " + def + " defined (" + codes.size() + " codes)";
            }
            start(m, codes);
            return null;
        } catch (Mistake e) {
            return "  mistake: " + e.getMessage();
        }
    }

    // ---- the machine: the program open in the editor ----
    record Machine(Network net, int room, int[] code, int stage, String problem) {}

    private Machine machine() {
        Compiler.Result r = program.get();
        if (!r.ok()) return new Machine(null, 0, null, 0, "the program in the editor has mistakes; fix them first");
        Network n = r.network();
        Map<String, Integer> slot = new HashMap<>();
        for (Network.Terminal o : n.terminals) slot.put(o.label(), o.slot());
        List<Integer> code = new ArrayList<>();
        while (slot.containsKey("code[" + code.size() + "]")) code.add(slot.get("code[" + code.size() + "]"));
        boolean inputs = n.externals().stream().anyMatch(x -> x.name().equals("program"))
                && n.externals().stream().anyMatch(x -> x.name().equals("given[0]"));
        if (code.isEmpty() || !slot.containsKey("stage") || !inputs)
            return new Machine(null, 0, null, 0, "this terminal runs the SKI machine: open examples/ski.ndl in the editor");
        return new Machine(n, code.size(), code.stream().mapToInt(Integer::intValue).toArray(), slot.get("stage"), null);
    }

    private void start(Machine m, List<Integer> codes) {
        Simulation sim = new Simulation(m.net, 0.01);
        sim.setInput("program", "-1");
        for (int j = 0; j < m.room; j++) sim.setInput("given[" + j + "]", j < codes.size() ? "" + codes.get(j) : "0");
        stopping = false;
        stop.setEnabled(true);
        running = new Thread(() -> {
            String shown = "";
            int stage = 0, last = 0;
            long step = 0;
            try {
                for (; step < maxSteps && stage < 3 && !stopping; step++) {
                    sim.step();
                    double[] c = new double[m.room];
                    for (int j = 0; j < m.room; j++) c[j] = sim.value(m.code[j]);
                    stage = (int) sim.value(m.stage);
                    String now = show(c);
                    if (stage == 3) out(String.format("  %4d  answer   %s", step, now));
                    else if (stage == 4) {
                        if (!quiet || !now.equals(shown)) out(String.format("  %4d  %-7s  %s", step, last == 1 ? "compile" : "run", now));
                        out("        stopped: the term no longer fits in the machine's " + m.room + " codes");
                    } else if (!quiet && !now.equals(shown)) out(String.format("  %4d  %-7s  %s", step, stage == 1 ? "compile" : "run", now));
                    shown = now;
                    last = stage;
                }
                if (stage < 3) {
                    if (quiet) out(String.format("  %4d  so far    %s", step - 1, shown));
                    out(stopping ? "        stopped" : "        still going after " + maxSteps + " steps (it may never stop; :steps N allows more)");
                }
            } catch (RuntimeException e) {
                out("  the machine failed: " + e.getMessage());
            }
            SwingUtilities.invokeLater(() -> { running = null; stop.setEnabled(false); });
        }, "ski");
        running.setDaemon(true);
        running.start();
    }

    private void out(String s) { SwingUtilities.invokeLater(() -> say(s)); }

    // ---- what the user types ----
    static final class Mistake extends RuntimeException { Mistake(String m) { super(m); } }

    sealed interface Term permits Var, App, Lam {}
    record Var(String name) implements Term {}
    record App(Term f, Term x) implements Term {}
    record Lam(String name, Term body) implements Term {}

    static final class Parser {
        private final String s;
        private int at;

        Parser(String s) { this.s = s; }

        private void skip() { while (at < s.length() && Character.isWhitespace(s.charAt(at))) at++; }
        private char peek() { skip(); return at < s.length() ? s.charAt(at) : 0; }

        private String name() {
            skip();
            int b = at;
            if (at < s.length() && (Character.isLetter(s.charAt(at)) && s.charAt(at) != 'λ' || s.charAt(at) == '_'))
                while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) && s.charAt(at) != 'λ'
                        || s.charAt(at) == '_' || s.charAt(at) == '\'')) at++;
            return at > b ? s.substring(b, at) : null;
        }

        /** "name =" at the start makes a definition. */
        String definition() {
            int b = at;
            String n = name();
            if (n != null && peek() == '=') { at++; return n; }
            at = b;
            return null;
        }

        Term whole() {
            Term t = term();
            char c = peek();
            if (c == ')') throw new Mistake("a ) has no (");
            if (c != 0) throw new Mistake("unexpected text at the end");
            return t;
        }

        /** f x y is (f x) y */
        private Term term() {
            Term t = atom();
            while (peek() != 0 && peek() != ')') t = new App(t, atom());
            return t;
        }

        private Term atom() {
            char c = peek();
            if (c == '(') {
                at++;
                Term t = term();
                if (peek() != ')') throw new Mistake("a ( is missing its )");
                at++;
                return t;
            }
            if (c == '\\' || c == 'λ') {
                at++;
                List<String> names = new ArrayList<>();
                for (String n; (n = name()) != null; ) names.add(n);
                if (names.isEmpty()) throw new Mistake("after \\ write a name, as in \\x. x");
                if (peek() != '.') throw new Mistake("after the names of a λ, write a dot, as in \\x. x");
                at++;
                Term body = term();
                for (int i = names.size() - 1; i >= 0; i--) body = new Lam(names.get(i), body);
                return body;
            }
            String n = name();
            if (n != null) return new Var(n);
            throw new Mistake(c == 0 ? "the term ends too early" : "unexpected '" + c + "'");
        }
    }

    /** Term -> codes, with de Bruijn numbers: V0 is the variable of the nearest λ. */
    void encode(Term t, List<String> bound, List<Integer> out, int limit) {
        if (t instanceof App a) {
            put(out, APP, limit);
            encode(a.f(), bound, out, limit);
            encode(a.x(), bound, out, limit);
        } else if (t instanceof Lam l) {
            put(out, LAM, limit);
            bound.add(l.name());
            encode(l.body(), bound, out, limit);
            bound.remove(bound.size() - 1);
        } else {
            String n = ((Var) t).name();
            int k = bound.lastIndexOf(n);
            if (k >= 0) {
                int d = bound.size() - 1 - k;
                if (d > 9) throw new Mistake("a variable is more than 10 λs away from its λ");
                put(out, V0 + d, limit);
            } else if (defs.containsKey(n)) {            // a definition has no free variables, so it fits anywhere
                for (int c : defs.get(n)) put(out, c, limit);
            } else if (n.equals("S")) put(out, S, limit);
            else if (n.equals("K")) put(out, K, limit);
            else if (n.equals("I")) put(out, I, limit);
            else if (n.length() == 1 && n.charAt(0) >= 'a' && n.charAt(0) <= 'z') put(out, LETTER + n.charAt(0) - 'a', limit);
            else throw new Mistake("'" + n + "' is not defined; free variables must be one letter, a to z");
        }
    }

    private static void put(List<Integer> out, int c, int limit) {
        if (out.size() >= limit) throw new Mistake("the term is too long for the machine (at most " + limit + " codes)");
        out.add(c);
    }

    // ---- codes -> text, with λs named v1, v2, ... by how deep they are ----
    static String show(double[] c) {
        int[] pos = {0};
        return show(c, pos, 0);
    }

    private static String show(double[] c, int[] pos, int depth) {
        if (pos[0] >= c.length) return "?";
        int x = (int) c[pos[0]++];
        if (x == APP) {
            String f = show(c, pos, depth), y = show(c, pos, depth);
            return (f.startsWith("λ") ? "(" + f + ")" : f) + " " + (y.contains(" ") ? "(" + y + ")" : y);
        }
        if (x == LAM) return "λv" + (depth + 1) + ". " + show(c, pos, depth + 1);
        if (x == S) return "S";
        if (x == K) return "K";
        if (x == I) return "I";
        if (x >= LETTER && x < LETTER + 26) return "" + (char) ('a' + x - LETTER);
        if (x >= V0 && x < LETTER) return "v" + (depth - (x - V0));
        return "?";
    }

    private static final String HELP = """
            Type a lambda term; the SKI machine open in the editor compiles it to S, K and I, then runs it.
              \\x. body  or  λx. body      a function (\\x y. b is \\x. \\y. b)
              f x y                       f applied to x, then to y
              S K I                       the combinators themselves
              a ... z                     free letters, which stand for themselves
              name = term                 a definition, used in later terms
              :defs  :steps N  :quiet  :clear  :help      Up and Down recall earlier lines; Esc stops a run
            In the steps, λv1 is the outermost λ and v1 its variable, λv2 the next one in, and so on.
            Try:  (\\f x. f (f x)) g y      two = \\f x. f (f x)      two two g y      (\\x. x x) (\\x. x x)""";
}
