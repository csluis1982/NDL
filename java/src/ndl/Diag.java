package ndl;

/** A message about the source text. Offsets are character positions, line and col start at 1. */
public record Diag(Level level, String message, int line, int col, int start, int end) {
    public enum Level { ERROR, WARNING }

    public boolean isError() { return level == Level.ERROR; }

    static Diag error(Token at, String msg) {
        return new Diag(Level.ERROR, msg, at.line(), at.col(), at.start(), at.end());
    }

    static Diag warn(Token at, String msg) {
        return new Diag(Level.WARNING, msg, at.line(), at.col(), at.start(), at.end());
    }

    @Override public String toString() {
        return line + ":" + col + ": " + level.name().toLowerCase() + ": " + message;
    }
}
