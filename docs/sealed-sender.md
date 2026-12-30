# Nachrichten ohne lesbare Absenderangabe (AX6, ab 2.1.0)

## Ziel

Eine Nachricht enthält für den Server keinen Absender mehr. Er sieht Empfänger, Zeitpunkt und ungefähre Größe.

## Ablauf

1. Jede App unterschreibt mit ihrer Aerox-Identität einen **Zustellausweis** und schickt ihn ihren Kontakten in einer
   AX5-Nachricht: `[TRIVOR_PASS:<Nummer>:<Signatur>:<Umschlagschlüssel>:<Geheimwert>]`. Alle Kontakte bekommen denselben.
   Bestätigt wird mit `[TRIVOR_PASS_OK:<Nummer>]`, sonst kommt er täglich noch einmal.
2. Wer den Ausweis hat, sendet an `POST /api/v1/deliver`, ohne sich anzumelden und jedes Mal über eine neue Verbindung:
   Kopfzeile `X-Aerox-Pass`, Body `{recipientId, encryptedData, messageId}`.
3. Der Server prüft nur den Ausweis und stellt mit `senderId = ""` zu.
4. Der Empfänger öffnet die Hülle und erfährt den angeblichen Absender. Bewiesen ist er erst durch die innere Nachricht.

## Zustellausweis

- Kopfzeile: `1.<öffentlicher Schlüssel, Base64 DER>.<Nummer>.<ECDSA-Signatur, Base64 DER>`
- Signierter Text: `AEROX-PASS-v1\n<Aerox-ID>\n<Nummer>`, die Nummer ist der Ausstellzeitpunkt in Millisekunden
- Neu alle 14 Tage, benutzbar 45 Tage (Server: 46), privater Umschlagschlüssel wird nach 53 Tagen gelöscht
- **Kontakt entfernt:** neuer Ausweis für alle übrigen. Eine Stunde später nennt die App dem Server beim Abholen und beim
  WebSocket den ältesten gültigen (`passMin` in der signierten Anfrage). Der Wert liegt nur im RAM und steigt nur.
- **Ausweis abgelehnt (403 `pass_rejected`) oder abgelaufen:** Nachrichten warten. Die App fragt über den angemeldeten Weg
  nach (`[TRIVOR_KEYREQ]`). Nur Ausweis, Startpaket und Schlüssel dürfen dann noch angemeldet hinaus.

## Hülle AX6

`"AX6." + Base64(Kopf) + "." + Inhalt`

- Kopf: Version(1) | Nummer(8) | Einmalschlüssel P-256(65) | IV(12) | AES-256-GCM-Chiffretext
- Klartext: Absender, Nachrichtennummer, Art, innerer Kopf, ab 2.14.0 Frage nach der Bestätigung (32 Zeichen), je mit Länge(4),
  aufgefüllt auf mindestens 1 KB
- AAD: Kopf bis zum IV und Aerox-ID des Empfängers
- Schlüssel: HKDF-SHA256 über ECDH(Einmalschlüssel, Umschlagschlüssel) und Geheimwert
- Inhalt: der schon verschlüsselte Inhalt der AX5-Nachricht, unverändert

Der Geheimwert kommt nur über AX5 (mit ML-KEM) zu den Kontakten. Fällt ECDH einmal durch Quantencomputer, kann der
Serverbetreiber die Hülle trotzdem nicht öffnen, außer ein Kontakt des Empfängers hilft ihm.

## Verborgene Kontaktaufnahme (ab 2.2.0)

Der QR-Code enthält neben ID und Schlüssel eine **Einladung** (`"i"`): `<Nummer, Basis 36>.<Base64 aus Signatur(64) | Umschlagschlüssel(33) |
Geheimwert(16)>`. Ältere Versionen überspringen das Feld.

Ab 2.5.0 steht auch der Name darin (`"name"`), gekürzt auf das, was ohne größeren Code passt. In der geteilten Einladung steht er nicht.

