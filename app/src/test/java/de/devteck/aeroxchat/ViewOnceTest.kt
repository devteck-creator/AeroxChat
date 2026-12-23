package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.ViewOnce
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewOnceTest {
    @Test
    fun wireTypeMarksOnlyImagesAndVideos() {
        assertEquals("image_once", ViewOnce.wireType("image", true))
        assertEquals("video_once", ViewOnce.wireType("video", true))
        assertEquals("image", ViewOnce.wireType("image", false))
        assertEquals("text", ViewOnce.wireType("text", true))
        assertEquals("audio", ViewOnce.wireType("audio", true))
    }

    @Test
    fun parseWireRoundTrips() {
        assertEquals(ViewOnce.Wire("image", true), ViewOnce.parseWire("image_once"))
        assertEquals(ViewOnce.Wire("video", true), ViewOnce.parseWire("video_once"))
        assertEquals(ViewOnce.Wire("image", false), ViewOnce.parseWire("image"))
        assertEquals(ViewOnce.Wire("text", false), ViewOnce.parseWire("text"))
    }

    @Test
    fun parseWireIgnoresOtherTypesWithSuffix() {
        assertEquals(ViewOnce.Wire("text_once", false), ViewOnce.parseWire("text_once"))
        assertEquals(ViewOnce.Wire("system_once", false), ViewOnce.parseWire("system_once"))
        assertEquals(ViewOnce.Wire("", false), ViewOnce.parseWire(""))
    }

    @Test
    fun labelsDescribeState() {
        assertEquals("Einmal-Foto · zum Öffnen tippen", ViewOnce.label("image", isFromMe = false, viewed = false))
        assertEquals("Einmal-Video · gesendet", ViewOnce.label("video", isFromMe = true, viewed = false))
        assertEquals("Einmal-Foto · geöffnet", ViewOnce.label("image", isFromMe = false, viewed = true))
    }

    @Test
    fun onlyReceiverCanOpenOnce() {
        assertTrue(ViewOnce.canOpen(isFromMe = false, viewOnce = true, viewed = false, isDeleted = false))
        assertFalse(ViewOnce.canOpen(isFromMe = true, viewOnce = true, viewed = false, isDeleted = false))
        assertFalse(ViewOnce.canOpen(isFromMe = false, viewOnce = true, viewed = true, isDeleted = false))
        assertFalse(ViewOnce.canOpen(isFromMe = false, viewOnce = true, viewed = false, isDeleted = true))
        assertFalse(ViewOnce.canOpen(isFromMe = false, viewOnce = false, viewed = false, isDeleted = false))
    }

    @Test
    fun openedReceiptRoundTrips() {
        val id = "3f2c9a10-7b1e-4d55-9a2f-0c1d2e3f4a5b"
        assertEquals(id, ViewOnce.parseOpened(ViewOnce.openedText(id)))
    }

    @Test
    fun openedReceiptRejectsInvalid() {
        assertEquals(null, ViewOnce.parseOpened("[TRIVOR_ONCE_OPENED:]"))
        assertEquals(null, ViewOnce.parseOpened("[TRIVOR_ONCE_OPENED:a b]"))
        assertEquals(null, ViewOnce.parseOpened("[TRIVOR_ONCE_OPENED:a/../b]"))
        assertEquals(null, ViewOnce.parseOpened("[TRIVOR_ONCE_OPENED:" + "a".repeat(65) + "]"))
        assertEquals(null, ViewOnce.parseOpened("[TRIVOR_READ:abc]"))
        assertEquals(null, ViewOnce.parseOpened("[TRIVOR_ONCE_OPENED:abc"))
    }
}
