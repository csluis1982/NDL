package ndl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Finds a place for every box of a graph. Boxes that are few wires apart end up close together,
 * so the best connected ones move to the middle and a loop opens into a ring.
 * The same graph always gets the same picture.
 */
final class GraphLayout {
    /** The least free space between two boxes. */
    static final double GAP_X = 34, GAP_Y = 34;

    private final int n;
    private final double[] w, h;
    private final List<int[]> wires = new ArrayList<>();
    private final double aspect;
    private final double[][] far;

    /** ends holds pairs of box numbers; aspect is width / height of the space to fill. */
    private GraphLayout(double[] w, double[] h, List<int[]> ends, double aspect) {
        this.n = w.length;
        this.w = w;
        this.h = h;
        this.aspect = aspect;
        boolean[][] near = new boolean[n][n];
        for (int[] e : ends) {
            if (e[0] == e[1] || near[e[0]][e[1]]) continue;
            near[e[0]][e[1]] = near[e[1]][e[0]] = true;
            wires.add(e);
        }
        far = distances(near);
    }

    /** The centre of every box, as {x, y}. No two boxes touch. */
    static double[][] place(double[] w, double[] h, List<int[]> ends, double aspect) {
        return new GraphLayout(w, h, ends, aspect).best();
    }

    private double[][] best() {
        int tries = n <= 30 ? 60 : n <= 60 ? 24 : n <= 120 ? 8 : 1;
        double[][] best = null;
        double least = Double.POSITIVE_INFINITY;
        for (int k = 0; k < tries; k++) {
            double[][] p = start(new Random(k + 1));
            relax(p);
            separate(p);
            if (tries == 1) return p;
            double c = cost(p);
            if (c < least) { least = c; best = p; }
        }
        return best;
    }

    /** How far apart each two boxes want to be: the length of the shortest path of wires. */
    private double[][] distances(boolean[][] near) {
        int[][] to = new int[n][];
        for (int i = 0; i < n; i++) {
            int a = i;
            to[i] = java.util.stream.IntStream.range(0, n).filter(j -> near[a][j]).toArray();
        }
        double[][] d = new double[n][n];
        double longest = 1;
        int[] queue = new int[n];
        for (int s = 0; s < n; s++) {
            Arrays.fill(d[s], -1);
            d[s][s] = 0;
            int head = 0, tail = 0;
            queue[tail++] = s;
            while (head < tail) {
                int a = queue[head++];
                for (int b : to[a]) if (d[s][b] < 0) { d[s][b] = d[s][a] + 1; queue[tail++] = b; longest = Math.max(longest, d[s][b]); }
            }
        }
        // Boxes with no path between them keep a little away from each other.
        for (double[] row : d) for (int j = 0; j < n; j++) if (row[j] < 0) row[j] = longest / 2 + 1;
        // A box with many wires needs room around it for all its neighbours.
        for (int[] e : wires) {
            double room = Math.max(1, Math.sqrt(Math.max(to[e[0]].length, to[e[1]].length)) / 2);
            d[e[0]][e[1]] = d[e[1]][e[0]] = room;
        }
        return d;
    }

    private double[][] start(Random r) {
        double[][] p = new double[n][];
        double size = Math.sqrt(n);
        for (int i = 0; i < n; i++) p[i] = new double[]{r.nextDouble() * size, r.nextDouble() * size};
        return p;
    }

    /** Moves each box in turn to where its distances to all the others fit best (stress majorization). */
    private void relax(double[][] p) {
        int rounds = n <= 120 ? 150 : n <= 400 ? 80 : 40;
        for (int k = 0; k < rounds; k++) {
            double moved = 0;
            for (int i = 0; i < n; i++) {
                double x = 0, y = 0, sum = 0;
                for (int j = 0; j < n; j++) {
                    if (i == j) continue;
                    double dx = p[i][0] - p[j][0], dy = p[i][1] - p[j][1], want = far[i][j];
                    double weight = 1 / (want * want), f = want / Math.max(1e-6, Math.hypot(dx, dy));
                    x += weight * (p[j][0] + dx * f);
                    y += weight * (p[j][1] + dy * f);
                    sum += weight;
                }
                if (sum == 0) continue;
                x /= sum;
                y /= sum;
                moved = Math.max(moved, Math.hypot(x - p[i][0], y - p[i][1]));
                p[i][0] = x;
                p[i][1] = y;
            }
            if (moved < 1e-3) break;
        }
    }

