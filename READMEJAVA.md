# NDL in Java

One program with a text editor, a compiler and a network simulator. It needs a Java 17 JDK or newer and nothing else.

    ./build.sh                  build it (./build.sh test also runs the tests)
    java -jar build/ndl.jar     open the editor

## Using the editor

| Key      | What it does                                   |
| -------- | ---------------------------------------------- |
| F7       | Check the program                              |
| F9       | Compile to a jar that runs by itself           |
| Shift+F9 | Compile to Java source                         |
| F5       | Load the program into the simulator            |
| F6       | Run or pause                                   |
| F8       | Run one step                                   |
| F11      | Show the graph in the whole window, or go back |
| Ctrl+F   | Find and replace                               |

On the graph, use the mouse wheel to zoom, drag to move, and double-click to fit.

Mistakes are underlined as you type. Click a problem in the list to jump to it.

## Without a window

    java -jar build/ndl.jar check file.ndl
    java -jar build/ndl.jar run file.ndl --steps 100 --dt 0.001 p=3 "r=sin(t)"
    java -jar build/ndl.jar compile file.ndl out.jar
    java -jar out.jar --steps 100 p=3

A compiled jar takes plain numbers as inputs, not formulas.

## The language

See `examples/`. The smallest program:

    type Num = Float;
    
    node Add(x: Num, y: Num = 10) -> (h: Num) { h = x + y; }
    
    net Example(p: Num) -> (out: Num) {
        let sum = Add(x: p, y: 2);
        out = sum;
    }

- **type** gives `Float` another name. `Float` is the only basic type.
- **node** is a kind of part. Each use makes a new copy, so one node can be used many times.
- **func** looks like a node with one output. Formulas call it by position, as in `f(1, 2)`, and it may call itself.
- **net** joins the parts. A file may have several; the last one is the one that runs.
- **Nested nets:** use a net like a node: `let s = Sort4(a: 1, b: 2, c: 3, d: 4);` then `s.o1`.
  Each use is a separate copy with its own memory. A net cannot contain itself.
- **Short names:** `net A Sort4(...)` can be called `A` or `Sort4`.
- **A net as an input:** `net Merge(a: net A, b: net A)` takes two whole nets, and reads `a.o1` and so on.
  In the net that runs, you set the inputs of such a net yourself, as `a.x`. See `examples/sort8.ndl`.
- **Inputs of a node** are always named: `Add(x: p, y: 2)`. An input with a default may be left out.
- **Outputs:** one output is used by itself. With several, write `name.output`.
- **Maths and nested nodes** work inside the net: `out = sum * 2 + Add(x: p);`
- **Loops:** a line that uses its own name or a later one reads the value from the step before (0 at first).
  Such wires are drawn dashed. You get a warning if there is no real loop.
- **Time:** net inputs called `t` and `dt` come from the simulator's clock.
- **Other net inputs** are set by you and start at 1, or at their default.
- **Maths:** `+ - * / % ^`, comparisons, `&& || !`, `test ? a : b`, `PI`, and
  sin cos tan asin acos atan tanh exp log sqrt abs floor ceil round sign min max pow.

Files in the old syntax (`Node A { in: ... }`) still open and run. One file cannot mix both.
