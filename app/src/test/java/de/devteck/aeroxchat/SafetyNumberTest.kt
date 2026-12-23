package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.SafetyNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyNumberTest {
    private val keyA = ByteArray(91) { (it * 3).toByte() }
    private val keyB = ByteArray(91) { (it * 7 + 1).toByte() }

    @Test
    fun sameOnBothSides() {
        val onA = SafetyNumber.compute("AER-AAAA-0000-0001", keyA, "AER-BBBB-0000-0002", keyB)
        val onB = SafetyNumber.compute("AER-BBBB-0000-0002", keyB, "AER-AAAA-0000-0001", keyA)
        assertEquals(onA, onB)
    }

    @Test
    fun formatIsTwelveGroupsOfFiveDigits() {
        val n = SafetyNumber.compute("AER-1", keyA, "AER-2", keyB)!!
        val groups = n.split(" ")
        assertEquals(12, groups.size)
        assertTrue(groups.all { it.length == 5 && it.all { c -> c.isDigit() } })
    }

    @Test
    fun changesWhenAnyKeyOrIdChanges() {
        val base = SafetyNumber.compute("AER-1", keyA, "AER-2", keyB)
        val otherKey = keyB.copyOf().also { it[10] = (it[10] + 1).toByte() }
        assertNotEquals(base, SafetyNumber.compute("AER-1", keyA, "AER-2", otherKey))
        assertNotEquals(base, SafetyNumber.compute("AER-1", keyA, "AER-3", keyB))
    }

    @Test
    fun missingKeyGivesNull() {
        assertNull(SafetyNumber.compute("AER-1", keyA, "AER-2", ByteArray(0)))
    }

    @Test
    fun caseAndSpacesInIdDoNotMatter() {
        assertEquals(
            SafetyNumber.compute("AER-ab", keyA, "AER-cd", keyB),
            SafetyNumber.compute(" aer-AB ", keyA, "AER-CD", keyB)
        )
    }

    
    @Test
    fun qrOfBothSidesMatches() {
        val onA = SafetyNumber.compute("AER-AAAA-0000-0001", keyA, "AER-BBBB-0000-0002", keyB)!!
        val onB = SafetyNumber.compute("AER-BBBB-0000-0002", keyB, "AER-AAAA-0000-0001", keyA)!!
        assertEquals(60, SafetyNumber.qrPayload(onA).length)
        assertEquals(SafetyNumber.QrResult.MATCH, SafetyNumber.checkScanned(onB, SafetyNumber.qrPayload(onA)))
    }

    
    @Test
    fun qrOfOtherKeyMismatches() {
        val own = SafetyNumber.compute("AER-1", keyA, "AER-2", keyB)!!
        val other = SafetyNumber.compute("AER-1", keyA, "AER-2", ByteArray(91) { 5 })!!
        assertEquals(SafetyNumber.QrResult.MISMATCH, SafetyNumber.checkScanned(own, SafetyNumber.qrPayload(other)))
    }

    @Test
    fun foreignQrIsInvalid() {
        val own = SafetyNumber.compute("AER-1", keyA, "AER-2", keyB)!!
        assertEquals(SafetyNumber.QrResult.INVALID, SafetyNumber.checkScanned(own, "AER-AAAA-0000-0001"))
        assertEquals(SafetyNumber.QrResult.INVALID, SafetyNumber.checkScanned(own, "12345"))
        assertEquals(SafetyNumber.QrResult.INVALID, SafetyNumber.checkScanned(own, ""))
    }
}
