# YFPaint

Zeichen-App für Android-Handys und -Tablets, mit Finger oder Stift. Handys bekommen eine eigene Oberfläche. Entwickelt auf dem Samsung Galaxy Tab S7+ mit S Pen, getestet auch auf dem Galaxy S25 Ultra.
Geschrieben in Kotlin, ohne UI-Framework: eine `Activity`, eine eigene `View`, zwei kleine AndroidX-Bibliotheken für niedrige Latenz, dazu `androidx.core` fürs Teilen.

## Funktionen

- **Oberfläche:** helles oder dunkles Grafit-Design (folgt dem Android-Dunkelmodus, in den Einstellungen umschaltbar) mit schwebenden Werkzeugleisten über der Leinwand: oben links Logo (Galerie) und Bildname (Datei-Menü), in der Mitte die Malwerkzeuge, rechts Verlauf, Ansicht und Ebenen, am linken Rand Farbe, Palette und Größe. Auf dem Handy (schmalste Bildschirmseite unter 600 dp) liegen die Malwerkzeuge in einer eigenen Leiste unten, die Knöpfe sind etwas kleiner, der Pinsel-Knopf zeigt nur sein Symbol, Spiegeln liegt auf langem Druck auf Einpassen, und Menüs, die am unteren Rand keinen Platz haben, öffnen sich nach oben. Das aktive Werkzeug ist bernsteinfarben hinterlegt, eingeschaltete Funktionen (Symmetrie, Auswahl, Hilfslinien, Ebenen-Panel) grau. Lange drücken auf einen Knopf zeigt seinen Namen. Alle Menüs sind Raster aus Kacheln mit Symbol oder Bild (Filter und Mischmodi zeigen ihre Wirkung an einem kleinen Beispielbild, die Papierfarbe als Farbfeld), in Abschnitten, das Gewählte oder Eingeschaltete hervorgehoben. Menüs und Popover wachsen aus ihrem Knopf heraus, Karten und Galerie blenden weich ein und aus. Knöpfe federn beim Drücken, die Markierung gleitet zum gewählten Werkzeug, das Ebenen-Panel gleitet herein, Ebenen erscheinen, verschwinden und rücken weich nach, Hinweise erscheinen als Pille oben, auch was Rückgängig und Wiederholen gerade getan haben; Hell und Dunkel blenden ineinander über (alles aus, wenn in Android „Animationen entfernen“ an ist).
- **Stift (z. B. S Pen):** Strichbreite folgt dem Druck, Seitentaste radiert (oder nimmt Farbe auf), Hover zeigt Pinselgröße und Farbe, Handballen werden ignoriert
- **Einstellungen:** was ein Finger beim Ziehen macht (automatisch, zeichnen, Bild verschieben, nichts), Farbe aufnehmen per langem Druck, Drehen mit zwei Fingern, Tipp-Gesten für Undo/Redo, Funktion der Stift-Seitentaste, Stift-Kalibrierung, hell oder dunkel. Alles gilt sofort und bleibt gespeichert.
- **Pinsel:** 52 Vorlagen in neun Gruppen: Stifte (u. a. Kugelschreiber, Pinselstift), Lineart (Striche mit spitzen Enden, u. a. Schwungstift, Manga-Feder, Comic-Pinsel, Haarsträhne, Lettering), Marker (u. a. Textmarker, Pinselmarker), Bleistift und Kreide (Bleistifte bis 6B, Buntstift, Kohle, Kreide, Wachsmalstift), Pinsel (u. a. Gouache, Flachpinsel, Trockenpinsel, Ölpinsel, Fell und Gras), Aquarell und Airbrush (u. a. Lasur, Aquarell-Spitzpinsel, Nebel), Tusche (u. a. Feder, Kalligraphie, Sumi-Pinsel), Struktur (Spritzer, Sprühdose, Lichtpunkte, Schwamm), Verwischen. Die Auswahl zeigt links die Gruppen, rechts die Pinsel der Gruppe mit Vorschau, eigene Pinsel in der Gruppe „Eigene“; sie öffnet bei der Gruppe des aktuellen Pinsels.
- **Pinsel-Editor:** Form (rund, körnig, Kreide, Spritzer, Borsten), dünner Anfang und dünnes Ende, Härte, Rundheit, Winkel (auch der Strichrichtung folgend), Abstand, Streuung, Zufall für Größe, Winkel und Fluss, Deckkraft, Fluss, Papierkörnung, Verwischen, Dynamik über Druck, Neigung und Tempo, jedes davon pro Pinsel abschaltbar (aus = wie voller Druck, aufrechter Stift, gleiches Tempo). Eigene Pinsel werden gespeichert. Name und Live-Vorschau bleiben oben, die Einstellungen liegen in Tabs (Kopf, Strich, Farbe, Dynamik), Werte stehen in Prozent oder Grad. Ändert man bei einem glatten Pinsel (Abstand 0) Form, Kopf, Fluss oder Streuung, malt er mit Abdrücken (Abstand 5 %), sodass die Änderung sofort wirkt. Ausgegraut sind nur Regler, die so nichts bewirken (z. B. Härte bei Form Kreide, Mindestgröße ohne Druck → Größe).
- **Stift-Kalibrierung:** Kurven für Druck, Neigung und Tempo, gelten für alle Pinsel
- **Werkzeuge:** Füllen (mit Toleranz, nur aktive Ebene oder Bild als Ganzes), Verläufe (linear, radial, kreisförmig, von der Farbe nach transparent), Linie, Rechteck, Ellipse, Polygon (wahlweise gefüllt), Lasso-Füllen (Umriss frei ziehen, die Fläche darin wird gefüllt), Klonstempel (malt mit dem aktuellen Pinsel die Pixel der Ebene oder des ganzen Bildes von einer gesetzten Quelle ab). Füllen, Verläufe und Lasso-Füllen radieren, wenn der Radierer aktiv ist.
- **Form-Erkennung:** Stift am Ende eines Strichs kurz ruhig halten macht eine gerade Linie, Ellipse/Kreis, ein Rechteck/Quadrat (auch gedreht) oder ein Dreieck daraus – auch bei kleinem Überzeichnen am Ende. Danach bleiben Ankerpunkte zum Skalieren (Ecken und Kanten), Verschieben (in der Form ziehen) und Drehen (oberer Griff) aktiv; ein Tipp außerhalb übernimmt die Form, Rückgängig verwirft sie.
- **Strich-Glättung** gegen zittrige Linien, ohne dass die Linie dem Stift hinterherhängt, pro Pinsel einstellbar (Pinsel-Editor → Strich → Glättung); die Vorlage „Monoline“ malt gleichmäßig breit und geglättet, für saubere Linien
- **Spitze Strichenden:** der Strich beginnt dünn, wird bis zur eingestellten Größe dicker und läuft am Ende wieder dünn aus, unabhängig vom Druck (Pinsel-Editor → Strich → Dünner Anfang, Dünnes Ende; Vorlagen in der Gruppe „Lineart“). Das dünne Ende läuft schon beim Zeichnen mit dem Stift mit, beim Absetzen bleibt der Strich, wie er ist. Kurze Striche bleiben insgesamt dünner, ein Tippen macht einen Punkt in voller Größe (beim Schwungstift und anderen Pinseln mit zwei spitzen Enden ohne „Druck → Größe“ etwa ein Drittel davon). Wirkt auch auf das Werkzeug „Linie“, nicht auf Radierer, Verwischen, Polygon und geschlossene Formen.
- **Symmetrie:** vertikal, horizontal, beides, radial und Kaleidoskop (2 bis 16 Segmente), um die Leinwandmitte, mit Hilfslinien
- **Ebenen:** beliebig viele, im Ebenen-Panel mit Vorschaubild. Deckkraft, 17 Mischmodi, Sichtbarkeit, Umbenennen, Duplizieren, Nach oben/unten, Mit unterer vereinen, Transparenz sperren, Schnittmaske
- **Ebenengruppen:** Ebenen in einer Gruppe zusammenfassen, mit eigener Sichtbarkeit, Deckkraft und eigenem Mischmodus; im Panel auf- und zuklappen, als Ganzes verschieben, zu einer Ebene vereinen, auflösen oder löschen. Mischmodi, Schnittmasken und Einstellungsebenen in einer Gruppe wirken nur auf die Ebenen der Gruppe.
- **Leinwand:** Größe beim neuen Bild wählbar (Bildschirm, Vorlagen bis 4K oder eigene Größe bis 16,7 Megapixel), Papierfarbe frei wählbar
- **Ansicht:** zoomen (10 % bis 1600 %), verschieben und drehen mit zwei Fingern, waagerecht spiegeln. Über die Zoom-Grenzen hinaus gibt das Bild nur noch zäh nach und federt beim Loslassen zurück; nahe 0°, 90°, 180° und 270° rastet die Drehung ein; beim Loslassen bleibt das Bild sofort stehen. Einpassen und Spiegeln laufen animiert.
- **Auswahl:** Lasso, Rechteck, Ellipse, Polygon, Zauberstab, Farbbereich, alles, aus dem Inhalt einer Ebene; neu, hinzufügen, abziehen oder Schnittmenge; umkehren, weiche Kante, erweitern, verkleinern (mit Schieber und Vorschau auf dem Bild), aufheben; als neue Ebene kopieren oder ausschneiden, auch aus allen Ebenen zusammen. Man bleibt beim Auswählen, bis man „Fertig“ drückt, und kann so mehrere Bereiche nacheinander verbinden; eine Leiste unten zeigt dabei die Verknüpfung und die häufigsten Aktionen. Malen, Verwischen, Füllen, Verläufe, Verflüssigen und Leeren wirken nur innerhalb der Auswahl.
- **Transformieren:** frei (verschieben, mit zwei Fingern skalieren und drehen), spiegeln, verzerren (vier Ecken, auch Perspektive), verformen (4 × 4 Gitter). Ohne Auswahl die ganze Ebene. Wahlweise die aktive Ebene, ihre ganze Gruppe oder alle Ebenen zusammen (ein Undo-Schritt). Die Auswahl wandert mit.
- **Zwischenablage:** Kopieren und Ausschneiden legen die Pixel auch in die Android-Zwischenablage; ein Bild, das eine andere App kopiert hat, lässt sich als neue Ebene einfügen.
- **Kopieren, Ausschneiden, Einfügen:** Einfügen legt eine neue Ebene an derselben Stelle an.
- **Anpassungen:** Helligkeit/Kontrast, Farbton/Sättigung, Tonwerte, Kurven, Invertieren, Graustufen, Sepia, Posterisieren, jeweils mit Vorschau und innerhalb der Auswahl
- **Filter:** Weichzeichnen, Schärfen, Bewegungsunschärfe, Rauschen, Pixel
- **Einstellungsebenen:** jede Anpassung und jeder Filter (auch Weichzeichnen, Schärfen, Bewegungsunschärfe, Rauschen, Pixel) als eigene Ebene, die alles darunter verändert und sich später bearbeiten lässt
- **Ebenenmasken:** neu oder aus der Auswahl; Malen zeigt, Radierer verbirgt; anwenden oder löschen
- **Verflüssigen:** Schieben, Aufblähen, Zusammenziehen, Wirbeln
- **Leinwand:** auf die Auswahl zuschneiden, Größe ändern (mit oder ohne Seitenverhältnis)
- **Farbwähler:** Farbrad (Farbton, Sättigung), Helligkeit, Hex-Eingabe (`#RRGGBB`), alte und neue Farbe nebeneinander, Pipette
- **Palette:** eigene Farben sammeln und entfernen, die ersten acht stehen als Schnellfarben in der Farbleiste links
- **Zuletzt benutzte Farben:** die letzten vier Farben, mit denen gemalt, gefüllt oder ein Verlauf gezogen wurde, stehen kleiner über der Palette in der Farbleiste (ohne die, die schon Schnellfarben sind)
- **Größe und Deckkraft pro Pinsel:** jeder Pinsel und der Radierer merken sich Größe und Deckkraft; beim Wechseln kommen die zuletzt benutzten zurück. Die Deckkraft wirkt auf Striche und Formen (zusätzlich zur Deckkraft des Pinsels), nicht auf Füllen und Verläufe.
- **Hilfslinien:** 1-, 2- und 3-Punkt-Perspektive und isometrisches Raster. Fluchtpunkte lassen sich verschieben, auch außerhalb der Leinwand. Pinselstriche rasten an den Linien ein (abschaltbar). Die Hilfslinien werden mit dem Bild gespeichert und wandern beim Zuschneiden und Größe ändern mit.
- **Lineal:** ein durchscheinendes Lineal über der Leinwand, mit zwei Fingern verschieben und drehen (rastet in 15°-Schritten ein, zeigt dabei den Winkel). Pinselstriche und Linien, die auf oder nahe am Lineal beginnen, laufen genau an seiner Kante entlang. Das Lineal wird mit dem Bild gespeichert und wandert beim Zuschneiden und Größe ändern mit.
- **Text:** mehrzeilig, Größe, fünf Schriften, fett; landet als neue Ebene und lässt sich gleich verschieben, drehen und skalieren. Mit dem Text-Werkzeug auf den Text tippen ändert ihn (Text, Größe, Schrift, wahlweise Farbe), an derselben Stelle.
- **Bilder importieren** aus der Galerie, direkt von der Kamera oder aus einer anderen App über „Teilen“ → YFPaint, als neue Ebene im offenen Bild
- **Referenzbild:** ein Bild schwebt über der Leinwand, lässt sich verschieben und mit zwei Fingern skalieren (Platz und Größe bleiben erhalten); antippen nimmt die Farbe daraus
- **Undo/Redo** für Striche, Verschieben, „Ebene leeren“ und alle Änderungen an der Ebenen-Liste (neu, löschen, duplizieren, verschieben, zusammenführen, Gruppen bilden, auflösen und ändern, welche Ebenen darin sind), Filter, Masken hinzufügen/löschen/anwenden, Einstellungsebenen bearbeiten und die Auswahl (neu, alles, umkehren, weiche Kante, aufheben; Undo eines Transformierens setzt auch die Auswahl zurück). Ebenen- und Gruppen-Einstellungen (Sichtbarkeit, Deckkraft, Modus, Name, Transparenz sperren, Schnittmaske) sind jeweils ein eigener Schritt, z. B. „Modus Multiplizieren · Ebene 2“; das Ziehen am Deckkraft-Regler zählt als ein Schritt, wenn sich der Dialog schließt. Nicht im Verlauf: Gruppen auf- und zuklappen und welche Ebene gerade gewählt ist.
- **Gesten:** mit zwei Fingern tippen = Undo, mit drei Fingern tippen = Redo; mit drei Fingern hoch/runter ziehen = Pinselgröße, seitwärts = Deckkraft (die Richtung zählt erst, wenn sie klar ist; hebt ein Finger kurz ab, geht es mit dem Wert weiter). Dabei zeigt die Bildmitte einen Abdruck des Pinsels in echter Größe beim aktuellen Zoom: mit seiner Spitze (weich, körnig, Kreide, Spritzer, schmal und schräg bei Kalligraphie), Papierkörnung, Farbe und Deckkraft
- **Verlauf:** Undo lange drücken öffnet einen Schieberegler durch alle Schritte, mit Namen (z. B. „Bleistift · Ebene 1“). Die Leinwand geht live mit; „Abbrechen“ springt zurück.
- **Versionen:** Jedes Bild bekommt automatisch eine Version, wenn du es verlässt (anderes Bild, App im Hintergrund), und beim Malen höchstens alle 10 Minuten, aber nur wenn sich etwas geändert hat. Dazu kommen Sicherungspunkte mit Namen. Eine Version lässt sich wiederherstellen (der aktuelle Stand wird vorher selbst zur Version, nichts geht verloren) oder als neues Bild öffnen. Die letzten 20 automatischen Versionen bleiben, benannte bis du sie löschst.
- **Galerie (Hauptmenü):** ganzer Bildschirm, beliebig viele Bilder mit Vorschau, Namen und Datum („Heute“, „Gestern“). Beim Öffnen fliegt das Bild von seiner Karte auf die Leinwand; Karten erscheinen nacheinander, gelöschte schrumpfen weg, Kopien wachsen herein. Öffnen, neu anlegen, umbenennen, duplizieren, löschen (wandert in den Papierkorb), Galerie sichern. Geöffnete Dateien heißen wie die Datei. Jedes Bild wird automatisch gespeichert.
- **Papierkorb:** Gelöschte Bilder aus der Galerie landen samt Vorschau, Namen, Versionen und Zeitraffer zunächst im Papierkorb (in der Galerie erreichbar) und bleiben dort 30 Tage erhalten, bevor sie automatisch endgültig gelöscht werden. Im Papierkorb lassen sich einzelne Bilder wiederherstellen oder endgültig löschen, oder der gesamte Papierkorb leeren.
- **Export:** PNG, JPEG, WebP (in `Bilder/YFPaint`), PSD mit Ebenen, alle Ebenen als PNGs in einer ZIP, Projekt als `.yfpaint`
- **Teilen:** das Bild als PNG direkt an eine andere App schicken (Messenger, Mail, Drive), ohne es in `Bilder/YFPaint` abzulegen
- **Öffnen:** `.yfpaint` und `.psd` (8 Bit RGB, mit Ebenen), jeweils als neues Bild in der Galerie
- **Zeitraffer:** jedes Bild nimmt beim Malen kleine Einzelbilder auf; Export als MP4-Video (in `Filme/YFPaint`)
- **Galerie-Backup:** alle Bilder samt Vorschau, Zeitraffer und Versionen in eine ZIP-Datei sichern (z. B. nach Downloads oder Google Drive) und wieder einlesen. Beim Wiederherstellen kommen nur fehlende Bilder dazu, nichts wird überschrieben.
- **Autosave:** das Bild wird zwei Sekunden nach jeder Änderung und beim Verlassen der App gesichert und beim Start wiederhergestellt
- **Werkzeug merken:** Pinsel, Farbe, Größe, Palette und Referenzbild bleiben nach einem Neustart erhalten
- **Niedrige Latenz:** der laufende Strich wird in einen Front-Buffer gezeichnet, dazu eine Bewegungsvorhersage

