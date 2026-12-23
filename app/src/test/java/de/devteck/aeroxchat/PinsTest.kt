package de.devteck.aeroxchat

import de.devteck.aeroxchat.network.Pins
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class PinsTest {
    private fun cert(name: String): X509Certificate =
        javaClass.getResourceAsStream("/pinning/$name.pem")!!.use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }

    private fun accepts(vararg names: String): Boolean = try {
        Pins.pinner().check(Pins.HOST, names.map { cert(it) })
        true
    } catch (_: SSLPeerUnverifiedException) {
        false
    }

    @Test
    fun fullCurrentChainIsAccepted() {
        assert(accepts("leaf", "ye2", "rootye", "x2"))
    }

    @Test
    fun chainEndingAtOwnRootIsAccepted() {
        assert(accepts("leaf", "ye2", "rootye"))
    }

    @Test
    fun chainViaOldRootsIsAccepted() {
        assert(accepts("leaf", "ye2", "rootye", "x2", "x1"))
        assert(accepts("leaf", "x1"))
    }

    @Test
    fun leafAloneIsRejected() {
        assert(!accepts("leaf"))
    }

    @Test
    fun foreignCertificateIsRejected() {
        assert(!accepts("fremd"))
    }

    @Test
    fun otherHostsAreNotAffected() {
        Pins.pinner().check("example.org", listOf(cert("fremd")))
    }

    @Test
    fun pinsAreWellFormed() {
        assertEquals(4, Pins.SHA256_PINS.size)
        Pins.SHA256_PINS.forEach { assertEquals(32, java.util.Base64.getDecoder().decode(it).size) }
    }
}
