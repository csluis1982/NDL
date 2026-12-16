#!/bin/sh
# Starts the SKI terminal: type lambda terms, watch the NDL SKI machine run them.
#   examples/ski_term.sh
# It compiles examples/ski.ndl to C, builds that and the terminal (examples/ski_term.c)
# into build/, and starts the terminal. It rebuilds only what changed.
#
# The terminal's machine holds 128 codes, so bigger terms fit than in the editor (64).
# Choose another size with SKI_ROOM, e.g.  SKI_ROOM=192 examples/ski_term.sh
# (a bigger machine takes longer to build, and each step takes longer).
set -e
cd "$(dirname "$0")/.."
room=${SKI_ROOM:-128}
[ -f build/ndl.jar ] || ./build.sh
machine=build/ski$room
if [ ! -x $machine ] || [ examples/ski.ndl -nt $machine ] || [ build/ndl.jar -nt $machine ]; then
    echo "Building the SKI machine with room for $room codes (the first time takes up to a minute)..."
    sed "s/^const N = [0-9]*;/const N = $room;/" examples/ski.ndl > $machine.ndl
    grep -q "^const N = $room;" $machine.ndl || { echo "cannot find 'const N = ...;' in ski.ndl"; exit 1; }
    java -jar build/ndl.jar compile $machine.ndl $machine.c > /dev/null
    cc -O2 -ffp-contract=off -o $machine $machine.c -lm -lpthread
fi
if [ ! -x build/ski_term ] || [ examples/ski_term.c -nt build/ski_term ]; then
    cc -O2 -o build/ski_term examples/ski_term.c
fi
# rlwrap, if you have it, gives the prompt history and arrow keys.
if command -v rlwrap > /dev/null; then exec rlwrap build/ski_term $machine $room; fi
exec build/ski_term $machine $room
