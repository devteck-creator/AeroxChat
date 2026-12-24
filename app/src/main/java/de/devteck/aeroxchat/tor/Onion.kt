package de.devteck.aeroxchat.tor

/**
 * Adresse des Servers im Tor-Netz. Sie ist zugleich sein öffentlicher Schlüssel: Tor verbindet nur mit dem, der den
 * passenden geheimen Schlüssel hat, und verschlüsselt bis dorthin. Ein Zertifikat ist dafür nicht nötig.
 * Steht auch in res/xml/network_security_config.xml, ein Unit-Test vergleicht beide.
 */
object Onion {
    const val HOST = "iydvlcqipci6aeqtp7dry7ktlwb5k5pj6tq4bqgrvepdg7ulxzeuapqd.onion"
    const val PORT = 80
    const val API = "http://$HOST/api/v1"
}
