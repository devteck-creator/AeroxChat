package de.devteck.aeroxchat

import de.devteck.aeroxchat.security.PinHasher
import de.devteck.aeroxchat.security.PinKey
import de.devteck.aeroxchat.security.PinRecord
import de.devteck.aeroxchat.security.PinRecord.Check
import de.devteck.aeroxchat.security.PinRecord.Slot
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class PinRecordTest {
    private val fast = 1_000
    private var stored: SecretKey? = null
    private var broken = false

    @Before
    fun setUp() {
        PinKey.keyForTesting = { create ->
            if (broken) throw IllegalStateException("Keystore")
            if (stored == null && create) stored = SecretKeySpec(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }, "HmacSHA256")
            stored
        }
    }

    @After
    fun tearDown() { PinKey.keyForTesting = null }

    /** So hat 2.14.0 gespeichert. */
    private fun old() = PinRecord(JSONObject().apply {
        PinHasher.hash("1234", fast).let { put("v", 2); put("salt", it.saltB64); put("hash", it.hashB64); put("iter", it.iterations); put("len", 4) }
        PinHasher.hash("9876", fast).let { put("emSalt", it.saltB64); put("emHash", it.hashB64); put("emIter", it.iterations); put("emLen", 4) }
    })

    private fun reload(r: PinRecord) = PinRecord(JSONObject(r.json.toString()))

    @Test
    fun oldPins_areBoundWithoutEnteringThem() {
        val r = old()
        val before = PinHasher.Hashed(r.json.getString("salt"), r.json.getString("hash"), fast)
        assertEquals(Check.OK, r.check(Slot.NORMAL, "1234"))
        assertTrue(r.bindAll())
        assertFalse(r.bindAll())
        val again = reload(r)
        assertEquals(Check.OK, again.check(Slot.NORMAL, "1234"))
        assertEquals(Check.WRONG, again.check(Slot.NORMAL, "1235"))
        assertEquals(Check.WRONG, again.check(Slot.NORMAL, "9876"))
        assertEquals(Check.OK, again.check(Slot.EMERGENCY, "9876"))
        assertEquals(Check.WRONG, again.check(Slot.EMERGENCY, "1234"))
        // Die Datei allein verrät die richtige PIN nicht mehr.
        assertTrue(PinHasher.verify("1234", before))
        assertFalse(PinHasher.verify("1234", before.copy(hashB64 = again.json.getString("hash"))))
        assertFalse(again.json.toString().contains(before.hashB64))
    }

    @Test
    fun silentKeystore_isNeverAWrongPin() {
        val r = old().apply { bindAll() }
        broken = true
        assertEquals(Check.UNAVAILABLE, r.check(Slot.NORMAL, "1234"))
        assertEquals(Check.UNAVAILABLE, r.check(Slot.NORMAL, "0000"))
        assertEquals(Check.UNAVAILABLE, r.check(Slot.EMERGENCY, "9876"))
        broken = false
        assertEquals(Check.OK, r.check(Slot.NORMAL, "1234"))
        stored = null
        assertEquals(Check.UNAVAILABLE, r.check(Slot.NORMAL, "1234"))
        assertEquals(null, stored) // Prüfen legt nie einen neuen Schlüssel an.
    }

    @Test
    fun withoutKeystore_everythingStaysAsBefore() {
        broken = true
        val r = old()
        val before = r.json.toString()
        assertFalse(r.bindAll())
        assertEquals(before, r.json.toString())
        assertEquals(Check.OK, r.check(Slot.NORMAL, "1234"))
        val fresh = PinRecord().apply { set(Slot.NORMAL, "4321", fast) }
        assertEquals(Check.OK, fresh.check(Slot.NORMAL, "4321"))
        broken = false
        assertTrue(fresh.bindAll())
        assertEquals(Check.OK, fresh.check(Slot.NORMAL, "4321"))
    }

    @Test
    fun missingKey_isNotReplacedWhileSomethingIsBoundToIt() {
        val r = PinRecord().apply { set(Slot.NORMAL, "1234", fast) }
        assertTrue(r.json.getBoolean("ks"))
        val key = stored
        stored = null
        r.set(Slot.EMERGENCY, "9876", fast)
        assertEquals(null, stored)
        stored = key
        assertEquals(Check.OK, r.check(Slot.NORMAL, "1234"))
        assertEquals(Check.OK, r.check(Slot.EMERGENCY, "9876"))
    }

    @Test
    fun clearAndCopy() {
        val r = old().apply { bindAll() }
        val to = PinRecord()
        r.copy(Slot.EMERGENCY, to)
        to.set(Slot.NORMAL, "5555", fast)
        assertEquals(Check.OK, to.check(Slot.EMERGENCY, "9876"))
        assertEquals(Check.OK, to.check(Slot.NORMAL, "5555"))
        r.clear(Slot.EMERGENCY)
        assertFalse(r.has(Slot.EMERGENCY))
        assertEquals(Check.WRONG, r.check(Slot.EMERGENCY, "9876"))
        assertFalse(r.json.toString().contains("em"))
        assertEquals(Check.OK, r.check(Slot.NORMAL, "1234"))
    }

    @Test
    fun brokenRecord_isWrongNotACrash() {
        stored = SecretKeySpec(ByteArray(32), "HmacSHA256")
        val r = PinRecord(JSONObject("""{"salt":"%%%","hash":"x","iter":0,"ks":true}"""))
        assertEquals(Check.WRONG, r.check(Slot.NORMAL, "1234"))
        assertEquals(Check.WRONG, PinRecord().check(Slot.NORMAL, ""))
    }
}
