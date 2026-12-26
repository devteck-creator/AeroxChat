# Längere Aerox-ID (Stufe 1 in 2.5.0, Stufe 2 in 2.6.0, Stufe 3 in 2.7.0)

## Problem

Die ID besteht aus 48 Bit des Schlüssel-Hashes. Ein zweiter Schlüssel mit derselben ID lässt sich mit etwa 2^48 Versuchen finden,
grob geschätzt in Tagen bis Wochen mit Grafikkarten. Folgen:

1. **Eingetippte ID:** Der Angreifer kann sich beim ersten Kontakt als der Gesuchte ausgeben. QR-Code und Einladung enthalten den ganzen
   Schlüssel und sind nicht betroffen, bestehende Kontakte auch nicht (ihr Schlüssel ist gespeichert und wird nie ersetzt).
2. **Server:** Er merkt sich den Schlüssel zu einer ID nur im RAM. Nach einem Neustart kann der Angreifer die ID zuerst belegen, der Besitzer
   wird mit 403 abgewiesen. Lesen kann der Angreifer die Nachrichten nicht.

## Neue ID

`AER-8A2F-9C31-4B70-D15E-07BC-A2F4-6E19-C3D8`

- 7 Gruppen: die ersten 14 Byte (112 Bit) desselben SHA-256 über denselben Schlüssel. **Die bisherige ID ist der Anfang der neuen.**
- 8. Gruppe: Prüfziffern, die ersten 2 Byte von SHA-256 über `AEROX-ID-v2\n` und die 14 Byte. Tippfehler fallen fast immer sofort auf.
- Niemand bekommt einen neuen Schlüssel. Die App rechnet die lange ID bestehender Kontakte aus dem gespeicherten Schlüssel selbst aus.

## Was innen bleibt

Die kurze Form bleibt als interner Name für Kontakte, Verläufe und Dateien, in der Sicherheitsnummer, in AX6-Hülle, Ausweis und Einladung.
Überall dort ist der ganze Schlüssel ohnehin beteiligt oder gespeichert. So müssen keine Chats umgezogen werden, und geprüfte Kontakte bleiben geprüft.
Zwei Kontakte mit gleicher kurzer ID lehnt die App weiterhin ab.

## Stufe 1: App (kein Server-Update)

- Profil, Kontaktprofil, Kopieren und Anfragen zeigen die lange ID, in zwei Zeilen zu vier Gruppen
- Eingetippt oder eingefügt: Prüfziffern prüfen und die lange ID beim Kontakt merken, bis sein Schlüssel da ist. Einen Schlüssel, der nicht zur
  langen ID passt, nimmt die App nicht an und warnt im Chat. Die Prüfung gilt an jeder Stelle, die einen ersten Schlüssel speichert
- Unvollständige lange ID: ablehnen, nie auf die kurze ausweichen
- Kurze ID eingetippt: nur noch nach einer Warnung, ab 2.7.0 gar nicht mehr
- Ältere Versionen erkennen im eingefügten Text den kurzen Anfang und funktionieren weiter, ohne den neuen Schutz

Behebt Folge 1 für alle, die die lange ID benutzen.

## Stufe 2: Server und App (2.6.0)

- Der Server versteht beide Formen, in der Anmeldung, beim Abholen, im WebSocket und als Empfänger. Ein Postfach gehört immer dem ganzen
  Schlüssel und heißt nach seiner langen ID
- **Verborgene Nachrichten** (`/deliver`): Im Ausweis steht der ganze Schlüssel des Empfängers. Der Server stellt immer an dessen lange ID zu,
  auch wenn eine ältere App noch die kurze nennt. Wer die kurze ID mit einem anderen Schlüssel belegt, bekommt davon nichts und kann nichts
  mehr blockieren
- **Offene Nachrichten** an eine kurze ID: Hat sich seit dem Start schon jemand mit ihr angemeldet, gehen sie in dessen Postfach. Sonst warten
  sie unter der kurzen ID, bis sich der Erste anmeldet
- Wer sich lang anmeldet, wird nie abgewiesen, weil ein anderer die kurze ID belegt. Er bekommt dann nur nicht, was an die kurze ging
- Beim Zustellen nennt der Server den Absender noch kurz, damit ältere Apps ihn erkennen. Gehört die kurze ID einem anderen Schlüssel, nimmt
  er offene Nachrichten dieses Absenders nicht an
