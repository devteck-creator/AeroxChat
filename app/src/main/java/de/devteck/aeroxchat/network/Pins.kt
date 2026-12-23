package de.devteck.aeroxchat.network

import okhttp3.CertificatePinner

/**
 * Zertifikats-Pinning für den Server.
 *
 * Die App vertraut nur noch Zertifikatsketten, die über eine dieser Let's-Encrypt-Wurzeln laufen.
 * Gepinnt werden bewusst die Wurzeln und nicht das Serverzertifikat: Caddy erneuert es alle paar
 * Wochen mit neuem Schlüssel und Let's Encrypt wechselt die Zwischenzertifikate. Ein Pin auf eines
 * davon würde die App bei der nächsten Erneuerung aussperren.
 *
 * Schutz: Eine andere Zertifizierungsstelle (zum Beispiel eine auf dem Gerät installierte oder
 * kompromittierte) wird abgelehnt. Kein Schutz: gegen jemanden, der sich selbst ein gültiges
 * Let's-Encrypt-Zertifikat für diese Domain besorgt, und gegen Wechsel der Zertifizierungsstelle.
 * Wechselt der Server die Zertifizierungsstelle, muss vorher ein App-Update mit den neuen Pins
 * erscheinen. Sonst erreicht die App den Server nicht mehr.
 */
object Pins {
    const val HOST = "trivor.devteck.de"

    /** SPKI-SHA-256 (Base64), Stand 21.12.2026. */
    val SHA256_PINS: List<String> = listOf(
        "C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=", // ISRG Root X1
        "diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=", // ISRG Root X2
        "sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=", // ISRG Root YE (ECDSA-Wurzel, ab 2026)
        "s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y="  // Zwischenzertifikat YE2
    )

    fun pinner(): CertificatePinner = CertificatePinner.Builder().apply {
        SHA256_PINS.forEach { add(HOST, "sha256/$it") }
    }.build()
}
