package ndl;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/** Library calls the NDL engine makes that Android, or an older one, does not have. The build sends the calls here. */
public final class Compat {
    public static Path path(String first, String... more) { return Paths.get(first, more); }

    /** Like Files.readString, this fails when the file is not UTF-8. */
    public static String readString(Path p) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(p))).toString();
    }

    public static Path writeString(Path p, CharSequence s, OpenOption... how) throws IOException {
        return Files.write(p, s.toString().getBytes(StandardCharsets.UTF_8), how);
    }

    @SuppressWarnings("unchecked")
    public static <T> List<T> toList(Stream<T> s) {
        return (List<T>) Collections.unmodifiableList(new ArrayList<>(Arrays.asList(s.toArray())));
    }

    /** Whether the line from 1 to 2 touches the line from 3 to 4, like java.awt.geom.Line2D. */
    public static boolean linesIntersect(double x1, double y1, double x2, double y2, double x3, double y3, double x4, double y4) {
        return side(x1, y1, x2, y2, x3, y3) * side(x1, y1, x2, y2, x4, y4) <= 0 && side(x3, y3, x4, y4, x1, y1) * side(x3, y3, x4, y4, x2, y2) <= 0;
    }

    /** The side of the line from a to b that p is on: 1 or -1. On the line it is 0 between a and b, -1 before a and 1 after b. */
    private static int side(double ax, double ay, double bx, double by, double px, double py) {
        double dx = bx - ax, dy = by - ay, ex = px - ax, ey = py - ay, c = ex * dy - ey * dx;
        if (c == 0) {
            c = ex * dx + ey * dy;
            if (c > 0) c = Math.max(0, (ex - dx) * dx + (ey - dy) * dy);
        }
        return c < 0 ? -1 : c > 0 ? 1 : 0;
    }

    /** The part of java.awt.geom.Rectangle2D.Double that the layout of the graph uses. */
    public static final class Box {
        private final double l, t, r, b;
        public Box(double x, double y, double w, double h) { l = x; t = y; r = x + w; b = y + h; }

        /** Whether any of the line from 1 to 2 is in the box. */
        public boolean intersectsLine(double x1, double y1, double x2, double y2) {
            if (Math.max(x1, x2) < l || Math.min(x1, x2) > r || Math.max(y1, y2) < t || Math.min(y1, y2) > b) return false;
            // It misses only when all four corners are on the same side of it.
            double dx = x2 - x1, dy = y2 - y1;
            double p = (l - x1) * dy - (t - y1) * dx, q = (r - x1) * dy - (t - y1) * dx, u = (l - x1) * dy - (b - y1) * dx, v = (r - x1) * dy - (b - y1) * dx;
            return !(p > 0 && q > 0 && u > 0 && v > 0 || p < 0 && q < 0 && u < 0 && v < 0);
        }
    }

    private Compat() {}
}
