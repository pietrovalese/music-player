package com.pietro.musicplayer.data.converter

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class PcmResamplerTest {

    @Test
    fun `passthrough preserves 48kHz stereo bytes identically`() {
        val resampler = PcmResampler(inputSampleRate = 48_000, inputChannels = 2)
        val input = ByteArray(16) { it.toByte() }
        val output = resampler.process(input)
        assertArrayEquals(input, output)
        assertEquals(0, resampler.flush().size)
    }

    @Test
    fun `resamples 44100Hz stereo sine wave to 48000Hz with expected frame count and continuity`() {
        val inRate = 44_100
        val outRate = 48_000
        val channels = 2
        val totalInFrames = 4_410 // 100 ms
        val inputBytes = generateSineStereoPcm(inRate, totalInFrames, freqHz = 440.0)

        val resampler = PcmResampler(inputSampleRate = inRate, inputChannels = channels, outputSampleRate = outRate)
        val chunkSizeFrames = 441 // 10 chunks
        val bytesPerFrame = channels * 2
        var totalOutBytes = 0
        val collected = ArrayList<Byte>()

        var frameOffset = 0
        while (frameOffset < totalInFrames) {
            val lenBytes = chunkSizeFrames * bytesPerFrame
            val chunkOut = resampler.process(inputBytes, frameOffset * bytesPerFrame, lenBytes)
            totalOutBytes += chunkOut.size
            for (b in chunkOut) collected.add(b)
            frameOffset += chunkSizeFrames
        }
        val flushed = resampler.flush()
        totalOutBytes += flushed.size
        for (b in flushed) collected.add(b)

        val outFrames = totalOutBytes / bytesPerFrame
        // Expected 100 ms at 48 kHz = 4800 frames (allow tiny tail rounding margin)
        assertTrue(
            "Expected ~4800 output frames, got $outFrames",
            abs(outFrames - 4_800) <= 10
        )

        // Check zero huge discontinuities between adjacent samples (no chunk boundary clicks)
        var maxJump = 0
        var prevLeft = readShortLe(collected, 0).toInt()
        for (i in 1 until outFrames) {
            val currLeft = readShortLe(collected, i * bytesPerFrame).toInt()
            val jump = abs(currLeft - prevLeft)
            if (jump > maxJump) maxJump = jump
            prevLeft = currLeft
        }
        assertTrue("Unexpected discontinuity jump $maxJump in resampled sine wave", maxJump < 2_500)
    }

    @Test
    fun `downmixes multi-channel audio cleanly to stereo`() {
        val resampler = PcmResampler(inputSampleRate = 48_000, inputChannels = 6)
        assertEquals(2, resampler.outputChannels)
        val input = ByteArray(100 * 6 * 2) // 100 frames of 5.1 silence
        val output = resampler.process(input) + resampler.flush()
        assertEquals(100 * 2 * 2, output.size)
    }

    @Test
    fun `processInto ByteBuffer matches process output identically across 2 seconds of stereo 44_1kHz`() {
        val inRate = 44_100
        val outRate = 48_000
        val channels = 2
        val bytesPerFrame = channels * 2
        val totalInFrames = inRate * 2 // 2 seconds
        val inputBytes = generateSineStereoPcm(inRate, totalInFrames, freqHz = 440.0)
        val directBuf = ByteBuffer.allocateDirect(inputBytes.size)
        directBuf.put(inputBytes)
        directBuf.flip()

        val resamplerBytes = PcmResampler(inRate, channels, outRate)
        val resamplerBuf = PcmResampler(inRate, channels, outRate)

        val outA = ByteArrayOutputStream()
        val outB = ByteArrayOutputStream()
        val chunkFrames = 1_152 // typical MP3 frame size
        var frameOffset = 0
        while (frameOffset < totalInFrames) {
            val frames = minOf(chunkFrames, totalInFrames - frameOffset)
            val byteOff = frameOffset * bytesPerFrame
            val byteLen = frames * bytesPerFrame

            val chunkA = resamplerBytes.process(inputBytes, byteOff, byteLen)
            if (chunkA.isNotEmpty()) outA.write(chunkA)

            resamplerBuf.processInto(directBuf, byteOff, byteLen) { buf, len ->
                outB.write(buf, 0, len)
            }
            frameOffset += frames
        }

        val flushA = resamplerBytes.flush()
        if (flushA.isNotEmpty()) outA.write(flushA)
        resamplerBuf.flushInto { buf, len -> outB.write(buf, 0, len) }

        val bytesA = outA.toByteArray()
        val bytesB = outB.toByteArray()
        assertArrayEquals(bytesA, bytesB)

        val outFrames = bytesB.size / bytesPerFrame
        assertTrue(
            "Expected ~96000 output frames for 2s at 48kHz, got $outFrames",
            abs(outFrames - 96_000) <= 15
        )
    }

    private fun generateSineStereoPcm(sampleRate: Int, frames: Int, freqHz: Double): ByteArray {
        val bytes = ByteArray(frames * 4)
        for (i in 0 until frames) {
            val sample = (sin(2.0 * PI * freqHz * i / sampleRate) * 16_000.0).roundToInt().toShort()
            val lo = (sample.toInt() and 0xFF).toByte()
            val hi = ((sample.toInt() shr 8) and 0xFF).toByte()
            val base = i * 4
            bytes[base] = lo
            bytes[base + 1] = hi
            bytes[base + 2] = lo
            bytes[base + 3] = hi
        }
        return bytes
    }

    private fun readShortLe(data: List<Byte>, index: Int): Short {
        val lo = data[index].toInt() and 0xFF
        val hi = data[index + 1].toInt() and 0xFF
        return ((hi shl 8) or lo).toShort()
    }
}
