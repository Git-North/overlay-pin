#!/bin/sh
# Builds dist/overlay-pin.jar (needs a JDK 17+). Same steps as build.cmd.
set -e
cd "$(dirname "$0")"
rm -rf build
mkdir -p build/classes dist
javac --release 17 -d build/classes src/OverlayPin.java
jar --create --file dist/overlay-pin.jar --main-class OverlayPin -C build/classes .
echo "built $(pwd)/dist/overlay-pin.jar"
