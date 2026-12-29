#!/bin/sh
# Compiles the app's thinking and these test tools into the folder $1.
cd "$(dirname "$0")/../.." || exit 1
mkdir -p "$1"
exec javac -nowarn -d "$1" -cp "$(echo desktop/ai/onnxruntime-*.jar)" app/src/main/java/app/sumopilot/robot/*.java desktop/src/app/sumopilot/desktop/DepthEye.java simulator/lab/*.java
