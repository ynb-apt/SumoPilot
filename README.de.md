<div align="center">

<img src="docs/img/icon.svg" alt="" width="96">

# SumoPilot

**Fahr deinen Parrot Jumping Sumo wieder**<br>
Eine neue App für Android und Linux, seit es die offizielle nicht mehr gibt. Ohne Konto, ohne Cloud.

[English](README.md) · **Deutsch**

[Download](https://github.com/ynb-apt/SumoPilot/releases/latest) ·
[So funktioniert es](https://ynb-apt.github.io/SumoPilot/) ·
[Ausführliche Anleitung](docs/ANLEITUNG.md)

<img src="docs/img/patrol.gif" alt="Links Kamerabild und geschätzte Entfernung, rechts fährt der Roboter durch eine Wohnung und zeichnet eine Karte." width="840">

<em>Patrouille in einer simulierten Wohnung. Links das Kamerabild und die geschätzte Entfernung (rot ist nah).<br>
Rechts die Wohnung von oben mit der Karte des Roboters: Wände rot, freier Boden grün.</em>

</div>

Der Parrot Jumping Sumo ist ein kleiner Roboter von 2014, der schnell fährt und bis zu 80 cm springt. Parrots App
FreeFlight gibt es nicht mehr, deshalb verstauben viele dieser Roboter. SumoPilot spricht direkt ihre WLAN-Sprache
und bringt ihnen Neues bei. Beide Apps
sprechen Deutsch und Englisch.

## Funktionen

| | Android | Computer |
|---|:-:|:-:|
| Kamerabild, Fahren, Drehen um 90° und 180°, Tricks, Haltungen | ✓ | ✓ |
| Hochsprung, Weitsprung und Kicken | ✓ | ✓ |
| Fotos und Videos | ✓ | ✓ |
| Gamepad | ✓ | ✓ (Linux) |
| Haus-WLAN: im ganzen Haus fahren | ✓ | ✓ (Linux) |
| Kipp-Lenkung, Fahrt merken und wiederholen | ✓ | |
| **VR-Modus**: Handy ins Headset schieben und mit dem Gamepad fahren | ✓ | |
| **Patrouille**: fährt selbst umher und weicht aus | | ✓ |
| **Karte** vom Raum, nur aus dem Kamerabild | | ✓ |
| Ball verfolgen | | ✓ |
| Eigene Töne, Lichteffekte der Augen | | ✓ |
| **KI-Steuerung** über MCP, zum Beispiel mit Claude | | ✓ |

Hindernisse erkennt eine kleine KI auf deinem Computer. Bilder bleiben dort, solange du die KI-Steuerung nicht
einschaltest.

<p align="center">
  <img src="docs/img/desktop-patrol.webp" alt="Die Computer-App auf Patrouille, links die Karte, freier Boden grün" width="640">
</p>
<p align="center"><em>Die Computer-App auf Patrouille, verbunden mit dem Simulator.</em></p>

### Was ist am echten Roboter erprobt?

- **Klappt:** Verbinden, Fahren, Springen, Haus-WLAN (ein erster Versuch schlug fehl, der nächste klappte) und
  Patrouille.
- **Bisher nur simuliert:** Ball verfolgen, eigene Töne, Augen, 5-GHz-Umschaltung, KI-Steuerung, VR-Modus und alles
  Neue seit Version 2.0, auch die verbesserte Karte und Patrouille. Die erste Fassung der Karte war in einer echten Wohnung falsch.

Hast du einen Jumping Sumo? Dann hilft [dein Bericht](https://github.com/ynb-apt/SumoPilot/issues/new/choose) sehr.

## Installieren

Alles liegt unter [Releases](https://github.com/ynb-apt/SumoPilot/releases/latest).

- **Android ab Version 10:** die `.apk` auf dem Handy öffnen und die Installation einmal erlauben.
- **Debian, Ubuntu und Verwandte:** `sudo apt install ./sumopilot_2.1_amd64.deb`
- **Andere Systeme mit Java ab 17:** `java -jar SumoPilot-Desktop.jar`. Windows und macOS sind nicht getestet.

Läuft eine Firewall, muss der Roboter antworten dürfen: `sudo ufw allow 43210/udp`

Danach Roboter einschalten, warten, bis beide Augen leuchten, und „Verbinden“ (Computer) oder „Roboter suchen“ (Handy)
drücken. Alles Weitere, auch Tasten und KI-Steuerung, steht in der [Anleitung](docs/ANLEITUNG.md).

> [!WARNING]
> Finger und Gesicht vom Sprungarm fernhalten. Vor einer Patrouille Treppen absperren, er erkennt sie nicht
> zuverlässig. Der Roboter hat keinen Passwortschutz: Wer im selben WLAN ist, kann ihn steuern.

## Mitmachen

Man braucht keinen Roboter: `python3 simulator/sumo_simulator.py` spielt einen. Gesucht sind vor allem weitere
[Sprachen](README.md#translate), Patrouille und Karte fürs Handy, Tests unter Windows und macOS und Berichte von echten Robotern.

SumoPilot ist freie Software unter der [GPL-3.0](LICENSE), ein unabhängiges Projekt und nicht mit Parrot verbunden.
Quellen und Dank stehen in der [englischen Fassung](README.md#thanks).
