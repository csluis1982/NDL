package ndl;

import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.*;
import javax.swing.event.*;
import javax.swing.text.*;
import javax.swing.undo.UndoManager;

/** The main window: text on the left, simulator on the right, problems below. */
public final class Editor extends JFrame {
    private static final String STARTER = """
            type Num = Float;

            node Add(x: Num, y: Num) -> (h: Num) { h = x + y; }

            net Example(p: Num, q: Num) -> (out: Num) {
                let sum = Add(x: p, y: q);
                out = sum;
            }
            """;

    final JTextPane text = new JTextPane();
    final SimulatorPanel simulator = new SimulatorPanel();
    final DefaultListModel<Object> problems = new DefaultListModel<>();
    private final JList<Object> problemList = new JList<>(problems);
    private final JLabel position = new JLabel("Line 1, column 1");
    private final UndoManager undo = new UndoManager();
    private final JTextField find = new JTextField(16), replace = new JTextField(16);
    private final JPanel findBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
    private final Timer recheck = new Timer(300, e -> refresh());
    private final JFileChooser chooser = new JFileChooser(new java.io.File("."));
    private final Highlighter.HighlightPainter red = new Squiggle(Color.RED), amber = new Squiggle(new Color(0xd97706));
    private final JTextPane cCode = new JTextPane();
    private final JLabel cNote = new JLabel(" ");
    private final JTabbedPane right = new JTabbedPane();
    private final SkiTerminal ski = new SkiTerminal(() -> Compiler.check(contents(), this.file));
    private final LambdacTerminal lambdac = new LambdacTerminal();
    private Path file;
    private String saved = "";
    private boolean loading;

