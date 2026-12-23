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
- Klartext: Absender, Nachrichtennummer, Art, innerer Kopf, je mit Länge(4), aufgefüllt auf mindestens 1 KB
- AAD: Kopf bis zum IV und Aerox-ID des Empfängers
- Schlüssel: HKDF-SHA256 über ECDH(Einmalschlüssel, Umschlagschlüssel) und Geheimwert
- Inhalt: der schon verschlüsselte Inhalt der AX5-Nachricht, unverändert

Der Geheimwert kommt nur über AX5 (mit ML-KEM) zu den Kontakten. Fällt ECDH einmal durch Quantencomputer, kann der
Serverbetreiber die Hülle trotzdem nicht öffnen, außer ein Kontakt des Empfängers hilft ihm.

## Regeln für den Empfang ohne Absenderangabe

Angenommen werden nur AX2 bis AX5 und unterschriebene Schlüssel (`KEYS3`) von bestätigten Kontakten. Anfragen, Bestätigungen und alle
anderen offenen Steuernachrichten werden verworfen. Ist etwas nicht lesbar, erscheint kein Hinweis im Chat des angeblichen Absenders.

## Grenzen

- **IP-Adresse:** Der Server sieht sie bei jeder Verbindung. Wer ihn manipuliert, kann sie mit der angemeldeten Verbindung
  desselben Handys vergleichen und den Absender oft erraten. Dagegen hilft nur ein unabhängiger Zwischenserver oder Tor.
- **Kontaktaufnahme:** Anfrage, Annahme, erster Schlüsselaustausch und die Verteilung des ersten Ausweises laufen angemeldet.
- **Erzwungene Nachfrage:** Lehnt ein manipulierter Server gültige Ausweise ab, verraten die Nachfragen, welche Kontakte es gibt.
  Nachrichten gehen trotzdem nicht offen hinaus.
- **Zeitmuster:** Bestätigungen kommen 2 bis 15 Sekunden verzögert, Schlüssel und Ausweise mit zufälligen Pausen. Ein
  Betreiber, der lange mitschreibt, kann aus Mustern trotzdem Vermutungen ableiten.