- Kopfzeile: `2.<öffentlicher Schlüssel>.<Nummer>.<Signatur>`, signierter Text `AEROX-INVITE-v1\n<Aerox-ID>\n<Nummer>`
- Der Server lässt damit nur kleine Nachrichten zu (16 KB) und höchstens 50 wartende je Empfänger
- Neu alle 7 Tage, benutzbar 30 Tage (Server: 31), privater Schlüssel wird nach 38 Tagen gelöscht
- „Neuen QR-Code erstellen“ löscht alle alten Schlüssel sofort und nennt dem Server die älteste gültige Nummer (`inviteMin`)

### Einladung teilen (ab 2.3.0)

Derselbe Inhalt als Text für andere Messenger: `AEROX1` und 250 Zeichen Base32 (A–Z, 2–7) aus Identitätsschlüssel, komprimiert (33) |
Nummer (6) | Signatur, Umschlagschlüssel, Geheimwert (113) | SHA-256 über `AEROX1` und die Daten davor, gekürzt (4). Die Aerox-ID ergibt sich aus dem Schlüssel.

- Eingefügt oder über „Teilen“ an AeroxChat geschickt. Vor jeder Anfrage steht eine Bestätigung, auch wenn eine andere App den Text schickt
- Unvollständige oder veränderte Einladungen lehnt die App ab und weicht nicht auf die offene Anfrage aus
- Absichtlich kein Link: Ein Webserver würde sehen, wer ihn öffnet
- Der Kontakt gilt nicht als geprüft, denn der Text könnte unterwegs ausgetauscht worden sein. Der Übertragungsweg sieht, wer wem eine Einladung schickt

### Ablauf

Alle Nachrichten stecken in einer AX6-Hülle mit immer 8 KB Kopfdaten und sehen für den Server gleich aus. Inhalt: `"AXC1." + Base64(Signatur) + "." + JSON`,
unterschrieben mit der Aerox-Identität über `AEROX-CONTACT-v1\n<Empfänger>\n<JSON>`.

1. **REQUEST** A → B: Schlüssel von A, Name, Empfangsschlüssel, AX5-Startpaket, aktuelle Einladung von A, Zufallszahl `ref`,
   ab 2.5.0 auch der Zustellausweis von A
2. **ACCEPT** B → A: AX5-Nachricht mit dem Zustellausweis von B, bezogen auf `ref`, ab 2.5.0 auch der Name von B.
   Kennt B den Ausweis von A schon aus der Anfrage, folgen Profil und Nachrichten von B sofort, sonst erst, wenn A ihn nachreicht.
   Danach schickt A Profil und (noch einmal) den eigenen Ausweis.
3. **REJECT** B → A oder **CANCEL** A → B, bezogen auf `ref`

Anfrage und Annahme werden nach 10 Minuten, 1 Stunde, 6 Stunden und dann täglich wiederholt, bis eine Antwort da ist. Beantwortete Anfragen merkt sich
die App, bis der Schlüssel zum Öffnen gelöscht ist. Erneut eingespielte bewirken nichts. Bis der Ausweis da ist, warten Nachrichten, die App fragt nicht offen nach.

B benutzt den Ausweis aus der Anfrage erst nach dem Annehmen und erst, wenn die Annahme beim Server ist: Vorher verwirft A alles andere von B.
Lehnt B ab oder bricht A ab, stellt A allen übrigen Kontakten einen neuen Ausweis aus, der alte läuft ab.

A legt absichtlich den allgemeinen Code bei und keine Einladung nur für B. An deren Nummer könnte der Server Anfrage und Antwort verbinden.

Fehlt eine gültige Einladung (ID eingetippt, alter Code), fragt die App, ob die Anfrage offen gesendet werden soll. Sie weicht nie still aus.

**Eine Anfrage löscht nichts.** Kommt sie von einem bestehenden Kontakt, läuft der Chat weiter, bis der Nutzer sie annimmt und das Löschen des
Verlaufs bestätigt. Ablehnung und Abbruch beenden nur die passende Anfrage, ein früherer Verlauf bleibt lesbar.

## Regeln für den Empfang ohne Absenderangabe

Mit dem Zustellausweis angenommen werden nur AX2 bis AX5 und unterschriebene Schlüssel (`KEYS3`) von bestätigten Kontakten. Anfragen, Bestätigungen und alle
anderen offenen Steuernachrichten werden verworfen. Ist etwas nicht lesbar, erscheint kein Hinweis im Chat des angeblichen Absenders.