    public static void launch(Path open) {
        SwingUtilities.invokeLater(() -> {
            try { UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel"); } catch (Exception e) { /* keep the default look */ }
            Editor ed = new Editor();
            if (open != null) ed.open(open);
            ed.setVisible(true);
        });
    }

    Editor() {
        super("NDL");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { quit(); }
        });
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("NDL programs (*.ndl)", "ndl"));
        text.setEditorKit(new NoWrapKit());
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
        text.setBackground(Color.WHITE);
        recheck.setRepeats(false);

        JScrollPane scroll = new JScrollPane(text);
        scroll.setRowHeaderView(new LineNumbers(text));
        JPanel left = new JPanel(new BorderLayout());
        left.add(findBar, BorderLayout.NORTH);
        left.add(scroll, BorderLayout.CENTER);
        buildFindBar();

        JScrollPane probs = new JScrollPane(problemList);
        probs.setBorder(BorderFactory.createTitledBorder("Problems and messages"));
        probs.setPreferredSize(new Dimension(500, 140));
        JSplitPane leftSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, left, probs);
        leftSplit.setResizeWeight(0.8);
        left.setPreferredSize(new Dimension(600, 560));
        buildCView();
        right.addTab("Simulator", simulator);
        right.addTab("C code", cPanel);
        right.addTab("SKI terminal", ski);
        right.addTab("lambdac terminal", lambdac);
        right.addChangeListener(e -> {
            if (right.getSelectedIndex() == 1) refresh();
            if (right.getSelectedIndex() == 2) SwingUtilities.invokeLater(ski::focus);
            if (right.getSelectedIndex() == 3) SwingUtilities.invokeLater(lambdac::focus);
        });
        JSplitPane main = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftSplit, right);
        main.setResizeWeight(0.5);
        simulator.big.addActionListener(e -> {
            leftSplit.setVisible(!simulator.big.isSelected());
            if (!simulator.big.isSelected()) main.resetToPreferredSizes();
            revalidate();
        });
        add(main, BorderLayout.CENTER);
        position.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        add(position, BorderLayout.SOUTH);
        buildMenus();

        text.addCaretListener(e -> showPosition());
        problemList.addListSelectionListener(e -> {
            if (problemList.getSelectedValue() instanceof Diag d && d.end() <= text.getDocument().getLength()) {
                text.select(d.start(), d.end());
                text.requestFocusInWindow();
            }
        });
        text.getDocument().addUndoableEditListener(e -> {
            // Colouring also counts as an edit; only real text changes can be undone.
            if (!loading && !(e.getEdit() instanceof AbstractDocument.DefaultDocumentEvent d && d.getType() == DocumentEvent.EventType.CHANGE))
                undo.addEdit(e.getEdit());
        });
        text.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { changed(); }
            public void removeUpdate(DocumentEvent e) { changed(); }
            public void changedUpdate(DocumentEvent e) { }
            private void changed() { if (!loading) { recheck.restart(); SwingUtilities.invokeLater(Editor.this::showTitle); } }
        });
        setContents(STARTER, null);
        pack();
        setSize(1280, 820);
        setLocationByPlatform(true);
    }

    // ---- menus ----
    private void buildMenus() {
        JMenuBar bar = new JMenuBar();
        JMenu f = menu(bar, "File", KeyEvent.VK_F);
        item(f, "New", "ctrl N", () -> { if (mayDiscard()) setContents("", null); });
        item(f, "Open...", "ctrl O", this::openDialog);
        item(f, "Save", "ctrl S", this::save);
        item(f, "Save As...", "ctrl shift S", this::saveAs);
        f.addSeparator();
        item(f, "Quit", "ctrl Q", this::quit);
        JMenu e = menu(bar, "Edit", KeyEvent.VK_E);
        item(e, "Undo", "ctrl Z", () -> { if (undo.canUndo()) undo.undo(); });
        item(e, "Redo", "ctrl Y", () -> { if (undo.canRedo()) undo.redo(); });
        e.addSeparator();
        item(e, "Cut", "ctrl X", text::cut);
        item(e, "Copy", "ctrl C", text::copy);
        item(e, "Paste", "ctrl V", text::paste);
        item(e, "Select All", "ctrl A", text::selectAll);
        e.addSeparator();
        item(e, "Find and Replace", "ctrl F", () -> { findBar.setVisible(true); find.requestFocusInWindow(); find.selectAll(); });
        JMenu v = menu(bar, "View", KeyEvent.VK_V);
        item(v, "Bigger Text", "ctrl EQUALS", () -> zoom(2));
        item(v, "Smaller Text", "ctrl MINUS", () -> zoom(-2));
        v.addSeparator();
        item(v, "Full Graph On or Off", "F11", () -> simulator.big.doClick());
        item(v, "Zoom Graph In", "ctrl shift EQUALS", () -> simulator.graph.zoomBy(1.25));
        item(v, "Zoom Graph Out", "ctrl shift MINUS", () -> simulator.graph.zoomBy(0.8));
        item(v, "Fit Graph", "ctrl 0", simulator.graph::fit);
        JMenu c = menu(bar, "Compile", KeyEvent.VK_C);
        item(c, "Check Program", "F7", () -> { if (compile() != null) say("No errors found"); });
        item(c, "Compile to Runnable Jar...", "F9", () -> export("jar"));
        item(c, "Compile to Java Source...", "shift F9", () -> export("java"));
        item(c, "Compile to C Source...", "ctrl F9", () -> export("c"));
        item(c, "Show C Code", "F12", () -> right.setSelectedIndex(right.getSelectedIndex() == 1 ? 0 : 1));
        JMenu s = menu(bar, "Simulate", KeyEvent.VK_S);
        item(s, "Load into Simulator", "F5", this::simulate);
        item(s, "Run or Pause", "F6", () -> simulator.play.doClick());
        item(s, "One Step", "F8", () -> simulator.step.doClick());
        item(s, "Reset", "shift F5", () -> simulator.reset.doClick());
        s.addSeparator();
        item(s, "Scatter Plot", "ctrl P", simulator::showScatter);
        item(s, "SKI Terminal", "ctrl T", () -> right.setSelectedIndex(right.getSelectedIndex() == 2 ? 0 : 2));
        item(s, "lambdac Terminal", "ctrl L", () -> right.setSelectedIndex(right.getSelectedIndex() == 3 ? 0 : 3));
        setJMenuBar(bar);
    }

    private static JMenu menu(JMenuBar bar, String name, int key) {
        JMenu m = new JMenu(name);
        m.setMnemonic(key);
        bar.add(m);
        return m;
    }

    private static void item(JMenu m, String name, String key, Runnable run) {
        JMenuItem i = new JMenuItem(name);
        i.setAccelerator(KeyStroke.getKeyStroke(key));
        i.addActionListener(e -> run.run());
        m.add(i);
    }

    private void zoom(int by) {
        Font f = text.getFont();
        text.setFont(f.deriveFont((float) Math.max(8, Math.min(48, f.getSize() + by))));
        cCode.setFont(text.getFont());
        ski.zoom(text.getFont());
        lambdac.zoom(text.getFont());
        revalidate();
        repaint();
    }

    // ---- files ----
    private void setContents(String s, Path p) {
        loading = true;
        text.setText(s.replace("\r\n", "\n"));
        loading = false;
        text.setCaretPosition(0);
        undo.discardAllEdits();
        file = p;
        saved = contents();
        refresh();
        showTitle();
    }

    /** The text with plain newlines, so positions match the document. */
    String contents() {
        try {
            return text.getDocument().getText(0, text.getDocument().getLength());
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void showTitle() {
        setTitle((contents().equals(saved) ? "" : "* ") + (file == null ? "Untitled" : file.getFileName()) + " - NDL");
    }

    void open(Path p) {
        try {
            setContents(Files.readString(p), p);
        } catch (IOException e) {
            complain("Cannot open " + p + "\n" + e.getMessage());
        }
    }

    private void openDialog() {
        if (mayDiscard() && chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) open(chooser.getSelectedFile().toPath());
    }

    private boolean save() { return file == null ? saveAs() : write(file); }

    private boolean saveAs() {
        Path p = askSave("ndl");
        return p != null && write(p);
    }

    boolean write(Path p) {
        try {
            String s = contents();
            Files.writeString(p, s);
            file = p;
            saved = s;
            showTitle();
            return true;
        } catch (IOException e) {
            complain("Cannot save " + p + "\n" + e.getMessage());
            return false;
        }
    }

    private Path askSave(String ext) {
        JFileChooser c = new JFileChooser(chooser.getCurrentDirectory());
        c.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("*." + ext, ext));
        String base = file == null ? "network" : file.getFileName().toString().replaceFirst("\\.ndl$", "");
        c.setSelectedFile(new java.io.File(c.getCurrentDirectory(), base + "." + ext));
        if (c.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return null;
        Path p = c.getSelectedFile().toPath();
        if (!p.getFileName().toString().contains(".")) p = p.resolveSibling(p.getFileName() + "." + ext);
        if (Files.exists(p) && !p.equals(file) && JOptionPane.showConfirmDialog(this, "Replace " + p.getFileName() + "?", "NDL",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return null;
        return p;
    }

    private boolean mayDiscard() {
        if (contents().equals(saved)) return true;
        int a = JOptionPane.showConfirmDialog(this, "Save your changes first?", "NDL", JOptionPane.YES_NO_CANCEL_OPTION);
        return a == JOptionPane.NO_OPTION || a == JOptionPane.YES_OPTION && save();
    }

    private void quit() { if (mayDiscard()) { dispose(); System.exit(0); } }

    private void complain(String msg) { JOptionPane.showMessageDialog(this, msg, "NDL", JOptionPane.ERROR_MESSAGE); }
    private void say(String msg) { problems.addElement(msg); }

    // ---- compile and simulate ----
    private Network compile() {
        recheck.stop();
        Compiler.Result r = refresh();
        if (!r.ok()) say("Fix the errors above first");
        return r.network();
    }

    private void export(String ext) {
        Network n = compile();
        if (n == null) return;
        Path p = askSave(ext);
        if (p != null) compileTo(n, p, ext);
    }

    void compileTo(Network n, Path p, String ext) {
        try {
            if (ext.equals("jar")) Compiler.toJar(n, p);
            else Files.writeString(p, ext.equals("c") ? CCompiler.toC(n) : Compiler.toJava(n));
            say("Compiled to " + p + (ext.equals("jar") ? "   (run it with: java -jar " + p.getFileName() + ")"
                    : ext.equals("c") ? "   (build it with: cc -O2 -ffp-contract=off -o prog " + p.getFileName() + " -lm -lpthread)" : ""));
        } catch (IOException e) {
            complain("Compiling failed\n" + e.getMessage());
        }
    }

    void simulate() {
        Network n = compile();
        if (n == null) return;
        simulator.load(n);
        say("Loaded into the simulator");
    }

    /** Colours the text, checks it and lists the problems. */
    Compiler.Result refresh() {
        String src = contents();
        StyledDocument doc = text.getStyledDocument();
        doc.setCharacterAttributes(0, src.length(), style(new Color(0x1e293b), false), true);
        List<Token> toks = Lexer.scan(src);
        for (int i = 0; i < toks.size(); i++) {
            Token t = toks.get(i);
            AttributeSet a = switch (t.kind()) {
                case COMMENT -> style(new Color(0x64748b), false);
                case NUMBER, UINT -> style(new Color(0xb45309), false);
                case STRING -> style(new Color(0x15803d), false);
                case IDENT -> {
                    boolean colon = i + 1 < toks.size() && toks.get(i + 1).isSym(":");
                    if (t.is("type") || t.is("let") || t.is("const") || t.is("for") || t.is("in") || t.is("Float") || t.is("Bool") || t.is("String") || t.is("UInt") || t.is("Ref") && toks.get(i + 1).kind() == Token.Kind.IDENT || t.is("with") && toks.get(i + 1).isSym("{") || t.isWord("node") || t.isWord("func") || t.isWord("net") || t.isWord("def") || t.isTerminal()
                            || colon && (t.isWord("in") || t.isWord("out"))) yield style(new Color(0x7e22ce), true);
                    boolean header = (t.is("module") || t.is("import")) && (i == 0 || toks.get(i - 1).isSym(";") || toks.get(i - 1).kind() == Token.Kind.COMMENT)
                            || t.is("as") && i >= 2 && toks.get(i - 2).is("import");
                    if (header) yield style(new Color(0x7e22ce), true);
                    boolean netOp = i >= 3 && toks.get(i - 1).isSym("=") && toks.get(i - 3).is("net")
                            && (t.is("compare") || t.is("merge") || t.is("split"));
                    if (t.is("true") || t.is("false") || t.is("none")) yield style(new Color(0xb45309), false);
                    yield netOp || Builtins.has(t.text()) || ArrayExpander.REDUCERS.contains(t.text()) ? style(new Color(0x0284c7), false) : null;
                }
                case SYMBOL -> t.isSym("=>") || t.isSym("->") || t.isSym("\\") || t.isSym("λ") ? style(new Color(0x15803d), true) : null;
                default -> null;
            };
            if (a != null) doc.setCharacterAttributes(t.start(), t.end() - t.start(), a, true);
        }
        Compiler.Result r = Compiler.check(src, file);
        if (right.getSelectedIndex() == 1) showC(r);
        problems.clear();
        Highlighter h = text.getHighlighter();
        h.removeAllHighlights();
        for (Diag d : r.diags()) {
            problems.addElement(d);
            int end = Math.min(src.length(), Math.max(d.end(), d.start() + 1));
            try {
                h.addHighlight(Math.max(0, Math.min(d.start(), end - 1)), end, d.isError() ? red : amber);
            } catch (BadLocationException e) {
                throw new IllegalStateException(e);
            }
        }
        return r;
    }

    // ---- the C code tab ----
    private final JPanel cPanel = new JPanel(new BorderLayout());
    private String shownC = "";

    private void buildCView() {
        cCode.setEditorKit(new NoWrapKit());
        cCode.setEditable(false);
        cCode.setFont(text.getFont());
        cCode.setBackground(new Color(0xf8fafc));
        JScrollPane sc = new JScrollPane(cCode);
        sc.setRowHeaderView(new LineNumbers(cCode));
        cNote.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        cPanel.add(cNote, BorderLayout.NORTH);
        cPanel.add(sc, BorderLayout.CENTER);
    }

    /** Shows the program as C. With errors, keeps the last C that worked and says so. */
    private void showC(Compiler.Result r) {
        if (!r.ok()) {
            cNote.setText(shownC.isEmpty() ? "Fix the errors to see the C code." : "Fix the errors to update the C code. This is the last version without errors.");
            cNote.setForeground(new Color(0xb91c1c));
            return;
        }
        cNote.setText("This program as C (read only). Save it with Compile > Compile to C Source.");
        cNote.setForeground(new Color(0x475569));
        String c = CCompiler.toC(r.network());
        if (c.equals(shownC)) return;
        shownC = c;
        Point at = ((JViewport) cCode.getParent()).getViewPosition();
        cCode.setText(c);
        colourC();
        SwingUtilities.invokeLater(() -> ((JViewport) cCode.getParent()).setViewPosition(at));
    }

    private static final java.util.regex.Pattern C_TOKENS = java.util.regex.Pattern.compile(
            "(/\\*.*?\\*/)|(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*')|(^#[^\\n]*)"
            + "|\\b(static|inline|double|void|int|long|char|const|return|if|else|for|while|size_t|pthread_t|pthread_attr_t)\\b"
            + "|\\b(\\d+\\.?\\d*(?:[eE][-+]?\\d+)?|NAN|INFINITY|NDL_PI)\\b",
            java.util.regex.Pattern.DOTALL | java.util.regex.Pattern.MULTILINE);

    private void colourC() {
        StyledDocument doc = cCode.getStyledDocument();
        String src = cCode.getText();
        doc.setCharacterAttributes(0, src.length(), style(new Color(0x1e293b), false), true);
        AttributeSet[] styles = {style(new Color(0x64748b), false), style(new Color(0x15803d), false),
                style(new Color(0x0284c7), false), style(new Color(0x7e22ce), true), style(new Color(0xb45309), false)};
        var m = C_TOKENS.matcher(src);
        while (m.find())
            for (int g = 1; g <= 5; g++)
                if (m.group(g) != null) doc.setCharacterAttributes(m.start(), m.end() - m.start(), styles[g - 1], true);
    }

    private static AttributeSet style(Color c, boolean bold) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, c);
        StyleConstants.setBold(a, bold);
        return a;
    }

    private void showPosition() {
        Element root = text.getDocument().getDefaultRootElement();
        int line = root.getElementIndex(text.getCaretPosition());
        position.setText("Line " + (line + 1) + ", column " + (text.getCaretPosition() - root.getElement(line).getStartOffset() + 1));
    }

    // ---- find and replace ----
    private void buildFindBar() {
        findBar.setVisible(false);
        JButton next = new JButton("Next"), one = new JButton("Replace"), all = new JButton("All"), close = new JButton("Close");
        for (Component c : new Component[]{new JLabel("Find"), find, next, new JLabel("Replace"), replace, one, all, close}) findBar.add(c);
        next.addActionListener(e -> findNext());
        find.addActionListener(e -> findNext());
        one.addActionListener(e -> {
            if (find.getText().equals(text.getSelectedText())) text.replaceSelection(replace.getText());
            findNext();
        });
        all.addActionListener(e -> replaceAll(find.getText(), replace.getText()));
        close.addActionListener(e -> { findBar.setVisible(false); text.requestFocusInWindow(); });
    }

    private void findNext() {
        String want = find.getText(), all = contents();
        if (want.isEmpty()) return;
        int i = all.indexOf(want, text.getSelectionEnd());
        if (i < 0) i = all.indexOf(want);
        if (i < 0) { position.setText("'" + want + "' was not found"); return; }
        text.requestFocusInWindow();
        text.select(i, i + want.length());
    }

    void replaceAll(String want, String with) {
        String all = contents();
        if (want.isEmpty() || !all.contains(want)) return;
        text.selectAll();
        text.replaceSelection(all.replace(want, with));
    }

    // ---- drawing helpers ----
    private static final class LineNumbers extends JComponent {
        private final JTextPane text;

        LineNumbers(JTextPane text) {
            this.text = text;
            text.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent e) { revalidate(); repaint(); }
                public void removeUpdate(DocumentEvent e) { revalidate(); repaint(); }
                public void changedUpdate(DocumentEvent e) { repaint(); }
            });
        }

        @Override public Dimension getPreferredSize() {
            int lines = text.getDocument().getDefaultRootElement().getElementCount();
            int w = text.getFontMetrics(text.getFont()).charWidth('0') * Math.max(3, String.valueOf(lines).length());
            return new Dimension(w + 14, text.getPreferredSize().height);
        }

        @Override protected void paintComponent(Graphics g) {
            g.setColor(new Color(0xf1f5f9));
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(new Color(0x94a3b8));
            g.setFont(text.getFont());
            ((Graphics2D) g).setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            FontMetrics m = g.getFontMetrics();
            Element root = text.getDocument().getDefaultRootElement();
            Rectangle clip = g.getClipBounds();
            int from = root.getElementIndex(text.viewToModel2D(new Point(0, clip.y)));
            int to = root.getElementIndex(text.viewToModel2D(new Point(0, clip.y + clip.height)));
            try {
                for (int i = from; i <= to; i++) {
                    var r = text.modelToView2D(root.getElement(i).getStartOffset());
                    if (r == null) continue;
                    String s = String.valueOf(i + 1);
                    g.drawString(s, getWidth() - 7 - m.stringWidth(s), (int) r.getY() + m.getAscent());
                }
            } catch (BadLocationException e) {
                // The text changed while painting; the next repaint fixes it.
            }
        }
    }

    /** Keeps each line of text on one line of the screen. */
    private static final class NoWrapKit extends StyledEditorKit {
        @Override public ViewFactory getViewFactory() {
            ViewFactory base = super.getViewFactory();
            return e -> !AbstractDocument.ParagraphElementName.equals(e.getName()) ? base.create(e) : new ParagraphView(e) {
                @Override public void layout(int w, int h) { super.layout(Short.MAX_VALUE, h); }
                @Override public float getMinimumSpan(int axis) { return super.getPreferredSpan(axis); }
            };
        }
    }

    private static final class Squiggle extends DefaultHighlighter.DefaultHighlightPainter {
        private final Color color;

        Squiggle(Color c) { super(c); color = c; }

        @Override public Shape paintLayer(Graphics g, int p0, int p1, Shape bounds, JTextComponent c, View view) {
            try {
                Rectangle r = view.modelToView(p0, Position.Bias.Forward, p1, Position.Bias.Backward, bounds).getBounds();
                g.setColor(color);
                int y = r.y + r.height - 2;
                for (int x = r.x; x < r.x + Math.max(4, r.width); x += 4) {
                    g.drawLine(x, y, x + 2, y - 2);
                    g.drawLine(x + 2, y - 2, x + 4, y);
                }
                return r;
            } catch (BadLocationException e) {
                return null;
            }
        }
    }
}
