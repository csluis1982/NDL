package ndl;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;

/**
 * A curve through points, chosen so that the sum of (y - curve(x))^2 is as small as it can be
 * (least squares). Lines, polynomials and logarithms are solved directly. Exponentials, powers
 * and bell curves start from a rough answer and improve it step by step (Levenberg-Marquardt).
 *
 * r2 is the share of the spread of y that the curve explains: 1 is perfect, 0 no better than the
 * mean; it is NaN when every y is the same. error is the typical distance of a point from the curve.
 * problem says why there is no curve; then curve is null.
 */
record Fit(DoubleUnaryOperator curve, String equation, double r2, double error, String problem) {
    enum Kind {
        LINE("Line", 2), QUADRATIC("Quadratic", 3), CUBIC("Cubic", 4), EXPONENTIAL("Exponential", 2),
        POWER("Power", 2), LOGARITHM("Logarithm", 2), BELL("Bell curve (normal)", 3);

        final String label;
        /** How many numbers the fit works out, and so how many different x it needs. */
        final int unknowns;
        Kind(String label, int unknowns) { this.label = label; this.unknowns = unknowns; }
        @Override public String toString() { return label; }
    }

    private static Fit none(String why) { return new Fit(null, "", Double.NaN, Double.NaN, why); }

    /** Fits kind to the points (x[i], y[i]), which must all be finite. */
    static Fit of(Kind kind, double[] x, double[] y) {
        if (Arrays.stream(x).distinct().limit(kind.unknowns).count() < kind.unknowns)
            return none("needs points at " + kind.unknowns + " different x or more");
        boolean logs = kind == Kind.POWER || kind == Kind.LOGARITHM;
        if (logs && Arrays.stream(x).anyMatch(v -> v <= 0)) return none("needs every x above 0");

        // Work with u, which is x (or ln x) moved and scaled to -1..1, so that large x lose no digits.
        double[] u = logs ? Arrays.stream(x).map(Math::log).toArray() : x.clone();
        double lo = Arrays.stream(u).min().orElse(0), hi = Arrays.stream(u).max().orElse(0);
        double mid = lo / 2 + hi / 2, half = hi / 2 - lo / 2;
        if (!(half > 0) || Double.isInfinite(half)) return none("the points are too close together or too far apart in x");
        for (int i = 0; i < u.length; i++) u[i] = (u[i] - mid) / half;
        DoubleUnaryOperator toU = logs ? v -> (Math.log(v) - mid) / half : v -> (v - mid) / half;

        double[] p;
        DoubleUnaryOperator f;
        String eq;
        switch (kind) {
            case LINE, QUADRATIC, CUBIC, LOGARITHM -> {
                double[] c = p = polynomial(u, y, null, kind.unknowns);
                if (p == null) return none("no such curve fits these points");
                f = v -> { double w = toU.applyAsDouble(v), s = 0; for (int k = c.length - 1; k >= 0; k--) s = s * w + c[k]; return s; };
                eq = sum(expand(c, mid, half), kind == Kind.LOGARITHM ? "ln(x)" : "x");
            }
            case EXPONENTIAL, POWER -> {
                p = best(new Exponential(), u, y, growth(u, y));
                if (p == null) return none("no such curve fits these points");
                double a = p[0], b = p[1], rate = b / half, first = a * Math.exp(-b * mid / half);
                f = v -> a * Math.exp(b * toU.applyAsDouble(v));
                eq = "y = " + num(first) + (kind == Kind.POWER ? " x^" + power(rate) : " exp(" + num(rate) + " x)");
            }
            default -> {
                p = best(new Bell(), u, y, hills(u, y));
                if (p == null) return none("no such curve fits these points");
                double a = p[0], m = p[1], s = Math.abs(p[2]);
                f = v -> a * Math.exp(-Math.pow((toU.applyAsDouble(v) - m) / s, 2) / 2);
                eq = "y = " + num(a) + " exp(-(x - m)² / (2 s²)),  m = " + num(mid + m * half) + ",  s = " + num(s * half);
            }
        }
        double[] at = Arrays.stream(x).map(f).toArray();
        if (!Arrays.stream(at).allMatch(Double::isFinite)) return none("no such curve fits these points");
        return new Fit(f, eq, r2(at, y), error(at, y), null);
    }

    /** How well the values at[i] of any curve match y[i]. */
    static double r2(double[] at, double[] y) {
        double mean = Arrays.stream(y).average().orElse(0), all = 0, left = 0;
        for (int i = 0; i < y.length; i++) { all += (y[i] - mean) * (y[i] - mean); left += (y[i] - at[i]) * (y[i] - at[i]); }
        // Rounding leaves a tiny spread even when every y is the same.
        double tiny = 1e-15 * Math.max(Math.abs(mean), Double.MIN_NORMAL);
        return all <= y.length * tiny * tiny ? Double.NaN : 1 - left / all;
    }

