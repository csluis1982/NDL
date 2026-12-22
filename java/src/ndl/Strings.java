package ndl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The strings of a running network. A wire carries a number, so a String travels as the
 * number of its text in this table. Each text is kept once, so two equal strings have the
 * same number and == compares them. Number 0 is "" and anything that is not a number of
 * the table (such as NaN, from an index outside an array) also reads as "".
 *
 * Lengths and places count characters as Unicode code points, the same way the C output
 * counts them in UTF-8. The Java output carries a copy of these rules (see Compiler.RUNTIME).
 */
final class Strings {
    private final List<String> all = new ArrayList<>();
    private final Map<String, Integer> ids = new HashMap<>();

    Strings(List<String> literals) { for (String s : literals) id(s); }

    synchronized double id(String s) {
        Integer k = ids.get(s);
        if (k == null) { k = all.size(); all.add(s); ids.put(s, k); }
        return k;
    }

    synchronized String get(double x) {
        int k = (int) x;
        return k == x && k >= 0 && k < all.size() ? all.get(k) : "";
    }

    double cat(double a, double b) { return id(get(a) + get(b)); }

    /** -1, 0 or 1, in the order of the code points (the order of UTF-8 bytes too). */
    double cmp(double a, double b) {
        int[] x = get(a).codePoints().toArray(), y = get(b).codePoints().toArray();
        for (int i = 0; i < Math.min(x.length, y.length); i++) if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
        return Integer.compare(x.length, y.length);
    }

    double len(double s) { String t = get(s); return t.codePointCount(0, t.length()); }

    /** n characters from place i (counting from 0); what lies outside the string is left out. */
    double sub(double s, double i, double n) {
        int[] c = get(s).codePoints().toArray();
        double from = Math.max(0, Math.floor(i)), count = Math.floor(n);
        if (!(from < c.length) || !(count > 0)) return 0;
        int end = (int) Math.min(c.length, from + count);
        return id(new String(c, (int) from, end - (int) from));
    }

    /** The place where t first appears in s, or -1. */
    double find(double s, double t) {
        String a = get(s);
        int k = a.indexOf(get(t));
        return k < 0 ? -1 : a.codePointCount(0, k);
    }

    double str(double x) { return id(text(x)); }

    double strb(double x) { return id(x != 0 ? "true" : "false"); }

    /** The number a string spells, or NaN. Spaces around it are allowed; nothing else is. */
    double num(double s) {
        String t = get(s).strip();
        return t.matches("[+-]?([0-9]+\\.?[0-9]*|\\.[0-9]+)([eE][+-]?[0-9]+)?") ? Double.parseDouble(t) : Double.NaN;
    }

    /** A number as str(x) writes it: like Java, but 3.0 is written 3. */
    static String text(double x) {
        String s = Double.toString(x);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }

    /** A value as the program prints it in its table of results. */
    String show(Network.Type type, double x) {
        return switch (type) {
            case NUM -> Double.toString(x);
            case BOOL -> x != 0 ? "true" : "false";
            case STR -> escape(get(x));
            case UINT -> UInts.text(x);
        };
    }

    /** Tabs and line breaks would break the table, so they are written \t, \n and \r. */
    static String escape(String s) { return s.replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r"); }
}
