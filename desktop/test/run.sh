#!/bin/bash
# Tests the desktop app against the simulators, in its own network and on an invisible screen.
# Needs a JDK, Blender, kwin_wayland, Xwayland, Pillow, busybox and bwrap.   Usage: [SPEAK=de] run.sh [result folder]
set -e
cd "$(dirname "$0")/.."
if [ -z "$MODE" ]; then
  BASE="$(realpath -m "${1:-$(mktemp -d)}")"
  export CLASSES="$BASE/classes"
  mkdir -p "$CLASSES"
  export AI="$PWD/ai:$(echo "$PWD"/ai/onnxruntime-*.jar)"
  javac --release 17 -encoding UTF-8 -cp "$AI" -d "$CLASSES" ../app/src/main/java/app/sumopilot/robot/*.java \
    src/app/sumopilot/desktop/*.java test/DesktopCheck.java
  mkdir -p "$CLASSES/app/sumopilot/desktop/lang" && cp src/app/sumopilot/desktop/lang/*.txt "$CLASSES/app/sumopilot/desktop/lang/"
  python3 test/texts.py
  for m in ${ONLY-language gamepad luna drive home lost silent band extras ball-still ball-circle ball-away ball-hide}; do  # side by side, each with its own robot, network and screen
    while [ "$(jobs -rp | wc -l)" -ge 4 ]; do wait -n; done  # but not too many, the robot must answer in time
    rm -rf "$BASE/$m"
    MODE=$m OUT="$BASE/$m" unshare -Urnm "$PWD/test/run.sh" &
  done
  wait
  for m in ${PATROL-patrol patrol-dark patrol-blind ai}; do  # these need the processor for themselves
    rm -rf "$BASE/$m"
    (
      FLAT="$(mktemp -u)"  # Blender only draws outside; its socket can be reached from the other network
      LP_NUM_THREADS=1 blender -b -t 1 --factory-startup -noaudio -P ../simulator/flat.py -- "$FLAT" > "$BASE/$m-flat.txt" 2>&1 &
      timeout 30 sh -c "until [ -S '$FLAT' ]; do sleep .2; done"
      FLAT="$FLAT" MODE=$m OUT="$BASE/$m" unshare -Urnm "$PWD/test/run.sh"
      kill $! 2>/dev/null; rm -f "$FLAT"
    ) &
  done
  wait
  cat "$BASE"/*/result.txt
  exit "$(grep -c ': OK' "$BASE"/*/result.txt | awk -F: '$2 != 1 {bad = 1} END {print bad + 0}')"
fi
mkdir -p "$OUT"/{shots,home,run,pad/input,pad/sys/js0/device/capabilities}
mount -t tmpfs tmpfs /tmp/.X11-unix  # the invisible screen needs its own
ip link set lo up
ip addr add 192.168.2.1/32 dev lo; ip addr add 10.0.0.55/32 dev lo
ip link add net0 type veth peer name net1; ip addr add 10.0.0.20/24 dev net0; ip link set net0 up; ip link set net1 up
export HOME="$OUT/home" XDG_RUNTIME_DIR="$OUT/run" FAKE="$OUT" PATH="$PWD/test:$PATH"
chmod 700 "$OUT/run"
unset WAYLAND_DISPLAY DISPLAY XAUTHORITY DBUS_SESSION_BUS_ADDRESS XDG_CONFIG_HOME XDG_DATA_HOME XDG_CACHE_HOME
BALL=; case $MODE in ball-*) BALL="--ball ${MODE#ball-} --delay 0.2";; esac
case $MODE in patrol*|ai) BALL="--flat $FLAT --delay 0.2";; esac
[ "$MODE" = patrol-dark ] && BALL="$BALL --lights-out 6"
[ "$MODE" = patrol-blind ] && BALL="$BALL --video-ends 6"
[ "$MODE" = extras ] && BALL="--files $OUT/shell/data/ftp --hurry 20"
[ "$MODE" = ball-circle ] && BALL="$BALL --turn-rate 2"
python3 ../simulator/sumo_simulator.py --bind 127.0.0.1 $BALL --log "$OUT/robot.jsonl" > "$OUT/robot.txt" 2>&1 &
if [ "$MODE" != lost ]; then
  python3 ../simulator/sumo_simulator.py --bind 10.0.0.55 > "$OUT/robot-home.txt" 2>&1 &
fi
python3 ../simulator/fake_robot_shell.py --bind "$([ "$MODE" = extras ] && echo 127.0.0.1 || echo 192.168.2.1)" --port 23 --ftp 21 --dir "$OUT/shell" > "$OUT/shell.txt" 2>&1 &
python3 - <<'P' > "$OUT/silent-robot.txt" 2>&1 &
import socket
s = socket.create_server(("127.0.0.2", 44444))
while True:
    c, _ = s.accept(); c.recv(999); c.sendall(b'{"status": 0, "c2d_port": 54321}\0'); c.close()
P
trap 'kill $(jobs -p) 2>/dev/null' EXIT
echo "7cdb000000000000 0 0 0 0" > "$OUT/pad/sys/js0/device/capabilities/key"
echo "3003f" > "$OUT/pad/sys/js0/device/capabilities/abs"
echo "Test Pad" > "$OUT/pad/sys/js0/device/name"
mkfifo "$OUT/pad/input/js0"
if [ "$MODE" = luna ]; then  # an Amazon Luna controller by Bluetooth, for the whole app
  echo "68db000000000000 0 0 0 0" > "$OUT/pad/sys/js0/device/capabilities/key"
  echo "30627" > "$OUT/pad/sys/js0/device/capabilities/abs"
  echo "Luna Gamepad" > "$OUT/pad/sys/js0/device/name"
  mount --bind "$OUT/pad/input" /dev/input
  mount --bind "$OUT/pad/sys" /sys/class/input
fi
LOG="$OUT/robot.jsonl"; [ "$MODE" = gamepad ] && LOG="$OUT/pad"
timeout 60 dbus-run-session -- kwin_wayland --virtual --xwayland --no-lockscreen --width 1400 --height 900 \
  --exit-with-session "java -Duser.language=${SPEAK:-en} -XX:ErrorFile=$OUT/crash.log -Duser.home=$HOME -Djava.util.prefs.userRoot=$HOME \
  -cp $CLASSES:$AI app.sumopilot.desktop.DesktopCheck $MODE $OUT/shots $LOG" > "$OUT/result.txt" 2> "$OUT/errors.txt" || true
if [ -e "$OUT/crash.log" ]; then sed -i "s/: OK$/: CRASHED, see crash.log/" "$OUT/result.txt"; fi
