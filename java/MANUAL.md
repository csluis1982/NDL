# NDL: a beginner's manual

NDL (Network Description Language) describes a **network**: boxes that do a small
calculation, joined by wires that carry numbers from one box to the next. You write the
network as text, NDL draws it as a graph, and then runs it **step by step**, like a clock
ticking. In every step each box takes the numbers on its input wires and works out new
numbers for its output wires.

That makes NDL good at things that change over time:

- electric circuits (`examples/LCR.ndl`)
- a ball falling, a tank filling, money growing in a bank
- sorting networks (`examples/sort8.ndl`)
- small economic models (`examples/economic.ndl`)
- neural networks that learn while they run (`examples/xor.ndl`)

You need no programming experience. If you can write `y = 2 * x + 1`, you can write NDL.

**Contents**

1. [Starting NDL](#1-starting-ndl)
2. [Your first program](#2-your-first-program)
3. [Numbers and maths](#3-numbers-and-maths), true or false (`Bool`), text (`String`), big whole numbers (`UInt`) and random numbers
4. [Nodes: the boxes](#4-nodes-the-boxes)
5. [Nets: joining the boxes](#5-nets-joining-the-boxes)
6. [Time and loops](#6-time-and-loops)
7. [Funcs: reusable formulas](#7-funcs-reusable-formulas), and lambdas: abstract functions
8. [Nets inside nets](#8-nets-inside-nets), comparing them, and projects of several files (modules)
9. [Arrays: many numbers at once](#9-arrays-many-numbers-at-once), objects and references
10. [The simulator window](#10-the-simulator-window)
11. [The command line, runnable jars and C](#11-the-command-line-runnable-jars-and-c)
12. [Larger examples](#12-larger-examples)
13. [Error messages](#13-error-messages)
14. [Cheat sheet](#14-cheat-sheet)

---

## 1. Starting NDL

NDL needs Java 17 or newer (a JDK, which includes `javac`). In the `java` folder:

```bash
./build.sh
```

```bash
java -jar build/ndl.jar
```

The first command builds NDL and the second opens the editor. To open a file straight away, add its name:

```bash
java -jar build/ndl.jar examples/xor.ndl
```

The window has the **text** on the left and the **simulator** on the right. The keys you will use most:

| Key      | What it does                        |
| -------- | ----------------------------------- |
| F7       | Check the program for mistakes      |
| F5       | Load the program into the simulator |
| F6       | Run or pause                        |
| F8       | Run one step                        |
| Shift+F5 | Go back to the start                |
| F11      | Show the graph in the whole window  |

Mistakes are underlined while you type. The list of problems below the text is clickable:
a click jumps to the line.

## 2. Your first program

Type this into the editor (or use File → New first):

```ndl
// My first network: it adds two numbers.
type Num = Float;

node Add(x: Num, y: Num) -> (sum: Num) {
    sum = x + y;
}

net First(a: Num, b: Num) -> (result: Num) {
    let adder = Add(x: a, y: b);
    result = adder;
}
```

Press **F5**, then **F8**. The graph shows one box, `adder: Add`, with two wires going in and
one coming out. In the table of inputs, change `a` to `3` and `b` to `4`, press F8 again,
and `result` becomes `7`.

Line by line:

- `// ...` is a **comment**. NDL ignores everything from `//` to the end of the line.
  Longer comments go between `/*` and `*/`.
- `type Num = Float;` gives the name `Num` to `Float`, NDL's usual kind of value: a number
  such as `3`, `-0.5` or `6.02e23`. You could write `Float` everywhere instead, but `Num` is shorter.
- `node Add(x: Num, y: Num) -> (sum: Num) { ... }` describes a **kind of box**. It has two
  inputs, `x` and `y`, and one output, `sum`. Inside the braces, each output gets a formula.
- `net First(a: Num, b: Num) -> (result: Num) { ... }` is the **network** itself. Its inputs
  `a` and `b` are numbers that you set from outside. Its output `result` is what gets shown and plotted.
- `let adder = Add(x: a, y: b);` makes one box of kind `Add` and calls it `adder`. The
  wire from `a` goes into its input `x`, and the wire from `b` into `y`.
- `result = adder;` sends the box's output to the net's output.

Every line inside braces ends with a **semicolon** `;`.

> **Tip.** A file can describe several nets. The **last** one in the file is the one that runs.

## 3. Numbers and maths

Formulas look like school maths:

| You write                          | Meaning                   |
| ---------------------------------- | ------------------------- |
| `a + b`, `a - b`, `a * b`, `a / b` | the usual four            |
| `a % b`                            | remainder: `7 % 3` is `1` |
| `a ^ b`                            | power: `2 ^ 10` is `1024` |
| `-a`                               | minus                     |
| `(a + b) * c`                      | brackets come first       |

`^` comes first, then `*` `/` `%`, then `+` `-`. So `1 + 2 * 3 ^ 2` is `19`. Be careful:
`-2 ^ 2` is `-4`, because the power comes before the minus. Write `(-2) ^ 2` for `4`.

**True and false.** A comparison gives `true` or `false` (inside, these are `1` and `0`):

| You write                            | Meaning                                           |
| ------------------------------------ | ------------------------------------------------- |
| `a == b`, `a != b`                   | equal, not equal                                  |
| `a < b`, `a <= b`, `a > b`, `a >= b` | smaller, bigger                                   |
| `a && b`, `a \|\| b`, `!a`           | and, or, not (any number except 0 counts as true) |
| `test ? yes : no`                    | if `test` is true then `yes`, otherwise `no`      |

For example, `x > 0 ? x : -x` is the size of `x` without its sign.

**Built-in functions:**

| Function                        | Meaning                           |
| ------------------------------- | --------------------------------- |
| `sin cos tan`                   | angles in radians                 |
| `asin acos atan`                | the reverse of those              |
| `exp log`                       | e to the power, natural logarithm |
| `sqrt abs`                      | square root, size without sign    |
| `tanh`                          | an S-shaped curve from -1 to 1    |
| `floor ceil round`              | round down, up, to nearest        |
| `sign`                          | -1, 0 or 1                        |
| `min(a, b) max(a, b) pow(a, b)` | smaller, bigger, `a ^ b`          |
| `PI`                            | 3.14159...                        |

Something like `0 / 0` doesn't stop the program. It gives **NaN** ("not a number"),
and the simulator's status line warns you about it.

### Three types: Float, Bool and String

Every value has a type. Until now all of them were `Float` (written `Num` after
`type Num = Float;`). There are two more here,
and a fourth, `UInt`, in the next part:

| Type     | Values                        | Shown as        |
| -------- | ----------------------------- | --------------- |
| `Float`  | numbers: `3`, `-0.5`, `1e6`   | `3.0`, `-0.5`   |
| `Bool`   | `true`, `false`               | `true`, `false` |
| `String` | text: `"hello"`, `""`         | `hello`         |

```ndl
type Num = Float;

net Hello(name: String = "world", loud: Bool = false) -> (greeting: String, size: Num, long: Bool) {
    let g = "Hello, " + name + (loud ? "!" : ".");
    greeting = g;              // Hello, world.
    size = len(g);             // 13
    long = len(g) > 10;        // true
}
```

**Bool mixes with numbers.** `true` counts as `1` and `false` as `0` in maths, so
`count + (x > 0)` adds one when `x` is positive. A number used as a test is true unless it is `0`.

**String never mixes.** `"n = " + 3` is a mistake: turn the number into text first,
`"n = " + str(3)`. What works on Strings:

| You write              | Gives                                                                                        |
| ---------------------- | -------------------------------------------------------------------------------------------- |
| `"ab" + "cd"`          | `"abcd"`: joins them                                                                         |
| `s == t`, `s != t`     | the same text, or not                                                                        |
| `s < t` and the others | dictionary order: `"apple" < "banana"`                                                       |
| `len(s)`               | how many characters                                                                          |
| `sub(s, i, n)`         | `n` characters from place `i` (the first is 0): `sub("hello", 1, 3)` is `"ell"`              |
| `find(s, t)`           | where `t` first is in `s` (from 0), or `-1`                                                  |
| `str(x)`               | text of a number or Bool: `str(2.5)` is `"2.5"`, `str(3)` is `"3"`, `str(true)` is `"true"` |
| `num(s)`               | the number in a text: `num("12.5")` is `12.5`, `num("hi")` is NaN                            |
| `"a\tb"`, `"say \"hi\""` | inside quotes: `\t` a tab, `\n` a new line, `\"` a quote, `\\` a backslash              |

- A String can be an input, an output, a `let`, a `const NAME = "pump";`, the input or result of a func, and
  an array (`["red", "green"]`). A let that reads itself keeps text from step to step: `let log = log + "*";`.
- On the command line, a String input takes the text as it is: `"name=Ada Lovelace"`. A Bool input takes
  `true` or `false`. In the simulator, type them in the inputs table the same way.
- In the printed table, tabs and line breaks inside a String are written `\t` and `\n`, so the columns stay in place.
- Text isn't plotted. Bools are plotted as 1 and 0.
- The C output works with UTF-8, so `len("é")` is `1` there too.

`examples/traffic.ndl` is a traffic light that uses all three types.

| Message                                                  | What to do                                 |
| -------------------------------------------------------- | ------------------------------------------ |
| `a String and a number cannot be added; ... str(...)`    | `"n = " + str(n)`                          |
| `output 'o' is a number but gets a String; ... num(...)` | the types of the two sides differ          |
| `a String can only be compared with a String ...`        | compare text with text                     |
| `a String is not true or false; compare it, ...`         | write `s != ""` instead of `s` as a test   |
| `the two sides of ? : must both be Strings, or neither`  | give both sides the same type              |
| `this string is never closed with " on its line`         | a closing `"` is missing                   |

### Big whole numbers: UInt

A `Float` keeps about 16 digits. A **`UInt`** is a whole number of 64 bits without a sign, from
`0` to `18446744073709551615`, and every digit is exact. It is the `unsigned long long` of C.

```ndl
net Whole(a: UInt = 17) -> (big: UInt, low: UInt, half: Float) {
    let n: UInt = n + 1;                    // counts the steps
    let x = a * 2862933555777941757u + n;   // the u at the end makes a number a UInt
    big  = x;
    low  = bitand(x, 0xffffffff);           // 0x... is always a UInt
    half = num(a) / 2;                      // 8.5
}
```

| You write                                    | Gives                                                             |
| -------------------------------------------- | ----------------------------------------------------------------- |
| `17u`, `0xff`                                | a UInt                                                            |
| `a + b`, `a - b`, `a * b`                    | exact, and past the end it starts again at 0, as in C             |
| `a / b`, `a % b`                             | whole division and its remainder; both are `0` when `b` is `0`    |
| `a == b`, `a < b` and the others             | a Bool                                                            |
| `bitand(a, b)`, `bitor(a, b)`, `bitxor(a, b)`, `bitnot(a)` | works on the bits: C's `a & b`, `a \| b`, `a ^ b`, `~a` |
| `shl(a, n)`, `shr(a, n)`                     | the bits moved `n` places: C's `a << n`, `a >> n`; 64 or more gives `0` |
| `uint(x)`                                    | a Float without its fraction; below 0 gives `0`                   |
| `num(a)`, `str(a)`                           | the nearest Float, and the digits as text                         |

- **A UInt never mixes with a Float.** Say which you want: `num(a) * 0.5` or `a * uint(x)`. Only a plain
  whole number is read as a UInt by itself, as in `a + 1`.
  In an array, say it: `[a, b, 7u]`, or `let w: UInt[3] = [a, b, 7];`.
- `^` is still the power of two Floats. The exclusive or is `bitxor`.
- As an input, a UInt takes a whole number only, such as `a=17` or `a=0xff`, not a formula.

| Message                                                   | What to do                                     |
| --------------------------------------------------------- | ---------------------------------------------- |
| `'+' cannot mix a UInt and a number; ...`                 | `num(a) + x` or `a + uint(x)`                  |
| `output 'o' is a number but gets a UInt; ... num(...)`    | the types of the two sides differ              |
| `'sin' takes Floats, not a UInt; ...`                     | `sin(num(a))`                                  |
| `'^' is the power of two Floats; ...`                     | `bitxor(a, b)`, or `num(a) ^ 2` for the power  |
| `number is too large`                                     | the biggest UInt is `18446744073709551615u`    |

### Random numbers

`examples/modules/Random.ndl` is a random number generator of high quality, the generator `Ran` of
the book _Numerical Recipes_. Copy it next to your file and import it (section 8 explains modules):

```ndl
import Random;

net Die(seed: UInt = 17) -> (big: UInt, x: Float, die: Float) {
    let rand = Random.Ran(seed: seed);
    big = rand.int64;                  // 0 to 18446744073709551615
    x   = rand.doub;                   // 0 to 1
    die = num(rand.int64 % 6) + 1;     // 1 to 6
}
```

- Each `Ran` draws **one** new number per step. `int64`, `doub` and `int32` are three ways to read that
  same number. For two independent numbers in a step, use two Rans with different seeds.
- The same seed always gives the same numbers, and they are the ones the C++ program gives.
- It is made for simulations, not for passwords or keys.

## 4. Nodes: the boxes

A node describes a kind of box. Each use of it makes a new, separate box.

```ndl
type Num = Float;

// A rectangle: two inputs, two outputs.
node Rectangle(width: Num, height: Num = 1) -> (area: Num, border: Num) {
    area   = width * height;
    border = 2 * (width + height);
}

net Garden(w: Num = 4) -> (grass: Num, fence: Num) {
    let lawn = Rectangle(width: w, height: 3);
    let path = Rectangle(width: w);           // height is 1, its default
    grass = lawn.area - path.area;
    fence = lawn.border;
}
```

- **Inputs always have names** when you use a node: `Rectangle(width: w, height: 3)`.
  The order doesn't matter.
- **Defaults.** `height: Num = 1` means you may leave `height` out. A default must be a plain number.
- **Several outputs.** With more than one output, pick one with a dot: `lawn.area`.
  With exactly one output, the name of the box is enough, as in `result = adder;` in section 2.
- A node's formulas can only use its own inputs, numbers, and funcs (section 7).
  They cannot use other nodes. Joining boxes is the net's job.

## 5. Nets: joining the boxes

A net has inputs, outputs, and lines inside braces. Each line is one of two things:

- `let name = formula;` gives a name to a box or a value, and puts it in the graph.
- `output = formula;` sets an output. Every output must be set exactly once.

The formula on the right can be anything: a node, maths, or a mix of both:

```ndl
type Num = Float;

node Add(x: Num, y: Num) -> (sum: Num) { sum = x + y; }

net Mix(p: Num, q: Num) -> (out: Num) {
    let s = Add(x: p, y: q);
    let doubled = s * 2;                           // maths gets a box of its own
    out = doubled + Add(x: s, y: 10) - max(p, q);   // a node used in the middle of maths
}
```

**Net inputs** are numbers you set yourself: in the simulator's input table, or on the
command line. They start at `1`, or at their default if they have one (`p: Num = 5`).

Two input names are special: **`t`** is the time and **`dt`** is the length of one step.
NDL fills them in for you, as the next section explains.

## 6. Time and loops

The simulator runs the whole net once per **step**. Time starts at `t = 0`, and each step
adds `dt` (0.001 unless you change it).

So far each step forgot the one before. The interesting part of NDL is **memory**:

> **A line that uses its own name, or a name defined further down, reads the value from
> the step before.** In the very first step that value is `0`.

(An array of boxes is a little different: see "Arrays of boxes" in section 9.)

That is all you need for counters, sums, and anything that grows or decays:

```ndl
net Counter() -> (count: Float) {
    let n = n + 1;      // n from the step before, plus 1
    count = n;
}
```

Step 1 gives 1, step 2 gives 2, and so on. In the graph, a wire that carries a value from the
step before is drawn **dashed**.

### Starting somewhere other than 0

To start from another value, check whether this is the first step, when `t` is 0:

```ndl
// Money in the bank: starts at 100, grows 5% each step.
net Bank(t: Float, dt: Float) -> (balance: Float) {
    let first = t < dt / 2;           // true only in the first step
    let money = first ? 100 : money * 1.05;
    balance = money;
}
```

### Things that change smoothly: a bouncing ball

Physics says the speed changes by `-g * dt` each step, and the height changes by
`speed * dt`. This is called _Euler's method_, and NDL is made for it:

```ndl
type Num = Float;

net Ball(t: Num, dt: Num, g: Num = 9.81, bounce: Num = 0.8) -> (height: Num) {
    let first = t < dt / 2;
    let v = first ? 0  : (y < 0 && v < 0 ? -v * bounce : v - g * dt);
    let y = first ? 10 : y + v * dt;
    height = y;
}
```

Load it, set the time step to `0.01`, and press F6. The plot shows the ball dropping from
10 m and bouncing lower each time. `v` uses `y`, which is defined below it, so `v` reads
the height from the step before.

`examples/LCR.ndl` uses exactly this idea for an electric circuit.

> **Warning: "used before this line".** If you use a later name by accident, and there is no
> real loop, NDL warns you. Move the line up and the warning goes away.

## 7. Funcs: reusable formulas

A **func** is a formula with a name. Unlike a node, it isn't a box in the graph. You
call it inside formulas, with the values **in order** and without names:

```ndl
type Num = Float;

func hypot(a: Num, b: Num) -> (c: Num) { c = sqrt(a * a + b * b); }

// A func may call itself.
func fact(n: Num) -> (r: Num) { r = n < 2 ? 1 : n * fact(n - 1); }

net Demo() -> (diagonal: Num, ways: Num) {
    diagonal = hypot(3, 4);   // 5
    ways = fact(5);           // 120
}
```

**Node or func?** Use a node when you want a box in the graph, with its own wires,
several outputs, or memory between steps. Use a func for plain maths that you use in many places.

### Lambdas: abstract functions

A func always takes numbers. A **lambda** is a function you can also hand to other
functions, or get back from them. It is written with a backslash (or `λ`), its
parameters, a dot, and the body:

```ndl
type Num = Float;

square  = \x. x * x;                 // one parameter
add     = \a b. a + b;               // two parameters
twice   = \f x. f(f(x));             // f is a function: twice applies it two times
compose = \f g x. f(g(x));           // f after g
inc     = add(1);                    // too few arguments: a lambda that still wants b

net Demo(x: Num = 3) -> (a: Num, b: Num, c: Num, d: Num) {
    let cube = \y. y * square(y);    // a lambda only this net knows
    a = square(x);                   // 9
    b = twice(square, x);            // (3²)² = 81
    c = compose(inc, cube)(x);       // 3³ + 1 = 28
    d = (\p q. p - q)(10, x);        // a lambda with no name, used on the spot: 7
}
```

- Define a lambda at the top of a file (`name = \x. ...;`) or inside a net (`let name = \x. ...;`).
- Call it like a func: `square(3)`. Arguments that aren't all there give back a lambda
  (`add(1)`), and a lambda that a call gives back can be called again: `add(1)(2)`.
- A lambda can take lambdas (`twice(square, x)`) and give lambdas (`\n. \x. x + n`).
- The body sees the names around it: in a net, its inputs and lets; at the top, consts and funcs.

**How it works.** Wires carry numbers, never functions. So lambdas only exist while
your program is **compiled**: each call is replaced by the lambda's body, with the
arguments put in for the parameters. `twice(square, x)` becomes `(x * x) * (x * x)`.
The net that runs (and its Java or C code) has no lambdas left. Two things follow:

- **A lambda never becomes a value on a wire**, so `o = square;` is a mistake: give it its argument.
  Nodes and funcs take numbers only, so `sin(square)` is a mistake too.
- **A lambda may call itself only if it is known when to stop while compiling.** A
  choice `test ? a : b` whose test uses only numbers, consts and `PI` keeps just the
  branch it picks:

  ```ndl
  fact = \n. n <= 1 ? 1 : n * fact(n - 1);
  const F = fact(5);           // 120: fine, 5 is known
  // fact(x) with an input x: an error, as it would never stop expanding
  ```

  For a function of a changing number that calls itself, use a func (section 7).

Lambdas work on arrays too, which gives the usual tools of functional programming:

```ndl
const N = 5;
map      = \f a. [f(a[i]) for i in 0..N];
zipWith  = \f a b. [f(a[i], b[i]) for i in 0..N];
foldFrom = \f acc a i. i >= N ? acc : foldFrom(f, f(acc, a[i]), a, i + 1);
fold     = \f z a. foldFrom(f, z, a, 0);
// fold(add, 0, xs) is the sum; fold(\a b. max(a, b), 0, map(square, xs)) the biggest square
```

`examples/lambdas.ndl` has all of these, plus numbers made of nothing but lambdas (Church numerals).

| Message                                                    | What it means                                         |
| ---------------------------------------------------------- | ----------------------------------------------------- |
| `'o' is the lambda 'square', not a number: ...`            | a call is missing its arguments                       |
| `'sin' takes numbers, but this is the lambda 'square' ...` | only lambdas take lambdas                             |
| `the lambda 'add' takes 2 arguments but is given 3`        | one argument too many                                 |
| `the lambda 'fact' calls itself too deeply ...`            | its stopping test isn't known when compiling          |
| `to choose between lambdas, the test must be known ...`    | `c ? f : g` with `c` an input: choose numbers instead |
| `'k' is a number, not a lambda; write  const k = ...;`     | top-level `name = ...` is for lambdas only            |
| `the lambdas expand into too much code ...`                | calls inside calls copy the body over and over        |

## 8. Nets inside nets

A net can be used just like a node. Each use is a separate copy **with its own memory**:

```ndl
type Num = Float;

// Follows its input slowly: a smoothing filter.
net Smooth(x: Num, k: Num = 0.05) -> (y: Num) {
    let s = s + k * (x - s);
    y = s;
}

net Signals(t: Num) -> (raw: Num, slow: Num, slower: Num) {
    let square = sign(sin(2 * PI * t));   // jumps between -1 and 1
    raw    = square;
    slow   = Smooth(x: square);
    slower = Smooth(x: square, k: 0.005);
}
```

Each `Smooth` has its own `s`, so the two curves on the plot are different.

In the graph a nested net is drawn as one box. A net cannot contain itself.

**More:**

- **Short names:** `net A Sort4(...)` can be called by either `A` or `Sort4`.
- **A whole net as an input:** `net Merge(a: net A, b: net A)`. See `examples/sort8.ndl`.

### Comparing, merging and splitting nets

Three one-line declarations make a new net out of nets you already have. Write them at the
top level, below the nets they use:

```ndl
net Check = compare(A, B);      // do A and B do the same thing?
net Both  = merge(A, B);        // A and B in one net
net Half  = split(Both, out1);  // only some outputs of a net
```

Each result is an ordinary net: it runs, nests and compiles like one you wrote yourself. If it
is the last net in the file, it is the one that runs.

**compare(A, B)** runs A and B side by side, on the same inputs, at every step. Its outputs:

- `same` is 1 while every output that A and B both have is equal, and 0 as soon as one differs;
- `diff_o`, for each shared output `o`, is A's `o` minus B's `o`, so you can see by how much.

Inputs with the same name are shared: one value goes to both. This is how you check that a new
version of a net still does what the old one did, even if it is built quite differently:

```ndl
type Num = Float;

net XorLogic(a: Num = 0, b: Num = 1) -> (out: Num) { out = (a || b) && !(a && b); }
net XorSum(a: Num = 0, b: Num = 1) -> (out: Num) { out = (a + b) % 2; }

net CheckXor = compare(XorLogic, XorSum);
```

With `a = 1, b = 1` the two agree (`same` is 1). With `a = 2, b = 0` they don't (`same` is 0,
`diff_out` is 1): both are right for 0 and 1, but not for other numbers. In the simulator,
try the input `a` as the formula `round(t) % 3` to watch `same` change as time goes on.

**merge(A, B)** puts A and B in one net. Inputs with the same name are shared, as in `compare`.
Every output of both is kept; an output name that both have becomes `A_o` and `B_o` (or `x_o`
and `y_o` when you merge a net with itself).

**split(N, o1, o2, ...)** keeps only the outputs you name, and only what they need: lets and
inputs that no kept output uses are left out. Splitting a merged net by A's outputs gives A back.

| You get                                                                   | When                                         |
| ------------------------------------------------------------------------- | -------------------------------------------- |
| `compare takes two nets, as in compare(A, B)`                             | one name, or three                           |
| `'Y' must be defined above this line ...`                                 | the net comes later in the file; move it up  |
| `... have no output with the same name, so there is nothing to compare`   | compare matches outputs by name              |
| `input 'x' is Num[3] in 'A' but Num[2] in 'B' ...`                        | a shared input must be the same size in both |
| warning: `not compared, because the other net has no output of that name` | an output only one net has                   |

`examples/nets.ndl` has all three, with a counter that is compared to the clock.

### Projects of several files: modules

When a program grows, split it into files. A file that starts with `module Name;` is a
**module**: other files can use everything it declares (types, consts, nodes, funcs and nets)
by writing the module's name and a dot in front.

```ndl
// Gates.ndl
module Gates;
type Bit = Float;
func and(a: Bit, b: Bit) -> (y: Bit) { y = a && b; }
func xor(a: Bit, b: Bit) -> (y: Bit) { y = (a || b) && !(a && b); }
```

```ndl
// main.ndl, in the same folder
import Gates;
type Num = Float;

net Half(a: Num = 1, b: Num = 1) -> (sum: Num, carry: Num) {
    sum = Gates.xor(a, b);
    carry = Gates.and(a, b);
}
```

- **`import Gates;`** reads `Gates.ndl` from the same folder as the file that imports it.
  Imports go at the top of the file, after the `module` line if there is one.
- **`import Gates as G;`** gives the module a shorter name: `G.xor(a, b)`.
- **Everything** in the module can be used this way: `Gates.Bit` as a type, `Shapes.SIDES` as a
  const, `Adder.Full(a: x, b: y, cin: 0)` as a net, and `compare(Adder.Full, MyFull)`.
- **Inside the module** its own names need no dot. A module can import other modules, but two
  modules cannot import each other.
- **Names don't clash:** your file can have its own `xor` next to `Gates.xor`.
- **Which net runs?** The last net of the file you open. The nets of an imported module never
  run by themselves, so the main file needs a net of its own. If you open a module on its own,
  its last net runs, which is handy for trying it out.
- **Mistakes in a module** are shown at its `import` line, as
  `in Gates.ndl line 5: unknown name 'x'`. Open the module to fix them; its warnings show there too.

`examples/modules/` is a small project: `Gates.ndl`, `Adder.ndl` (which imports Gates) and
`main.ndl`, which builds a 4-bit adder from them and compares it with plain `+`.

| You get                                                              | When                                         |
| -------------------------------------------------------------------- | -------------------------------------------- |
| `cannot find module 'Gates': there is no Gates.ndl in ...`           | the file is missing, or is in another folder |
| `Plain.ndl is not a module: add the line  module Plain;  at its top` | the file has no `module` line                |
| `'xor' is in module Gates: write Gates.xor`                          | the dot in front was forgotten               |
| `module 'Gates' has no node, net, func, const or lambda called 'nand'` | a typing mistake after the dot               |
| `imports go at the top of the file ...`                              | move the `import` line up                    |
| `modules cannot import each other in a circle: ...`                  | A imports B and B imports A                  |

## 9. Arrays: many numbers at once

When you have many numbers of the same kind, such as the readings of ten sensors, or the
weights of a neuron, an **array** saves you writing them out one by one.

### Making arrays

```ndl
const N = 4;     // a number known before the program runs

net Arrays() -> (out: Float) {
    let a = [5, 7, 9];                     // three numbers
    let squares = [i * i for i in 0..N];   // 0, 1, 4, 9
    let grid = [[1, 2], [3, 4]];           // two rows of two
    out = a[0] + squares[3] + grid[1][0];  // 5 + 9 + 3 = 17
}
```

- **Counting starts at 0.** `a[0]` is the first element, and `a[2]` the last of three.
- `[formula for i in 0..N]` makes an array by working out the formula for
  `i = 0, 1, ..., N-1`. The end, `N`, is **left out**.
- `[0..N]` is short for `[i for i in 0..N]`: the whole numbers themselves. `[0..10]` is 0 to 9, ten
  numbers, and `[3..6]` is `[3, 4, 5]`. A range fills a whole array: `[0..3, 7]` is a mistake.
- `const` names a number that never changes. Sizes and ranges must be known before the program runs.

### Array types

Write the size after the type: `Num[3]` is three numbers, and `Num[2][3]` is two rows of three.
Inputs and outputs can be arrays:

```ndl
type Num = Float;

node Scale(v: Num[3], k: Num) -> (w: Num[3]) {
    w = v * k;                       // every element times k
}

net Vectors(x: Num[3]) -> (big: Num[3], total: Num) {
    let s = Scale(v: x, k: 10);
    big = s.w;
    total = sum(x);
}
```

From outside, the elements have numbered names: `x[0]`, `x[1]`, `x[2]`, and `big[0]`
and so on. That is what you see in the input table and the plot.

### Maths on whole arrays

Maths works **element by element**. `[1, 2, 3] + [10, 20, 30]` is `[11, 22, 33]`, and
`[1, 2, 3] * 2` is `[2, 4, 6]`. Functions too: `abs([-1, 2])` is `[1, 2]`. Two arrays must be the same size.

These turn an array into one number:

| You write                        | Gives                                        |
| -------------------------------- | -------------------------------------------- |
| `sum(a)`, `prod(a)`              | all elements added, or multiplied            |
| `min(a)`, `max(a)`               | the smallest, the biggest                    |
| `len(a)`                         | how many elements                            |
| `dot(a, b)`                      | `a[0]*b[0] + a[1]*b[1] + ...`                |
| `sum(x[i] * w[i] for i in 0..N)` | short for `sum([x[i] * w[i] for i in 0..N])` |

### Arrays that remember

Memory works for arrays exactly as in section 6. This keeps the last five values of a signal
and gives their average:

```ndl
type Num = Float;

net Average(t: Num) -> (now: Num, average: Num) {
    let x = sin(t * 20);
    // past[0] is this step's value; past[i] is the value from i steps ago.
    let past: Num[5] = [i == 0 ? x : past[i - 1] for i in 0..5];
    now = x;
    average = sum(past) / 5;
}
```

Because the line uses its own name, `past[i - 1]` is the value from the step before, so the
values move one place along each step. In the graph, each of those reads shows up as a small
box called `past[0] before`, `past[1] before`, and so on.

`let past: Num[5] = ...` states the size. NDL can usually work it out by itself, and
tells you when it can't.

### An index that changes while running

`a[i]` normally needs an `i` known in advance. You can also use a value that changes while
running, such as a let. Then the element is chosen anew each step:

```ndl
net Cycle(t: Float, dt: Float) -> (light: Float) {
    let k = round(t / dt) % 3;      // 0, 1, 2, 0, 1, 2, ...
    light = [10, 20, 30][k];
}
```

An index outside the array gives NaN.

### Arrays of boxes

A `for` around a node makes one box per element:

```ndl
type Num = Float;

node Neuron(x: Num[2], w: Num[2], b: Num) -> (y: Num) {
    y = tanh(dot(x, w) + b);
}

net Layer(input: Num[2]) -> (out: Num[3]) {
    let w = [[1, -1], [0.5, 0.5], [-2, 1]];
    let layer = [Neuron(x: input, w: w[j], b: 0) for j in 0..3];
    out = layer.y;                  // the output y of every neuron
}
```

The graph shows three boxes, `layer[0]`, `layer[1]` and `layer[2]`.

To read one box chosen while running, write `layer[k].y`.

**Boxes that read each other.** The boxes of an array run in order, from the first to the last. A box
that reads an *earlier* box of its own array gets that box's value from **this** step. Only itself
and later boxes are read from the step before. (In an array of plain numbers, every
element is read from the step before.) To read all the boxes from the step before, copy their
outputs in a line above:

```ndl
type Num = Float;

node Next(x: Num) -> (y: Num) { y = x + 1; }

net Chain() -> (now: Num[3], late: Num[3]) {
    let a = [Next(x: i == 0 ? 0 : a[i - 1].y) for i in 0..3];
    now = a.y;                      // 1, 2, 3 in the first step

    let before = b.y;               // b is made below, so this is the step before
    let b = [Next(x: i == 0 ? 0 : before[i - 1]) for i in 0..3];
    late = b.y;                     // 1, 1, 1, then 1, 2, 2, then 1, 2, 3
}
```

NDL warns that `b` is used before its line, because there is no real loop here. That is what we want
this time, so you can leave it.

### Objects: several values under one name

An **object** keeps values that belong together. Declare its type with the names and types of
its **fields**, then make one with the type's name and a value for every field:

```ndl
type Num = Float;
type Vec = { x: Num, y: Num };
type Ball = { pos: Vec, vel: Vec, name: String };

func add(a: Vec, b: Vec, k: Num) -> (r: Vec) { r = Vec { x: a.x + k * b.x, y: a.y + k * b.y }; }

net Fly(t: Num, dt: Num, wind: Num = 1) -> (at: Vec, name: String) {
    let start = Ball { pos: Vec { x: 0, y: 10 }, vel: Vec { x: wind, y: 0 }, name: "red" };
    let ball = t < dt / 2 ? start : next;                 // the object of the step before
    let vel  = add(ball.vel, Vec { x: 0, y: -9.81 }, dt);
    let next = ball with { vel: vel, pos: add(ball.pos, vel, dt) };
    at = ball.pos;
    name = ball.name;
}
```

- **Read a field** with a dot: `ball.pos.x`.
- **`ball with { vel: v }`** is a copy of `ball` with a different `vel`. Nothing changes `ball`
  itself: as with any let, you say what the value of the next step is.
- Objects go in and out of nodes, nets, funcs and lambdas, and `test ? a : b` and `==` work on whole objects.
- A field can be an array or another object, and `Ball[5]` is an array of five. `balls.name` is
  the field `name` of every one. For maths, use the fields: there is no `v + w` for two objects.
- From outside, every field has its own name, such as `at.x`, or `balls[0].pos.x` in an array.
  An input that is an object cannot have a default.

### References: pointing to an object

A **reference** says *which* object of an array you mean. Its type is `Ref` and the type of the
object. With references, objects can point to each other, as in this tree:

```ndl
type Num = Float;
type Tree = { key: Num, left: Ref Tree, right: Ref Tree };

net Walk(find: Num = 6) -> (key: Num, found: Bool) {
    let nodes = [
        Tree { key: 8,  left: 1,    right: 2 },       //        8
        Tree { key: 3,  left: 3,    right: 4 },       //      /   \
        Tree { key: 10, left: none, right: none },    //     3     10
        Tree { key: 1,  left: none, right: none },    //    / \
        Tree { key: 6,  left: none, right: none }     //   1   6
    ];
    let cur   = next;                                 // from the step before; starts at 0
    let here  = nodes[cur];
    let child = find < here.key ? here.left : here.right;
    let next  = here.key == find || child == none ? cur : child;
    key = here.key;
    found = here.key == find;
}
```

- **`none`** points to nothing. Test for it with `r == none` or `r != none`.
- **A reference is a position**, so read the object from its array: `nodes[r].key`, not `r.key`.
- **It never mixes with numbers**, so a mistake such as `r + 1` is found before the program runs. You can write a
  known position, as in `left: 1`. For a number worked out while running, `ref(n)` makes a
  reference (`none` when `n` is below 0), and `num(r)` gives the position back (-1 for `none`).
- **Reading through `none`** gives NaN for a number, `""` for a String and `none` for a reference.
- **A let starts at 0 in the first step**, and so does a reference: at the first object, not at `none`.
- A reference does not remember which array it is for. With two arrays of `Tree`, take care to use the right one.
- **There is no "new".** The array has a fixed size, so choose enough room, and count how many
  objects are in use. `bst_objects.ndl` grows a tree that way.
- Choosing with a reference compares it with every position, so it suits tens or hundreds of objects,
  not many thousands.

In the simulator and the output table a reference shows as its position, and `none` as -1.

## 10. The simulator window

After **F5** the right side shows:

- **The graph** at the top: the boxes and wires. Boxes that are connected sit close together,
  with the busiest ones near the middle, and the picture fills the panel. A value is written
  in the box it comes from; a box with several values has a small label for each. Dashed
  wires carry values from the step before, and blue labels with **OUT** are the net's
  outputs. Use the mouse wheel to zoom, drag to move, and double-click to fit. F11 or
  **Full graph** gives it the whole window.
- **The plot**: the net's outputs over time.
- **The input table** (bottom left). Type a number, or a **formula of `t`**, such as `sin(t)`
  or `t > 1 ? 5 : 0`. That turns an input into a signal that changes over time.
- **The signal table** (bottom right): the current value on every wire.
- **The toolbar**: Run/Pause, Step, Reset, the time step `dt`, and how many steps to run
  between screen updates ("Steps per frame"). Raise that to run long simulations faster.

The status line shows the step number and the time.

### The scatter plot

**Scatter plot** in the toolbar (or Ctrl+P) opens a window that draws one output against another,
with **one point for each step**. Use it to see how points lie around a curve. Try it with
`examples/modules/scatter.ndl`: load it with F5, open the scatter plot and press F6.

- **Across (x)** and **Up (y)** choose what to draw: the time `t` or any output that is not text.
- **Curve** draws a line through the points:
  - A **fit** is worked out from the points by least squares: Line, Quadratic, Cubic, Exponential,
    Power, Logarithm or Bell curve (the shape of a normal distribution).
  - **Output ...** uses another output of your net as the curve, to compare points with a theory.
- **The line at the bottom** gives the formula, which you can copy, and how good it is. **R²** is 1 when the
  curve explains the points completely and 0 when it is no better than their mean. The
  **typical error** is how far a point usually is from the curve, in the units of y.
- **Point at a dot** to read its numbers.

It shows the newest 5000 steps, the same ones as the plot. The bell curve is fitted to the heights of
the points, so y must be a density or a count; it does not count values of x into a histogram for you.

## 11. The command line, runnable jars and C

You don't need the window to run a program:

```bash
java -jar build/ndl.jar check examples/xor.ndl
```

```bash
java -jar build/ndl.jar run examples/LCR.ndl --steps 1000 --dt 0.001 R=2 "L=0.1"
```

`run` prints one row per step: the time, then each output, separated by tabs. Set inputs
with `name=value`, where the value may be a formula of `t` (`"p=sin(t)"`). Quote names that
contain brackets: `"x[0]=3"`. The tab-separated output pastes straight into a spreadsheet.

**Making a program that runs by itself.** F9 in the editor, or:

```bash
java -jar build/ndl.jar compile examples/xor.ndl xor.jar
```

```bash
java -jar xor.jar --steps 20000
```

The jar needs only Java, not NDL. Its inputs take plain numbers, not formulas.
Shift+F9, or `compile` with an `out.java` name, writes the Java source instead.

**Seeing your network as C.** Press F12 (Compile > Show C Code) and the right side of the
editor switches to a **C code** tab that shows your program as C. It follows you as you type.
While the program has a mistake it keeps the last C that worked and says so in red. F12 again
goes back to the simulator.

To keep the C, press Ctrl+F9 or use `compile` with an `out.c` name, which writes the
network as one plain C program:

```bash
java -jar build/ndl.jar compile examples/xor.ndl xor.c
```

```bash
cc -O2 -ffp-contract=off -o xor xor.c -lm -lpthread
```

```bash
./xor --steps 20000 | tail -1
```

The C file is meant to be read, so it is laid out like your network:

- `v[...]` holds every value in the network, one slot each.
- Each node becomes a function `n0`, `n1`, ... with a comment giving its name. It reads its
  inputs into `x0`, `x1`, ... and writes its outputs into `v`.
- Each `func` you call becomes `f0`, `f1`, ..., with its NDL name in a comment.
- `step()` calls the nodes in order, and `run()` prints one row per step.

It takes the same `--steps`, `--dt` and `name=number` options as the jar, and prints the same
table as the simulator. Only results of `exp`, `sin`, `log` and the like may differ, in the last
of their 17 digits, because C's maths library rounds a few of them differently from Java's.

## 12. Larger examples

All of these are in the `examples` folder.

- **`LCR.ndl`**: a coil, a resistor and a capacitor driven by an AC voltage. The
  current and voltages form a loop, and the plot shows the capacitor voltage ringing.
- **`economic.ndl`**: a person choosing between restaurant, delivery and cooking.
  Change `wage_rate` and see which choice wins.
- **`sort8.ndl`**: eight numbers sorted by a network of compare-and-swap boxes. Nets inside nets.
- **`triangle.ndl`**: the multiplication table of the six symmetries of a triangle, one row per step.
- **`xor.ndl`**: a neural network that **learns** while it runs.
- **`xor_check.lmb`**: a lambdac program that checks the trained network on every input,
  and the code the SKI machine compiles.
- **`lambda.ndl`**: a compiler from lambda calculus to S, K, I combinators, one rewrite per step.
  `ski.awk` prints its answer as text.
- **`ski.ndl`**: an SKI machine: it compiles a lambda program and then runs it.
- **`ski_term.sh`**: a terminal where you type lambda terms and watch `ski.ndl` run them.
- **`nets.ndl`**: `compare`, `merge` and `split` on small nets (section 8).
- **`modules/`**: a project of three files that import each other: a 4-bit adder made of gates (section 8).
  Also there: **`Random.ndl`**, a random number generator, and **`dice.ndl`**, which uses it to throw
  two dice and to find pi (section 3).
- **`bst.ndl`**: a binary search tree kept in arrays; draw it with `bst.awk`.
- **`bst_objects.ndl`**: the same tree, written with objects and references (section 9).
- **`modules/scatter.ndl`**: random points around a line and around a normal distribution, for the scatter plot (section 10).
- **`traffic.ndl`**: a traffic light with `Bool` and `String` values: lamps, a walk sign and a history (section 3).
- **`lambdas.ndl`**: lambdas: `map`, `fold`, `compose`, functions that make functions, and Church numerals (section 7).

### The neural network, explained

XOR is "one or the other, but not both": it gives 1 for (0,1) and (1,0), and 0 for
(0,0) and (1,1). No single neuron can learn it, but two layers can. `xor.ndl` has 2
inputs, 3 hidden neurons and 1 output neuron. Each step does three things:

1. **Choose an example.** `k = round(t / dt) % 4` counts 0, 1, 2, 3, 0, ...
   and `x = X[k]` picks the inputs.
2. **Forward.** Each neuron adds its inputs times its weights, then squashes the result
   between 0 and 1 with `sigmoid`.
3. **Backward and learn.** `d_o` measures how wrong the output was, and `d_h` shares
   the blame among the hidden neurons. Then every weight moves a little the other way:
   `w2 - RATE * d_o * h`. Because the weights are lets that use themselves, each step
   learns on top of the step before.

Run it with `--steps 20000` and watch `loss` fall towards 0, while `out[0]` to `out[3]` go to 0, 1, 1, 0.
In the editor, set "Steps per frame" to 100 or more.

Things to try: change `H` (the number of hidden neurons) or `RATE`, or teach it AND or
OR by changing `Y`.

### Checking the trained network with lambdac

A low `loss` suggests the network has learned XOR, but it isn't a proof. A proof checks
**every** input. With only four inputs, a computer can simply try them all. The file
`examples/xor_check.lmb` does that in **lambdac**, a separate lambda calculus compiler (in
`/home/guest/lambda/lambdac`), and goes a little further.

**Step 1: get the trained weights out of NDL.** The weights are lets inside the net, so
make them outputs too. In a copy of `xor.ndl`, change the net's first line and the line `out = guess;`:

```
net XOR(t: Num, dt: Num) -> (loss: Num, out: Num[4], W1: Num[H][2], B1: Num[H], W2: Num[H], B2: Num) {
    ...
    out = guess; W1 = w1; B1 = b1; W2 = w2; B2 = b2;
```

Then run 20000 steps and look at the last line:

```bash
java -jar build/ndl.jar run my_xor.ndl --steps 20000 | tail -1
```

**Step 2: write the network in lambdac.** `xor_check.lmb` holds those numbers, and the same
formulas as `xor.ndl`:

```haskell
hidden j x y = sigmoid (w1 j 0 * x + w1 j 1 * y + b1 j);
net x y = sigmoid (w2 0 * hidden 0 x y + w2 1 * hidden 1 x y + w2 2 * hidden 2 x y + b2);
answer x y = if net x y > 0.5 then 1 else 0;
```

**Step 3: run it.** From the `java` folder:

```bash
/home/guest/lambda/lambdac/lambdac -T all -r examples/xor_check.lmb
```

`-T all` builds the program twice, as C and as assembly, and runs both. Each part prints
`1` for true and `0` for false:

| It asks                                                         | Answer                     | What it means                                                           |
| --------------------------------------------------------------- | -------------------------- | ----------------------------------------------------------------------- |
| the four outputs                                                | 0.011, 0.987, 0.990, 0.010 | the same numbers NDL printed, so both programs compute the same network |
| for all x, y in {0,1}: answer(x, y) ⟷ xor(x, y)                 | 1                          | the network is right on **every** input                                 |
| closest any answer comes to 0.5                                 | 0.487                      | every answer is confident, none is a near miss                          |
| still right if each input is off by up to 0.2?                  | 1                          | small noise on the inputs doesn't fool it                               |
| how many of the 16 functions of two bits one neuron can compute | 14                         | everything except two                                                   |
| can one neuron compute XOR? XNOR?                               | 0, 0                       | XOR **needs** the hidden layer                                          |
| does the trained network compute XOR?                           | 1                          | and this network has one                                                |

The "for all" questions are **quantifiers**. `forallBit p` asks whether `p` holds for both 0
and 1. Nesting two of them covers all four inputs. The last part goes one level higher: it
quantifies over the 16 possible **functions** of two bits, so it is a small piece of
second-order logic. That only works because everything here is finite: 4 inputs, 16
functions, and weights from −2 to 2. For weights of any size, the end of the file has a
four-line proof that one neuron can never compute XOR.

> **After retraining.** The weights in `xor_check.lmb` are copied by hand. If you change
> `xor.ndl` and train again, repeat step 1 and paste the new numbers into `w1`, `b1`, `w2`
> and `b2`. If you change `H`, also change `w1`, `b1`, `w2` and `net`, which are written for 3 hidden neurons.

### A lambda calculus compiler

`lambda.ndl` turns lambda terms into the combinators **S**, **K** and **I**, which need no
variables at all. A network has no strings or trees, so the term is an array of numbers in
prefix order (each `APP` is followed by the function, then the argument), and variables are
**de Bruijn** numbers: `V0` is the variable of the nearest `λ`, `V0 + 1` the next one out.

| Lambda term       | As an array                                |
| ----------------- | ------------------------------------------ |
| `λx. x`           | `[LAM, V0]`                                |
| `λx. λy. x`       | `[LAM, LAM, V0 + 1]`                       |
| `λf. λx. f (f x)` | `[LAM, LAM, APP, V0 + 1, APP, V0 + 1, V0]` |

The array is a `let` that uses the step before (`let a = start ? ... : next;`), so it changes
over time, like the weights in `xor.ndl`. Each step finds the **last** `λ`. Its body has no `λ`
left, so one of four rules fits:

| Body of the last λ     | Becomes                                         |
| ---------------------- | ----------------------------------------------- |
| just `V0`              | `I`                                             |
| no `V0` in it          | `K` and the body, with every variable one lower |
| `M V0`, no `V0` in `M` | `M`, with every variable one lower              |
| anything else, `M N`   | `S (λ. M) (λ. N)`                               |

Each rule is a copy of the array with a shift around the `λ`, written as one big comprehension.
When no `λ` is left, `done` turns 1. The input `term` picks one of seven examples:

```bash
java -jar build/ndl.jar run examples/lambda.ndl --steps 20 term=3 | awk -f examples/ski.awk
```

prints `S (S (K S) K) I`, the Church numeral two. Leave out the `awk` part to watch the array
being rewritten step by step (codes: 1 = APP, 2 = LAM, 3 = S, 4 = K, 5 = I, 10 = V0, ...).

| term | Lambda                  | Compiled                        |
| ---- | ----------------------- | ------------------------------- |
| 0    | `λx. x`                 | `I`                             |
| 1    | `λx. λy. x`             | `K`                             |
| 2    | `λx. λy. λz. x z (y z)` | `S`                             |
| 3    | `λf. λx. f (f x)`       | `S (S (K S) K) I`               |
| 4    | `λx. x x`               | `S I I`                         |
| 5    | `λf. λg. λx. f (g x)`   | `S (K S) K`                     |
| 6    | `λf. λx. λy. f y x`     | `S (S (K S) (S (K K) S)) (K K)` |

To compile your own term, add a row to `examples` (pad it with `0` to 10 codes, or raise `L`)
and choose it with `term`. If `full` turns 1, the term ran out of room: raise `N`.

### An SKI machine

`ski.ndl` takes the compiler one step further: it compiles a lambda term, then **runs** the
combinators. The program can use letters (`a`, `b`, `c`, `f`, `g`, `x`, `y`) that stand for
themselves, so you can see what a term does: `two f x` should give `f (f x)`.

Each step does one thing. While a `λ` is left it compiles, exactly as `lambda.ndl` does
(`stage` is 1). Then it reduces (`stage` is 2), with three rules:

| Combinator | Rule                    |
| ---------- | ----------------------- |
| `I`        | `I p` → `p`             |
| `K`        | `K p q` → `p`           |
| `S`        | `S p q r` → `p r (q r)` |

It always reduces the **leftmost outermost** redex first (normal order), so it finds the
answer whenever there is one. In the array that is easy to find: a combinator's arguments are
the `APP`s just before it (`APP APP K p q` is `(K p) q`), so a redex starts `arity` places
before its combinator, and the one that starts first wins. When nothing is left to reduce,
`stage` turns 3.

```bash
java -jar build/ndl.jar run examples/ski.ndl --steps 50 program=6 | awk -f examples/ski.awk
```

prints `f (f (f (f x)))`: two applied to two is four. Add `-v all=1` after `awk` to see
every step, from the lambda term through the combinators to the answer.

| program | Term                  | Answer               | Steps |
| ------- | --------------------- | -------------------- | ----- |
| 0       | `(λx. x) a`           | `a`                  | 2     |
| 1       | `(λx. λy. x) a b`     | `a`                  | 3     |
| 2       | `S a b c`             | `a c (b c)`          | 6     |
| 3       | `two f x`             | `f (f x)`            | 14    |
| 4       | `B f g x`             | `f (g x)`            | 11    |
| 5       | `C f x y`             | `f y x`              | 23    |
| 6       | `two two f x`         | `f (f (f (f x)))`    | 41    |
| 7       | `(λx. x x) (λx. x x)` | none: it never stops |       |

Program 7 is the famous term that reduces to itself forever. Here it keeps growing until
the array is full; then the machine stops with `stage` 4 and `full` 1, instead of running past
the end. To give it more room, raise `N` (each step then takes longer: the network grows
with `N × N`).

### The SKI terminal

Typing codes into `given[0]`, `given[1]`, ... is no fun, so `ski_term.sh` does it for you.
You type a lambda term with ordinary names; it turns the term into codes, runs `ski.ndl`
(compiled to C) with `program=-1`, and prints every step:

```bash
examples/ski_term.sh
```

The first start builds the machine, which takes about half a minute. Then:

```
ski> two = \f x. f (f x)
  two defined (7 codes)
ski> two g y
     0  compile  (λv1. λv2. v1 (v1 v2)) g y
     ...
     8  run      S (S (K S) K) I g y
     ...
    14  answer   g (g y)
```

| You type                  | It means                                                       |
| ------------------------- | -------------------------------------------------------------- |
| `\x. body` or `λx. body`  | a function; `\x y. b` is short for `\x. \y. b`                 |
| `f x y`                   | `f` applied to `x`, then to `y`                                |
| `S`, `K`, `I`             | the combinators themselves                                     |
| `a` … `z`                 | free letters, which stand for themselves                       |
| `name = term`             | a definition, for later terms (names need two letters or more) |
| `:quiet`                  | show only the answers, or every step again                     |
| `:steps N`                | give up after `N` steps (normally 1000)                        |
| `:defs`, `:help`, `:quit` | list definitions, help, leave                                  |

In the steps, a `λ` is named by how deep it is: `λv1` is the outermost one and `v1` its
variable. Some things to try:

```
plus = \m n f x. m f (n f x)
three = \f x. f (f (f x))
plus two three g y
true = \x y. x
false = \x y. y
not = \p. p false true
not true a b
(\x. x x) (\x. x x)
```

The terminal's machine has room for 128 codes, twice as much as `ski.ndl` in the editor, so
`plus two three` fits. For even bigger terms, start it with `SKI_ROOM=192 examples/ski_term.sh`.
The machine then takes longer to build, and each step takes longer.

**Inside the editor.** The same terminal is also a tab of the NDL editor. Open
`examples/ski.ndl`, then press **Ctrl+T** (Simulate > SKI Terminal), or click the
**SKI terminal** tab next to the simulator. Type at the `ski>` line at the bottom. Up and
Down bring back earlier lines, and **Esc** or **Stop** ends a long run. `:clear` empties
the screen.

This one needs no C compiler: it runs the program open in the editor, with the simulator.
So if you change `ski.ndl`, for example a rule or `N`, the terminal uses your changed
machine on its next run. With 64 codes it has less room than the stand-alone terminal, and
long runs are slower; `plus two three` needs the stand-alone one, or `N = 128`.

### The lambdac terminal

The editor has a fourth tab for **lambdac**, the lambda calculus compiler in `~/lambda/lambdac`
(see its own `MANUAL.md` for the language). Press **Ctrl+L** (Simulate > lambdac Terminal) or
click the **lambdac terminal** tab, and type at the `λ>` line. It doesn't matter which file
is open in the editor.

```text
λ> sq x = x * x
  sq defined
λ> sq 12
144
λ> fact n = if n < 2 then 1 else n * fact (n - 1); fact 10
3628800
  fact defined
λ> sq y
  error: unbound variable 'y'
```

- **Definitions** (`name = ...`, or `name x y = ...` for functions) are kept for the rest of
  the session. Typing one again replaces it.
- **Expressions** are compiled by lambdac together with every definition, run, and what they
  print is shown. Several items go on one line, separated by `;`, as in a `.lmb` file.
- **Mistakes** say where they are: `error in the definition of bad: ...`. A definition with a
  mistake is not kept, so fix it and type it again.
- **Esc** or **Stop** ends a program that runs too long; on its own a run stops after 10 s.

| Command                            | What it does                                                                            |
| ---------------------------------- | --------------------------------------------------------------------------------------- |
| `:defs`, `:show sq`                | the names defined so far; the text of one, or of all                                    |
| `:forget sq`, `:reset`             | forget one definition, or all of them                                                   |
| `:c sq 3`, `:asm sq 3`             | show the C, or the x86-64 assembly, that lambdac makes                                  |
| `:ir sq 3`, `:ast sq 3`            | lambdac's own view of the program                                                       |
| `:target nasm`, `:target c`        | run programs as assembly, or as C (the default)                                         |
| `:timeout 30`                      | let a run take up to 30 seconds                                                         |
| `:load file.lmb`, `:save file.lmb` | run a lambdac file here and keep its definitions; write the definitions to a file       |
| `:lambdac path`                    | use another lambdac (it is looked for in `$LAMBDAC`, `~/lambda/lambdac`, then the PATH) |
| `:clear`, `:help`                  | empty the screen; list the commands                                                     |

Try `:load ~/lambda/lambdac/examples/church.lmb`, then `toInt (times two three)`.

### Checking the SKI machine with lambdac

The machine gives the right answers for its examples, but is the **compiled code** right in
general? Part 4 of `xor_check.lmb` checks it in lambdac, where `S`, `K` and `I` are just three
ordinary functions:

```haskell
S x y z = x z (y z);
K x y = x;
I x = x;
```

So the combinators the machine made can run as they are, next to the lambda terms they came from:

```haskell
cTwo = S (S (K S) K) I;          -- what ski.ndl made
lTwo = \g. \x. g (g x);          -- the lambda term it came from
```

Then each pair is compared on many arguments, including whole **families of functions**:
`fn k` is the function `n ↦ k·n + 1`, for every `k` from 0 to 3. The same command as above
runs it, and Part 4 adds these lines, all `1`:

| It asks                                                            | Program |
| ------------------------------------------------------------------ | ------- |
| `I x = x` and `K x y = x` for all x, y                             | 0, 1    |
| `S (op k) (fn j) x` equals the lambda term, for all k, j, x        | 2       |
| `two (fn k) x = fn k (fn k x)` for all k, x                        | 3       |
| `B (fn k) (fn j) x = fn k (fn j x)` for all k, j, x                | 4       |
| `C (op k) a b = op k b a` for all k, a, b                          | 5       |
| `S I I (times k) n = k · n`: `S I I` makes recursion with no names | λx. x x |
| `two two (fn k) x` applies `fn k` four times                       | 6       |

Program 7 isn't run: it never stops, in lambdac too. If you compile a new term with
`lambda.ndl`, add its combinators and its lambda term to Part 4 the same way, and check
that they agree.

## 13. Error messages

NDL explains every mistake in a sentence and points to where it is. The most common:

| Message                                      | What to do                                       |
| -------------------------------------------- | ------------------------------------------------ |
| `expected ';' but found ...`                 | a line is missing its `;` at the end             |
| `unknown name 'x'`                           | a typing mistake, or a name you didn't define    |
| `'Add' is missing input 'y'`                 | give the input, or give it a default in the node |
| `name the inputs, as in Add(x: ..., y: ...)` | nodes take named inputs, not values in order     |
| `'r' has 2 outputs; write r.output`          | pick one with a dot, such as `r.area`            |
| `output 'out' is never set`                  | add a line `out = ...;`                          |
| `'p' is already used`                        | two things have the same name                    |
| `'x' is not an array`                        | `[ ]` after a name that is one number            |
| `index 3 is outside 0..2`                    | counting starts at 0, so 3 elements are 0, 1, 2  |
| `... is an array[3] but gets an array[2]`    | the sizes don't match                            |
| `... must be known before the program runs`  | use a number or a `const` for sizes and ranges   |
| `cannot work out the size of 'w'`            | state it: `let w: Num[3] = ...`                  |
| `this Tree is missing field left`             | give every field a value, `none` for a reference |
| `'Tree' has no field 'x'; it has ...`        | a typing mistake, or the wrong object            |
| `cannot compare a Ref Tree and one number`   | use `num(r)` or `ref(n)` to make them the same   |
| `a Ref Tree is only a position; ...`         | read the object from its array: `nodes[r].key`   |
| `a file cannot mix the old and new syntax`   | see below                                        |

**Warnings** (underlined in amber) don't stop the program. Typical ones are
`'x' is never used`, and the "used before this line" warning from section 6.

> **The old syntax.** Older NDL files look like `Node A { in: x; out: y = ...; }` with a
> `NET { A -> END }` block. They still open and run, but arrays and the other features in
> this manual need the new syntax used here.

## 14. Cheat sheet

```
// comment          /* longer comment */

type Num = Float;                         a name for the number type
Bool   true false                         Bool mixes with numbers: true is 1, false is 0
String "text"  "a\tb"                     s + t  len(s)  sub(s, i, n)  find(s, t)  str(x)  num(s)
UInt   17u  0xff                          whole, 64 bits: + - * / %  bitand  bitor  bitxor  bitnot
                                          shl(a, n)  shr(a, n)  uint(x)  num(a)
const N = 3;                              a fixed number

node Name(in1: Num, in2: Num = 5) -> (out1: Num, out2: Num) {
    out1 = formula;                       every output gets a formula
    out2 = formula;
}

func name(a: Num, b: Num) -> (r: Num) { r = formula; }    called as name(1, 2)
square = \x. x * x;                       a lambda; \a b. ... for two; λx. works too
twice  = \f x. f(f(x));                   lambdas take and give lambdas: twice(square, 3)
inc    = add(1);                          too few arguments: a lambda for the rest

net Name(t: Num, dt: Num, p: Num = 1, v: Num[N]) -> (o: Num, arr: Num[N]) {
    let box = Name(in1: p);               a box; inputs by name
    let x   = box.out1 * 2;               a value; .out picks an output
    let n   = n + 1;                      own name: the value from the step before (0 at first)
    let f   = \y. y + p;                  a lambda only this net knows
    o   = x;                              set every output once
    arr = v * 2;
}
                                          the last net in the file runs

net Check = compare(A, B);                same, and diff_o for each output o both have
net Both  = merge(A, B);                  both in one net; shared inputs; A_o and B_o
net Half  = split(Both, A_o);             only those outputs, and what they need

module Gates;                             first line of a file that others can import
import Gates;                             then Gates.xor(a, b), Gates.Bit, Gates.Half(a: 1, b: 0)
import Gates as G;                        then G.xor(a, b)

maths    + - * / % ^   == != < <= > >=   && || !   test ? a : b   PI
         sin cos tan asin acos atan tanh exp log sqrt abs floor ceil round sign min max pow
arrays   [1, 2, 3]   [0..N]   [f(i) for i in 0..N]   a[i]   a[i][j]   Num[N]   Num[2][3]
         sum prod min max len dot   element-by-element maths   boxes.out
objects  type P = { x: Num, next: Ref P };   P { x: 1, next: none }   p.x   p with { x: 2 }   P[N]
refs     Ref P   none   r == none   ps[r].x   ref(n)   num(r)
time     t (time), dt (step length)
```
