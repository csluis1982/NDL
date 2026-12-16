# Prints the last row of lambda.ndl's or ski.ndl's output as a term, e.g. S (S (K S) K) I.
#   java -jar build/ndl.jar run examples/ski.ndl --steps 50 program=3 | awk -f examples/ski.awk
# Add -v all=1 to print every step instead of only the last.
BEGIN { FS = "\t" }
NR == 1 { for (i = 1; i <= NF; i++) if ($i ~ /^code\[/) col[n++] = i; next }
{ row = $0; if (all) show(row) }
END { if (!all) show(row) }
function show(r,    f, i) {
    split(r, f, "\t")
    for (i = 0; i < n; i++) c[i] = f[col[i]] + 0
    p = 0
    print term()
}
function term(    x, g, y) {
    x = c[p++]
    if (x == 1) {
        g = term(); y = term()
        if (g ~ /^λ/) g = "(" g ")"
        return g " " (index(y, " ") ? "(" y ")" : y)
    }
    if (x == 2) return "λ. " term()
    if (x == 3) return "S"
    if (x == 4) return "K"
    if (x == 5) return "I"
    if (x >= 20) return substr("abcdefghijklmnopqrstuvwxyz", x - 19, 1)
    return "v" (x - 10)
}
