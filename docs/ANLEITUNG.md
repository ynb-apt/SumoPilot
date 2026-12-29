# Anleitung zu SumoPilot

Wie das alles zusammenspielt, zeigt mit Bildern die [Erklärseite](https://ynb-apt.github.io/SumoPilot/).

App für Android (ab Version 10) und für den Computer zum Steuern des Parrot Jumping Sumo. Sie
ersetzt die eingestellte Parrot-App, braucht kein Internet und kein Konto.

Die ersten Abschnitte beschreiben das Handy; was am Computer anders ist, steht unter
[Am Computer](#am-computer).

## Installieren

`SumoPilot.apk` aufs Handy kopieren und dort öffnen (Android fragt einmal, ob Apps aus
dieser Quelle erlaubt sind), oder mit USB-Debugging:

```bash
adb install -r SumoPilot.apk
```

## Fahren

1. Akku einsetzen, Roboter einschalten, auf dauerhaft leuchtende Augen warten.
2. In der App „Roboter suchen“ antippen und das WLAN `JumpingSumo-…` auswählen.
   Taucht es nicht auf (z. B. weil es umbenannt wurde): in den WLAN-Einstellungen selbst
   verbinden und dann „Im aktuellen WLAN suchen“ antippen.
3. Links der Fahrhebel, rechts Sprünge, Drehungen, Haltung und Tricks. Loslassen hält an.

**Vorsicht beim Springen:** Der Sprungarm schlägt kräftig aus. Finger und Gesicht weghalten.
„STOPP“ hält Räder, Tricks und Sprungmotor an.

### Springen und Kicken

- Hochsprung nur in der Haltung „Springen“, Weitsprung in „Springen“ oder „Kicken“. In der
  falschen Haltung wechselt die App zuerst in die Sprunghaltung und springt dann von selbst.
- Der Roboter spannt zuerst die Feder, der Sprung kommt also erst nach ein paar Sekunden.
  Mit „Feder spannen“ geht das vorab.
- „Kicken“: erster Tipp spannt, zweiter Tipp tritt zu.
- Bei schwachem Akku und solange man ihn in der Hand hält, springt der Roboter nicht.
- Laut Parrot-Anleitung kann der erste Weitsprung einen vorherigen Hochsprung brauchen.

Akku laut Parrot: etwa 1,5 bis 2 Stunden laden (LED rot, danach grün), rund 20 Minuten fahren.

Fotos sind Standbilder aus dem Kamerabild und landen in der Galerie unter `Pictures/SumoPilot`.

„Video“ nimmt das Kamerabild ohne Ton auf und speichert es unter `Movies/SumoPilot`.

### Unter „Mehr“

- **Lautstärke** und **Stimme** (Normal, Roboter, Insekt, Monster)
- **Kipp-Lenkung:** Hebel vor/zurück gibt Gas, das Handy wie ein Lenkrad kippen lenkt.
- **Fahrt merken:** zeichnet Fahren, Sprünge und Tricks auf und spielt sie wieder ab. Der
  Roboter weiß nicht, wo er ist; er wiederholt nur die Befehle. Die Fahrt geht beim Trennen verloren.

### Gamepad

Per Bluetooth mit dem Handy verbinden, mehr ist nicht nötig. Linker Stick fährt, die hinteren
Schultertasten geben Gas und bremsen, L1/R1 drehen um 90°, A springt hoch, X weit, Y spannt die
Feder, B ist STOPP (Bezeichnungen wie beim Xbox-Gamepad). „Select“ wechselt das Tempo.

### VR-Modus

Noch nicht mit einem echten Headset erprobt. Für Headsets, in die man das Handy schiebt. Erst das Gamepad
verbinden, dann „Mehr“ → „VR-Modus“ oder „Start“ am Gamepad drücken und das Handy einlegen. Beide Augen sehen
dasselbe Bild, denn der Roboter hat nur eine Kamera; räumlich wirkt es deshalb nicht. Den Kopf zu drehen
bewegt nichts, gelenkt wird mit dem Gamepad.

![VR-Modus: dasselbe Kamerabild für beide Augen](img/android-vr.webp)

| Gamepad | |
|---|---|
| Steuerkreuz links, rechts | Augenabstand: so einstellen, dass aus zwei Bildern eins wird |
| Steuerkreuz hoch, runter | Bildgröße |
| linken Stick drücken | Linsenausgleich aus, leicht, stark: so wählen, dass gerade Kanten gerade aussehen |
| Select | Tempo |
| Start | VR-Modus beenden (auch: zweimal auf den Bildschirm tippen oder „Zurück“) |

Die Einstellungen bleiben gespeichert. Das Bild kommt etwas verspätet und nur etwa 15-mal je Sekunde, dabei
kann einem schwindelig werden: im Sitzen fahren, mit Tempo 1 anfangen und beim ersten Unwohlsein aufhören.

## Am Computer

Debian, Ubuntu und Verwandte (bringt alles mit, erscheint im Startmenü unter „Spiele“):

```bash
sudo apt install ./sumopilot_2.1_amd64.deb
```

Überall sonst mit Java 17 oder neuer: `java -jar SumoPilot-Desktop.jar`.

**Firewall:** Der Roboter schickt seine Daten von sich aus an UDP-Port 43210. Läuft eine Firewall,
muss sie das einmalig erlauben, bei `ufw`:

```bash
sudo ufw allow 43210/udp
```

Rückgängig: `sudo ufw delete allow 43210/udp`.

**Verbinden:** „Verbinden“ sucht den Roboter erst im aktuellen Netz (Haus-WLAN). Ist er dort nicht,
wechselt die App unter Linux (NetworkManager) selbst ins WLAN des Roboters und beim Trennen oder
Beenden zurück; solange ist das Internet über WLAN weg. Reißt die Verbindung ab, versucht die App
etwa 45 Sekunden lang, sie wiederherzustellen. Unter Windows und
macOS den Computer zuerst selbst mit `JumpingSumo-…` verbinden. Dort ist die App nicht getestet,
Gamepad und „Haus-WLAN“ einrichten gibt es nur unter Linux.

| Taste | Wirkung |
|---|---|
| W A S D oder Pfeile | fahren, Loslassen hält an |
| Leertaste | STOPP |
| 1 2 3 | Tempo |
| H / J | hoch / weit springen, geht vorher selbst in Sprunghaltung (in der Haltung „Kicken“ tritt J zu) |
| F | Feder spannen oder entspannen |
| Q / E / R | 90° links / 90° rechts / umdrehen |
| G / T / M | Haltung / Tricks / Mehr |
| N | hupen |
| P / V | Foto / Video starten und beenden |
| B | Ball verfolgen starten und beenden |
| U | Patrouille starten und beenden |
| K | Karte vom Raum zeichnen, an / aus |
| F11 / Esc | Vollbild an / aus |
| I | Messwerte zu Bild und Verbindung |
| F1 | Hilfe |

Der Fahrhebel geht auch mit der Maus. Statt der Kipp-Lenkung gibt es die Tastatur. Verliert das
Fenster den Fokus, hält der Roboter an. Fotos landen im Bilder-, Videos (AVI) im Videos-Ordner,
jeweils unter `SumoPilot`.

### Gamepad am Computer

Nur unter Linux. Den Controller in den Bluetooth-Einstellungen verbinden (oder per USB anstecken), die App
erkennt ihn auch während sie läuft und zeigt seinen Namen. Die Belegung folgt der Beschriftung von Luna und Xbox;
mit angeschlossenem Gamepad steht sie auch in der Hilfe (F1).

| Taste | Wirkung |
|---|---|
| Linker Stick | fahren und lenken, gedrückt: hupen |
| Rechter Stick | lenken, gedrückt: umdrehen |
| RT / LT | Gas / rückwärts |
| B | STOPP |
| A / X | hoch / weit springen |
| Y | Feder spannen oder entspannen |
| LB / RB | 90° links / rechts |
| Menü (☰) | auf der Startseite: verbinden; beim Fahren: Patrouille starten und beenden |
| Steuerkreuz oben / unten | schneller / langsamer |
| Steuerkreuz links / rechts | Karte an oder aus / Foto |

- Das Fenster der App muss vorn sein, sonst reagiert der Roboter nicht.
- Trennt sich der Controller, hält der Roboter an.
- Der Luna-Controller ist über Bluetooth vorgesehen („Luna Gamepad“). Getestet ist er bisher nur nachgestellt,
  mit der Tastenliste der SDL-Bibliothek. Die Tasten mit Luna-Zeichen, Mikrofon und Kreispfeil haben keine Funktion.

### Bild und Verzögerung

Die Kamera schickt 640 × 480 Punkte und etwa 15 Bilder pro Sekunde, mehr gibt sie nicht her.

- „Mehr“ → „Bild verbessern“ (an) schärft, entrauscht und hellt dunkle Räume auf. Fotos und Videos
  speichert die App unverändert.
- Ruckelt es: „Mehr“ → „WLAN-Band“ → „5 GHz“. Dort funken meist weniger Nachbarn dazwischen, die
  Reichweite ist aber kleiner. Die Verbindung bricht dabei kurz ab. Das ist noch nicht am echten Roboter
  erprobt; der Computer muss 5 GHz können. Zurück geht es im selben Menü.
- Die Taste I zeigt Signal, Antwortzeit, Bilder pro Sekunde und verlorene Bilder.

### Patrouille

Bisher nur am Computer. „Selbst fahren“ → „Patrouille“ (Taste U):
Der Roboter fährt umher und weicht Hindernissen aus. Grün eingefärbt ist, was er für freien Boden hält.

- Eine kleine KI schätzt aus dem Kamerabild, was nah und was fern ist. Sie läuft nur auf diesem
  Computer, Bilder verlassen ihn nicht.
- **Treppen und Absätze vorher absperren**, er erkennt sie nicht zuverlässig. Dabeibleiben.
- Glas, Spiegel, Kabel und sehr dünne Beine kann er übersehen. Alle paar Sekunden prüft er, ob er
  vorwärtskommt; sonst fährt er zurück und dreht ab.
- Ist es zu dunkel oder kommt kein Bild, wartet er.
- STOPP, Lenken, jede andere Aktion oder ein Wechsel in ein anderes Fenster bricht ab. Foto, Video
  und Tempo (1 bis 3) gehen auch unterwegs. Mit Tempo 1 anfangen.
- Er merkt sich, wo er schon war. Findet er beim Umherfahren eine Weile nichts Neues, fährt er gezielt dorthin, wo er
  noch nicht war, auch durch offene Türen. War er überall, geht es dorthin, wo er am längsten nicht war. Die Karte entsteht dafür immer mit, auch wenn sie
  ausgeblendet ist. Ist sie eingeblendet, zeigt eine gestrichelte Linie dann sein nächstes Ziel.
- Er rechnet mit seiner ganzen Breite samt Rädern und hält an den Seiten etwa 8 cm Abstand. Hängt ein Rad fest, merkt
  er es nach etwa zwei Sekunden und fährt ein Stück weg.
- „Schnell“ fährt bis zu 62 % des höchsten Tempos und dreht schneller, aber nur, wo mindestens 1,5 Meter in einer
  Breite von 50 cm frei sind. Sonst fährt er wie „Mittel“. In engen Zimmern ist der Unterschied deshalb klein.
  Niedrige Dinge erkennt er erst ab 75 cm.
- Vor Hindernissen wird er langsamer, und ebenso, wenn der Computer zu beschäftigt ist und nur wenige
  Bilder pro Sekunde schafft.

### Karte vom Raum

Bisher nur am Computer. Am echten Roboter war die erste Fassung (1.9) noch falsch; die verbesserte ist dort noch nicht
erprobt. Bei der Patrouille entsteht die Karte von
selbst, beim eigenen Fahren mit der Taste K (oder „Selbst fahren“ → „Karte vom Raum zeichnen“).

- Der Pfeil ist der Roboter, der Kreis der Start, die Linie der Fahrweg. Ein Kästchen ist 1 Meter.
- **Speichern** legt die Karte als Bild (PNG) mit Maßstab und Legende im Bilder-Ordner unter `SumoPilot`
  ab. „Neu“ fängt von vorn an. „Zu“ blendet sie aus und hört auf zu zeichnen, die Karte bleibt aber erhalten,
  bis die App beendet wird.
- Der Roboter meldet nicht, wo er ist. Die App erkennt auffällige Stellen im Kamerabild wieder
  (Bilder, Bücher, Kanten, Muster) und errechnet daraus den Standort. Wie weit er sich dreht, liest sie aus der
  Verschiebung des ganzen Bildes ab. Auch die Verzögerung des WLANs misst sie selbst. Kommt er an eine bekannte
  Stelle, korrigiert sie den ganzen Weg, dabei kann die Karte einen Ruck machen.
- Steht „Standort nur geschätzt“ und der Pfeil ist hohl, sieht er gerade nichts Bekanntes, etwa vor einer
  kahlen Wand. Dann zählen nur die Fahrbefehle.
- Hochheben und woanders absetzen: Er findet sich oft wieder, sobald er etwas Bekanntes sieht. Klappt das
  nicht, „Neu“ drücken.
- In vier nachgestellten Fahrten (je eine Minute) lag der Standort im Mittel 11 bis 31 cm daneben, höchstens 67 cm. Die Karte
  ist dabei bis zu 11 % zu groß, und etwa die Hälfte der gezeichneten Wände liegt höchstens 10 cm daneben.
  **Zum Ausmessen taugt die Karte nicht.** Der echte Roboter kann davon abweichen.
- So wird sie gut: helles Licht, Tempo 1 oder 2, ein paar Minuten, und mehrmals an denselben Stellen vorbei.
- Alles wird auf diesem Computer berechnet, Bilder und Karte verlassen ihn nicht.

### KI-Steuerung

Eine KI wie Claude kann den Roboter über einen MCP-Server steuern: Kamerabild und Karte ansehen, fahren, drehen,
Patrouille, springen, Haltung, Tricks, hupen, Augen und anhalten. Geprüft ist das nur mit einem nachgestellten Roboter
und einem Testprogramm, noch nicht mit Claude selbst.

1. Den Roboter ins [Haus-WLAN](#haus-wlan) bringen. In seinem eigenen WLAN hat der Computer kein Internet, eine KI in
   der Cloud braucht es aber.
2. Verbinden, dann „Mehr“ → „KI-Steuerung“ → „KI darf steuern“. Das ist nach jedem Start aus.
3. Einmalig „Mehr“ → „KI-Steuerung“ → „Befehl zum Einrichten kopieren (Claude Code)“, im Terminal ausführen und
   Claude Code neu starten. Andere MCP-Programme starten `/opt/sumopilot/bin/SumoPilot --mcp`.

- SumoPilot muss offen und verbunden sein. Oben im Fenster steht, was die KI gerade macht.
- STOPP, Leertaste oder B am Gamepad halten an und sperren die KI aus, bis man sie wieder erlaubt.
- Eine Fahrt dauert höchstens 5 Sekunden, eine Patrouille höchstens 10 Minuten. Vor erkannten Hindernissen bremst die
  App selbst. **Treppen, Glas und Kabel erkennen weder App noch KI zuverlässig:** absperren und dabeibleiben.
- Die Kamerabilder und die Karte gehen dabei an den Anbieter der KI. Ohne KI-Steuerung verlassen sie den Computer nicht.

### Ball verfolgen

Bisher nur am Computer, und noch nicht am echten Roboter erprobt. „Selbst fahren“ → „Ball verfolgen“ (Taste B), dann im
Kamerabild auf den Ball. Der Roboter fährt hinterher und wartet kurz davor.

- Er folgt der Farbe. Am besten geht ein kräftig bunter Ball bei gutem Licht; weiße, graue und
  schwarze Dinge gehen nicht.
- STOPP, Lenken, jede andere Aktion oder ein Wechsel in ein anderes Fenster bricht ab.
- Verschwindet der Ball, fährt er nicht weiter. Rollte der Ball seitlich weg, dreht er sich kurz
  hinterher. Nach 20 Sekunden ohne Ball endet das Verfolgen.
- Das Tempo stellen die Tasten 1 bis 3 ein; mit 1 anfangen.
- **Hindernisse und Treppen erkennt er nicht.** Nur auf freier Fläche benutzen und dabeibleiben.

## Ton

Der Jumping Sumo hat einen Lautsprecher für seine eingebauten Geräusche; Lautstärke und Stimme
stehen unter „Mehr“. Ein Mikrofon zum Mithören gibt es nicht: Parrots
[Befehlsliste](https://github.com/Parrot-Developers/arsdk-xml/blob/master/xml/common.xml) sieht die
Tonübertragung nur für die Nachfolger Jumping Night und Jumping Race vor.

**Eigene Töne** (am Computer, noch nicht am echten Roboter erprobt): „Mehr“ → „Eigene Töne“, Anlass
wählen, Datei wählen. WAV geht immer, MP3 und andere, wenn `ffmpeg` installiert ist.

- Der Roboter kann nur Dateien zu festen Anlässen abspielen. Ein eigener Ton ersetzt deshalb einen
  eingebauten: Hupe, Springen, Feder spannen, Herunterfallen, Drehen oder Akku schwach.
- **Hupe** (Taste N) ist das Geräusch beim Wechsel der Haltung. Die App fordert dazu die Haltung an, die er
  schon hat.
- Höchstens 10 Sekunden. Der Lautsprecher klingt wie ein Telefon (8 kHz), Stimmen und Effekte gehen
  besser als Musik.
- Die Töne bleiben auch nach dem Ausschalten. „Alle Originaltöne zurück“ stellt den alten Zustand
  her; die Originale bleiben dafür auf dem Roboter.

## Augen

Am Computer, noch nicht am echten Roboter erprobt: „Mehr“ → „Augen“ → am hellsten, gedimmt, aus, rot, blinken,
Wechselblinker oder pulsieren.

- Das Grün leuchtet ab Werk schon auf der höchsten Stufe. „Am hellsten“ schaltet Rot dazu, mehr Licht
  gibt es nicht. Ein Scheinwerfer sind die Augen nicht.
- Der Roboter nimmt Befehle für die Augen nur in Lichtprogrammen an und kann währenddessen nicht fahren. Die App
  beendet das Programm deshalb beim Losfahren und setzt es im Stand nach kurzer Zeit fort.
- Nach STOPP oder dem Ausschalten leuchten die Augen wieder normal.

## Haus-WLAN

Am echten Roboter erprobt: Er ließ sich im ganzen Haus steuern. Ein früherer Versuch schlug fehl, die
Ursache ist unbekannt. Klappt es einmal nicht: Roboter aus- und einschalten und noch einmal versuchen.

1. Roboter normal einschalten, in der App „Haus-WLAN“ öffnen, Name und Passwort eingeben.
2. „Einwählen“ antippen und das WLAN `JumpingSumo-…` auswählen.
3. Der Roboter wechselt ins Haus-WLAN, die App sucht ihn dort. Das Handy muss im selben WLAN sein.

- Der Wechsel gilt nur bis zum Ausschalten. Danach ist der Roboter wieder wie vorher; auf ihm
  bleibt nur die Protokolldatei `/data/sumopilot.log`.
- Klappt das Einwählen nicht, startet er nach spätestens gut einer Minute von selbst neu, und die App
  gibt nach 100 Sekunden auf. Danach zeigt „Fehlerbericht“, woran es lag. Er enthält den WLAN-Namen,
  aber weder Passwort noch Schlüssel.
- Es braucht WPA2 (oder WPA2/WPA3 gemischt). Gastnetze trennen die Geräte oft voneinander, dann
  findet die App den Roboter nicht.
- Der Roboter hat keinerlei Passwortschutz. Wer im selben WLAN ist, kann ihn steuern und den
  WLAN-Schlüssel auslesen. Beim Einrichten läuft der Schlüssel (nicht das Passwort) kurz durch das
  offene Roboter-WLAN; damit könnte sich jemand in Funkreichweite im Haus-WLAN anmelden.

## Selbst bauen

```bash
./gradlew assembleDebug
```

Der Pfad zum Android-SDK steht in `local.properties`. Die Computer-App baut `desktop/build.sh deb`
(ohne `deb` nur die JAR-Datei).

## Ohne Roboter testen

`simulator/sumo_simulator.py` spielt einen Jumping Sumo samt Kamerabild (braucht Pillow):

```bash
python3 simulator/sumo_simulator.py
```

Im Emulator die App mit der Adresse des Rechners starten und „Roboter suchen“ antippen:

```bash
adb shell am start -n app.sumopilot/.MainActivity --es host 10.0.2.2
```

`simulator/SimulatorCheck.java` schickt alle Befehle ohne Handy durch; mit `--loss 0.15`
verliert der Simulator dabei absichtlich 15 % der Pakete.

`simulator/fake_robot_shell.py` stellt die Linux-Konsole des Roboters nach, um das Einwählen ins
Haus-WLAN samt Fehlerfällen zu testen (braucht `busybox` und `bwrap`), und mit `--ftp` auch seinen Dateispeicher.

`desktop/test/run.sh` bedient die Computer-App automatisch, mit nachgestelltem Roboter, WLAN und
Gamepad, in einem eigenen Netz und auf einem unsichtbaren Bildschirm.

### Fahrten nachstellen

`simulator/lab/` prüft Karte und Patrouille ohne Roboter in erfundenen Wohnungen. Die Kamera dort ist den echten
Aufnahmen nachempfunden: Neigung, Verzerrung, Rauschen, Verwischen und Verzögerung.

```bash
simulator/lab/build.sh /tmp/lab
```

| Aufruf mit `simulator/lab/run.sh /tmp/lab app.sumopilot.robot.…` | Zweck |
|---|---|
| `Quick 1 12 2 60 explore` | 12 Wohnungen, Tempo 2 (0 bis 2), je 60 Sekunden, ohne KI und deshalb schnell |
| `Drive 1 1 90 /tmp/lab record` | eine Fahrt mit der echten KI; schreibt Weg, Karte und Aufzeichnung |
| `Story /tmp/lab/1-1.rec /tmp/lab 12` | macht aus einer Aufzeichnung Bilder zum Erklären |
| `Replay /tmp/lab/1-1.rec` | rechnet die Karte aus einer Aufzeichnung neu und vergleicht sie mit der Wohnung |

## Aufbau

| Datei | Aufgabe |
|---|---|
| `robot/Protocol.java` | Konstanten und Paketformat (ARSDK3) |
| `robot/SumoClient.java` | Verbindung, Befehle, Bestätigungen, Ereignisse |
| `robot/VideoAssembler.java` | setzt die Kamerabilder zusammen |
| `robot/HomeWifi.java` | schickt den Roboter ins Haus-WLAN |
| `robot/RobotShell.java`, `RobotFtp.java` | Konsole und Dateispeicher des Roboters |
| `robot/Sounds.java` | eigene Töne: umwandeln, austauschen, zurücksetzen |
| `robot/Lights.java` | Lichtprogramme für die Augen |
| `robot/Finder.java` | sucht den Roboter im WLAN |
| `robot/FloorView.java` | erkennt im Tiefenbild den freien Boden |
| `robot/PatrolPilot.java` | fährt die Patrouille und weicht aus |
| `robot/Explorer.java` | sucht das nächste Ziel, an dem die Patrouille noch nicht war |
| `desktop/…/DepthEye.java`, `desktop/ai/` | die KI für das Tiefenbild und ihre Lizenzen |
| `simulator/flat.py` | nachgestellte Wohnung für die Tests (braucht Blender) |
| `robot/Landmarks.java` | findet auffällige Stellen im Bild und erkennt sie wieder |
| `robot/Compass.java` | liest aus dem Bild, wie weit sich der Roboter gedreht hat |
| `robot/Orders.java` | merkt sich die Fahrbefehle und misst ihre Verzögerung |
| `robot/RoomMapper.java` | errechnet daraus Weg und Standort |
| `robot/RoomMap.java` | die Karte: frei, Wand, unbekannt |
| `desktop/…/Mapping.java`, `MapPicture.java` | Karte im Hintergrund berechnen, zeichnen und speichern |
| `robot/BallTracker.java` | findet den Ball im Kamerabild |
| `robot/BallFollower.java` | entscheidet, wie der Roboter ihm folgt |
| `MainActivity.java` | WLAN-Auswahl und Bedienung |
| `VideoRecorder.java` | speichert das Kamerabild als MP4 |
| `JoystickView.java`, `VideoView.java` | Fahrhebel, Kamerabild |
| `VrOptics.java` | wo und wie verzerrt das Bild im VR-Modus für jedes Auge liegt |
| `desktop/…/Main.java` | Computer-App: Fenster, Verbindung, Tastatur (nutzt `robot/` mit) |
| `desktop/…/Text.java`, `lang/` | Texte der Computer-App und ihre Übersetzungen (Handy: `res/values`, `res/values-de`) |
| `desktop/…/Wifi.java` | wechselt mit dem Computer ins Roboter-WLAN und zurück |
| `desktop/…/Gamepad.java`, `AviWriter.java` | Gamepad unter Linux, Videodatei |
| `desktop/…/Mcp.java`, `AiControl.java`, `Json.java` | MCP-Server und das, was eine KI darf |
| `desktop/…/DriveLog.java` | schreibt zu jedem Video die Fahrbefehle auf |

Protokollquellen: [node-sumo](https://github.com/forgeByAcision/node-sumo),
[sumo-py](https://github.com/quva-lab/sumo-py) (enthält Parrots Befehlsliste),
[libsumo](https://github.com/iloreen/libsumo). Haus-WLAN nach
[Parrots Anleitung für den Bebop](https://github.com/Parrot-Developers/Samples/wiki/Convert-Bebop-to-client-instead-of-access-point),
[Jumping-PEAP](https://github.com/CoyoteProd/Jumping-PEAP) und
[kekse23.de](https://kekse23.de/2016.06.12/678/parrot-jumping-sumo-und-verschluesseltes-wlan/).
