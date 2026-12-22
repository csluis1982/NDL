package ndl;

import android.content.Context;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The SKI terminal: lambda terms run on the SKI machine (examples/ski.ndl) open in the editor.
 * Reading terms and showing them is done by the desktop's SkiTerminal; this is the same session around it.
 */
final class SkiView extends TerminalView {
    /** The program in the editor, as a job to do off the UI thread. */
    private final Supplier<Supplier<Compiler.Result>> program;
    private final Map<String, List<Integer>> defs = new LinkedHashMap<>();
    private volatile int maxSteps = 1000;
    private volatile boolean quiet, stopping;
    private Thread running;

    SkiView(Context c, Supplier<Supplier<Compiler.Result>> program) {
        super(c, "ski>", 0xff0f172a, 0xffe2e8f0, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        this.program = program;
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setOnEditorActionListener((v, id, e) -> {
            if (e == null || e.getAction() == android.view.KeyEvent.ACTION_DOWN) enter();
            return true;
        });
        say("SKI terminal: lambda terms run on the SKI machine open in the editor (examples/ski.ndl).");
        say("Type :help for help.  Try:  two = \\f x. f (f x)   then   two g y\n");
    }

    boolean busy() { return running != null; }

    @Override void halt() { stopping = true; }

    @Override void enter() {
        String line = take(running != null);
        if (line == null) return;
        say("ski> " + line);
        if (line.isEmpty() || line.startsWith("--")) return;
        remember(line);
        String said = command(line);
        if (said != null) { say(said); return; }
        Supplier<Compiler.Result> check = program.get();
        stopping = false;
        stop.setEnabled(true);
        running = Ui.deep(() -> {
            try { term(line, check); }
            catch (SkiTerminal.Mistake e) { out("  mistake: " + e.getMessage()); }
            catch (StackOverflowError e) { out("  mistake: the term is nested too deeply"); }
            catch (RuntimeException e) { out("  the machine failed: " + e.getMessage()); }
            Ui.MAIN.post(() -> { running = null; stop.setEnabled(false); });
        }, "ski");
        running.start();
    }

    /** Does a command, or returns null when the line is a term. */
    private String command(String line) {
        switch (line) {
            case ":help", ":h" -> { return HELP; }
            case ":quiet" -> { quiet = !quiet; return quiet ? "  only answers" : "  every step"; }
            case ":clear" -> { clear(); return "  cleared"; }
            case ":defs" -> { return defs.isEmpty() ? "  nothing defined yet" : "  " + String.join("  ", defs.keySet()); }
            default -> { }
        }
        if (line.startsWith(":steps")) {
            try { int n = Integer.parseInt(line.substring(6).strip()); if (n > 0 && n <= 1_000_000) maxSteps = n; }
            catch (NumberFormatException e) { /* show the current limit */ }
            return "  at most " + maxSteps + " steps";
        }
        return line.startsWith(":") ? "  unknown command; :help lists them" : null;
    }

    /** One term, off the UI thread. Only one runs at a time, so defs is safe here. */
    private void term(String line, Supplier<Compiler.Result> check) {
        Machine m = machine(check.get());
        if (m.problem != null) { out("  " + m.problem); return; }
        SkiTerminal.Parser p = new SkiTerminal.Parser(line);
        String def = p.definition();
        SkiTerminal.Term t = p.whole();
        if (def != null && (def.equals("S") || def.equals("K") || def.equals("I"))) throw new SkiTerminal.Mistake("S, K and I cannot be redefined");
        if (def != null && def.length() == 1 && Character.isLowerCase(def.charAt(0)))
            throw new SkiTerminal.Mistake("one-letter names are free letters; use a longer name");
        List<Integer> codes = new ArrayList<>();
        encode(t, new ArrayList<>(), codes, m.code.length - 8);
        if (def != null) {
            Ui.MAIN.post(() -> { defs.remove(def); defs.put(def, codes); });
            out("  " + def + " defined (" + codes.size() + " codes)");
            return;
        }
        run(m, codes);
    }

    /** code and stage are slots of the network's outputs. */
    private record Machine(Network net, int[] code, int stage, String problem) {}

    private static Machine machine(Compiler.Result r) {
        if (!r.ok()) return new Machine(null, null, 0, "the program in the editor has mistakes; fix them first");
        Network n = r.network();
        Map<String, Integer> slot = new HashMap<>();
        for (Network.Terminal o : n.terminals) slot.put(o.label(), o.slot());
        List<Integer> code = new ArrayList<>();
        while (slot.containsKey("code[" + code.size() + "]")) code.add(slot.get("code[" + code.size() + "]"));
        boolean program = false, given = false;
        for (Network.External x : n.externals()) { program |= x.name().equals("program"); given |= x.name().equals("given[0]"); }
        if (code.isEmpty() || !slot.containsKey("stage") || !program || !given)
            return new Machine(null, null, 0, "this terminal runs the SKI machine: open examples/ski.ndl in the editor");
        return new Machine(n, code.stream().mapToInt(Integer::intValue).toArray(), slot.get("stage"), null);
    }

    private void run(Machine m, List<Integer> codes) {
        Simulation sim = new Simulation(m.net, 0.01);
        int room = m.code.length;
        sim.setInput("program", "-1");
        for (int j = 0; j < room; j++) sim.setInput("given[" + j + "]", j < codes.size() ? "" + codes.get(j) : "0");
        String shown = "";
        int stage = 0, last = 0;
        long step = 0;
        for (; step < maxSteps && stage < 3 && !stopping; step++) {
            sim.step();
            double[] c = new double[room];
            for (int j = 0; j < room; j++) c[j] = sim.value(m.code[j]);
            stage = (int) sim.value(m.stage);
            String now = SkiTerminal.show(c);
            if (stage == 3) out(String.format("  %4d  answer   %s", step, now));
            else if (stage == 4) {
                if (!quiet || !now.equals(shown)) out(String.format("  %4d  %-7s  %s", step, last == 1 ? "compile" : "run", now));
                out("        stopped: the term no longer fits in the machine's " + room + " codes");
            } else if (!quiet && !now.equals(shown)) out(String.format("  %4d  %-7s  %s", step, stage == 1 ? "compile" : "run", now));
            shown = now;
            last = stage;
        }
        if (stage < 3) {
            if (quiet) out(String.format("  %4d  so far    %s", step - 1, shown));
            out(stopping ? "        stopped" : "        still going after " + maxSteps + " steps (it may never stop; :steps N allows more)");
        }
    }

    private void out(String s) { Ui.MAIN.post(() -> say(s)); }

    /** Term -> codes, with de Bruijn numbers: V0 is the variable of the nearest λ. */
    private void encode(SkiTerminal.Term t, List<String> bound, List<Integer> out, int limit) {
        if (t instanceof SkiTerminal.App a) {
            put(out, SkiTerminal.APP, limit);
            encode(a.f(), bound, out, limit);
            encode(a.x(), bound, out, limit);
        } else if (t instanceof SkiTerminal.Lam l) {
            put(out, SkiTerminal.LAM, limit);
            bound.add(l.name());
            encode(l.body(), bound, out, limit);
            bound.remove(bound.size() - 1);
        } else {
            String n = ((SkiTerminal.Var) t).name();
            int k = bound.lastIndexOf(n);
            if (k >= 0) {
                int d = bound.size() - 1 - k;
                if (d > 9) throw new SkiTerminal.Mistake("a variable is more than 10 λs away from its λ");
                put(out, SkiTerminal.V0 + d, limit);
            } else if (defs.containsKey(n)) {            // a definition has no free variables, so it fits anywhere
                for (int c : defs.get(n)) put(out, c, limit);
            } else if (n.equals("S")) put(out, SkiTerminal.S, limit);
            else if (n.equals("K")) put(out, SkiTerminal.K, limit);
            else if (n.equals("I")) put(out, SkiTerminal.I, limit);
            else if (n.length() == 1 && n.charAt(0) >= 'a' && n.charAt(0) <= 'z') put(out, SkiTerminal.LETTER + n.charAt(0) - 'a', limit);
            else throw new SkiTerminal.Mistake("'" + n + "' is not defined; free variables must be one letter, a to z");
        }
    }

    private static void put(List<Integer> out, int c, int limit) {
        if (out.size() >= limit) throw new SkiTerminal.Mistake("the term is too long for the machine (at most " + limit + " codes)");
        out.add(c);
    }

    private static final String HELP = """
            Type a lambda term; the SKI machine open in the editor compiles it to S, K and I, then runs it.
              \\x. body  or  λx. body      a function (\\x y. b is \\x. \\y. b)
              f x y                       f applied to x, then to y
              S K I                       the combinators themselves
              a ... z                     free letters, which stand for themselves
              name = term                 a definition, used in later terms
              :defs  :steps N  :quiet  :clear  :help      ↑ and ↓ recall earlier lines; Stop stops a run
            In the steps, λv1 is the outermost λ and v1 its variable, λv2 the next one in, and so on.
            Try:  (\\f x. f (f x)) g y      two = \\f x. f (f x)      two two g y      (\\x. x x) (\\x. x x)""";
}
