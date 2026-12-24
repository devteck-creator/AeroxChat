# AeroxChat

Privater Android-Messenger von [DevTeck](https://devteck.de). Nachrichten sind Ende-zu-Ende-verschlüsselt. Der Server leitet sie nur weiter und hält sie höchstens vorübergehend im Arbeitsspeicher.

Dieses Repository enthält den vollständigen Quellcode der Android-App.

## Verschlüsselung

- **Nachrichten:** Double Ratchet mit PQXDH (X25519 und ML-KEM/Kyber) über [libsignal](https://github.com/signalapp/libsignal), Inhalt mit AES-256-GCM. Einstieg: [`crypto/Ratchet.kt`](app/src/main/java/de/devteck/aeroxchat/crypto/Ratchet.kt)
- **Absender:** Ab 2.1.0 steht der Absender nur noch verschlüsselt in der Nachricht, ab 2.2.0 auch bei Kontaktanfragen per QR-Code, ab 2.3.0 auch über eine geteilte Einladung. IP-Adresse, Empfänger und Zeitpunkt sieht der Server weiterhin, bei eingetippten IDs auch, wer anfragt. Beschreibung mit Grenzen: [`docs/sealed-sender.md`](docs/sealed-sender.md)
- **Ältere App-Versionen:** Mit Kontakten, deren App das neue Format noch nicht kennt, nutzt die App ein älteres Format mit wechselnden Schlüsseln. Einstieg: [`crypto/E2ee.kt`](app/src/main/java/de/devteck/aeroxchat/crypto/E2ee.kt)
- **Ablage auf dem Gerät:** AES-256-GCM mit einem Schlüssel aus dem Android-Keystore. Einstieg: [`crypto/SecureFileStore.kt`](app/src/main/java/de/devteck/aeroxchat/crypto/SecureFileStore.kt)
- **Anmeldung am Server:** Signatur je Anfrage, ohne Konto und Passwort. Beschreibung: [`docs/server-auth-spec.md`](docs/server-auth-spec.md)

Die App wurde bisher nicht von unabhängiger Stelle geprüft.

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
