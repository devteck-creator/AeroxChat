package de.devteck.aeroxchat

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.ContactQr
import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.SafetyNumber
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.util.AddContact
import de.devteck.aeroxchat.util.Handshake
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ContactQrTest {
    private class Person {
        val der: ByteArray = MessageCrypto.generateEncryptionKeyPair().public.encoded
        val key: String = Base64.getEncoder().encodeToString(der)
        val id: String = AeroxId.fromPublicKeyBytes(der)
    }

    private val me = Person()
    private val bob = Person()
    private val eve = Person()

    private fun number(p: Person) = SafetyNumber.computeB64(me.id, me.key, p.id, p.key)!!

    private fun plan(existing: Contact?, id: String = bob.id, key: String = bob.key, number: String = "") =
        AddContact.plan(existing, me.id, id, "", key, number, 1000L)

    private fun contact(key: String = bob.key, pending: Boolean = false, last: String = "Hallo") = Contact(
        id = "7x", name = "Bob", trivorId = bob.id, publicKeyBase64 = key, isPending = pending, lastMessage = last,
        note = "Notiz", preKeyBase64 = "pk", preKeyId = 5L
    )

    // ---- Format ----

    @Test
    fun roundTripKeepsIdAndKey() {
        assertEquals(ContactQr.Result.Full(bob.id, "", bob.key), ContactQr.parse(ContactQr.encode(bob.id, bob.key)))
    }

    /** Ältere Versionen lesen den Code über JSONObject mit "id", "name" (Ersatz: ID) und "key". */
    @Test
    fun olderAppVersionsReadTheNewCode() {
        val json = JSONObject(ContactQr.encode(bob.id, bob.key))
        assertEquals(bob.id, json.optString("id", ""))
        assertEquals(bob.id, json.optString("name", json.optString("id")))
        assertEquals(bob.key, json.optString("key", ""))
    }

    /** Lesen kann den Code jeder, der ihn sieht. Deshalb steht kein Name darin, und er bleibt bei höchstens 65 × 65 Kästchen. */
    @Test
    fun codeHoldsOnlyIdKeyAndInvite() {
        val invite = "abcdefgh." + "A".repeat(151) // so lang wie eine echte, siehe InviteTextTest
        val text = ContactQr.encode(bob.id, bob.key, invite)
        assertEquals(setOf("id", "key", "i"), JSONObject(text).keys().asSequence().toSet())
        assertTrue("${text.length}", text.length <= ContactQr.MAX_LENGTH && text.all { it in ' '..'~' })
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 0))
        assertTrue("${m.width}", m.width <= 65)
        assertEquals("", (ContactQr.parse(text) as ContactQr.Result.Full).name)
    }

    /** Codes aus 2.5.0 bis 2.7.0 enthalten den Namen. */
    @Test
    fun nameFromAnOlderCodeIsStillRead() {
        fun name(field: String) = (ContactQr.parse("{\"id\":\"${bob.id}\",\"key\":\"${bob.key}\",\"name\":\"$field\"}") as ContactQr.Result.Full).name
        assertEquals("Leon", name("Leon"))
        assertEquals("Jörg", name("J\\u00f6rg"))
        assertEquals("A\"b\\c", name("A\\\"b\\\\c"))
    }

    @Test
    fun nameReplacesOnlyTheId() {
        val old = contact().copy(name = bob.id)
        assertEquals("Bobby", (AddContact.plan(old, me.id, bob.id, "Bobby", bob.key, "", 1000L) as AddContact.Plan.Known).contact.name)
        assertEquals("Bob", (AddContact.plan(contact(), me.id, bob.id, "Bobby", bob.key, "", 1000L) as AddContact.Plan.Known).contact.name)
    }

    @Test
    fun oldCodeWithOnlyTheIdStillWorks() {
        assertEquals(ContactQr.Result.IdOnly(bob.id, ""), ContactQr.parse(" ${bob.id.lowercase()} "))
    }

    @Test
    fun foreignKeyForAnIdIsRejected() {
        assertEquals(ContactQr.Result.KeyMismatch, ContactQr.parse(ContactQr.encode(bob.id, eve.key)))
        assertEquals(ContactQr.Result.KeyMismatch, ContactQr.parse(ContactQr.encode(bob.id, "kaputt!")))
        // Bytes, deren Hash zur ID passt, die aber kein Schlüssel sind
        val junk = ByteArray(91) { 1 }
        assertEquals(
            ContactQr.Result.KeyMismatch,
            ContactQr.parse(ContactQr.encode(AeroxId.fromPublicKeyBytes(junk), Base64.getEncoder().encodeToString(junk)))
        )
    }

    @Test
    fun otherCodesAreInvalid() {
        listOf("", "https://devteck.de", "{kaputt", "{\"id\":\"X\"}", "123456", "AER-1234").forEach {
            assertEquals(it, ContactQr.Result.Invalid, ContactQr.parse(it))
        }
    }

    /** Hell auf dunkel wie in der App, mit wenig Auflösung (4 Pixel je Kästchen). */
    @Test
    fun codeIsReadableAtLowResolution() {
        // Fester Inhalt: Von zufälligen erkennt ZXing in einem einzelnen Bild etwa jeden sechzigsten nicht. Die Kamera liefert viele Bilder.
        val key = Base64.getEncoder().encodeToString(ByteArray(91) { (it * 37 + 11).toByte() })
        val text = ContactQr.encode("AER-0123-4567-89AB", key)
        val size = 260
        val m = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1)
        )
        val data = ByteArray(size * size) { i -> (if (m.get(i % size, i / size)) 255 else 30).toByte() }
        val src = PlanarYUVLuminanceSource(data, size, size, 0, 0, size, size, false)
        assertEquals(text, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src.invert()))).text)
    }

    // ---- Hinzufügen ----

    @Test
    fun scannedContactIsCheckedImmediately() {
        val c = (plan(null, number = number(bob)) as AddContact.Plan.Request).contact
        assertEquals(bob.key, c.publicKeyBase64)
        assertTrue(c.isPending)
        assertTrue(Handshake.acceptsConfirm(c))
        assertTrue(SafetyNumber.isChecked(me.id, me.key, c))
        // Nach einem anderen Schlüssel wäre er es nicht mehr.
        assertFalse(SafetyNumber.isChecked(me.id, me.key, c.copy(publicKeyBase64 = eve.key)))
    }

    @Test
    fun typedContactIsNotChecked() {
        val c = (AddContact.plan(null, me.id, bob.id, "", "", "", 1000L, de.devteck.aeroxchat.crypto.AeroxId.full(bob.key)) as AddContact.Plan.Request).contact
        assertEquals("", c.publicKeyBase64)
        assertFalse(SafetyNumber.isChecked(me.id, me.key, c))
        assertFalse(SafetyNumber.isChecked(me.id, "", c))
    }

    @Test
    fun keyFromPhotoIsStoredButNotChecked() {
        val c = (plan(null) as AddContact.Plan.Request).contact
        assertEquals(bob.key, c.publicKeyBase64)
        assertFalse(SafetyNumber.isChecked(me.id, me.key, c))
    }

    @Test
    fun scanningAnExistingContactChecksItWithoutNewRequest() {
        val p = plan(contact(), number = number(bob)) as AddContact.Plan.Known
        assertFalse(p.incoming)
        assertFalse(p.contact.isPending)
        assertEquals("Notiz", p.contact.note)
        assertEquals(5L, p.contact.preKeyId)
        assertTrue(SafetyNumber.isChecked(me.id, me.key, p.contact))
    }

    @Test
    fun differentStoredKeyIsAConflict() {
        assertEquals(AddContact.Plan.KeyConflict, plan(contact(key = eve.key), number = number(bob)))
        assertEquals(AddContact.Plan.KeyConflict, plan(contact(key = eve.key, pending = true, last = Handshake.WAITING)))
    }

    @Test
    fun incomingRequestStaysAndGetsChecked() {
        val p = plan(contact(key = "", pending = true, last = "Möchte Sie als Kontakt hinzufügen"), number = number(bob)) as AddContact.Plan.Known
        assertTrue(p.incoming)
        assertTrue(p.contact.isPending)
        assertTrue(SafetyNumber.isChecked(me.id, me.key, p.contact))
    }

    @Test
    fun askingAgainKeepsKeyAndCheck() {
        val old = contact().copy(removedByPeer = true, verifiedSafetyNumber = number(bob))
        val c = (plan(old, key = "") as AddContact.Plan.Request).contact
        assertTrue(c.isPending)
        assertFalse(c.removedByPeer)
        assertEquals(bob.key, c.publicKeyBase64)
        assertTrue(SafetyNumber.isChecked(me.id, me.key, c))
    }

    @Test
    fun ownIdIsRefused() {
        assertEquals(AddContact.Plan.OwnId, plan(null, id = me.id.lowercase(), key = ""))
    }

    // ---- Prüfen im Kontaktprofil ----

    @Test
    fun profileCodeChecksTheStoredKey() {
        assertEquals(SafetyNumber.QrResult.MATCH, ContactQr.compare(bob.id, bob.key, ContactQr.encode(bob.id, bob.key)))
        assertEquals(SafetyNumber.QrResult.MISMATCH, ContactQr.compare(bob.id, eve.key, ContactQr.encode(bob.id, bob.key)))
        assertEquals(SafetyNumber.QrResult.MISMATCH, ContactQr.compare(bob.id, bob.key, ContactQr.encode(eve.id, eve.key)))
        assertNull(ContactQr.compare(bob.id, bob.key, bob.id))
        assertNull(ContactQr.compare(bob.id, bob.key, "123456789012345678901234567890"))
    }
}