## Bedienung

| Was | Wie |
|---|---|
| Malen | Finger oder Stift. Solange kein Stift benutzt wurde, malt ein Finger. Ob Finger malen, lässt sich in den Einstellungen festlegen. |
| Radieren | Seitentaste gedrückt halten (einstellbar) oder den Radierer antippen. Ein Kreis am Stift zeigt beim Radieren, wie breit gerade radiert wird (je nach Druck), beim Schweben die eingestellte Größe. |
| Größe | Runder Größen-Knopf in der Farbleiste links: der Punkt darin wächst mit der Größe, darunter steht sie in px. Auf dem Knopf nach oben (größer) oder unten (kleiner) ziehen, oder mit drei Fingern auf der Leinwand. Gilt für den aktuellen Pinsel bzw. den Radierer. |
| Deckkraft | Runder Deckkraft-Knopf unter der Größe: das Tortenstück in der aktuellen Farbe zeigt den Anteil, darunter steht er in %. Auf dem Knopf nach oben (deckender) oder unten (durchsichtiger) ziehen, antippen = 100 %. Oder mit drei Fingern nach rechts bzw. links ziehen. Beim Ziehen steht der Wert oben in der Mitte. |
| Farbe wählen | Runder Farb-Knopf oben in der Farbleiste öffnet daneben Farbrad, Helligkeit, Hex-Feld und Palette. Jede Änderung gilt sofort; „Alt“ antippen nimmt die vorherige Farbe zurück, außerhalb tippen schließt. Palette: antippen = Farbe nehmen, lange drücken = entfernen, „+“ = aktuelle Farbe aufnehmen. Die Schnellfarben darunter antippen = Farbe nehmen. Den Farb-Knopf mit Stift oder Finger aufs Bild ziehen = Pipette: ein Ring folgt (oben die Farbe darunter, unten die aktuelle), loslassen übernimmt sie: der Ring wird zum Farbtropfen, der zurück in den Farb-Knopf fliegt; zurück auf der Farbleiste loslassen bricht ab. |
| Hilfslinien | Hilfslinien-Button (Fluchtpunkt-Symbol): Lineal, Perspektive oder isometrisch wählen (die gewählte nochmals antippen = aus), „Punkte verschieben“ (dann die orangen Punkte mit dem Stift ziehen, zum Beenden den nun bernsteinfarbenen Button antippen), „Pinsel rastet ein“ an/aus, „Aus“. Ein Strich nimmt die Linie, deren Richtung am besten zur ersten Bewegung passt. |
| Text | Werkzeug „Text“, an die gewünschte Stelle tippen, Text eingeben. Danach verschieben, drehen, skalieren wie beim Transformieren, „Auswahl“ → „Fertig“. Farbe = aktuelle Farbe. Später mit dem Werkzeug „Text“ auf den Text tippen, um ihn zu ändern. |
| Bild importieren | Bildname oben links → „Bild importieren…“ oder „Foto aufnehmen…“, oder in einer anderen App (Galerie, Browser, Messenger) ein Bild „Teilen“ → YFPaint. Das Bild wird auf die Leinwand verkleinert, mittig als neue Ebene eingefügt und kann gleich transformiert werden. Fotos landen auch in `Bilder/YFPaint`. |
| Lineal | Hilfslinien-Button → „Lineal“ (an/aus). Zwei Finger auf dem Lineal verschieben und drehen es statt der Ansicht. Mit dem Stift auf oder bis kurz neben dem Lineal ansetzen: der Strich (auch mit dem Werkzeug „Linie“) folgt der näheren Kante. |
| Referenzbild | Hilfslinien-Button → Referenzbild „Öffnen“. Ziehen = verschieben, zwei Finger = Größe, antippen = Farbe übernehmen. Im selben Menü „Schließen“ (die Kachel zeigt das Bild). |
| Werkzeug | Werkzeug-Button (zeigt das Symbol des gewählten Werkzeugs) öffnet ein Raster mit Symbolen, das gewählte Werkzeug ist hervorgehoben: Malen (Pinsel, Füllen, Klonstempel, Verflüssigen, Text), Verläufe (linear, radial, kreisförmig), Formen (Linie, Rechteck, Ellipse, Polygon, Lasso-Füllen), darunter „Optionen…“ (Toleranz, Bild als Ganzes füllen, Klonstempel, Formen gefüllt, Verflüssigen). Verlauf und Formen: mit dem Stift ziehen. Füllen: antippen. Polygon: Ecken antippen (die Ecke lässt sich ziehen, solange der Stift aufliegt); die erste Ecke antippen schließt es (gefüllt, wenn Formen gefüllt sind), die letzte nochmals antippen beendet es offen. Mit Einrasten folgen Linie, Rechteck, Ellipse und Polygon-Kanten den Hilfslinien (Rechteck und Ellipse in der Perspektive). Lasso-Füllen: Umriss ziehen, beim Absetzen wird die Fläche in der aktuellen Farbe gefüllt (Deckkraft und Papierkörnung vom Pinsel); der Anfang muss nicht getroffen werden, die Linie schließt sich selbst. Klonstempel: erst die Quelle antippen (ein Fadenkreuz zeigt sie), dann woanders malen; das Fadenkreuz wandert mit dem Stift mit, der Abstand zur Quelle bleibt auch für die nächsten Striche gleich (in „Optionen…“ abschaltbar: dann beginnt jeder Strich wieder an der Quelle). Ebenfalls in „Optionen…“: „Bild als Ganzes“ liest alle sichtbaren Ebenen statt nur der aktiven (ohne Papierfarbe). Stift kurz ruhig halten setzt eine neue Quelle. Form, Größe, Härte und Deckkraft kommen vom aktuellen Pinsel. |
| Anpassungen, Filter, Leinwand | Bild-Button (Regler-Symbol) öffnet ein Raster: jede Anpassung und jeder Filter als Kachel mit einem kleinen Beispielbild, das zeigt, was sie tut (wirkt auf die aktive Ebene oder ihre Maske); darunter Einstellungsebene (gleiches Raster), „Auf Auswahl zuschneiden“, „Größe ändern“ |
| Ebenenmaske | Ebenen-Panel → „⋯“ → „Maske hinzufügen“ oder „Maske aus Auswahl“. Danach wird die Maske bearbeitet (das Panel zeigt „Maske (wird bearbeitet)“): Malen zeigt, Radierer verbirgt. Umschalten mit „Maske bearbeiten“. |
| Verflüssigen | Werkzeug „Verflüssigen“, Art und Stärke unter „Optionen…“, Größe über den Größen-Knopf |
| Symmetrie | Symmetrie-Button: Aus, Vertikal, Horizontal, Vertikal + horizontal, Radial…, Kaleidoskop… |
| Pinsel wählen, bearbeiten | Pinsel-Button (zeigt den Namen des aktuellen Pinsels). Ist gerade Radierer, Pipette oder ein anderes Werkzeug aktiv, schaltet der erste Tipp zurück auf den Pinsel, der nächste öffnet die Auswahl; lange drücken öffnet sie immer (auch für Formen, die mit dem Pinsel gezeichnet werden). Die Auswahl klappt unter dem Knopf auf, als Raster mit Probestrich: Pinsel antippen, „Bearbeiten“ für den aktuellen, „Stift kalibrieren“. Eine Vorlage bearbeiten speichert einen neuen eigenen Pinsel. Eigene Pinsel lassen sich überschreiben und löschen. |
| Zoomen, verschieben, drehen | Zwei Finger. Sobald der Stift einmal benutzt wurde, malen Finger nicht mehr. Einstellungen: ein Finger kann stattdessen immer malen, das Bild verschieben oder nichts tun; Drehen lässt sich abschalten. |
| Undo, Redo | Mit zwei bzw. drei Fingern kurz tippen, oder die Buttons. Undo lange drücken = Verlauf-Schieberegler |
| Versionen | Bildname oben links → „Versionen…“ (oder in der Galerie „⋯“ → „Versionen…“): Version antippen = wiederherstellen, als neues Bild öffnen, benennen (dann bleibt sie) oder löschen. „Sicherungspunkt…“ sichert den jetzigen Stand mit Namen. |
| Farbe aus dem Bild nehmen | Pipette und dann ins Bild tippen, oder mit einem Finger lange drücken (sobald der Stift benutzt wurde) |
| Ganze Leinwand zeigen | Einpassen (Rahmen mit Rechteck, rechts oben; setzt auch Drehung und Spiegeln zurück; meldet „Bereits eingepasst“, wenn schon eingepasst) |
| Vollbild | Vollbild (vier Ecken, rechts oben) blendet alle Werkzeug- und Systemleisten aus; ein dezenter Knopf oben rechts (oder Zurück) beendet den Vollbild-Modus wieder |
| Ansicht spiegeln | Spiegeln (rechts oben neben Einpassen) oder lange auf Einpassen drücken (auf dem Handy der einzige Weg); das Bild dreht sich um seine Mitte wie eine Karte |
| Auswahl | Auswahl-Button (Lasso) → Werkzeug antippen, darunter wie eine neue Auswahl mit der alten verknüpft wird (Neu, Hinzufügen, Abziehen, Schnittmenge); dann mit dem Stift ziehen (Polygon: Ecken antippen, erste Ecke schließt; Zauberstab und Farbbereich: antippen). Man bleibt beim Auswählen, bis man in der Leiste unten „Fertig“ drückt, das Werkzeug im Menü nochmals antippt oder Pinsel, Radierer, Pipette oder ein Werkzeug wählt. Die Leiste zeigt „⋯“ (das Menü), die Verknüpfung (Neu, +, −, ∩), Umkehren, Weiche Kante und Aufheben. „Aktive Ebene“ (oder im Ebenen-Menü „Auswählen“) wählt aus, was auf der Ebene gemalt ist. Die Auswahl ist blau getönt. Im selben Menü: umkehren, weiche Kante, erweitern, verkleinern (Schieber unten, das Bild zeigt das Ergebnis schon beim Ziehen), aufheben, füllen, leeren, als neue Ebene kopieren, ausschneiden oder aus allen Ebenen kopieren, transformieren, kopieren, ausschneiden, einfügen. |
| Transformieren | Auswahl-Button → darüber „Transformieren für“ Ebene, Gruppe oder Alle Ebenen, dann Transformieren, Verzerren oder Verformen. Mit dem Stift ziehen = verschieben, blaue Punkte ziehen = verzerren/verformen, zwei Finger = skalieren und drehen (nur Transformieren). Menü: Fertig, spiegeln, Abbrechen. Undo bricht ebenfalls ab. |
| Ebenen | Ebenen-Button (rechts oben) öffnet das Panel. Zeile antippen = Ebene wählen (der Rest des Bildes blasst kurz ab, ihr Inhalt bleibt in seinen Farben und bekommt einen blauen Schein), Auge = ein-/ausblenden, „+“ = neue Ebene, Zeile gedrückt halten und ziehen = Ebene oder ganze Gruppe verschieben (auch in eine aufgeklappte Gruppe hinein oder heraus), „⋯“ oder lange drücken und loslassen = Optionen als Raster mit Symbolen: Ebene (umbenennen, duplizieren, auswählen, nach oben/unten, mit unterer vereinen, leeren, löschen), Darstellung (Deckkraft, Modus, Transparenz sperren, Schnittmaske; eingeschaltete sind hervorgehoben), Maske. Ebenen mit Schnittmaske sind mit einem Pfeil eingerückt. |
| Ebenengruppen | Ebene → „⋯“ → „Neue Gruppe“ legt eine Gruppe mit dieser Ebene an. Neue Ebenen landen in der Gruppe der aktiven Ebene. „Nach oben/unten“ an der Kante einer Gruppe nimmt die Ebene erst heraus, neben einer Gruppe erst hinein; „Aus Gruppe lösen“ setzt sie direkt über die Gruppe. Gruppenzeile antippen = auf- oder zuklappen, Auge = ein-/ausblenden, „⋯“ = umbenennen, nach oben/unten, zu einer Ebene vereinen, auflösen, löschen, Deckkraft, Modus. |
| Galerie | Logo oben links: Bild antippen = öffnen, „⋯“ oder lange drücken = umbenennen, Versionen, duplizieren oder löschen (verschiebt das Bild für 30 Tage in den Papierkorb). Oben „Öffnen“, Sichern/Wiederherstellen und „Neues Bild“; rechts über dem Raster „Papierkorb“ (dort lassen sich Bilder wiederherstellen, endgültig löschen oder der Papierkorb leeren). Das aktuelle Bild hat einen bernsteinfarbenen Rahmen, antippen führt zurück. Löscht man es, ist danach eine leere Leinwand offen; sie kommt erst in die Galerie, wenn man darauf etwas macht. Die Galerie kann also auch leer sein. Zurück-Geste schließt die Galerie (im Papierkorb führt sie zurück zur Galerie). |
| Einstellungen | Datei-Menü (Bildname) → „Einstellungen…“ oder Galerie → Zahnrad |
| Hell oder dunkel | Einstellungen → Design: „Wie Android“, „Hell“ oder „Dunkel“ (ab Android 12). Das Bild und der Undo-Verlauf bleiben beim Umschalten erhalten. |
| Speichern, öffnen, exportieren | Bildname oben links: Umbenennen, Neues Bild (Größe, Papierfarbe), Öffnen (`.yfpaint`, `.psd`), Versionen, Papierfarbe, Bild importieren, Foto aufnehmen, „Teilen…“ (PNG an eine andere App), „Exportieren…“ (PNG, JPEG, WebP, PSD, Ebenen als ZIP, Projekt, Zeitraffer-Video), „Galerie sichern (ZIP)…“, „Galerie wiederherstellen…“ |

