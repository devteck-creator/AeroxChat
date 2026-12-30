# Anrufe

Anrufe gibt es ab 2.11.0. Das Gespräch ist Ende-zu-Ende verschlüsselt, mit neuen Schlüsseln für jeden Anruf. Ab 2.13.0 gibt es zwei Wege dafür.
Ab Werk läuft alles über Tor.

## Klingeln

Der Anrufer schickt ein Angebot als verborgene Nachricht über den Server, siehe [`sealed-sender.md`](sealed-sender.md). Es ist so groß und so
aufgebaut wie eine kurze Textnachricht. Darin stehen eine zufällige Anrufnummer, ein einmaliger öffentlicher Schlüssel und der Weg, auf dem der
Anrufer zu erreichen ist. Verschlüsselt ist es zusätzlich mit einem Anruf-Schlüssel, den beide Kontakte vorher im Chat ausgetauscht haben.

## Weg 1: über Tor (ab Werk)

Der Anrufer ist für diesen einen Anruf unter einer neuen Tor-Adresse erreichbar, der Angerufene verbindet sich dorthin. Der Server ist am
Gespräch nicht beteiligt. Keiner sieht die IP-Adresse des anderen.

## Weg 2: über den Server (ab 2.13.0, ab Werk aus)

Einschaltbar unter „Tor & Bridges“ mit „Anrufe über den Server“. Der Server reicht dann verschlüsselte Pakete zwischen beiden Handys weiter.

- **Nur wenn beide es eingeschaltet haben.** Der Anrufer bietet zuerst den Server an und nach etwa 3 Sekunden zusätzlich Tor, wenn bis dahin
  keine Verbindung steht. Wer den Weg nicht eingeschaltet hat, übergeht das erste Angebot, ohne sich beim Server für das Gespräch zu melden. Es klingelt dann über Tor
- **Hat ihn nur der Anrufer eingeschaltet,** meldet sich sein Handy trotzdem beim Server und wartet dort. Der Server sieht dann seine IP-Adresse
  und den Zeitpunkt, das Gespräch selbst läuft über Tor
- **Kein stilles Ausweichen.** Kommt ein Anruf über Tor nicht durch, wechselt die App nie von selbst zum Server
- Wer Tor ausschaltet, schaltet diesen Weg mit ein, der Dialog davor sagt das. Wer Tor schon vor dem Update aus hatte, telefoniert weiter
  über Tor, bis er den Schalter selbst umlegt
- Er geht nicht zusammen mit „Über Tor empfangen“, denn der Server soll die IP-Adresse dann gar nicht sehen
- Das Klingeln selbst geht weiter über Tor, solange „Über Tor senden“ an ist. Sonst erführe der Server auch bei Kontakten ohne diesen Weg, wer
  anruft. In Netzen, die Tor ganz sperren, hilft dieser Weg deshalb nur mit ausgeschaltetem Tor
- Der Anruf-Bildschirm nennt den Weg, den das Gespräch nimmt

Ablauf: Der Anrufer denkt sich eine Raumnummer aus (32 zufällige Byte) und schickt sie im verschlüsselten Angebot. Beide verbinden sich mit
`wss://…/api/v1/call` und nennen sie im ersten Paket, nicht in der Adresse. Angemeldet wird sich dort nicht, und eine Aerox-ID kommt nicht vor.
Danach reicht der Server nur noch Pakete von genau 300 Byte durch. Er speichert und protokolliert nichts.

## Verschlüsselung (auf beiden Wegen gleich)

Aus zwei einmaligen Schlüsseln (ECDH, secp256r1) und dem Anruf-Schlüssel der beiden Kontakte entsteht für jeden Anruf ein neuer, je Richtung
einer (HKDF, AES-256-GCM). Beide legen sich dabei auf beide Aerox-IDs, die Anrufnummer und den Weg fest. Wer dazwischen sitzt, auch der Server,
kann nicht mithören und sich nicht als einer der beiden ausgeben. Alle 60 ms geht ein gleich großes Paket hinaus, egal ob jemand spricht.
Code: [`call/CallCrypto.kt`](../app/src/main/java/de/devteck/aeroxchat/call/CallCrypto.kt),
[`call/Calls.kt`](../app/src/main/java/de/devteck/aeroxchat/call/Calls.kt), [`call/RelayPipe.kt`](../app/src/main/java/de/devteck/aeroxchat/call/RelayPipe.kt)

## Grenzen

| | über Tor | über den Server |
|---|---|---|
| Server hört mit | nein | nein |
| Server sieht beim Gespräch die IP-Adressen | nein | ja, beide |
| Server sieht, wann und wie lange telefoniert wird | nur das Klingeln, und das nicht als solches erkennbar | ja |
| Server kann erkennen, wer mit wem spricht | nicht am Gespräch | ja, über die IP-Adressen der angemeldeten Verbindungen |
| Gesprächspartner sieht die IP-Adresse | nein | nein |
| Internetanbieter sieht | dass Tor benutzt wird | dass eine Verbindung zum Server besteht |

- Am gleichmäßigen Datenstrom kann der Internetanbieter auf beiden Wegen vermuten, dass telefoniert wird
- Dass der Server nichts speichert, lässt sich von außen nicht prüfen. Wer ihm nicht traut, bleibt bei Tor
- Bei wenigen Nutzern lässt sich auch bei Tor aus Zeitpunkten raten, siehe [`sealed-sender.md`](sealed-sender.md)
