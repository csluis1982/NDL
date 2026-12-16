#!/bin/sh
# ./build.sh        makes build/ndl.jar
# ./build.sh test   also runs the tests
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build/classes build/tests
javac --release 17 -encoding UTF-8 -d build/classes src/ndl/*.java
jar --create --file build/ndl.jar --main-class ndl.Main -C build/classes .
echo "Built build/ndl.jar"
if [ "$1" = test ]; then
    javac --release 17 -encoding UTF-8 -cp build/classes -d build/tests test/ndl/*.java
    java -cp build/classes:build/tests ndl.Tests
fi
