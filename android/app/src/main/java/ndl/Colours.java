package ndl;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Which part of a text gets which colour. The rules are those of the desktop editor. */
final class Colours {
    record Part(int start, int end, int color, boolean bold) {}

    static List<Part> ndl(String src) {
        List<Part> out = new ArrayList<>();
        List<Token> toks = Lexer.scan(src);
        for (int i = 0; i < toks.size(); i++) {
            Token t = toks.get(i);
            int color = 0;
            boolean bold = false;
            switch (t.kind()) {
                case COMMENT -> color = Ui.GREY;
                case NUMBER, UINT -> color = Ui.AMBER;
                case STRING -> color = Ui.GREEN;
                case SYMBOL -> { if (t.isSym("=>") || t.isSym("->") || t.isSym("\\") || t.isSym("λ")) { color = Ui.GREEN; bold = true; } }
                case IDENT -> {
                    boolean colon = i + 1 < toks.size() && toks.get(i + 1).isSym(":");
                    boolean word = t.is("type") || t.is("let") || t.is("const") || t.is("for") || t.is("in") || t.is("Float") || t.is("Bool")
                            || t.is("String") || t.is("UInt") || t.is("Ref") && toks.get(i + 1).kind() == Token.Kind.IDENT
                            || t.is("with") && toks.get(i + 1).isSym("{") || t.isWord("node") || t.isWord("func") || t.isWord("net") || t.isWord("def")
                            || t.isTerminal() || colon && (t.isWord("in") || t.isWord("out"));
                    boolean header = (t.is("module") || t.is("import")) && (i == 0 || toks.get(i - 1).isSym(";") || toks.get(i - 1).kind() == Token.Kind.COMMENT)
                            || t.is("as") && i >= 2 && toks.get(i - 2).is("import");
                    boolean netOp = i >= 3 && toks.get(i - 1).isSym("=") && toks.get(i - 3).is("net")
                            && (t.is("compare") || t.is("merge") || t.is("split"));
                    if (word || header) { color = Ui.PURPLE; bold = true; }
                    else if (t.is("true") || t.is("false") || t.is("none")) color = Ui.AMBER;
                    else if (netOp || Builtins.has(t.text()) || ArrayExpander.REDUCERS.contains(t.text())) color = Ui.BLUE;
                }
                default -> { }
            }
            if (color != 0) out.add(new Part(t.start(), t.end(), color, bold));
        }
        return out;
    }

    private static final Set<String> C_WORDS = Set.of("static", "inline", "double", "void", "int", "long", "char", "const", "return",
            "if", "else", "for", "while", "size_t", "pthread_t", "pthread_attr_t"), C_NUMBERS = Set.of("NAN", "INFINITY", "NDL_PI");

    /** The colours of C, as the pattern in the desktop editor gives them. By hand, since Android's patterns are slow on megabytes. */
    static List<Part> c(String s) {
        List<Part> out = new ArrayList<>();
        for (int i = 0, n = s.length(); i < n; ) {
            char c = s.charAt(i);
            int end = -1, color = 0;
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int e = s.indexOf("*/", i + 2);
                if (e >= 0) { end = e + 2; color = Ui.GREY; }
            } else if (c == '"' || c == '\'') {
                int e = i + 1;
                while (e < n && s.charAt(e) != c) e += s.charAt(e) == '\\' ? 2 : 1;
                if (e < n) { end = e + 1; color = Ui.GREEN; }
            } else if (c == '#' && (i == 0 || s.charAt(i - 1) == '\n')) {
                int e = s.indexOf('\n', i);
                end = e < 0 ? n : e;
                color = Ui.BLUE;
            } else if (word(s, i)) {
                int e = i;
                while (word(s, e)) e++;
                if (digit(s, i)) {
                    end = number(s, i);
                    color = Ui.AMBER;
                } else if (e - i <= 14) {
                    String w = s.substring(i, e);
                    if (C_WORDS.contains(w)) { end = e; color = Ui.PURPLE; }
                    else if (C_NUMBERS.contains(w)) { end = e; color = Ui.AMBER; }
                }
                if (end < 0) { i = e; continue; }
            }
            if (end < 0) { i++; continue; }
            out.add(new Part(i, end, color, color == Ui.PURPLE));
            i = end;
        }
        return out;
    }

    /** Where the number at i ends, or -1 when it runs into letters, as in 0x1p64. */
    private static int number(String s, int i) {
        int whole = i;
        while (digit(s, whole)) whole++;
        boolean dot = whole < s.length() && s.charAt(whole) == '.';
        int e = dot ? whole + 1 : whole;
        while (dot && digit(s, e)) e++;
        if (e < s.length() && (s.charAt(e) == 'e' || s.charAt(e) == 'E')) {
            int x = e + 1;
            if (x < s.length() && (s.charAt(x) == '+' || s.charAt(x) == '-')) x++;
            if (digit(s, x)) {
                while (digit(s, x)) x++;
                if (!word(s, x)) return x;
            }
        }
        if (dot && e > whole + 1) return word(s, e) ? whole + 1 : e;
        if (dot && word(s, e)) return e;
        return dot || !word(s, whole) ? whole : -1;
    }

    private static boolean digit(String s, int i) { return i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9'; }
    private static boolean word(String s, int i) {
        if (i >= s.length()) return false;
        char c = s.charAt(i);
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    private Colours() {}
}