## Sofortige Empfangsbestätigung (ab 2.14.0)

Der zweite Haken wartet nicht mehr auf die verschlüsselte Bestätigung. Sie kommt weiterhin 2 bis 15 Sekunden verzögert, denn eine sofortige
Nachricht zurück würde dem Server zeigen, wer geschrieben hat.

1. Der Absender lässt die anonyme Verbindung seiner Nachricht offen und fragt darüber `POST /api/v1/arrived` mit der Nummer der Hülle
2. Hat das Handy des Empfängers die Nachricht gespeichert, schickt es über seine angemeldete Verbindung `{"got": [Nummer, Nachweis]}`
3. Der Server reicht den Nachweis an die wartende Verbindung weiter. Nach 45 Sekunden antwortet er ohne

- Frage und Nachweis: je HMAC-SHA256 über die innere Nachrichtennummer, gekürzt auf 16 Byte, mit dem Schlüssel, den beide Kontakte auch für
  Anrufe teilen. Der Server kann den Nachweis nicht fälschen
- Der Empfänger antwortet nur, wenn die Frage in der Hülle stimmt. Sonst könnte ein Kontakt unter fremdem Namen testen, wen er kennt
- Je Nachricht nur einmal und mit einer zufälligen Pause bis zu einer halben Sekunde
- Geht auch bei gesperrter App: Dann liegt die Nachricht verschlüsselt auf dem Handy, gelesen ist sie nicht
- Der Nachweis ändert nur die Anzeige. Aufgehoben und notfalls erneut gesendet wird die Nachricht, bis die verschlüsselte Bestätigung da ist
- Der Server sieht zusätzlich, wie lange die anonyme Verbindung offen bleibt. Verliert das Handy des Absenders in diesen Sekunden das Netz,
  enden seine Verbindungen gleichzeitig. Ein Betreiber, der darauf achtet, könnte sie dann eher zusammenbringen
- Ein Kontakt erfährt dadurch schneller als bisher, ob das andere Handy gerade verbunden ist

## Senden über Tor (ab 2.4.0)

- Nur `POST /api/v1/deliver` geht über Tor, an einen Onion-Dienst neben dem Server. Seine Adresse steht fest in der App ([`tor/Onion.kt`](../app/src/main/java/de/devteck/aeroxchat/tor/Onion.kt)) und ist
  zugleich der Schlüssel, mit dem Tor den Server prüft und bis zu ihm verschlüsselt. Es ist kein Austrittsknoten beteiligt
- Jede Nachricht bekommt eine eigene Verbindung und mit einem zufälligen SOCKS-Namen einen eigenen Weg
- Antwortet ein Weg nicht zügig, beginnt die App nach 6 und 13 Sekunden daneben weitere und nimmt den schnellsten. Übertragen wird nur über einen
- Solange die App offen ist (und bis zu zwei Minuten danach), hält sie zwei fertige Wege bereit, damit das Senden nicht erst auf den
  Aufbau wartet. Jeder trägt weiterhin nur eine Nachricht. Der Server sieht dadurch unbenutzte Verbindungen aus dem Tor-Netz. Sie
  entstehen zufällig versetzt, bei wenigen Nutzern lässt sich aus den Zeitpunkten trotzdem eher raten, welche zusammengehören
- Antwortet ein Weg bei einer kleinen Nachricht 7 Sekunden nicht, nimmt der nächste Versuch einen anderen
- Der verschlüsselte Inhalt nennt ab 2.5.0 die Schreibzeit. Der Empfänger ordnet danach, wenn eine spätere Nachricht früher ankommt
- Ohne Netz schaltet die App Tor ab (`DisableNetwork`). Sonst hielte es nacheinander alle Einstiegsknoten für defekt, auch seine festen,
  und müsste danach fremde nehmen. Ist das Netz wieder da oder hat es gewechselt, setzt sie Tor neu an, ebenso,
  wenn trotz Netz nichts hinausging. Entsteht ein Weg nicht zügig, lässt sie die Liste der Zugänge zum Server neu laden (`NEWNYM`)
