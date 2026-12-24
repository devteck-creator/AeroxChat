package de.devteck.aeroxchat.network

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import de.devteck.aeroxchat.tor.TorSocketFactory
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Verbindungen für Nachrichten ohne Absenderangabe. Jede bekommt eine eigene, ohne Anmeldung und ohne Wiederaufnahme einer
 * früheren TLS-Sitzung. Sonst ließen sie sich untereinander und mit der angemeldeten Verbindung in Zusammenhang bringen.
 * Über [viaTor] sieht der Server auch die IP-Adresse nicht. [fresh] ist der direkte Weg, bei dem er sie sieht.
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

    /** Über Tor, jede Verbindung auf einem eigenen Weg. Erreicht nur den Onion-Dienst des Servers. */
    private val tor: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                // Den Namen löst Tor auf. Hier darf keine Anfrage ins normale Netz gehen.
                override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
            })
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .build()
    }

    fun viaTor(second: Boolean): OkHttpClient = tor.newBuilder().socketFactory(TorSocketFactory(second)).connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()

    fun fresh(): OkHttpClient {
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return base.newBuilder()
            .sslSocketFactory(tls.socketFactory, trust)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()
    }
}
