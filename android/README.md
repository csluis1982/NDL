# NDL for Android

The editor, compiler and simulator of `ndl.jar` as an Android app, for Android 8.0 and newer.

    ./gradlew assembleDebug        the app: app/build/outputs/apk/debug/app-debug.apk
    ./gradlew testDebugUnitTest    the tests; pictures of the screens go to app/build/screenshots

It needs JDK 17 and the Android SDK (platform 36). Say where the SDK is in `local.properties`: `sdk.dir=/home/you/Android/Sdk`.

## How it relates to ndl.jar

The build compiles `../java/src` as it is, so the language is always the same as in the desktop program.
Nothing there is changed or copied. `app/build.gradle.kts` then leaves the Swing windows out of the compiled
classes and sends to `Compat.java` four library calls that older Androids lack and the geometry of `java.awt` that the
layout of the graph uses. The screens in
`app/src/main/java/ndl` do what the Swing ones do. A change to the look of the desktop editor (`Editor`,
`GraphPanel`, `ScatterPanel`, `SkiTerminal`...) has to be made here too.

The tests run every program in `../java/examples` on both engines and compare messages, Java, C, values and jars.

## What is different on Android

- **Files** live in the app's own folder, with the examples. *File > Open from this device* copies a program in;
  *Save a copy to this device* and the *Compile to...* items write one out. Hold a file in the Open list to delete it.
  Modules must be in the same folder as the program that imports them, as on a computer.
- **Runnable jars** are made by the Eclipse compiler, since Android has no `javac`. They run on a computer, with Java 11 or newer.
- **The lambdac terminal** opens, but cannot run anything: lambdac and the C compiler it needs do not exist on Android.
- **The scatter plot** takes the place of the graph instead of opening a window. Touch a point to read its numbers.
- **Graph:** pinch to zoom, drag to move, double tap to fit. The keys of the desktop work with a real keyboard.
- The simulation pauses when you leave the app. Text you have not saved is kept.