    static double error(double[] at, double[] y) {
        double left = 0, top = 0;
        for (int i = 0; i < y.length; i++) { left += (y[i] - at[i]) * (y[i] - at[i]); top = Math.max(top, Math.abs(y[i])); }
        double e = Math.sqrt(left / y.length);
        return e < 1e-13 * top ? 0 : e;        // only rounding is left
    }

    // ---- curves that are solved directly ----
    /** c[0] + c[1] u + c[2] u^2 + ... with n terms; w holds a weight for each point, or is null. */
    private static double[] polynomial(double[] u, double[] y, double[] w, int n) {
        double[][] a = new double[n][n + 1];
        double[] row = new double[n];
        for (int i = 0; i < u.length; i++) {
            double k = w == null ? 1 : w[i];
            row[0] = 1;
            for (int j = 1; j < n; j++) row[j] = row[j - 1] * u[i];
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) a[r][c] += k * row[r] * row[c];
                a[r][n] += k * row[r] * y[i];
            }
        }
        return solve(a);
    }

    /** Gauss with pivots; a has the right-hand side as its last column. Null when there is no single answer. */
    private static double[] solve(double[][] a) {
        int n = a.length;
        double[] size = new double[n];
        for (int r = 0; r < n; r++) for (int c = 0; c < n; c++) size[r] = Math.max(size[r], Math.abs(a[r][c]));
        for (int c = 0; c < n; c++) {
            int best = c;
            for (int r = c + 1; r < n; r++) if (Math.abs(a[r][c]) > Math.abs(a[best][c])) best = r;
            double[] t = a[c]; a[c] = a[best]; a[best] = t;
            double s = size[c]; size[c] = size[best]; size[best] = s;
            if (!(Math.abs(a[c][c]) > 1e-14 * size[c])) return null;
            for (int r = c + 1; r < n; r++) {
                double k = a[r][c] / a[c][c];
                for (int j = c; j <= n; j++) a[r][j] -= k * a[c][j];
            }
        }
        double[] x = new double[n];
        for (int r = n - 1; r >= 0; r--) {
            x[r] = a[r][n];
            for (int c = r + 1; c < n; c++) x[r] -= a[r][c] * x[c];
            x[r] /= a[r][r];
            if (!Double.isFinite(x[r])) return null;
        }
        return x;
    }

    /** The numbers in front of 1, x, x^2, ... of a polynomial in (x - mid) / half. */
    private static double[] expand(double[] c, double mid, double half) {
        double[] out = new double[c.length];
        for (int k = c.length - 1; k >= 0; k--) {          // out = out * (x - mid) / half + c[k]
            for (int j = c.length - 1; j >= 0; j--) out[j] = ((j > 0 ? out[j - 1] : 0) - out[j] * mid) / half;
            out[0] += c[k];
        }
        // What only rounding left over is 0: seen next to the values the curve really takes.
        double all = 0;
        for (double v : c) all += Math.abs(v);
        double reach = Math.abs(mid) + half;
        for (int j = 0; j < out.length; j++) if (Math.abs(out[j]) * Math.pow(reach, j) < 1e-9 * all) out[j] = 0;
        return out;
    }

    // ---- curves that are improved step by step ----
    private interface Curve {
        double at(double[] p, double u);
        /** How much the value changes with each of p. */
        void slope(double[] p, double u, double[] out);
    }

    /** p0 exp(p1 u) */
    private static final class Exponential implements Curve {
        public double at(double[] p, double u) { return p[0] * Math.exp(p[1] * u); }
        public void slope(double[] p, double u, double[] d) { d[0] = Math.exp(p[1] * u); d[1] = p[0] * u * d[0]; }
    }

    /** p0 exp(-((u - p1) / p2)^2 / 2) */
    private static final class Bell implements Curve {
        public double at(double[] p, double u) { double z = (u - p[1]) / p[2]; return p[0] * Math.exp(-z * z / 2); }
        public void slope(double[] p, double u, double[] d) {
            double z = (u - p[1]) / p[2];
            d[0] = Math.exp(-z * z / 2);
            d[1] = p[0] * d[0] * z / p[2];
            d[2] = d[1] * z;
        }
    }

    /** A first guess for an exponential: a line through ln y, for the points on the side of 0 where most of y is. */
    private static double[][] growth(double[] u, double[] y) {
        double sign = Arrays.stream(y).sum() < 0 ? -1 : 1, top = Arrays.stream(y).map(Math::abs).max().orElse(1);
        double[] ln = new double[y.length], w = new double[y.length];
        for (int i = 0; i < y.length; i++) if (sign * y[i] > 0) { ln[i] = Math.log(sign * y[i]); w[i] = Math.pow(y[i] / top, 2); }
        double[] c = polynomial(u, ln, w, 2);
        double mean = Arrays.stream(y).average().orElse(0);
        double[] flat = {mean == 0 ? top : mean, 0};
        return c == null ? new double[][] {flat} : new double[][] {{sign * Math.exp(c[0]), c[1]}, flat};
    }

    /** First guesses for a bell: around the highest (or lowest) point, from narrow to wide. */
    private static double[][] hills(double[] u, double[] y) {
        int top = 0;
        double sign = Arrays.stream(y).sum() < 0 ? -1 : 1, all = 0, m = 0;
        for (int i = 0; i < y.length; i++) {
            if (sign * y[i] > sign * y[top]) top = i;
            double k = Math.max(0, sign * y[i]);
            all += k;
            m += k * u[i];
        }
        m = all > 0 ? m / all : 0;
        double[] widths = {0.05, 0.15, 0.4, 1};
        double[][] out = new double[2 * widths.length][];
        for (int k = 0; k < widths.length; k++) {
            out[2 * k] = new double[] {y[top], u[top], widths[k]};
            out[2 * k + 1] = new double[] {y[top], m, widths[k]};
        }
        return out;
    }

    /** Improves every first guess and keeps the best; null when none gives a curve. */
    private static double[] best(Curve f, double[] u, double[] y, double[][] guesses) {
        double[] best = null;
        double least = Double.POSITIVE_INFINITY;
        for (double[] g : guesses) {
            double[] p = improve(f, u, y, g);
            double left = left(f, u, y, p);
            if (left < least) { least = left; best = p; }
        }
        return best;
    }

    private static double left(Curve f, double[] u, double[] y, double[] p) {
        double s = 0;
        for (int i = 0; i < u.length; i++) { double d = y[i] - f.at(p, u[i]); s += d * d; }
        return Double.isNaN(s) ? Double.POSITIVE_INFINITY : s;
    }

    /** Levenberg-Marquardt: long steps while they help, shorter ones when they do not. */
    private static double[] improve(Curve f, double[] u, double[] y, double[] start) {
        int n = start.length;
        double[] p = start.clone(), d = new double[n];
        double now = left(f, u, y, p), damp = 1e-3;
        for (int round = 0; round < 100 && now > 0 && damp < 1e12; round++) {
            double[][] a = new double[n][n + 1];
            for (int i = 0; i < u.length; i++) {
                double miss = y[i] - f.at(p, u[i]);
                f.slope(p, u[i], d);
                for (int r = 0; r < n; r++) {
                    for (int c = 0; c < n; c++) a[r][c] += d[r] * d[c];
                    a[r][n] += d[r] * miss;
                }
            }
            boolean better = false;
            while (!better && damp < 1e12) {
                double[][] b = new double[n][];
                for (int r = 0; r < n; r++) { b[r] = a[r].clone(); b[r][r] += damp * Math.max(a[r][r], 1e-300); }
                double[] by = solve(b);
                double[] q = p.clone();
                if (by != null) for (int r = 0; r < n; r++) q[r] += by[r];
                double then = by == null ? Double.POSITIVE_INFINITY : left(f, u, y, q);
                if (then < now) {
                    better = true;
                    damp = Math.max(damp / 10, 1e-12);
                    boolean done = now - then <= 1e-13 * now;
                    p = q;
                    now = then;
                    if (done) return p;
                } else damp *= 10;
            }
        }
        return p;
    }

    // ---- text ----
    /** y = 2 x + 1 */
    private static String sum(double[] c, String x) {
        StringBuilder s = new StringBuilder("y =");
        String[] powers = {"", " " + x, " " + x + "²", " " + x + "³"};
        boolean first = true;
        for (int k = c.length - 1; k >= 0; k--) {
            if (c[k] == 0 && !(first && k == 0)) continue;
            s.append(first ? c[k] < 0 ? " -" : " " : c[k] < 0 ? " - " : " + ").append(num(Math.abs(c[k]))).append(powers[k]);
            first = false;
        }
        return s.toString();
    }

    private static String power(double p) { String s = num(p); return s.startsWith("-") ? "(" + s + ")" : s; }

    /** Four digits, without zeros at the end: 2, 0.5, 1.234, 1.2e-07 */
    static String num(double d) {
        if (!Double.isFinite(d)) return Double.toString(d);
        String s = String.format(Locale.ROOT, "%.4g", d), e = "";
        int k = s.indexOf('e');
        if (k >= 0) { e = s.substring(k); s = s.substring(0, k); }
        if (s.contains(".")) s = s.replaceFirst("\\.?0+$", "");
        return (s.equals("-0") ? "0" : s) + e;
    }
}