    /** Scales the picture to the shape of the panel, and pushes boxes apart until none touch. */
    private void separate(double[][] p) {
        double wide = Math.sqrt(aspect);
        for (double[] q : p) { q[0] *= 90 * wide; q[1] *= 90 / wide; }
        while (touching(p) > n / 6) grow(p, 1.1);
        for (int k = 0; push(p); k++) if (k % 50 == 49) grow(p, 1.1);
    }

    private static void grow(double[][] p, double f) { for (double[] q : p) { q[0] *= f; q[1] *= f; } }

    private double overX(double[][] p, int i, int j) { return (w[i] + w[j]) / 2 + GAP_X - Math.abs(p[i][0] - p[j][0]); }
    private double overY(double[][] p, int i, int j) { return (h[i] + h[j]) / 2 + GAP_Y - Math.abs(p[i][1] - p[j][1]); }

    private int touching(double[][] p) {
        int c = 0;
        for (int i = 0; i < n; i++) for (int j = 0; j < i; j++) if (overX(p, i, j) > 0.5 && overY(p, i, j) > 0.5) c++;
        return c;
    }

    private boolean push(double[][] p) {
        boolean any = false;
        for (int i = 0; i < n; i++) for (int j = 0; j < i; j++) {
            double ox = overX(p, i, j), oy = overY(p, i, j);
            if (ox <= 0.5 || oy <= 0.5) continue;
            any = true;
            int axis = ox < oy ? 0 : 1;
            double by = Math.min(ox, oy) / 2 * (p[i][axis] >= p[j][axis] ? 1 : -1);
            p[i][axis] += by;
            p[j][axis] -= by;
        }
        return any;
    }

    /** Lower is easier to read: few crossings, few wires behind boxes, and a small picture. */
    private double cost(double[][] p) {
        int bad = 0;
        for (int a = 0; a < wires.size(); a++) {
            int[] e = wires.get(a);
            double[] s = p[e[0]], t = p[e[1]];
            for (int i = 0; i < n; i++)
                if (i != e[0] && i != e[1] && new java.awt.geom.Rectangle2D.Double(p[i][0] - w[i] / 2, p[i][1] - h[i] / 2, w[i], h[i])
                        .intersectsLine(s[0], s[1], t[0], t[1])) bad += 4;
            for (int b = 0; b < a; b++) {
                int[] f = wires.get(b);
                if (e[0] == f[0] || e[0] == f[1] || e[1] == f[0] || e[1] == f[1]) continue;
                double[] u = p[f[0]], v = p[f[1]];
                if (java.awt.geom.Line2D.linesIntersect(s[0], s[1], t[0], t[1], u[0], u[1], v[0], v[1])) bad++;
            }
        }
        double[] box = bounds(p, w, h);
        return (bad + 2) * Math.max((box[2] - box[0]) / aspect, box[3] - box[1]);
    }

    /** The {left, top, right, bottom} of all the boxes together. */
    static double[] bounds(double[][] p, double[] w, double[] h) {
        double[] b = {1e18, 1e18, -1e18, -1e18};
        for (int i = 0; i < p.length; i++) {
            b[0] = Math.min(b[0], p[i][0] - w[i] / 2);
            b[1] = Math.min(b[1], p[i][1] - h[i] / 2);
            b[2] = Math.max(b[2], p[i][0] + w[i] / 2);
            b[3] = Math.max(b[3], p[i][1] + h[i] / 2);
        }
        return b;
    }
}
