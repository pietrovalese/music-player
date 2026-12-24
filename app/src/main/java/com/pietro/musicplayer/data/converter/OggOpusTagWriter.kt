package com.pietro.musicplayer.data.converter

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

data class OpusTagMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null
)

/**
 * Pure-Kotlin RFC 7845 / RFC 3533 Ogg/Opus header rewriter that replaces the `OpusTags`
 * VorbisComment page produced by Android's `MediaMuxer` with full track metadata and valid
 * Ogg CRC-32 checksums, streaming audio pages untouched to keep memory usage tiny.
 */
object OggOpusTagWriter {

    private val OGGS_MAGIC = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte())
    private val OPUS_HEAD_MAGIC = "OpusHead".toByteArray(StandardCharsets.US_ASCII)
    private val OPUS_TAGS_MAGIC = "OpusTags".toByteArray(StandardCharsets.US_ASCII)
    private const val VENDOR_STRING = "SpotifyLocalOpus"
    private const val MAX_SINGLE_PAGE_PAYLOAD = 60_000
    private const val IO_BUFFER_BYTES = 64 * 1024

    private val crcTable = IntArray(256).also { table ->
        val poly = 0x04C11DB7
        for (i in 0 until 256) {
            var r = i shl 24
            repeat(8) {
                r = if ((r and 0x80000000.toInt()) != 0) {
                    (r shl 1) xor poly
                } else {
                    r shl 1
                }
            }
            table[i] = r
        }
    }

    private class ParsedOggPage(
        val rawPage: ByteArray,
        val headerType: Int,
        val serialNumber: Int,
        val sequenceNumber: Int,
        val payloadOffset: Int,
        val payloadLength: Int
    ) {
        fun payloadStartsWith(magic: ByteArray): Boolean {
            if (payloadLength < magic.size) return false
            for (i in magic.indices) {
                if (rawPage[payloadOffset + i] != magic[i]) return false
            }
            return true
        }
    }

    fun computeOggCrc32(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0
        val end = offset + length
        for (i in offset until end) {
            val idx = ((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF
            crc = (crc shl 8) xor crcTable[idx]
        }
        return crc
    }

    fun buildOpusTagsPacket(tags: OpusTagMetadata): ByteArray {
        val comments = mutableListOf<String>()
        tags.title?.trim()?.takeIf { it.isNotEmpty() }?.let { comments.add("TITLE=$it") }
        tags.artist?.trim()?.takeIf { it.isNotEmpty() }?.let { comments.add("ARTIST=$it") }
        tags.album?.trim()?.takeIf { it.isNotEmpty() }?.let { comments.add("ALBUM=$it") }
        tags.genre?.trim()?.takeIf { it.isNotEmpty() }?.let { comments.add("GENRE=$it") }
        tags.year?.takeIf { it in 1900..2100 }?.let { comments.add("DATE=$it") }
        tags.trackNumber?.takeIf { it > 0 }?.let { comments.add("TRACKNUMBER=$it") }

        val vendorBytes = VENDOR_STRING.toByteArray(StandardCharsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(OPUS_TAGS_MAGIC)
        writeInt32Le(out, vendorBytes.size)
        out.write(vendorBytes)
        writeInt32Le(out, comments.size)
        for (comment in comments) {
            val bytes = comment.toByteArray(StandardCharsets.UTF_8)
            writeInt32Le(out, bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    fun injectTags(inputBytes: ByteArray, tags: OpusTagMetadata): ByteArray {
        val input = inputBytes.inputStream()
        val output = ByteArrayOutputStream(inputBytes.size + 512)
        return if (injectTagsStream(input, output, tags)) {
            output.toByteArray()
        } else {
            inputBytes
        }
    }

    fun injectTags(inputFile: File, outputFile: File, tags: OpusTagMetadata): Boolean {
        val succeeded = try {
            BufferedInputStream(FileInputStream(inputFile), IO_BUFFER_BYTES).use { input ->
                BufferedOutputStream(FileOutputStream(outputFile), IO_BUFFER_BYTES).use { output ->
                    injectTagsStream(input, output, tags)
                }
            }
        } catch (_: Exception) {
            false
        }
        if (!succeeded) {
            return try {
                inputFile.copyTo(outputFile, overwrite = true)
                true
            } catch (_: Exception) {
                false
            }
        }
        return true
    }

    private fun injectTagsStream(
        input: InputStream,
        output: java.io.OutputStream,
        tags: OpusTagMetadata
    ): Boolean {
        val headPage = readNextPage(input) ?: return false
        if (!headPage.payloadStartsWith(OPUS_HEAD_MAGIC)) return false

        val firstTagsPage = readNextPage(input) ?: return false
        if (!firstTagsPage.payloadStartsWith(OPUS_TAGS_MAGIC)) return false

        // Consume any continuation pages belonging to the original OpusTags packet
        var originalLastHeaderSeq = firstTagsPage.sequenceNumber
        var nextPageAfterTags: ParsedOggPage? = null
        while (true) {
            val candidate = readNextPage(input) ?: break
            if ((candidate.headerType and 0x01) != 0 && candidate.serialNumber == headPage.serialNumber) {
                originalLastHeaderSeq = candidate.sequenceNumber
            } else {
                nextPageAfterTags = candidate
                break
            }
        }

        // Write original OpusHead page verbatim
        output.write(headPage.rawPage)

        // Write new OpusTags page(s) with matching serial and sequence starting at 1
        val newTagsPacket = buildOpusTagsPacket(tags)
        val tagPages = buildOggPagesForPacket(
            payload = newTagsPacket,
            serialNumber = headPage.serialNumber,
            startSequence = headPage.sequenceNumber + 1
        )
        for (page in tagPages) {
            output.write(page)
        }

        val lastNewHeaderSeq = headPage.sequenceNumber + tagPages.size
        val seqDelta = lastNewHeaderSeq - originalLastHeaderSeq

        // Copy remaining audio pages, updating sequence number + CRC only if page count changed
        var current = nextPageAfterTags
        while (current != null) {
            if (seqDelta == 0) {
                output.write(current.rawPage)
            } else {
                val updated = rewritePageSequence(current.rawPage, current.sequenceNumber + seqDelta)
                output.write(updated)
            }
            current = readNextPage(input)
        }
        return true
    }

    private fun buildOggPagesForPacket(
        payload: ByteArray,
        serialNumber: Int,
        startSequence: Int
    ): List<ByteArray> {
        val pages = mutableListOf<ByteArray>()
        var offset = 0
        var seq = startSequence
        var isFirst = true

        while (true) {
            val remaining = payload.size - offset
            val chunkLen = remaining.coerceAtMost(MAX_SINGLE_PAGE_PAYLOAD)
            val isLast = (offset + chunkLen) >= payload.size
            val chunk = payload.copyOfRange(offset, offset + chunkLen)
            val headerType: Byte = if (isFirst) 0 else 1
            pages.add(
                buildOggPage(
                    headerType = headerType,
                    granulePosition = 0L,
                    serialNumber = serialNumber,
                    sequenceNumber = seq,
                    payload = chunk,
                    terminateLastSegment = isLast
                )
            )
            offset += chunkLen
            seq++
            isFirst = false
            if (isLast) break
        }
        return pages
    }

    internal fun buildOggPage(
        headerType: Byte,
        granulePosition: Long,
        serialNumber: Int,
        sequenceNumber: Int,
        payload: ByteArray,
        terminateLastSegment: Boolean = true
    ): ByteArray {
        val fullSegments = payload.size / 255
        val rem = payload.size % 255
        val needsZeroTerminator = terminateLastSegment && rem == 0
        val segmentCount = fullSegments + (if (rem > 0) 1 else 0) + (if (needsZeroTerminator) 1 else 0)

        val headerLen = 27 + segmentCount
        val page = ByteArray(headerLen + payload.size)

        // Capture pattern "OggS"
        OGGS_MAGIC.copyInto(page, destinationOffset = 0)
        page[4] = 0 // version
        page[5] = headerType
        writeLong64Le(page, 6, granulePosition)
        writeInt32Le(page, 14, serialNumber)
        writeInt32Le(page, 18, sequenceNumber)
        // CRC slot 22..25 initially zeroed
        page[26] = (segmentCount and 0xFF).toByte()

        var segIdx = 27
        repeat(fullSegments) {
            page[segIdx++] = 0xFF.toByte()
        }
        if (rem > 0) {
            page[segIdx++] = (rem and 0xFF).toByte()
        }
        if (needsZeroTerminator) {
            page[segIdx] = 0
        }

        payload.copyInto(page, destinationOffset = headerLen)

        val crc = computeOggCrc32(page)
        writeInt32Le(page, 22, crc)
        return page
    }

    private fun rewritePageSequence(rawPage: ByteArray, newSequence: Int): ByteArray {
        val copy = rawPage.copyOf()
        writeInt32Le(copy, 18, newSequence)
        copy[22] = 0
        copy[23] = 0
        copy[24] = 0
        copy[25] = 0
        val crc = computeOggCrc32(copy)
        writeInt32Le(copy, 22, crc)
        return copy
    }

    private fun readNextPage(input: InputStream): ParsedOggPage? {
        val header = ByteArray(27)
        val headerRead = readExactOrEof(input, header)
        if (headerRead == 0) return null
        if (headerRead < 27) return null
        if (header[0] != OGGS_MAGIC[0] || header[1] != OGGS_MAGIC[1] ||
            header[2] != OGGS_MAGIC[2] || header[3] != OGGS_MAGIC[3]
        ) {
            return null
        }

        val segmentCount = header[26].toInt() and 0xFF
        val segmentTable = ByteArray(segmentCount)
        if (segmentCount > 0 && readExactOrEof(input, segmentTable) < segmentCount) return null

        var payloadLen = 0
        for (b in segmentTable) {
            payloadLen += b.toInt() and 0xFF
        }

        val totalLen = 27 + segmentCount + payloadLen
        val fullPage = ByteArray(totalLen)
        header.copyInto(fullPage, destinationOffset = 0)
        if (segmentCount > 0) {
            segmentTable.copyInto(fullPage, destinationOffset = 27)
        }
        val payloadOffset = 27 + segmentCount
        if (payloadLen > 0) {
            val payloadRead = readExact(input, fullPage, payloadOffset, payloadLen)
            if (payloadRead < payloadLen) return null
        }

        return ParsedOggPage(
            rawPage = fullPage,
            headerType = header[5].toInt() and 0xFF,
            serialNumber = readInt32Le(fullPage, 14),
            sequenceNumber = readInt32Le(fullPage, 18),
            payloadOffset = payloadOffset,
            payloadLength = payloadLen
        )
    }

    private fun readExactOrEof(input: InputStream, buffer: ByteArray): Int =
        readExact(input, buffer, 0, buffer.size)

    private fun readExact(input: InputStream, buffer: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, offset + total, length - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun writeInt32Le(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeInt32Le(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeLong64Le(dest: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            dest[offset + i] = ((value ushr (i * 8)) and 0xFFL).toByte()
        }
    }

    private fun readInt32Le(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)
}
