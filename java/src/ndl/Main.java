package ndl;

import java.nio.file.Files;
import java.nio.file.Path;

public final class Main {
    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].endsWith(".ndl")) {
            Editor.launch(args.length == 0 ? null : Path.of(args[0]));
            return;
        }
        int[] code = {0};
        Thread w = new Thread(null, () -> code[0] = cli(args), "ndl", 256L << 20);
        w.start();
        w.join();
        System.exit(code[0]);
    }

    private static int usage() {
        System.err.println("""
            ndl [file.ndl]                  open the editor
            ndl check file.ndl              look for mistakes
            ndl run file.ndl [--steps N] [--dt X] [Node.input=formula ...]
            ndl compile file.ndl out.jar    make a runnable jar (or out.java / out.c for source)""");
        return 2;
    }

    private static int cli(String[] a) {
        if (a.length < 2) return usage();
        try {
            Compiler.Result r = Compiler.check(Files.readString(Path.of(a[1])), Path.of(a[1]));
            for (Diag d : r.diags()) System.err.println(a[1] + ":" + d);
            if (!r.ok()) return 1;
            switch (a[0]) {
                case "check" -> System.out.println("OK: " + r.network().nodes.size() + " nodes");
                case "run" -> run(r.network(), a);
                case "compile" -> {
                    if (a.length != 3) return usage();
                    Path out = Path.of(a[2]);
                    if (a[2].endsWith(".java")) Files.writeString(out, Compiler.toJava(r.network()));
                    else if (a[2].endsWith(".c")) Files.writeString(out, CCompiler.toC(r.network()));
                    else Compiler.toJar(r.network(), out);
                    System.out.println("Wrote " + out);
                }
                default -> { return usage(); }
            }
            return 0;
        } catch (java.nio.file.NoSuchFileException e) {
            System.err.println("Cannot find " + e.getMessage());
        } catch (NumberFormatException e) {
            System.err.println("Not a number: " + e.getMessage());
        } catch (Exception e) {
            System.err.println(e.getMessage());
        }
        return 1;
    }

    private static void run(Network net, String[] a) {
        int steps = 1;
        double dt = 0.001;
        java.util.Map<String, String> in = new java.util.LinkedHashMap<>();
        for (int i = 2; i < a.length; i++) {
            if (a[i].equals("--steps") && i + 1 < a.length) steps = Integer.parseInt(a[++i]);
            else if (a[i].equals("--dt") && i + 1 < a.length) dt = Double.parseDouble(a[++i]);
            else if (a[i].indexOf('=') > 0) in.put(a[i].substring(0, a[i].indexOf('=')), a[i].substring(a[i].indexOf('=') + 1));
            else throw new SimulationException("unknown option " + a[i]);
        }
        if (steps < 1) throw new SimulationException("steps must be at least 1");
        Simulation s = new Simulation(net, dt);
        in.forEach(s::setInput);
        StringBuilder head = new StringBuilder("t");
        for (Network.Terminal o : net.terminals) head.append('\t').append(o.label());
        System.out.println(head);
        for (int k = 0; k < steps; k++) {
            double t = s.time();
            s.step();
            StringBuilder row = new StringBuilder().append(t);
            for (Network.Terminal o : net.terminals) row.append('\t').append(s.value(o.slot()));
            System.out.println(row);
        }
    }
}
