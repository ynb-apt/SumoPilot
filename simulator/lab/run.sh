#!/bin/sh
# run.sh <compiled classes> <class> <arguments>
P="$(dirname "$0")/../../desktop/ai"; C=$1; shift
exec java -Xmx3g --enable-native-access=ALL-UNNAMED -cp "$P:$(echo "$P"/onnxruntime-*.jar):$C" "$@"