- Die App ab 2.6.0 meldet sich lang an und adressiert lang, sobald sie den Schlüssel oder die lange ID des Kontakts kennt. Innen bleibt alles
  kurz, übersetzt wird nur in `network/WireId.kt`
- Der Server muss zuerst umgestellt sein: Einen Server, der nur die kurze Form kennt, erreicht 2.6.0 nicht

Von Folge 2 blieb bis Stufe 3: Wer die kurze ID zuerst belegt, verhindert offene Nachrichten des Besitzers und bekommt offene Nachrichten, die noch an
die kurze ID gehen. Das betrifft vor allem Anfragen an eine kurz eingetippte ID. Lesen kann er verschlüsselte Inhalte nicht. Er sieht
aber, wer angefragt hat, und könnte die Anfrage annehmen. Davor schützt schon seit Stufe 1 nur die lange ID, der QR-Code oder die Einladung.

## Stufe 3: Kurze Adressen abschalten (Server und App 2.7.0)

Unsicher ist nicht das Anmelden mit der kurzen ID, sondern das Adressieren. Bei der Anmeldung steht der ganze Schlüssel in der Anfrage, und nur
aus ihm ergibt sich das Postfach. Deshalb muss keine ältere App ausgesperrt werden.

- **Server:** Offene Nachrichten nimmt er nur noch an lange IDs an (sonst 410 `short_address`). Die Liste „ID zu Schlüssel“ ist weg, denn die
  lange ID beweist sich selbst. Den Absender nennt er lang. Nur Apps, die sich noch kurz anmelden (bis 2.5.0), bekommen ihn kurz
- **App 2.7.0:** Eine kurze ID allein nimmt sie nicht mehr an, eingetippt oder aus einem sehr alten QR-Code. Nennt der Server einen anderen
  Schlüssel mit derselben kurzen ID als Absender, verwirft sie die offene Nachricht. Bei einer Anfrage merkt sie sich die lange ID des
  Absenders und nimmt danach nur noch einen Schlüssel an, der dazu passt. Ist von einem Kontakt nur die kurze bekannt, wartet die Antwort,
  bis er sich meldet
- **Ältere Apps:** 2.6.0 läuft weiter, nur eine Anfrage an eine kurz eingetippte ID kommt nicht mehr an, ebenso Ablehnen und Zurückziehen einer
  offenen Anfrage. Bis 2.5.0 empfangen sie weiter und senden verborgen weiter (ab 2.1.0). Was sie offen senden, kommt
  erst nach dem Update an: neue Anfragen und die Annahme einer Anfrage, die über die lange ID kam. QR-Code und Einladung gehen weiter

Folge 2 ist damit behoben. Wer einen zweiten Schlüssel mit derselben kurzen ID hat, bekommt ein eigenes Postfach, in dem nichts Fremdes landet.
Empfänger mit Versionen bis 2.6.0 sehen bei offenen Nachrichten nur die kurze ID des Absenders. Ihm glauben sie wie bisher nichts, was nicht
unterschrieben ist, außer Anfragen und Antworten auf eigene offene Anfragen.

## Verworfen

- **Zuordnung auf dem Server speichern:** ergäbe eine dauerhafte Liste aller Nutzer
- **Neue Schlüssel für alle:** alle Kontakte müssten neu aufgebaut werden
- **Eingetippte IDs ganz abschaffen:** schützt gleich gut, nimmt aber den einzigen Weg ohne Kamera und ohne zweite App

## Grenzen

- Die lange ID beweist, wem der Schlüssel gehört, nur wenn sie selbst unverfälscht ankam (persönlich, am Telefon)
- Eine Anfrage über eine eingetippte ID bleibt für den Server sichtbar. Verborgen ist sie nur mit QR-Code oder Einladung

## Tests

Prüfziffern und Vertipper; kurze ID ist Anfang der langen; künstlich gleiche kurze ID mit anderem Schlüssel wird in jedem Weg abgelehnt; Sicherheitsnummer
bestehender Kontakte unverändert; Update über 2.4.0 ohne Verlust; gemischte Versionen in beide Richtungen; gleiche Testwerte in App und Server.
