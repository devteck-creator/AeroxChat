# Server-Anmeldung per Signatur (Phase 2c)

Stand: Client und Server fertig. Der Server lehnt Anfragen ohne gültige Signatur ab.

## Ziel

Ohne dieses Verfahren würde die Aerox ID genügen, um Nachrichten eines anderen abzuholen (`/messages/poll`, `/ws/{id}`) oder in
seinem Namen zu senden. Mit diesem Verfahren beweist der Client bei jeder Anfrage, dass er den privaten
Schlüssel zur ID besitzt. Der Server braucht dafür **keine Sitzungen und keine Passwörter**.

## Warum das ohne Schlüsselverzeichnis geht

**Ab 2.6.0** meldet sich die App mit der langen Aerox-ID an: 14 Byte des Hashes und 2 Byte Prüfziffern (siehe `long-id.md`). Der Server
nimmt zum Anmelden auch die kurze Form älterer Versionen an, die hier beschrieben ist. Alles andere gilt für beide gleich.

Die Aerox ID ist `AER-` + die ersten 6 Byte von `SHA-256(öffentlicher Schlüssel, DER/X.509)` als Hex in
Dreiergruppen zu je 4 Zeichen, Großbuchstaben (`AER-8A2F-9C31-4B70`). Der Client schickt den öffentlichen Schlüssel
mit. Der Server prüft: (1) Hash des Schlüssels passt zur ID, (2) Signatur passt zum Schlüssel.

**Ausnahme ab 2.1.0:** `POST /deliver` nimmt Nachrichten ohne Anmeldung an, dafür mit dem Zustellausweis des Empfängers
oder ab 2.2.0 zur Kontaktaufnahme mit dessen Einladung (siehe `sealed-sender.md`).

## Header (jede Anfrage, auch WebSocket-Handshake)

| Header | Inhalt |
|---|---|
| `X-Aerox-Sig-Version` | `1` |
| `X-Aerox-Id` | Aerox ID des Absenders |
| `X-Aerox-Pub` | öffentlicher Schlüssel, Base64 (DER/X.509, secp256r1) |
| `X-Aerox-Ts` | Zeit in Millisekunden seit 1970 |
| `X-Aerox-Nonce` | 32 Hex-Zeichen, pro Anfrage neu |
| `X-Aerox-Sig` | Base64 der ECDSA-Signatur (DER) über den Text unten, SHA-256 |

Ausgenommen: `GET …/version` (öffentlich).

## Signierter Text

Neun Zeilen, getrennt durch `\n`, ohne abschließenden Zeilenumbruch:

```
AEROX-SIG-v1
<METHODE in Großbuchstaben>
<Host in Kleinbuchstaben, ohne Port>
<Pfad, wie auf der Leitung, z. B. /api/v1/messages>
<Query, wie auf der Leitung, ohne "?", leer wenn keine>
<X-Aerox-Ts>
<X-Aerox-Nonce>
<SHA-256 des Request-Bodys als Hex, bei leerem Body der Hash von 0 Byte>
<X-Aerox-Id>
```

**Achtung Reverse-Proxy:** Der Pfad muss so rekonstruiert werden, wie der Client ihn gesendet hat. Entfernt Caddy
ein Präfix (`handle_path`), ergänzt der Server es wieder (Konfigurationswert) oder liest `X-Forwarded-Uri`.

## Prüfregeln auf dem Server

1. Version, ID, Pub, Ts, Nonce und Sig sind vorhanden, sonst `401`.
2. `|jetzt − Ts| ≤ 5 Minuten`, sonst `401`. Das begrenzt Wiedereinspielen.
3. Nonce wurde in den letzten 10 Minuten nicht gesehen (Speicher im RAM genügt), sonst `401`.
4. `ID == AER-… aus SHA-256(Pub)`, kurz oder lang, und Signatur über den rekonstruierten Text stimmt, sonst `401`.
5. **Postfach aus dem Schlüssel:** Es heißt immer nach der langen ID von `Pub`, auch bei einer Anmeldung mit der kurzen. Der Server merkt sich
   deshalb nicht, welcher Schlüssel zu welcher ID gehört (bis Stufe 3 der langen ID tat er das im RAM).
