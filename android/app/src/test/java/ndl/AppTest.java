package ndl;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/** Drives the real screens. Pictures of them go to build/screenshots. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w411dp-h891dp-xhdpi")
public class AppTest {
    private ActivityController<MainActivity> c;
    private MainActivity a;

    @Before public void start() {
        c = Robolectric.buildActivity(MainActivity.class).setup();
        a = c.get();
        checked();
    }

    @After public void stop() { if (c != null) c.pause().stop().destroy(); }

    private static void until(String what, BooleanSupplier done) {
        long end = System.currentTimeMillis() + 30_000;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > end) fail("waited too long for " + what);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20));
            try { Thread.sleep(5); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private Compiler.Result checked() {
        Compiler.Result[] r = {null};
        a.check(x -> r[0] = x);
        until("a check", () -> r[0] != null);
        return r[0];
    }

    private void example(String name) {
        File f = new File(a.files.root, "examples/" + name);
        assertTrue(f + " is missing", f.exists());
        a.open(f.toPath());
        try { assertEquals(name, Compat.readString(f.toPath()), a.contents()); } catch (java.io.IOException e) { throw new AssertionError(e); }
        assertTrue(name + " " + a.problems, checked().ok());
    }

    private void load() {
        a.simulate();
        until("loading", () -> a.simulator.play.isEnabled() && a.tab() == 1);
    }

    private void step() {
        assertTrue(a.simulator.step.isEnabled());
        a.simulator.step.performClick();
        until("a step", () -> a.simulator.step.isEnabled());
    }

    private void shot(String name) throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        View v = a.getWindow().getDecorView();
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        File f = new File(System.getProperty("ndl.shots"), name + ".png");
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
    }

    @Test public void editsUndoesAndMarksMistakes() throws Exception {
        String first = a.contents();
        assertTrue(first.startsWith("type Num = Float;"));
        a.text.setSelection(first.indexOf("sum;"));
        a.text.insert("oops");
        assertFalse(checked().ok());
        assertTrue(a.problems.toString(), a.problems.toString().contains("oopssum"));
        shot("editor-mistake");
        a.text.undo();
        assertEquals(first, a.contents());
        a.text.redo();
        assertTrue(a.contents().contains("oopssum"));
        a.text.undo();
        a.replaceAll("Example", "Other");
        assertTrue(a.contents().contains("net Other("));
        a.text.undo();
        assertEquals(first, a.contents());
        assertTrue(checked().ok());
    }

    @Test public void simulates() throws Exception {
        load();
        a.simulator.inputField(0).setText("3");
        a.simulator.inputField(1).setText("sin(t) + 2");
        step();
        assertTrue(a.simulator.status.getText().toString(), a.simulator.status.getText().toString().startsWith("Step 1"));
        assertEquals("OUT out = 5", a.simulator.signal(0));
        a.simulator.speed.setText("500");
        a.simulator.play.performClick();
        until("many steps", () -> a.simulator.status.getText().toString().matches("Step \\d{4,}.*"));
        shot("simulator");
        a.simulator.play.performClick();
        assertFalse(a.simulator.running());
        a.simulator.inputField(0).setText("1 +");
        a.simulator.step.performClick();
        assertFalse(a.simulator.status.getText().toString(), a.simulator.status.getText().toString().startsWith("Step"));
        a.simulator.setFull(true);
        shot("full-graph");
        a.onBackPressed();
        assertFalse(a.simulator.isFull());
    }

    @Test public void examplesLoadAndStep() throws Exception {
        for (String n : new String[]{"xor", "traffic", "economic", "sort8", "circuit", "lambdas", "modules/main", "modules/dice"}) {
            example(n + ".ndl");
            load();
            step();
            if (n.equals("xor") || n.equals("traffic") || n.equals("sort8")) shot("graph-" + n);
            a.select(0);
        }
    }

    /** No boxes of the graph touch, and all are on the screen. */
    @Test public void graphHasAPlaceForEveryBox() throws Exception {
        for (String n : new String[]{"LCR", "ex", "traffic", "sort8", "xor", "bst", "lambda", "ideologies"}) {
            example(n + ".ndl");
            load();
            for (boolean full : new boolean[]{false, true}) {
                a.simulator.setFull(full);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                GraphView g = a.simulator.graph;
                java.util.List<android.graphics.RectF> boxes = g.boxes();
                assertTrue(n, boxes.size() > 1);
                for (int i = 0; i < boxes.size(); i++) {
                    android.graphics.RectF b = boxes.get(i);
                    assertTrue(n + " " + b, b.left >= -1 && b.top >= -1 && b.right <= g.getWidth() + 1 && b.bottom <= g.getHeight() + 1);
                    for (int j = 0; j < i; j++) assertFalse(n + " boxes touch", android.graphics.RectF.intersects(b, boxes.get(j)));
                }
                if (n.equals("ideologies")) shot("graph-ideologies" + (full ? "-full" : ""));
            }
            a.simulator.setFull(false);
            a.select(0);
        }
    }

    @Test public void scatterPlot() throws Exception {
        example("modules/scatter.ndl");
        load();
        ScatterView s = a.simulator.scatter;
        a.simulator.points.performClick();
        assertEquals(View.GONE, a.simulator.graph.getVisibility());
        assertEquals("No points yet: tap Run", s.result.getText().toString());
        assertEquals("x y Line", s.xs.now + " " + s.ys.now + " " + s.curves.now);
        a.simulator.speed.setText("200");
        step();
        a.simulator.play.performClick();
        until("many points", () -> a.simulator.status.getText().toString().matches("Step \\d{4,}.*") && s.result.getText().toString().contains("R² ="));
        a.simulator.play.performClick();
        s.refresh();
        String line = s.result.getText().toString();
        assertTrue(line, line.matches("y = (1\\.9|2|2\\.0)\\d* x \\+ (2\\.[6-9]|3)\\S*     R² = 0\\.9.*points"));
        shot("scatter");
        s.ys.setSelection(s.ys.getCount() - 2);
        until("another output", () -> "bell".equals(s.ys.now));
        s.curves.setSelection(7);
        until("another curve", () -> s.curves.now == Fit.Kind.BELL);
        assertTrue(s.result.getText().toString(), s.result.getText().toString().contains("exp(-(x - m)²"));
        shot("scatter-bell");
        s.curves.setSelection(s.curves.getCount() - 1);
        until("an output as the curve", () -> s.result.getText().toString().startsWith("curve: density"));
        a.simulator.setFull(true);
        shot("scatter-full");
        a.simulator.setFull(false);
        a.simulator.points.performClick();
        assertEquals(View.VISIBLE, a.simulator.graph.getVisibility());
    }

    /** Where people write 0,5 the app must still write 0.5, which NDL can read. */
    @Test public void decimalPointInEveryLanguage() throws Exception {
        java.util.Locale was = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(new java.util.Locale("pt", "BR"));
            a.setContents("net N(p: Float = 0.5) -> (o: Float) { o = p; }", null);
            load();
            step();
            assertEquals("OUT o = 0.5000", a.simulator.signal(0));
        } finally {
            java.util.Locale.setDefault(was);
        }
    }

    @Test public void showsC() throws Exception {
        example("traffic.ndl");
        shot("editor");
        a.select(2);
        until("the C code", () -> !a.shownC().isEmpty());
        assertTrue(a.shownC().contains("int main("));
        shot("c-code");
    }

    @Test public void skiTerminal() throws Exception {
        a.select(3);
        ski("K g y");
        assertTrue(last(a.ski), last(a.ski).contains("open examples/ski.ndl"));
        example("ski.ndl");
        a.select(3);
        ski("two = \\f x. f (f x)");
        assertTrue(last(a.ski), last(a.ski).startsWith("  two defined ("));
        ski("two g y");
        assertTrue(last(a.ski), last(a.ski).matches("\\s+\\d+  answer   g \\(g y\\)"));
        ski("(x");
        assertEquals("  mistake: a ( is missing its )", last(a.ski));
        a.ski.recall(2);
        assertEquals("two g y", a.ski.input.getText().toString());
        shot("ski");
    }

    private void ski(String s) { a.ski.input.setText(s); a.ski.enter(); until("the ski machine", () -> !a.ski.busy()); }
    private static String last(TerminalView t) { return t.lines.get(t.lines.size() - 1); }

    @Test public void lambdacTerminal() throws Exception {
        a.select(4);
        a.lambdac.input.setText("sq x =");
        a.lambdac.input.setSelection(6);
        a.lambdac.input.getText().insert(6, "\n");           // the Enter of a touch keyboard
        assertEquals("sq x =\n  ", a.lambdac.input.getText().toString());
        a.lambdac.input.setText(":target nasm");
        a.lambdac.input.setSelection(12);
        a.lambdac.input.getText().insert(12, "\n");
        assertEquals("", a.lambdac.input.getText().toString());
        until("the session", () -> last(a.lambdac).contains("NASM"));
        a.lambdac.input.setText("1 + 2");
        a.lambdac.enter();
        until("the answer", () -> last(a.lambdac).contains("lambdac was not found"));
        shot("lambdac");
    }

    @Test public void keepsUnsavedWork() throws Exception {
        example("traffic.ndl");
        a.text.setSelection(0);
        a.text.insert("// mine\n");
        c.pause().stop().destroy();
        c = Robolectric.buildActivity(MainActivity.class).setup();
        a = c.get();
        assertTrue(a.contents().startsWith("// mine\n"));
        assertEquals("* examples/traffic.ndl", a.titleText());
        assertTrue(checked().ok());
        a.save();
        assertEquals("examples/traffic.ndl", a.titleText());
        c.pause().stop().destroy();
        c = Robolectric.buildActivity(MainActivity.class).setup();
        a = c.get();
        assertEquals("examples/traffic.ndl", a.titleText());
        assertTrue(Compat.readString(new File(a.files.root, "examples/traffic.ndl").toPath()).startsWith("// mine\n"));
    }

    @Test public void opensAndExportsThroughAndroid() throws Exception {
        Uri in = Uri.parse("content://test/hello.ndl");
        String src = "import Adder;\nnet N(p: Float) -> (o: Float) { o = p + 1; }\n";
        Shadows.shadowOf(a.getContentResolver()).registerInputStream(in, new ByteArrayInputStream(src.getBytes()));
        a.onActivityResult(1, -1, new Intent().setData(in));
        until("the file", () -> a.contents().equals(src));
        assertFalse(checked().ok());
        Files.copy(new File(a.files.root, "examples/modules/Adder.ndl").toPath(), new File(a.files.root, "Adder.ndl").toPath());
        Files.copy(new File(a.files.root, "examples/modules/Gates.ndl").toPath(), new File(a.files.root, "Gates.ndl").toPath());
        assertTrue(a.problems.toString(), checked().ok());

        for (String kind : new String[]{"jar", "java", "c"}) {
            a.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F9, 0,
                    kind.equals("java") ? KeyEvent.META_SHIFT_ON : kind.equals("c") ? KeyEvent.META_CTRL_ON : 0));
            Intent[] ask = {null};
            until("the question where", () -> (ask[0] = Shadows.shadowOf(a).getNextStartedActivity()) != null);
            assertEquals("hello." + kind, ask[0].getStringExtra(Intent.EXTRA_TITLE));
            Uri to = Uri.parse("content://test/out." + kind);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Shadows.shadowOf(a.getContentResolver()).registerOutputStream(to, out);
            a.onActivityResult(2, -1, new Intent().setData(to));
            until("the export", () -> a.problems.toString().contains("Compiled to"));
            byte[] b = out.toByteArray();
            if (kind.equals("jar")) assertTrue(b.length > 1000 && b[0] == 'P' && b[1] == 'K');
            else assertTrue(new String(b).contains(kind.equals("c") ? "int main(" : "class NdlProgram"));
        }
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") public void wideScreen() throws Exception {
        example("xor.ndl");
        load();
        a.simulator.speed.setText("50");
        a.simulator.play.performClick();
        until("steps", () -> a.simulator.status.getText().toString().matches("Step \\d{3,}.*"));
        shot("tablet");
    }

    @Test @Config(sdk = 26) public void oldestAndroid() throws Exception { simulates(); }
}
