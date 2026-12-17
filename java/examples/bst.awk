# Draws the tree that examples/bst.ndl builds, from its table of results.
#
#   java -jar build/ndl.jar run examples/bst.ndl --steps 30 find=7 | awk -f examples/bst.awk
#
# It draws the last step. With -v all=1 it draws every step where something changed.
# Each node shows its key, then [its position in the arrays]; L and R mark left and right children.
BEGIN { FS = "\t" }

NR == 1 { for (c = 1; c <= NF; c++) col[$c] = c; next }

{
    if (all) {
        row = $0; sub(/^[^\t]*\t/, "", row)
        if (row != last) draw()
        last = row
    } else keep = $0
}

END { if (!all && keep != "") { $0 = keep; draw() } }

function v(name) { return $(col[name]) + 0 }

function draw(   n) {
    n = v("size")
    printf "t = %s   size %d   height %d\n", $1, n, v("height")
    if (n == 0) print "  (empty tree)"
    else {
        printf "  %g [0]\n", v("key[0]")
        below(0, "  ")
    }
    if (v("inserting")) printf "  inserting... (walking at depth %d)\n", v("depth")
    else if (!v("done")) printf "  searching... (at depth %d)\n", v("depth")
    else if (v("found")) printf "  search: found at depth %d\n", v("depth")
    else printf "  search: not in the tree (stopped at depth %d)\n", v("depth")
    print ""
}

# The children of node j, each line starting with pad.
function below(j, pad,   l, r) {
    l = v("left[" j "]"); r = v("right[" j "]")
    if (l >= 0) child(l, "L", pad, r >= 0)
    if (r >= 0) child(r, "R", pad, 0)
}

function child(j, side, pad, more) {
    printf "%s%s %s %g [%d]\n", pad, more ? "├─" : "└─", side, v("key[" j "]"), j
    below(j, pad (more ? "│    " : "     "))
}