## Bauen und installieren

Voraussetzungen: Android SDK mit Plattform 36, JDK 17. Das Gerät braucht Android 11 oder neuer.

```powershell
.\gradlew.bat installDebug       # Entwicklungs-Build
.\gradlew.bat installRelease     # Release-Build (kleiner, schneller, nicht debugbar)
```

Die APKs landen in `build/outputs/apk/debug/` und `build/outputs/apk/release/`.

**Signatur:** Debug- und Release-Build werden mit demselben Schlüssel signiert, damit sich jeder Build über jeden anderen installieren lässt, ohne die App (und damit die Galerie) zu löschen. Der Schlüssel liegt unter `%USERPROFILE%\.android\yfpaint-release.jks`, das Passwort in `keystore.properties` im Projektordner (nicht in Git). **Beide Dateien sichern:** Ohne sie lässt sich kein Update mehr über die installierte App spielen. Fehlt `keystore.properties` (anderer Rechner), signiert Gradle Debug-Builds mit dem Standard-Debug-Schlüssel, und der Release-Build bleibt unsigniert.

**Releases:** Bei jedem Push auf `main` baut GitHub Actions die Release-APK mit demselben Schlüssel und legt sie als Release „latest“ ab (`https://github.com/YannikFroehlich/YFPaint/releases/latest/download/YFPaint.apk`, nur mit Zugriff aufs Repo). Die Versionsnummer ist die Anzahl der Commits, jede APK ist also höher als die vorige. Der Schlüssel kommt aus zwei Repository-Secrets (Alias `yfpaint`, PKCS12, ein Passwort für Schlüssel und Store). Einmalig in PowerShell:

