#!/bin/bash
# Builds SumoPilot-Desktop.jar (any system with Java 17+) and, with "deb", a Debian package
# that brings its own Java.   Usage: build.sh [deb]
set -e
cd "$(dirname "$0")"
VERSION=2.1
# The network and the program that runs it are too big for the repository, so they are fetched once.
fetch() {
  [ -f "ai/$1" ] || curl -fL --retry 3 -o "ai/$1.part" "$2"
  [ -f "ai/$1" ] || { echo "$3  ai/$1.part" | sha256sum -c --quiet && mv "ai/$1.part" "ai/$1"; }
}
AI=ai/onnxruntime-1.32.0.jar
fetch onnxruntime-1.32.0.jar https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.32.0/onnxruntime-1.32.0.jar \
  5f14563a52ac9dd5166c18b18ce837fd7589d4834e76e4e552c7b053d4b0538c
fetch depth.onnx https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_quantized.onnx \
  fcf51f1b230362b28690bb9d1809bf0431f29cad20534e3f589bd7285547f20d
rm -rf build; mkdir -p build/classes build/input
javac --release 17 -encoding UTF-8 -cp "$AI" -d build/classes ../app/src/main/java/app/sumopilot/robot/*.java src/app/sumopilot/desktop/*.java
# The network and the program that runs it go into the same file, without debugging data.
(cd build/classes && jar --extract --file "../../$AI" ai ThirdPartyNotices.txt && rm -rf ai/onnxruntime/native/{linux-aarch64,*/*.dSYM})
cp ai/depth.onnx ai/LICENSES.txt build/classes/
mkdir -p build/classes/app/sumopilot/desktop/lang && cp src/app/sumopilot/desktop/lang/*.txt build/classes/app/sumopilot/desktop/lang/
echo "Enable-Native-Access: ALL-UNNAMED" > build/manifest.txt
pack() { jar --create --file "$1" --manifest build/manifest.txt --main-class app.sumopilot.desktop.Main -C build/classes .; }
pack ../SumoPilot-Desktop.jar
[ "$1" = deb ] || exit 0
rm -rf build/classes/ai/onnxruntime/native/{win,osx}-*
pack build/input/SumoPilot-Desktop.jar
java -Djava.awt.headless=true -cp build/classes app.sumopilot.desktop.Look build/SumoPilot.png
jpackage --type deb --name SumoPilot --linux-package-name sumopilot --app-version $VERSION --vendor SumoPilot --license-file ../LICENSE \
  --description "Control for the Parrot Jumping Sumo robot" --input build/input --main-jar SumoPilot-Desktop.jar \
  --icon build/SumoPilot.png --add-modules java.desktop,java.prefs,java.logging --java-options --enable-native-access=ALL-UNNAMED --linux-shortcut --linux-menu-group "Game;" \
  --about-url https://github.com/ynb-apt/SumoPilot --linux-deb-maintainer sumopilot@localhost --dest ..