- Wartende Chat-Nachrichten gehen zu viert gleichzeitig hinaus, jede auf ihrem eigenen Weg. Mitteilungen wie „bearbeitet“ gehen einzeln
- **Kein stilles Ausweichen:** Kommt Tor nicht durch, wartet die Nachricht. Direkt gesendet wird nur nach Zustimmung (10 Minuten) oder wenn
  Tor in den Einstellungen aus ist
- Tor läuft in einem eigenen Prozess und ist nur über eine Datei im privaten Ordner der App erreichbar, nicht über einen offenen Port
- **Bridges (ab 2.12.0):** Kommt Tor nicht durch, versucht es die App nach etwa 12 Sekunden über mitgelieferte öffentliche obfs4-Bridges,
  danach über Snowflake. Der letzte Weg, der ging, wird bis zu 6 Stunden zuerst probiert. Einstellbar sind auch „Immer“ und eine eigene Bridge.
  Dann verbindet sich Tor nie direkt. Fehlt die Bibliothek oder geht keine Bridge, bleibt die Nachricht liegen
- Über eine Bridge gelten doppelte Wartezeiten, weil Wege dort länger zum Entstehen brauchen
- Nur solange eine Bridge benutzt wird, lauscht die Bibliothek [IPtProxy](https://github.com/tladesignz/IPtProxy) auf einem Port, der nur auf dem
  Handy selbst erreichbar ist (`127.0.0.1`). Andere Apps auf dem Handy könnten ihn mitbenutzen, um die Bridge zu erreichen. An Tor, Nachrichten oder Schlüssel kommen sie darüber nicht
- Bibliothek: [tor-android](https://github.com/guardianproject/tor-android) des Guardian Project mit Tor, OpenSSL, libevent, zlib, zstd und xz. Lizenzen: [`third-party-licenses.md`](third-party-licenses.md)

## Grenzen

- **IP-Adresse:** Beim verborgenen Senden über Tor (ab 2.4.0) sieht der Server sie nicht. Beim Empfangen, Anmelden und bei offenen
  Nachrichten sieht er sie weiterhin, außer „Über Tor empfangen“ ist an (ab 2.9.0, ab Werk aus). Dann läuft auch das über Tor. Aerox-ID
  und Verbindungszeiten sieht er in jedem Fall. Bis 2.3.0 oder ohne Tor kann ein manipulierter Server beides vergleichen und den Absender oft erraten.
- **Wenige Nutzer:** Tor verbirgt, woher eine Nachricht kommt, nicht wann. Sind nur wenige Handys verbunden, lässt sich aus Zeitpunkten raten.
- **Tor ist erkennbar:** Der Internetanbieter sieht, dass das Handy Tor nutzt. Manche Netze sperren es. Bridges erschweren beides, verhindern es
  aber nicht sicher: Die mitgelieferten sind öffentlich bekannt. Eine Bridge sieht die IP-Adresse des Handys, wie sonst der erste Tor-Knoten
- **Kontaktaufnahme:** Ohne gültige Einladung laufen Anfrage, Annahme, erster Schlüsselaustausch und die Verteilung des ersten Ausweises
  angemeldet. Mit Einladung sieht der Server, dass jemand angefragt wird, aber nicht von wem. Beim Scannen sind beide Handys oft im selben WLAN:
  Ohne Tor lässt sich die Anfrage über die IP-Adresse leicht zuordnen.
- **QR-Code ist kein Geheimnis:** Wer ihn hat, kann Anfragen schicken. Bewiesen ist nur die Aerox-ID. Den Namen enthält er ab 2.8.0 nicht
  mehr (2.5.0 bis 2.7.0 schon), er kommt verschlüsselt nach dem Annehmen. Aus älteren Codes zeigt die App ihn weiterhin an.
- **Erzwungene Nachfrage:** Lehnt ein manipulierter Server gültige Ausweise ab, verraten die Nachfragen, welche Kontakte es gibt.
  Nachrichten gehen trotzdem nicht offen hinaus.
- **Zeitmuster:** Bestätigungen kommen 2 bis 15 Sekunden verzögert, Schlüssel und Ausweise mit zufälligen Pausen. Ein
  Betreiber, der lange mitschreibt, kann aus Mustern trotzdem Vermutungen ableiten.
