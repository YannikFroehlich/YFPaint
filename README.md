# YF Paint

Mal-App für Android-Tablets mit Stift, entwickelt und getestet auf dem Samsung Galaxy Tab S7+ mit S Pen.
Geschrieben in Kotlin, ohne UI-Framework: eine `Activity`, eine eigene `View`, zwei kleine AndroidX-Bibliotheken für niedrige Latenz.

## Funktionen

- **S Pen:** Strichbreite folgt dem Druck, Seitentaste radiert, Hover zeigt Pinselgröße und Farbe, Handballen werden ignoriert
- **Pinsel:** Stift, Marker (halbtransparent), Bleistift (körnig), Airbrush (weich)
- **Ebenen:** beliebig viele, mit Deckkraft, Mischmodus (Multiplizieren, Negativ multiplizieren, Ineinanderkopieren, Addieren) und Sichtbarkeit
- **Zoom und Verschieben** mit zwei Fingern (10 % bis 1600 %)
- **Lasso-Auswahl:** verschieben, skalieren, drehen
- **Farbwähler** (Farbton, Sättigung, Helligkeit) plus sechs Schnellfarben
- **Undo/Redo** für Striche, Verschieben und „Ebene leeren“. Ebenen-Einstellungen und das Löschen einer Ebene lassen sich nicht rückgängig machen. Löschen fragt deshalb nach.
- **Projekte** als `.yfpaint`-Datei speichern und öffnen, Export als PNG
- **Autosave:** das Bild wird zwei Sekunden nach jeder Änderung und beim Verlassen der App gesichert und beim Start wiederhergestellt
- **Werkzeug merken:** Pinsel, Farbe und Größe bleiben nach einem Neustart erhalten
- **Niedrige Latenz:** der laufende Strich wird in einen Front-Buffer gezeichnet, dazu eine Bewegungsvorhersage

## Bedienung

| Was | Wie |
|---|---|
| Malen | S Pen. Ohne Stift (Emulator, Handy) malt ein Finger. |
| Radieren | Seitentaste gedrückt halten oder „Radierer“ antippen |
| Zoomen, verschieben | Zwei Finger. Sobald der Stift einmal benutzt wurde, malen Finger nicht mehr. |
| Ganze Leinwand zeigen | „Einpassen“ |
| Auswahl | „Auswahl“ → Lasso mit dem Stift ziehen → mit dem Stift verschieben, mit zwei Fingern skalieren/drehen → „Fertig“. Undo bricht ab. |
| Ebenen | Ebenen-Button: Ebene wählen, neue Ebene, Deckkraft, Modus, ein-/ausblenden, leeren, löschen |
| Speichern, öffnen | „Datei“: Neues Bild, Projekt speichern/öffnen, als PNG speichern (landet in `Bilder/YFPaint`) |

## Bauen und installieren

Voraussetzungen: Android SDK mit Plattform 36, JDK 17. Das Gerät braucht Android 11 oder neuer.

```powershell
.\gradlew.bat installDebug
```

Gradle braucht den SDK-Pfad, entweder über die Umgebungsvariable `ANDROID_HOME` oder in `local.properties` (die legt Android Studio beim Öffnen des Projekts selbst an):

```properties
sdk.dir=C\:\\Users\\<name>\\AppData\\Local\\Android\\Sdk
```

Vor einer Neuinstallation die App einmal verlassen (Home), damit Autosave das aktuelle Bild sichert. `adb install` beendet die App sonst ohne Sicherung.

## Aufbau

| Datei | Inhalt |
|---|---|
| `MainActivity.kt` | Werkzeugleiste, Menüs, Farbwähler, Dateidialoge, Autosave |
| `PaintView.kt` | Ebenen, Undo-Historie, Touch- und Stift-Eingabe, Zoom, Auswahl, Darstellung |
| `Brush.kt` | Pinsel-Definitionen und `StrokeRenderer`, der Striche zeichnet |
| `WetLayer.kt` | Front-Buffer-Ebene für den laufenden Strich, mit Vorhersage |
| `ProjectFile.kt` | Lesen und Schreiben von `.yfpaint`-Dateien |

Wie es funktioniert:

- **Ebenen** sind Bitmaps in Dokumentgröße. Fertige Striche werden einmal hineingezeichnet. Die Ansicht setzt pro Frame nur die Bitmaps zusammen.
- **Undo** speichert Operationen (Strich, Leeren, Verschieben), keine Bilder. Rückgängig machen leert die Ebene und spielt ihre übrigen Operationen neu ab. Ein geladenes Projekt dient dabei als Ausgangsbild der Ebene.
- **Der laufende Strich** wird von `WetLayer` über `LowLatencyCanvasView` (androidx.graphics) direkt in den Front-Buffer gezeichnet und ist damit beim nächsten Display-Refresh sichtbar. Am Strich-Ende landet er in der Ebene, und der Front-Buffer wird im selben Frame geleert.
- **Die Vorhersage** (androidx.input.motionprediction) zeichnet ein kurzes Stück voraus. Im nächsten Frame wird dieses Stück weggewischt und die echte Tinte darunter pixelgenau neu gezeichnet.
- **Der schnelle Weg** wird nur genommen, wenn er exakt aussieht. Radierer, Marker, Ebenen mit Deckkraft oder Mischmodus und Ebenen unter einer sichtbaren Ebene laufen über die normale Darstellung.
- **Pinselgefühl einstellen:** `MIN_WIDTH` und `PRESSURE_GAMMA` in `Brush.kt`, `PRESSURE_SMOOTHING` in `PaintView.kt`.

## Dateiformat `.yfpaint`

Eine ZIP-Datei mit:

- `project.json`: Bildgröße, aktive Ebene und pro Ebene Name, Sichtbarkeit, Deckkraft, Mischmodus
- `layer0.png`, `layer1.png`, …: eine PNG pro Ebene, von unten nach oben

Gespeichert werden nur die Pixel, nicht die Undo-Historie. Beim Öffnen wird die Datei geprüft (höchstens 8192 px pro Seite, alle Ebenen in Bildgröße). Eine kaputte Datei lässt das aktuelle Bild unverändert.

## Bekannte Grenzen

- Das Bild hat die Bildschirmgröße beim ersten Start (2800 × 1752 auf dem Tab S7+). Größere Leinwände bräuchten Kacheln (Tiling).
- Jede Ebene belegt etwa 18 MB, eine Obergrenze gibt es nicht.
- Undo spielt alle Operationen einer Ebene neu ab. Bei sehr vielen Strichen wird es langsamer.
- Ein Absturz verliert die Änderungen der letzten zwei Sekunden.
- Die Ränder der Lasso-Auswahl sind beim Übernehmen hart.
