package ndl;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;

/** Line chart of the network's outputs over time. Keeps the newest points only. */
final class PlotPanel extends JPanel {
    private static final int MAX = 5000;
    private static final Color[] COLORS = {new Color(0x0284c7), new Color(0xc2410c), new Color(0x15803d), new Color(0x7e22ce), new Color(0xb45309)};

    private List<String> names = List.of();
    /** Each row is {t, output 1, output 2, ...}. */
    private final List<double[]> rows = new ArrayList<>();

    PlotPanel() { setBackground(Color.WHITE); setPreferredSize(new Dimension(520, 190)); }

    /** The rows drawn now; the scatter plot shows the same ones. */
    List<double[]> rows() { return rows; }

    void reset(List<String> names) { this.names = names; rows.clear(); repaint(); }

    void add(List<double[]> more) {
        rows.addAll(more);
        if (rows.size() > MAX) rows.subList(0, rows.size() - MAX).clear();
        repaint();
    }

    @Override protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        int l = 70, r = getWidth() - 15, top = 28, bot = getHeight() - 24;
        g.setColor(new Color(0xcbd5e1));
        g.drawRect(l, top, r - l, bot - top);
        int lx = l;
        for (int s = 0; s < names.size() && lx < r; s++) {
            g.setColor(COLORS[s % COLORS.length]);
            g.fillRect(lx, 11, 12, 4);
            g.drawString(names.get(s), lx + 17, 17);
            lx += 35 + g.getFontMetrics().stringWidth(names.get(s));
        }
        if (rows.isEmpty()) { g.dispose(); return; }
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double[] row : rows) for (int i = 1; i < row.length; i++)
            if (Double.isFinite(row[i])) { lo = Math.min(lo, row[i]); hi = Math.max(hi, row[i]); }
        if (lo > hi) { lo = 0; hi = 1; }
        if (hi == lo) { double d = Math.max(1, Math.abs(hi) * 0.1); hi += d; lo -= d; }
        double t0 = rows.get(0)[0], t1 = rows.get(rows.size() - 1)[0], span = t1 > t0 ? t1 - t0 : 1;
        g.setColor(Color.DARK_GRAY);
        g.drawString(GraphPanel.fmt(hi), 8, top + 8);
        g.drawString(GraphPanel.fmt(lo), 8, bot);
        g.drawString("t = " + GraphPanel.fmt(t0), l, bot + 16);
        String end = GraphPanel.fmt(t1);
        g.drawString(end, r - g.getFontMetrics().stringWidth(end), bot + 16);
        g.setStroke(new BasicStroke(1.6f));
        for (int s = 1; s <= names.size(); s++) {
            g.setColor(COLORS[(s - 1) % COLORS.length]);
            int px = 0, py = 0;
            boolean pen = false;
            for (double[] row : rows) {
                if (!Double.isFinite(row[s])) { pen = false; continue; }
                int x = l + (int) ((row[0] - t0) / span * (r - l));
                int y = bot - (int) ((row[s] / 2 - lo / 2) / (hi / 2 - lo / 2) * (bot - top));
                if (pen) g.drawLine(px, py, x, y); else g.fillOval(x - 2, y - 2, 4, 4);
                px = x; py = y; pen = true;
            }
        }
        g.dispose();
    }
}