```powershell
keytool -genkeypair -v -keystore "$env:USERPROFILE\.android\yfpaint-release.jks" -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 10000 -alias yfpaint -dname "CN=YFPaint"
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$env:USERPROFILE\.android\yfpaint-release.jks")) | gh secret set ANDROID_KEYSTORE_BASE64 -R YannikFroehlich/YFPaint
gh secret set ANDROID_KEYSTORE_PASSWORD -R YannikFroehlich/YFPaint
```

Ohne die Secrets bricht der Release-Build ab, statt eine unsignierte APK zu veröffentlichen.

Gradle braucht den SDK-Pfad, entweder über die Umgebungsvariable `ANDROID_HOME` oder in `local.properties` (die legt Android Studio beim Öffnen des Projekts selbst an):

```properties
sdk.dir=C\:\\Users\\<name>\\AppData\\Local\\Android\\Sdk
```

Die Bilder der Galerie liegen im App-Speicher unter `files/pictures/`. Wird die App deinstalliert, sind sie weg; regelmäßig „Galerie sichern (ZIP)…“ (Bildname oben links oder in der Galerie) schützt davor. Vor einer Neuinstallation die App einmal verlassen (Home), damit Autosave das aktuelle Bild sichert. `adb install` beendet die App sonst ohne Sicherung.

