<div align="center">

<img src="docs/img/icon.svg" alt="" width="96">

# SumoPilot

**Drive your Parrot Jumping Sumo again**<br>
A new app for Android and Linux, now that the official one is gone. No account, no cloud.

**English** · [Deutsch](README.de.md)

[Download](https://github.com/ynb-apt/SumoPilot/releases/latest) ·
[How it works](https://ynb-apt.github.io/SumoPilot/) (German) ·
[Full manual](docs/ANLEITUNG.md) (German)

[![Build](https://github.com/ynb-apt/SumoPilot/actions/workflows/build.yml/badge.svg)](https://github.com/ynb-apt/SumoPilot/actions/workflows/build.yml)
[![Licence: GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-55c878)](LICENSE)

<img src="docs/img/patrol.gif" alt="Left: camera picture and estimated depth. Right: the robot drives through a flat and draws a map of it." width="840">

<em>On patrol in a simulated flat. Left: the camera picture and how near things are (red is near).<br>
Right: the flat from above, with the map the robot draws in red (walls) and green (free floor).</em>

</div>

The Parrot Jumping Sumo is a small robot from 2014 that drives fast and jumps up to 80 cm. Parrot's
FreeFlight app is no longer available, so many of these robots are gathering dust. SumoPilot speaks their
Wi-Fi protocol directly and adds a few tricks they never had.

Both apps speak **English and German**. They follow the language of your device, and you can change it on the start
page. [More languages](#translate) are very welcome.

## Features

| | Android | Desktop |
|---|:-:|:-:|
| Live camera, driving, 90° and 180° turns, tricks, postures | ✓ | ✓ |
| High jump, long jump and kick | ✓ | ✓ |
| Photos and video recording | ✓ | ✓ |
| Gamepad | ✓ | ✓ (Linux) |
| Joins your home Wi-Fi, so you can drive through the whole house | ✓ | ✓ (Linux) |
| Tilt steering, recording and repeating a drive | ✓ | |
| **VR mode**: slide the phone into a headset and drive with a gamepad | ✓ | |
| **Patrol**: drives around by itself and avoids obstacles | | ✓ |
| **Map** of the room, drawn while driving, from the camera alone | | ✓ |
| Follows a coloured ball | | ✓ |
| Your own sounds, eye light effects | | ✓ |
| **AI control**: lets Claude and other AI assistants drive it over MCP | | ✓ |

The obstacle detection is a small neural network that runs on your computer. Pictures stay there unless you
turn on AI control.

<p align="center">
  <img src="docs/img/desktop-patrol-en.webp" alt="The desktop app on patrol, with the map on the left and free floor marked green" width="640">
</p>
<p align="center"><em>The desktop app on patrol, connected to the simulator. Green is what it takes for free floor.</em></p>

### What has been tried on a real robot?

- **Works:** connecting, driving, jumping, home Wi-Fi (a first attempt failed, the next one worked) and patrol.
- **Only tested in simulation so far:** ball following, own sounds, eye lights, the 5 GHz switch, AI control, VR mode
  and everything that is new since version 2.0, including the improved map and patrol. The first version of the map
  was wrong in a real home.

If you have a Jumping Sumo, [your report](https://github.com/ynb-apt/SumoPilot/issues/new/choose) helps a lot.
SumoPilot was made for the original Jumping Sumo. The Jumping Race and Jumping Night speak a similar
protocol, but nobody has tried them yet.

## Install

Everything is under [Releases](https://github.com/ynb-apt/SumoPilot/releases/latest).

- **Android 10 or newer:** open the `.apk` on your phone and allow the installation once.
- **Debian, Ubuntu and relatives:** `sudo apt install ./sumopilot_2.1_amd64.deb`. It brings its own Java.
- **Other systems with Java 17 or newer:** `java -jar SumoPilot-Desktop.jar`. Windows and macOS are untested. There
  you have to connect the computer to the robot's Wi-Fi yourself.

If a firewall is running, the robot must be allowed to answer: `sudo ufw allow 43210/udp`

## First drive

1. Insert the battery, switch the robot on and wait until both eyes stay lit.
2. Press **Connect** (desktop) or **Find robot** (Android) and choose the Wi-Fi `JumpingSumo-…` if asked.
3. Drive with the stick, <kbd>W</kbd><kbd>A</kbd><kbd>S</kbd><kbd>D</kbd> or a gamepad. Letting go stops the robot.
   <kbd>Space</kbd> or the red button is the emergency stop.

> [!WARNING]
> Keep fingers and faces away from the jumping arm. Block stairs before you start a patrol: neither the robot nor
> an AI recognises them reliably. The robot has no password, so anyone in the same Wi-Fi can control it.

### VR mode (Android)

Not tried with a real headset yet. Connect a gamepad to the phone, press **Start** on it (or **More → VR mode**) and
slide the phone into the headset. The robot has only one camera, so both eyes see the same picture, without depth.

<p align="center">
  <img src="docs/img/android-vr-en.webp" alt="VR mode: the camera picture side by side for both eyes, with battery, signal and speed" width="560">
</p>

- **D-pad:** left and right set the eye distance, up and down the picture size.
- **Press the left stick:** lens correction off, light or strong.
- **Select:** speed. **Start**, or tapping the screen twice, ends VR mode.

The picture lags a little and only has about 15 frames per second, which can make you feel sick. Sit down, start at
the slowest speed and stop as soon as you feel unwell.

### Controls of the desktop app

| | Keys | Gamepad |
|---|---|---|
| Drive and steer | <kbd>W</kbd><kbd>A</kbd><kbd>S</kbd><kbd>D</kbd>, arrow keys | left stick, triggers |
| **STOP** | <kbd>Space</kbd> | B |
| Slow · medium · fast | <kbd>1</kbd> <kbd>2</kbd> <kbd>3</kbd> | D-pad up and down |
| High jump · long jump | <kbd>H</kbd> <kbd>J</kbd> | A · X |
| Load or release the spring | <kbd>F</kbd> | Y |
| Turn left · right · around | <kbd>Q</kbd> <kbd>E</kbd> <kbd>R</kbd> | LB · RB · press right stick |
| Patrol · follow a ball · map | <kbd>U</kbd> <kbd>B</kbd> <kbd>K</kbd> | menu · – · D-pad left |
| Photo · video | <kbd>P</kbd> <kbd>V</kbd> | D-pad right · – |
| Posture · tricks · more | <kbd>G</kbd> <kbd>T</kbd> <kbd>M</kbd> | |
| Help | <kbd>F1</kbd> | |

## Let an AI drive

SumoPilot contains an [MCP](https://modelcontextprotocol.io) server. An assistant like Claude can look through the
camera, read the map, drive, turn, jump and start a patrol.

1. Bring the robot into your home Wi-Fi. In the robot's own network your computer has no internet.
2. In the desktop app: **More → AI control → The AI may drive**. This is off after every start.
3. Add the server once, for example to Claude Code, and restart it:

```bash
claude mcp add --scope user sumopilot -- /opt/sumopilot/bin/SumoPilot --mcp
```

Then ask something like “Take the Sumo for a drive and tell me what you see.” The app still brakes for obstacles it
recognises, and STOP locks the AI out. While this is on, camera pictures go to the provider of your AI.

## Build and test

```bash
./gradlew assembleDebug     # Android, needs the Android SDK
desktop/build.sh deb        # desktop, needs JDK 17+; fetches the neural network on the first run
```

You don't need a robot to work on SumoPilot. `python3 simulator/sumo_simulator.py` pretends to be one, including
camera picture, and `simulator/lab/` drives through made-up flats to measure map and patrol. The
[manual](docs/ANLEITUNG.md#ohne-roboter-testen) explains the details and the source files.

Good first contributions: another language, bringing patrol and map to the phone, tests on Windows and macOS,
and reports from real robots.

### Translate

- **Desktop:** copy [`lang/de.txt`](desktop/src/app/sumopilot/desktop/lang/de.txt), translate the lines that begin with `=`
  and add the language to `LANGUAGES` in [`Text.java`](desktop/src/app/sumopilot/desktop/Text.java).
  `python3 desktop/test/texts.py` shows what is still missing.
- **Android:** copy [`values-de/strings.xml`](app/src/main/res/values-de/strings.xml) to `values-xx/`, translate it, and add the
  language to `languages` in [`values/strings.xml`](app/src/main/res/values/strings.xml) and to `LANGUAGES` in
  [`MainActivity.java`](app/src/main/java/app/sumopilot/MainActivity.java).

## Thanks

The protocol was worked out with the help of [node-sumo](https://github.com/forgeByAcision/node-sumo),
[sumo-py](https://github.com/quva-lab/sumo-py), [libsumo](https://github.com/iloreen/libsumo) and Parrot's published
[ARSDK command list](https://github.com/Parrot-Developers/arsdk-xml). Obstacle detection uses
[Depth Anything V2 Small](https://github.com/DepthAnything/Depth-Anything-V2) (Apache 2.0) and
[ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT).

SumoPilot is free software under the [GPL-3.0](LICENSE). It is an independent project and not affiliated with
Parrot. “Parrot” and “Jumping Sumo” are names of their respective owner.
