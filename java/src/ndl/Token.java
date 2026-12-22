package ndl;

public record Token(Kind kind, String text, int line, int col, int start, int end) {
    public enum Kind { IDENT, NUMBER, UINT, STRING, SYMBOL, COMMENT, BAD, EOF }

    /** Keywords ignore case: the existing NDL files use both "Node" and "node". */
    boolean isWord(String word) { return kind == Kind.IDENT && text.equalsIgnoreCase(word); }

    /** Keywords of the new syntax are lower case only. */
    boolean is(String word) { return kind == Kind.IDENT && text.equals(word); }

    boolean isSym(String s) { return kind == Kind.SYMBOL && text.equals(s); }

    boolean isTerminal() { return isWord("return") || isWord("end") || isWord("output"); }
}
