#!/bin/sh
# ./build.sh        makes java/build/ndl.jar
# ./build.sh test   also runs the tests
exec sh "$(dirname "$0")/java/build.sh" "$@"
