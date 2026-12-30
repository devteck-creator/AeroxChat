package de.devteck.aeroxchat

import de.devteck.aeroxchat.network.RequestSigner
import de.devteck.aeroxchat.network.SigningInterceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

class SigningInterceptorTest {
    private val sent = mutableListOf<Request>()

    private fun call(path: String, key: () -> KeyPair?) = OkHttpClient.Builder().addInterceptor(SigningInterceptor(key)).addInterceptor { chain ->
        sent += chain.request()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").body("".toResponseBody()).build()
    }.build().newCall(Request.Builder().url("https://example.org/api/v1/$path").post("x".toRequestBody()).build()).execute().close()

    private fun pair(type: String) = KeyPairGenerator.getInstance(type).apply { if (type == "EC") initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    @Test
    fun signedRequestGoesOut() {
        call("messages") { pair("EC") }
        assertNotNull(sent.single().header(RequestSigner.HEADER_SIG))
    }

    @Test
    fun withoutSignatureNothingGoesOut() {
        assertThrows(IOException::class.java) { call("messages") { null } }
        assertThrows(IOException::class.java) { call("messages") { throw IllegalStateException("Keystore") } }
        assertThrows(IOException::class.java) { call("messages") { pair("RSA") } } // Signieren schlägt fehl
        assertEquals(0, sent.size)
    }

    @Test
    fun versionNeedsNoSignature() {
        call("version") { null }
        assertNull(sent.single().header(RequestSigner.HEADER_SIG))
    }
}
