package com.pietro.musicplayer.data.converter

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class OggOpusTagWriterTest {

    @Test
    fun `computeOggCrc32 produces valid zeroed-CRC verification`() {
        val page = OggOpusTagWriter.buildOggPage(
            headerType = 2,
            granulePosition = 0L,
            serialNumber = 0x12345678,
            sequenceNumber = 0,
            payload = "OpusHead".toByteArray(StandardCharsets.US_ASCII)
        )
        val storedCrc = readInt32Le(page, 22)
        val copy = page.copyOf()
        copy[22] = 0; copy[23] = 0; copy[24] = 0; copy[25] = 0
        val recomputed = OggOpusTagWriter.computeOggCrc32(copy)
        assertEquals(storedCrc, recomputed)
    }

    @Test
    fun `injectTags replaces OpusTags page preserving OpusHead audio page and valid CRCs`() {
        val serial = 42
        val headPayload = "OpusHead\u0001\u0002\u0000\u0000\u0080\u00BB\u0000\u0000\u0000\u0000\u0000".toByteArray(StandardCharsets.ISO_8859_1)
        val emptyTagsPayload = "OpusTags\u0004\u0000\u0000\u0000test\u0000\u0000\u0000\u0000".toByteArray(StandardCharsets.ISO_8859_1)
        val audioPayload = ByteArray(120) { (it + 1).toByte() }

        val original = ByteArrayOutputStream().apply {
            write(OggOpusTagWriter.buildOggPage(2, 0L, serial, 0, headPayload))
            write(OggOpusTagWriter.buildOggPage(0, 0L, serial, 1, emptyTagsPayload))
            write(OggOpusTagWriter.buildOggPage(4, 960L, serial, 2, audioPayload))
        }.toByteArray()

        val updated = OggOpusTagWriter.injectTags(
            original,
            OpusTagMetadata(
                title = "Instant Crush",
                artist = "Daft Punk",
                album = "Random Access Memories",
                genre = "Elettronica",
                year = 2013,
                trackNumber = 5
            )
        )

        val text = String(updated, StandardCharsets.UTF_8)
        assertTrue(text.contains("TITLE=Instant Crush"))
        assertTrue(text.contains("ARTIST=Daft Punk"))
        assertTrue(text.contains("ALBUM=Random Access Memories"))
        assertTrue(text.contains("GENRE=Elettronica"))
        assertTrue(text.contains("DATE=2013"))
        assertTrue(text.contains("TRACKNUMBER=5"))

        // Verify all 3 Ogg pages have valid OggS headers and matching CRC-32
        var offset = 0
        var pageCount = 0
        while (offset < updated.size) {
            assertEquals('O'.code.toByte(), updated[offset])
            assertEquals('g'.code.toByte(), updated[offset + 1])
            assertEquals('g'.code.toByte(), updated[offset + 2])
            assertEquals('S'.code.toByte(), updated[offset + 3])
            val segCount = updated[offset + 26].toInt() and 0xFF
            var payloadLen = 0
            for (i in 0 until segCount) payloadLen += updated[offset + 27 + i].toInt() and 0xFF
            val pageLen = 27 + segCount + payloadLen
            val pageCopy = updated.copyOfRange(offset, offset + pageLen)
            val stored = readInt32Le(pageCopy, 22)
            pageCopy[22] = 0; pageCopy[23] = 0; pageCopy[24] = 0; pageCopy[25] = 0
            assertEquals("Invalid CRC on page $pageCount", stored, OggOpusTagWriter.computeOggCrc32(pageCopy))
            assertEquals(serial, readInt32Le(updated, offset + 14))
            assertEquals(pageCount, readInt32Le(updated, offset + 18))
            offset += pageLen
            pageCount++
        }
        assertEquals(3, pageCount)
    }

    @Test
    fun `injectTags safely returns original bytes for non-ogg input`() {
        val junk = "not an ogg stream".toByteArray(StandardCharsets.UTF_8)
        assertArrayEquals(junk, OggOpusTagWriter.injectTags(junk, OpusTagMetadata(title = "Test")))
    }

    private fun readInt32Le(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)
}