## Aufbau

| Datei | Inhalt |
|---|---|
| `MainActivity.kt` | Werkzeugleisten, Ebenen-Panel, Galerie, Menüs, Farbwähler, Dateidialoge, Autosave |
| `PaintView.kt` | Ebenen, Undo-Historie, Touch- und Stift-Eingabe, Zoom, Auswahl, Darstellung |
| `Brush.kt` | Pinsel-Definitionen und `StrokeRenderer`, der Striche zeichnet |
| `Ink.kt` | Fertiger Teil langer Striche, die nicht über die schnelle Anzeige laufen (Radierer, Symmetrie, Auswahl) |
| `WetLayer.kt` | Front-Buffer-Ebene für den laufenden Strich, mit Vorhersage |
| `ProjectFile.kt` | Lesen und Schreiben von `.yfpaint`-Dateien |
| `Trash.kt` | Papierkorb-Speicher für gelöschte Galeriebilder und automatisches Löschen nach 30 Tagen |
| `Guides.kt` | Perspektive- und Isometrie-Hilfslinien, Farbrad |
| `Export.kt` | PSD lesen und schreiben, Ebenen als ZIP, Zeitraffer-Video |
| `Motion.kt` | Feder-Kurve, Auf-/Zu-Animation von Menüs und Popovern, federnde Knöpfe, gleitende Markierung |

