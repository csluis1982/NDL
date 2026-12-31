import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.*

plugins {
    id("com.android.application")
}

/*
 * The language, compiler and simulator are the ones of ndl.jar: the build compiles ../java/src as it is.
 * This task then makes the classes fit Android, without changing what they do:
 *  - the Swing windows are left out (the app has its own screens), and so is every method that needs them;
 *  - four library calls that older Androids lack, and the geometry of java.awt that the layout of the graph uses,
 *    go to ndl.Compat, which does the same.
 */
abstract class PrepareEngine : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classes: ConfigurableFileCollection
    @get:OutputFile
    abstract val jar: RegularFileProperty

    private val windows = setOf("Editor", "SimulatorPanel", "GraphPanel", "PlotPanel", "ScatterPanel", "Main")
    private val dropped = HashSet<String>()

    private fun desktop(name: String): Boolean = name.startsWith("java/awt/") || name.startsWith("javax/swing/")
            || name.startsWith("javax/tools/") || name == "java/lang/ProcessHandle" || name in dropped

    private fun desktop(t: Type): Boolean = when (t.sort) {
        Type.ARRAY -> desktop(t.elementType)
        Type.OBJECT -> desktop(t.internalName)
        Type.METHOD -> desktop(t.returnType) || t.argumentTypes.any { desktop(it) }
        else -> false
    }

    @TaskAction
    fun run() {
        val all = classes.asFileTree.files.filter { it.name.endsWith(".class") }.sortedBy { it.name }
            .map { f -> ClassNode().also { ClassReader(f.readBytes()).accept(it, 0) } }
        if (all.isEmpty()) throw GradleException("The NDL engine was not compiled")
        for (c in all) if (c.name.substringAfter("ndl/").substringBefore("$") in windows) dropped += c.name
        // First, so that the layout of the graph is not taken for a window.
        for (c in all) if (c.name == "ndl/GraphLayout") for (m in c.methods) for (i in m.instructions) {
            if (i is TypeInsnNode && i.desc == "java/awt/geom/Rectangle2D\$Double") i.desc = "ndl/Compat\$Box"
            if (i is MethodInsnNode && i.owner == "java/awt/geom/Rectangle2D\$Double") i.owner = "ndl/Compat\$Box"
            if (i is MethodInsnNode && i.owner == "java/awt/geom/Line2D" && i.name == "linesIntersect") i.owner = "ndl/Compat"
        }
        for (c in all) if (Regex(".*\\$\\d+").matches(c.name) && (desktop(c.superName) || c.interfaces.any { desktop(it) })) dropped += c.name
        val kept = all.filter { it.name !in dropped }
        for (c in kept) {
            if (desktop(c.superName)) c.superName = "java/lang/Object"
            c.innerClasses.removeIf { desktop(it.name) }
            c.nestMembers?.removeIf { it in dropped }
        }
        // Take out what needs the desktop, then what needed that, until nothing is left to take out.
        val gone = HashSet<String>()
        fun needs(m: MethodNode): Boolean {
            fun handle(h: Handle) = desktop(h.owner) || desktop(Type.getType(h.desc)) || h.owner + "." + h.name + h.desc in gone
            if (desktop(Type.getMethodType(m.desc))) return true
            return m.instructions.any { i ->
                when (i) {
                    is MethodInsnNode -> desktop(i.owner) || desktop(Type.getMethodType(i.desc)) || i.owner + "." + i.name + i.desc in gone
                    is FieldInsnNode -> desktop(i.owner) || desktop(Type.getType(i.desc)) || i.owner + "." + i.name in gone
                    is TypeInsnNode -> desktop(Type.getObjectType(i.desc))
                    is InvokeDynamicInsnNode -> desktop(Type.getMethodType(i.desc)) || i.bsmArgs.any { it is Handle && handle(it) || it is Type && desktop(it) }
                    is LdcInsnNode -> i.cst is Type && desktop(i.cst as Type)
                    else -> false
                }
            }
        }
        for (c in kept) c.fields.removeIf { f -> desktop(Type.getType(f.desc)).also { if (it) gone += c.name + "." + f.name } }
        do {
            val before = gone.size
            for (c in kept) c.methods.removeIf { m -> needs(m).also { if (it) gone += c.name + "." + m.name + m.desc } }
        } while (gone.size > before)

        val moved = mapOf(
            "java/nio/file/Path.of(Ljava/lang/String;[Ljava/lang/String;)Ljava/nio/file/Path;" to "path",
            "java/nio/file/Files.readString(Ljava/nio/file/Path;)Ljava/lang/String;" to "readString",
            "java/nio/file/Files.writeString(Ljava/nio/file/Path;Ljava/lang/CharSequence;[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;" to "writeString",
            "java/util/stream/Stream.toList()Ljava/util/List;" to "toList")
        ZipOutputStream(jar.get().asFile.outputStream()).use { zip ->
            for (c in kept) {
                for (m in c.methods) for (i in m.instructions) {
                    if (i is MethodInsnNode) moved[i.owner + "." + i.name + i.desc]?.let { to ->
                        if (i.opcode != Opcodes.INVOKESTATIC) i.desc = i.desc.replaceFirst("(", "(L" + i.owner + ";")
                        i.opcode = Opcodes.INVOKESTATIC
                        i.owner = "ndl/Compat"; i.name = to; i.itf = false
                    }
                    if (i is InvokeDynamicInsnNode) for (a in i.bsmArgs)
                        if (a is Handle && a.owner + "." + a.name + a.desc in moved) throw GradleException(c.name + "." + m.name + " refers to " + a)
                }
                val w = ClassWriter(0)
                c.accept(w)
                zip.putNextEntry(ZipEntry(c.name + ".class").also { it.time = 0 })
                zip.write(w.toByteArray())
                zip.closeEntry()
            }
        }
        logger.lifecycle("NDL engine: ${kept.size} classes kept, ${dropped.size} window classes left out")
    }
}