6. Berechtigung je Endpunkt:
   - `POST /auth/register`: Body-`trivorId` == `X-Aerox-Id`. Nur bis App 2.5.0: Sie schickte dabei den Anzeigenamen mit, der Server verwarf ihn.
     Ab 2.6.0 ruft die App das nicht mehr auf, den Namen bekommen nur Kontakte.
   - `POST /messages`: Body-`senderId` == `X-Aerox-Id`. `recipientId` muss eine lange ID mit richtigen Prüfziffern sein, sonst `410`.
   - `GET /messages/poll?recipientId=…`: `recipientId` == `X-Aerox-Id`.
     Ab App 2.8.1 zusätzlich, alles mit unterschrieben:
     - `keep=1`: Der Server löscht beim Abholen nichts und liefert Portionen (bis 1 MB und 50 Nachrichten, Größere einzeln zuletzt). Jede
       Nachricht trägt eine zufällige Nummer `ref`, alle stehen auch in der Kopfzeile `X-Aerox-Refs`. Auch über den WebSocket kommt sie mit.
     - `ack=<ref>.<ref>…`: Diese Nachrichten hat die App gespeichert, der Server löscht sie. Fremde Postfächer erreicht das nicht.
     - `small=1`: Größere gerade nicht, ihre Übertragung ist eben abgerissen.
     - Ohne `keep` (bis App 2.8.0) kommt alles auf einmal und ist danach gelöscht, auch wenn es unterwegs verloren geht.
   - `WS /ws/{id}`: `{id}` == `X-Aerox-Id`.
   - Alle weiteren Endpunkte mit einer ID im Pfad oder Body: dieselbe Regel.

Verletzung der Berechtigung: `403`.

## Einführung ohne Ausfall

1. **Beobachten:** Server prüft und protokolliert nur den Zähler "gültig / ungültig / fehlend" (keine IDs, keine Inhalte), lehnt nichts ab.
2. Neue App-Version an alle verteilen (`/version` mit `forceUpdate`).
3. Wenn fast alle Anfragen gültig sind: **erzwingen**. Alte Versionen ohne Header werden abgelehnt.

## Referenz (FastAPI, ungetestet)

```python
import base64, hashlib, time
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from starlette.middleware.base import BaseHTTPMiddleware
from starlette.responses import JSONResponse

SKEW_MS = 5 * 60 * 1000
NONCE_TTL = 10 * 60
seen_nonces: dict[str, float] = {}      # nonce -> Ablaufzeit
PUBLIC_PREFIX = ""                      # falls der Proxy ein Präfix entfernt, hier ergänzen

def aerox_id(pub_der: bytes) -> str:
    h = hashlib.sha256(pub_der).digest()[:6].hex().upper()
    return f"AER-{h[0:4]}-{h[4:8]}-{h[8:12]}"

class AeroxAuth(BaseHTTPMiddleware):
    async def dispatch(self, request, call_next):
        if request.url.path.endswith("/version"):
            return await call_next(request)
        h = request.headers
        try:
            assert h["x-aerox-sig-version"] == "1"
            id_, ts, nonce = h["x-aerox-id"], int(h["x-aerox-ts"]), h["x-aerox-nonce"]
            pub = base64.b64decode(h["x-aerox-pub"]); sig = base64.b64decode(h["x-aerox-sig"])
            now = time.time()
            assert abs(now * 1000 - ts) <= SKEW_MS
            seen_nonces.update({k: v for k, v in seen_nonces.items() if v > now})
            assert nonce not in seen_nonces
            assert aerox_id(pub) == id_
            body = await request.body()
            canonical = "\n".join([
                "AEROX-SIG-v1", request.method.upper(), request.url.hostname.lower(),
                PUBLIC_PREFIX + request.url.path, request.url.query or "",
                str(ts), nonce, hashlib.sha256(body).hexdigest(), id_,
            ])
            key = serialization.load_der_public_key(pub)
            key.verify(sig, canonical.encode(), ec.ECDSA(hashes.SHA256()))
        except Exception:
            return JSONResponse({"detail": "unauthorized"}, status_code=401)
        seen_nonces[nonce] = time.time() + NONCE_TTL
        request.state.aerox_id = id_
        return await call_next(request)
```

Danach in jedem Endpunkt `request.state.aerox_id` gegen `senderId` / `recipientId` / `{id}` vergleichen.
Für den WebSocket-Handshake gilt dasselbe (Header im Upgrade-Request); BaseHTTPMiddleware erfasst WebSockets nicht,
dort die Prüfung direkt im Endpunkt vor `accept()` aufrufen.

## Grenzen

- Die kurze ID hat nur 48 Bit. Mit viel Rechenleistung lässt sich ein zweiter Schlüssel mit derselben ID finden. Als Adresse nimmt der Server
  sie deshalb nicht mehr an, siehe `long-id.md`.
- Dieses Verfahren regelt nur die Anmeldung. Die Inhalte sind davon unabhängig Ende-zu-Ende-verschlüsselt (Double Ratchet mit PQXDH über libsignal).
- Bei angemeldeten Anfragen sieht der Server IP-Adresse, ID und Zeitpunkt. Mit „Über Tor empfangen“ (ab 2.9.0) sieht er die IP-Adresse nicht. Was beim Senden verborgen bleibt, steht in `sealed-sender.md`.
