package ndl;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Splits text into tokens. It never fails; unknown text becomes a BAD token. */
public final class Lexer {
    private static final Set<String> TWO = Set.of("..", "=>", "->", "<=", ">=", "==", "!=", "&&", "||");
    private static final String ONE = "{}[]():;,.=+-*/%^<>!?\\";

    private final String src;
    private int pos, line = 1, lineStart;
    private final List<Token> out = new ArrayList<>();

    private Lexer(String src) { this.src = src; }

    /** All tokens, including comments (the editor colours those). */
    public static List<Token> scan(String src) { return new Lexer(src).run(); }

    private char at(int i) { return i < src.length() ? src.charAt(i) : 0; }

    private List<Token> run() {
        while (pos < src.length()) {
            char c = at(pos);
            if (Character.isWhitespace(c)) {
                if (c == '\n') { line++; lineStart = pos + 1; }
                pos++;
            } else if (c == '/' && at(pos + 1) == '/') {
                int e = src.indexOf('\n', pos);
                add(Token.Kind.COMMENT, e < 0 ? src.length() : e);
            } else if (c == '/' && at(pos + 1) == '*') {
                int e = src.indexOf("*/", pos + 2);
                if (e < 0) add(Token.Kind.BAD, src.length());
                else add(Token.Kind.COMMENT, e + 2);
            } else if (c == '"') {
                int e = pos + 1;
                while (e < src.length() && at(e) != '"' && at(e) != '\n') e += at(e) == '\\' && at(e + 1) != '\n' ? 2 : 1;
                if (at(e) == '"') add(Token.Kind.STRING, e + 1);
                else add(Token.Kind.BAD, Math.min(e, src.length()));     // never closed on its line
            } else if (c == 'λ') {
                add(Token.Kind.SYMBOL, pos + 1);       // the same as a backslash: λx. x * x
            } else if (Character.isLetter(c) || c == '_') {
                int e = pos;
                while (Character.isLetterOrDigit(at(e)) || at(e) == '_') e++;
                add(Token.Kind.IDENT, e);
            } else if (wholeEnd() > 0) {
                int e = wholeEnd();
                boolean fits = true;
                try { UInts.parse(src.substring(pos, e)); } catch (NumberFormatException x) { fits = false; }
                add(fits ? Token.Kind.UINT : Token.Kind.BAD, e);
            } else if (digit(c) || c == '.' && digit(at(pos + 1))) {
                int e = pos;
                while (digit(at(e))) e++;
                if (at(e) == '.' && at(e + 1) != '.') { e++; while (digit(at(e))) e++; }
                if (at(e) == 'e' || at(e) == 'E') {
                    int x = e + 1;
                    if (at(x) == '+' || at(x) == '-') x++;
                    if (digit(at(x))) { while (digit(at(x))) x++; e = x; }
                }
                boolean finite = Double.isFinite(Double.parseDouble(src.substring(pos, e)));
                add(finite ? Token.Kind.NUMBER : Token.Kind.BAD, e);
            } else if (pos + 1 < src.length() && TWO.contains(src.substring(pos, pos + 2))) {
                add(Token.Kind.SYMBOL, pos + 2);
            } else {
                add(ONE.indexOf(c) >= 0 ? Token.Kind.SYMBOL : Token.Kind.BAD, pos + 1);
            }
        }
        add(Token.Kind.EOF, pos);
        return out;
    }

    /** Where a UInt that starts here ends (17u, 0xff, 0xffu), or -1 when there is none. */
    private int wholeEnd() {
        if (!digit(at(pos))) return -1;
        boolean hex = at(pos) == '0' && (at(pos + 1) == 'x' || at(pos + 1) == 'X');
        int from = hex ? pos + 2 : pos, e = from;
        while (digit(at(e)) || hex && Character.digit(at(e), 16) >= 0 && at(e) < 128) e++;
        if (e == from) return -1;
        if (at(e) == 'u') e++;
        else if (!hex) return -1;
        return Character.isLetterOrDigit(at(e)) || at(e) == '_' ? -1 : e;
    }

    private static boolean digit(char c) { return c >= '0' && c <= '9'; }

    private void add(Token.Kind kind, int end) {
        String text = src.substring(pos, end);
        out.add(new Token(kind, text, line, pos - lineStart + 1, pos, end));
        for (int i = pos; i < end; i++) if (src.charAt(i) == '\n') { line++; lineStart = i + 1; }
        pos = end;
    }
}