Wie es funktioniert:

- **Ebenen** sind Bitmaps in Dokumentgröße. Fertige Striche werden einmal hineingezeichnet. Die Ansicht setzt pro Frame nur die Bitmaps zusammen, aus GPU-Kopien, die nur neu entstehen, wenn sich eine Ebene geändert hat (sonst lädt Android jede Ebene in jedem Frame neu hoch). Vorschaubilder und Zeitraffer nehmen kleine Kopien der Ebenen, Autosave kopiert und kodiert nur geänderte Ebenen.
- **Undo** speichert Operationen (Strich, Leeren, Verschieben), keine Bilder. Rückgängig machen leert die Ebene und spielt ihre übrigen Operationen neu ab. Ein geladenes Projekt dient dabei als Ausgangsbild der Ebene.
- **Der laufende Strich** wird von `WetLayer` über `LowLatencyCanvasView` (androidx.graphics) direkt in den Front-Buffer gezeichnet und ist damit beim nächsten Display-Refresh sichtbar. Am Strich-Ende landet er in der Ebene, und der Front-Buffer wird im selben Frame geleert.
- **Die Vorhersage** (androidx.input.motionprediction) zeichnet ein kurzes Stück voraus. Im nächsten Frame wird dieses Stück weggewischt und die echte Tinte darunter pixelgenau neu gezeichnet.
- **Der schnelle Weg** wird nur genommen, wenn er exakt aussieht. Radierer, Marker, Ebenen mit Deckkraft oder Mischmodus (auch in einer Gruppe mit Deckkraft oder Mischmodus) und Ebenen unter einer sichtbaren Ebene laufen über die normale Darstellung.
- **Pinselgefühl einstellen:** pro Pinsel im Pinsel-Editor (auch die Glättung), für alle Pinsel in der Stift-Kalibrierung. Im Code: `PRESSURE_SMOOTHING`, `VELOCITY_SMOOTHING` und `VELOCITY_FULL` in `PaintView.kt`.