/** What Java 11's own classes look like, without their code: the compiler that makes jars needs it. Comes from the JDK. */
abstract class JavaStubs : DefaultTask() {
    @get:Input abstract val javaHome: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val wanted = Regex("[0-9A-Z]*B[0-9A-Z]*/java\\.base/(java/.*)\\.sig")
        val seen = HashSet<String>()
        ZipFile(File(javaHome.get(), "lib/ct.sym")).use { from ->
            ZipOutputStream(outputDir.get().file("javastubs.jar").asFile.outputStream()).use { to ->
                for (e in from.entries()) {
                    val name = wanted.matchEntire(e.name)?.groupValues?.get(1) ?: continue
                    if (!seen.add(name)) continue
                    to.putNextEntry(ZipEntry("$name.class").also { it.time = 0 })
                    from.getInputStream(e).use { it.copyTo(to) }
                    to.closeEntry()
                }
            }
        }
        if ("java/lang/String" !in seen) throw GradleException("No Java 11 signatures in this JDK's lib/ct.sym")
    }
}

abstract class Examples : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val from: ConfigurableFileCollection
    @get:Internal abstract val root: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val names = from.files.map { it.relativeTo(root.get().asFile).invariantSeparatorsPath }.sorted()
        for (n in names) root.get().asFile.resolve(n).copyTo(out.resolve("examples/$n"))
        out.resolve("examples/index.txt").writeText(names.joinToString("\n"))
    }
}

android {
    namespace = "ndl.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "ndl.editor"      // not ndl.android: another NDL app already has that name
        minSdk = 26          // java.nio.file, which modules use
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.resources.excludes += listOf("ant_tasks/**", "META-INF/eclipse.inf", "META-INF/services/**", "META-INF/maven/**", "plugin.*", "about*", "jdtCompilerAdapter.jar")
    testOptions.unitTests.isIncludeAndroidResources = true
    lint.checkReleaseBuilds = false
}

val java = rootProject.layout.projectDirectory.dir("../java")

val compileEngine = tasks.register<JavaCompile>("compileEngine") {
    source(java.dir("src"))
    classpath = files()
    destinationDirectory.set(layout.buildDirectory.dir("engine/classes"))
    options.release.set(17)
    options.encoding = "UTF-8"
}
val prepareEngine = tasks.register<PrepareEngine>("prepareEngine") {
    classes.from(compileEngine)
    jar.set(layout.buildDirectory.file("engine/ndl-engine.jar"))
}
val javaStubs = tasks.register<JavaStubs>("javaStubs") { javaHome.set(System.getProperty("java.home")) }
val examples = tasks.register<Examples>("examples") {
    root.set(java.dir("examples"))
    from.from(fileTree(java.dir("examples")) { include("**/*.ndl") })
}
extensions.getByType(ApplicationAndroidComponentsExtension::class.java).onVariants { v ->
    v.sources.assets?.addGeneratedSourceDirectory(javaStubs, JavaStubs::outputDir)
    v.sources.assets?.addGeneratedSourceDirectory(examples, Examples::outputDir)
}

dependencies {
    implementation(files(prepareEngine.flatMap { it.jar }))
    // Turns the Java that NDL writes into a runnable jar. Android has no javac.
    implementation("org.eclipse.jdt.core.compiler:ecj:4.6.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}

// The tests compare the app with the desktop program, built from the same sources.
tasks.withType<Test>().configureEach {
    dependsOn(compileEngine, javaStubs)
    systemProperty("ndl.stubs", javaStubs.flatMap { it.outputDir.file("javastubs.jar") }.get().asFile.path)
    systemProperty("ndl.desktop", layout.buildDirectory.dir("engine/classes").get().asFile.path)
    systemProperty("ndl.examples", java.dir("examples").asFile.path)
    systemProperty("ndl.shots", layout.buildDirectory.dir("screenshots").get().asFile.path)
    systemProperty("robolectric.graphicsMode", "NATIVE")
    maxHeapSize = "768m"
    maxParallelForks = 2
    testLogging { events("failed", "passed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
