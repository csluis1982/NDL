# NDL in Java

One program with a text editor, a compiler and a network simulator. It needs a Java 17 JDK or newer and nothing else.

New to NDL? Start with [MANUAL.md](MANUAL.md), a step-by-step guide for beginners.

    ./build.sh                  build it (./build.sh test also runs the tests)
    java -jar build/ndl.jar     open the editor

## Using the editor

| Key | What it does |
|---|---|
| F7 | Check the program |
| F9 | Compile to a jar that runs by itself |
| Shift+F9 | Compile to Java source |
| Ctrl+F9 | Compile to C source |
| F12 | Show the program as C, in a tab next to the simulator |
| Ctrl+T | The SKI terminal: type lambda terms, run them on examples/ski.ndl |
| Ctrl+L | The lambdac terminal: definitions and expressions, compiled and run by lambdac |
| F5 | Load the program into the simulator |
| F6 | Run or pause |
| Ctrl+P | Scatter plot: one output against another, with a regression curve through the points |
| F8 | Run one step |
| F11 | Show the graph in the whole window, or go back |
| Ctrl+F | Find and replace |

On the graph, use the mouse wheel to zoom, drag to move, and double-click to fit.

Mistakes are underlined as you type. Click a problem in the list to jump to it.

## Without a window

    java -jar build/ndl.jar check file.ndl
    java -jar build/ndl.jar run file.ndl --steps 100 --dt 0.001 p=3 "r=sin(t)"
    java -jar build/ndl.jar compile file.ndl out.jar
    java -jar out.jar --steps 100 p=3

A compiled jar takes plain numbers as inputs, not formulas.

The same network can also be written out as one plain C file, which needs only a C compiler:

    java -jar build/ndl.jar compile file.ndl out.c
    cc -O2 -ffp-contract=off -o out out.c -lm -lpthread
    ./out --steps 100 p=3

It prints the same table as the simulator. Numbers that pass through `exp`, `sin` and the like
can differ in the last digit, because C's maths library rounds a few results differently from Java's.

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

### Comparing, merging and splitting nets

    net Check = compare(A, B);    // same = 1 while A and B give equal outputs; diff_o = A.o - B.o
    net Both  = merge(A, B);      // A and B in one net; inputs with the same name are shared
    net Half  = split(Both, A_o); // only the named outputs, and only what they need

The results are ordinary nets. See `examples/nets.ndl` and section 8 of the manual.

### Modules

    // Gates.ndl                         // main.ndl, in the same folder
    module Gates;                        import Gates;          // or: import Gates as G;
    type Bit = Float;                    type Num = Float;
    func xor(a: Bit, b: Bit) -> ...      net M(a: Num, b: Num) -> (o: Num) { o = Gates.xor(a, b); }

A module's types, consts, nodes, funcs and nets are used as `Gates.name`. Modules may import
other modules. Mistakes in a module are shown at the import line. See `examples/modules/`.

### Whole numbers and random numbers

`UInt` is a whole number of 64 bits without a sign, C's `unsigned long long`: `17u`, `0xff`, `+ - * / %`
that wrap around, `bitand bitor bitxor bitnot shl shr`, and `uint(x)` and `num(a)` to change from and to
`Float`. `examples/modules/Random.ndl` uses it for the random number generator `Ran`:

    let rand = Random.Ran(seed: 17);              // rand.int64, rand.doub, rand.int32

### Arrays

See `examples/xor.ndl`, a neural network that learns XOR while it runs.

    const N = 3;                                  // a number known before the program runs

    node Scale(v: Num[N], k: Num) -> (w: Num[N]) { w = v * k; }

    net Demo(x: Num[N]) -> (out: Num[2]) {
        let a = [1, 2, 3];                        // an array
        let sq = [i * i for i in 0..N];           // 0, 1, 4: the end of a range is left out
        let m = [[1, 2], [3, 4]];                 // an array of arrays: m[1][0] is 3
        let s = Scale(v: x + a, k: 2);            // whole arrays go in and out
        let adders = [Add(x: a[i]) for i in 0..N];  // one node for each element
        out = [sum(s.w) + m[1][0], dot(x, sq) + sum(adders)];
    }

- **Types:** `Num[3]` is three numbers, `Num[2][3]` is two rows of three. Inputs and outputs of nodes and nets,
  and the inputs of a func, can be arrays. A func still gives one number.
- **Sizes** and the ends of ranges must be known before the program runs: numbers, `const`s, `len(a)` and maths on those.
- **Maths works element by element:** `a + b`, `a * 2`, `tanh(a)`, `p > 0 ? a : b`, and a func that takes one number.
  Two arrays must be the same size.
- **Reading:** `a[i]` with `i` known before running picks that element. With an `i` that changes while running,
  such as `a[k]` where `k` is a let, the element is chosen each step, and an index outside the array gives NaN.
  `nodes.h` is the output `h` of every node in an array.
- **Folding:** `sum(a)`, `prod(a)`, `min(a)`, `max(a)` use every element, `len(a)` is the first size and `dot(a, b)`
  multiplies element by element and adds. `sum(x[i] * w[i] for i in 0..N)` is short for `sum([... for i in 0..N])`.
- **State:** `let w = w - rate * grad;` keeps an array from step to step, like any let. A let that reads its own
  elements reads all of them from the step before, so `[i == 0 ? x : past[i - 1] for i in 0..5]` shifts the values
  along by one each step. Reads of earlier elements appear in the graph as `past[0] before` and so on. If NDL cannot work out its size,
  give it one: `let w: Num[N] = ...`.
- **Outside:** the inputs and outputs are numbered, as in `x[0]` and `out[1]`. Set them with `"x[0]=3"` on the command line.
  Each element is its own node in the graph.

### Objects and references

See `examples/bst_objects.ndl`, a binary search tree.

    type Tree = { key: Num, left: Ref Tree, right: Ref Tree };

    let leaf = Tree { key: 3, left: none, right: none };   // every field gets a value
    let more = leaf with { key: 4 };                       // a copy with another key
    let nodes = [leaf, Tree { key: 8, left: 0, right: none }];
    let r = nodes[1].left;                                 // a reference: which object of the array
    let k = r == none ? 0 : nodes[r].key;                  // read it from the array

- **Objects** go in and out of nodes, nets, funcs and lambdas. Fields can be arrays and other objects.
  Outside, each field has its own name, as in `v.x`.
- **References** are positions in an array of objects. They never mix with numbers: `num(r)` gives the
  position (-1 for `none`) and `ref(n)` makes a reference from a number.
- **Fixed room:** there is no "new"; the size of the array is the most objects there can be.
- Both are gone once the program is compiled: wires still carry one value each.

Files in the old syntax (`Node A { in: ... }`) still open and run. One file cannot mix both.
