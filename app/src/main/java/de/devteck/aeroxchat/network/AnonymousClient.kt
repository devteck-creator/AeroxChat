package de.devteck.aeroxchat.network

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Verbindungen für Nachrichten ohne Absenderangabe. Jede bekommt eine eigene, ohne Anmeldung und ohne Wiederaufnahme einer
 * früheren TLS-Sitzung. Sonst ließen sie sich untereinander und mit der angemeldeten Verbindung in Zusammenhang bringen.
 * Die IP-Adresse sieht der Server trotzdem.
 */
internal object AnonymousClient {
    private val trust: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(null as KeyStore?)
            trustManagers.filterIsInstance<X509TrustManager>().single()
        }
    }

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .certificatePinner(Pins.pinner())
            .build()
    }

    fun fresh(): OkHttpClient {
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return base.newBuilder()
            .sslSocketFactory(tls.socketFactory, trust)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()
    }
}
