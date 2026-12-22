package ndl;

import android.content.Context;
import android.content.res.AssetManager;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The app's own folder of programs. Modules are real files next to each other, so import works as on a computer. */
final class Workspace {
    final File root;
    private final Context c;

    Workspace(Context c) {
        this.c = c;
        root = new File(c.getFilesDir(), "programs");
        root.mkdirs();
        // The lambdac terminal looks for ~ here.
        System.setProperty("user.home", root.getPath());
    }

    /** Puts the examples of NDL in the folder. Ones that are there already may have been changed, so they stay. */
    void addExamples() throws IOException {
        AssetManager am = c.getAssets();
        List<String> names = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(am.open("examples/index.txt"), StandardCharsets.UTF_8))) {
            for (String n; (n = r.readLine()) != null; ) if (!n.isEmpty()) names.add("examples/" + n);
        }
        for (String n : names) {
            File to = new File(root, n);
            if (to.exists()) continue;
            to.getParentFile().mkdirs();
            try (InputStream i = am.open(n)) { Files.copy(i, to.toPath()); }
        }
    }

    /** What describes Java's own classes to the compiler that makes jars, unpacked once for each version of the app. */
    File stubs() throws IOException {
        File f = new File(c.getCodeCacheDir(), "javastubs.jar");
        if (!f.exists()) {
            File part = new File(f.getPath() + ".part");
            try (InputStream i = c.getAssets().open("javastubs.jar")) { Files.copy(i, part.toPath(), StandardCopyOption.REPLACE_EXISTING); }
            if (!part.renameTo(f)) throw new IOException("cannot unpack " + f.getName());
        }
        return f;
    }

    /** Folders first, then programs, by name. */
    static File[] list(File dir) {
        File[] fs = dir.listFiles(f -> f.isDirectory() || f.getName().endsWith(".ndl") || f.getName().endsWith(".lmb"));
        if (fs == null) return new File[0];
        Arrays.sort(fs, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
        return fs;
    }

    /** "examples/ski.ndl" */
    String shortName(Path p) { return p.startsWith(root.toPath()) ? root.toPath().relativize(p).toString() : p.toString(); }

    /** Writes the whole file or, when something goes wrong, leaves the old one alone. */
    static void write(Path p, String s) throws IOException {
        Path part = p.resolveSibling(p.getFileName() + ".part");
        Files.write(part, s.getBytes(StandardCharsets.UTF_8));
        Files.move(part, p, StandardCopyOption.REPLACE_EXISTING);
    }
}
