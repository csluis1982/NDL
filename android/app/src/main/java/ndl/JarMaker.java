package ndl;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/** Does what Compiler.toJar does, from the same Java source, with a Java compiler that works on Android. */
final class JarMaker {
    /** stubs describes Java's own classes; dir is an empty folder to work in, which is emptied again. */
    static void toJar(Network net, File stubs, File dir, OutputStream to) throws IOException {
        Files.createDirectories(dir.toPath());
        clear(dir);
        try {
            File src = new File(dir, Compiler.CLASS + ".java");
            Compat.writeString(src.toPath(), Compiler.toJava(net));
            StringWriter log = new StringWriter();
            PrintWriter w = new PrintWriter(log);
            boolean ok = new org.eclipse.jdt.internal.compiler.batch.Main(w, w, false, null, null).compile(new String[]{
                    "-1.8", "-proc:none", "-nowarn", "-encoding", "UTF-8", "-bootclasspath", stubs.getPath(),
                    "-classpath", dir.getPath(), "-d", dir.getPath(), src.getPath()});
            w.flush();
            if (!ok) throw new IOException("The Java compiler failed:\n" + log);
            Manifest m = new Manifest();
            m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            m.getMainAttributes().put(Attributes.Name.MAIN_CLASS, Compiler.CLASS);
            try (JarOutputStream out = new JarOutputStream(to, m)) {
                File[] made = dir.listFiles();
                Arrays.sort(made);
                for (File f : made) {
                    out.putNextEntry(new JarEntry(f.getName()));
                    Files.copy(f.toPath(), out);
                    out.closeEntry();
                }
            }
        } finally {
            clear(dir);
        }
    }

    private static void clear(File dir) {
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
    }

    private JarMaker() {}
}
