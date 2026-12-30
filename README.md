# AeroxChat

Privater Android-Messenger von [DevTeck](https://devteck.de). Nachrichten sind Ende-zu-Ende-verschlüsselt. Der Server leitet sie nur weiter und hält sie höchstens vorübergehend im Arbeitsspeicher.

Dieses Repository enthält den vollständigen Quellcode der Android-App. Der Code des Servers liegt in [AeroxChat-Server](https://github.com/devteck-creator/AeroxChat-Server). Welcher Code auf dem Server von DevTeck läuft, lässt sich von außen nicht prüfen. Die Verschlüsselung ist deshalb so gebaut, dass sie dem Server nicht vertrauen muss.

## Verschlüsselung

- **Nachrichten:** Double Ratchet mit PQXDH (X25519 und ML-KEM/Kyber) über [libsignal](https://github.com/signalapp/libsignal), Inhalt mit AES-256-GCM. Einstieg: [`crypto/Ratchet.kt`](app/src/main/java/de/devteck/aeroxchat/crypto/Ratchet.kt)
- **Absender:** Ab 2.1.0 steht der Absender nur noch verschlüsselt in der Nachricht, ab 2.2.0 auch bei Kontaktanfragen per QR-Code, ab 2.3.0 auch über eine geteilte Einladung. Empfänger und Zeitpunkt sieht der Server weiterhin, bei eingetippten IDs auch, wer anfragt. Beschreibung mit Grenzen: [`docs/sealed-sender.md`](docs/sealed-sender.md)
- **IP-Adresse:** Ab 2.4.0 gehen Nachrichten ohne Absenderangabe über [Tor](https://www.torproject.org/) an den Server, er sieht dabei die IP-Adresse nicht. Beim Empfangen und Anmelden sieht er sie weiterhin, außer man schaltet ab 2.9.0 „Über Tor empfangen“ ein (ab Werk aus). Die Aerox-ID und wann jemand verbunden ist, sieht er auch dann. Sperrt ein Netz Tor, versucht es die App ab 2.12.0 über Bridges (obfs4, Snowflake), ohne Garantie, dass sie durchkommen. Ohne Tor wartet die Nachricht, direkt gesendet wird nur nach Zustimmung oder wenn Tor in den Einstellungen aus ist. Einstieg: [`tor/Tor.kt`](app/src/main/java/de/devteck/aeroxchat/tor/Tor.kt), [`tor/Receive.kt`](app/src/main/java/de/devteck/aeroxchat/tor/Receive.kt)
- **Anrufe:** Ab 2.11.0 Ende-zu-Ende-verschlüsselt über Tor, mit neuen Schlüsseln für jeden Anruf. Ab 2.13.0 geht das auf Wunsch auch über den Server (ab Werk aus, beide müssen es einschalten). Er kann nicht mithören, sieht dann aber beide IP-Adressen und die Dauer. Beschreibung mit Grenzen: [`docs/calls.md`](docs/calls.md)
- **Aerox-ID:** Ab 2.5.0 zeigt die App eine längere ID mit Prüfziffern. Wird sie eingetippt, nimmt die App nur den Schlüssel an, der dazu passt. Ab 2.6.0 meldet sich die App auch am Server mit der langen ID an. Ab 2.7.0 reicht die kurze ID allein nicht mehr, und der Server stellt an kurze IDs nichts mehr zu. Beschreibung mit Grenzen: [`docs/long-id.md`](docs/long-id.md)
- **Ältere App-Versionen:** Mit Kontakten, deren App das neue Format noch nicht kennt, nutzt die App ein älteres Format mit wechselnden Schlüsseln. Einstieg: [`crypto/E2ee.kt`](app/src/main/java/de/devteck/aeroxchat/crypto/E2ee.kt)
- **Ablage auf dem Gerät:** AES-256-GCM mit einem Schlüssel aus dem Android-Keystore. Einstieg: [`crypto/SecureFileStore.kt`](app/src/main/java/de/devteck/aeroxchat/crypto/SecureFileStore.kt)
- **Anmeldung am Server:** Signatur je Anfrage, ohne Konto und Passwort. Beschreibung: [`docs/server-auth-spec.md`](docs/server-auth-spec.md)

Die App wurde bisher nicht von unabhängiger Stelle geprüft.

## Sicherheitslücke gefunden?

Bitte nicht öffentlich als Issue melden, sondern über „Report a vulnerability“ im Reiter „Security“ dieses Repositorys.

## Selbst bauen

Benötigt werden das Android SDK und ein JDK (zum Beispiel aus Android Studio).

```
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

Das Ergebnis ist nicht signiert. Für den Emulator (x86_64) zusätzlich `-PemulatorAbi` angeben.

## Lizenz

Copyright (C) 2026 DevTeck

AeroxChat ist freie Software unter der GNU Affero General Public License, nur Version 3 (AGPL-3.0-only). Der volle Text steht in [`LICENSE`](LICENSE). Die Software wird ohne jede Gewährleistung bereitgestellt.

Enthält [libsignal](https://github.com/signalapp/libsignal), Copyright Signal Messenger, LLC, AGPL-3.0-only. AeroxChat ist kein Produkt von Signal und steht in keiner Verbindung zu Signal.

Enthält [tor-android](https://github.com/guardianproject/tor-android) des Guardian Project mit Tor und weiteren Bibliotheken sowie ab 2.12.0 [IPtProxy](https://github.com/tladesignz/IPtProxy) für die Bridges. Lizenztexte: [`docs/third-party-licenses.md`](docs/third-party-licenses.md). AeroxChat ist kein Produkt des Tor Project oder des Guardian Project und steht in keiner Verbindung zu ihnen.