## Dateiformat `.yfpaint`

Eine ZIP-Datei mit:

- `project.json`: Bildgröße, aktive Ebene, Papierfarbe, Hilfslinien, Lineal und pro Ebene Name, Sichtbarkeit, Deckkraft, Mischmodus, Gruppe; die Gruppen mit Name, Sichtbarkeit, Deckkraft, Mischmodus
- `layer0.png`, `layer1.png`, …: eine PNG pro Ebene, von unten nach oben

Gespeichert werden nur die Pixel, nicht die Undo-Historie. Beim Öffnen wird die Datei geprüft (höchstens 8192 px pro Seite, alle Ebenen in Bildgröße). Eine kaputte Datei lässt das aktuelle Bild unverändert.

## Bekannte Grenzen

- Die Leinwand ist höchstens 16,7 Megapixel groß (z. B. 4096 × 4096). Größere bräuchten Kacheln (Tiling).
- Jede Ebene belegt Breite × Höhe × 4 Byte (18 MB bei Bildschirmgröße, 67 MB bei 4096 × 4096), eine Obergrenze für die Ebenen-Anzahl gibt es nicht.
- Undo spielt höchstens 25 Operationen pro Ebene neu ab, dafür hält jede Ebene bis zu drei Zwischenstände im Speicher, alle zusammen höchstens ein Sechzehntel des Gerätespeichers (128 bis 512 MB). Weiter zurück und bei sehr großen Bildern wird es langsamer.
- Gelöschte und zusammengeführte Ebenen bleiben im Speicher, solange sie im Undo-Verlauf stehen.
- Den Front-Buffer mit niedriger Latenz nutzen alle Pinsel außer Verwischen und dem Radierer, auch halbtransparente (Marker, Aquarell) und solche mit Körnung. Ebenso über die normale Darstellung laufen Striche in einer Auswahl, auf halbtransparenten Ebenen, mit Mischmodus, gesperrter Transparenz oder Schnittmaske und unter einer sichtbaren Ebene. Die Körnung im laufenden Strich wird in Bildschirmauflösung gezeichnet und rauscht deshalb im Detail etwas anders als im fertigen Strich.
- Glatte Pinsel (Abstand 0) haben keinen Kopf: Form, Härte, Zufall und „Druck → Fluss“ wirken erst mit Abstand über 0 (der Pinsel-Editor schaltet dann von selbst um).
- Der Klonstempel liest nur die aktive Ebene (nicht das Bild als Ganzes) und hat keine Symmetrie. Die Quelle wird nicht gespeichert und ist beim Wechsel des Bildes weg. Jeder Klon-Strich behält für Undo die Pixel, die er erreicht, im Speicher.
- Verwischen hat keine Symmetrie. Es lädt die ganze Ebene in jedem Frame neu auf die Grafikkarte, sehr große Pinsel ruckeln deshalb noch etwas.
- Jeder Auswahl-Schritt im Undo-Verlauf hält seine Maske im Speicher (ein Byte pro Pixel des ganzen Bildes, rund 5 MB bei Bildschirmgröße). „Als neue Ebene ausschneiden“ sind zwei Undo-Schritte (Leeren, dann die neue Ebene). Erweitern und Verkleinern messen Abstände näherungsweise, große Werte runden Ecken achteckig statt kreisrund.
- Transformieren wirkt auf die aktive Ebene, ihre Gruppe oder alle Ebenen, nicht auf eine freie Auswahl mehrerer Ebenen. Der Verlauf-Schieberegler zählt eine Gruppen-Transformation als einen Schritt je Ebene.
- Gruppen haben nur eine Stufe, Gruppen in Gruppen gibt es nicht. Eine Gruppe wird immer für sich zusammengesetzt (wie „Normal“ in Photoshop, nicht „Hindurchwirken“). Schnittmasken wirken nicht auf eine Gruppe als Ganzes.
- Die Android-Zwischenablage nimmt Bilder auf, keinen Text. Eine eigene Kopie wird an ihrer alten Stelle eingefügt, ein Bild aus einer anderen App in der Mitte (verkleinert, wenn es größer als das Bild ist).
- Filter rechnen beim Anwenden im Hintergrund (mit „Wird berechnet…“), beim Wiederholen aber im Vordergrund, ebenso wenn Undo hinter den ältesten Zwischenstand zurückgeht (nach jedem Filter wird einer angelegt). Bei großen Leinwänden und großen Radien kann die App dann kurz hängen.
- Zuschneiden und Größe ändern beginnen einen neuen Undo-Verlauf.
- Jede Version ist eine volle Kopie des Bildes (meist einige 100 KB bis wenige MB). Viele benannte Versionen großer Bilder brauchen entsprechend Platz.
- Der Verlauf-Schieberegler rechnet jeden Schritt sofort; mit vielen Filtern im Verlauf kann er ruckeln.
- Einstellungsebenen ignorieren Deckkraft und Mischmodus. Tonwerte, Kurven, Posterisieren und die Filter als Einstellungsebene rechnet auf dem Bildschirm die Grafikkarte (Weichzeichnen ab Android 12, die anderen ab Android 13), davor der Prozessor: Malen unter so einer Ebene ruckelt dort. Schärfen, Pixel und Rauschen sehen auf dem Bildschirm etwas anders aus als im Export (Rauschen hat ein anderes Muster). Ein Filter als Einstellungsebene behält sein Ergebnis für Export, Vorschau und Farbaufnahme als Kopie des ganzen Bildes im Speicher; nach Änderungen darunter rechnet er es neu, die Galerie-Vorschau braucht dann einen Moment (rund 0,2 s bei Weichzeichnen), die erste Farbaufnahme länger.
- Symmetrie, gefüllte Formen, Verläufe und Füllen laufen ohne den Front-Buffer.
- Füllen und Zauberstab rechnen im Hintergrund, auf großen Leinwänden dauert das spürbar (Hinweis „Wird berechnet…“, bei 3840 × 2160 etwa eine halbe Sekunde). Bis das Ergebnis da ist, nehmen sie keinen weiteren Tipp an.
- Jede Füllung behält ihre Maske für Undo im Speicher (ein Byte pro Pixel der gefüllten Fläche).
- Das Polygon zeigt beim Zeichnen nur seine Linie, nicht den fertigen Pinselstrich.
- Ein Finger allein bewegt das Lineal nicht. Es wirkt auf Pinsel, Radierer und das Werkzeug „Linie“, nicht auf Rechteck, Ellipse, Polygon und Verläufe.
- Mit Einrasten gibt es keine Form-Erkennung. Rechteck und Ellipse wählen die zwei Fluchtrichtungen selbst (die, die die Diagonale am gleichmäßigsten teilen); für eine bestimmte Fläche ist das Polygon genauer.
- Text bleibt bearbeitbar, solange er nur als Ganzes frei transformiert wurde (verschieben, drehen, skalieren, spiegeln). Malen, Filter, Verzerren oder Transformieren mit Auswahl machen ihn zu Pixeln; Rückgängig macht ihn wieder zu Text.
- Es gibt ein Referenzbild, nicht mehrere. Es gehört zur App, nicht zum einzelnen Bild.
- Die Handy-Oberfläche ist fürs Hochformat gemacht; im Querformat bleibt für das Bild wenig Höhe. Ob Handy- oder Tablet-Oberfläche, wird beim Start entschieden (ein Foldable wechselt beim Aufklappen nicht).
- Wird die App beendet, während die Kamera offen ist, geht das Foto nicht ins Bild (es liegt aber in `Bilder/YFPaint`).
- Ein Absturz verliert die Änderungen der letzten zwei Sekunden.
- PSD-Export: Ebenenmasken werden in die Pixel eingerechnet, Einstellungsebenen fehlen. Gruppen bleiben Gruppen, mit Name, Sichtbarkeit, Deckkraft und Mischmodus (wie hier für sich zusammengesetzt, nicht „Hindurchwirken“). Komprimiert wird wie bei Photoshop (RLE): Zeichnungen werden klein, Fotos bleiben groß.
- PSD-Import: nur 8 Bit RGB, keine PSB. Gruppen bleiben Gruppen, aber nur eine Stufe: eine Gruppe, die eine andere enthält, wird aufgelöst (ihre Einstellungen gehen verloren); „Hindurchwirken“ wird zu „Normal“. Masken, Effekte und Einstellungsebenen werden ignoriert, Textebenen kommen als Pixel.
- Der Zeitraffer nimmt ein Bild pro Änderung auf (nach kurzer Pause), höchstens 1280 px groß, als JPEG. Lange Bilder sammeln viele Einzelbilder (rund 50–100 KB pro Strich). Er beginnt mit dem Öffnen oder Anlegen in der App, nicht mit dem ursprünglichen Bild.
