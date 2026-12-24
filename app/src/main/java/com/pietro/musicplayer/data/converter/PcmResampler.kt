package com.pietro.musicplayer.data.converter

import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Stateful streaming 16-bit interleaved little-endian PCM resampler targeting Opus's native
 * 48 kHz sample rate. Uses Catmull-Rom cubic Hermite interpolation across consecutive chunks
 * with pre-allocated scratch buffers and unrolled stereo/mono hot loops for near-zero GC.
 */
class PcmResampler(
    private val inputSampleRate: Int,
    private val inputChannels: Int,
    private val outputSampleRate: Int = TARGET_SAMPLE_RATE
) {
    val outputChannels: Int = if (inputChannels <= 1) 1 else 2

    private val isPassthrough: Boolean =
        inputSampleRate == outputSampleRate && inputChannels in 1..2

    private val step: Double = inputSampleRate.toDouble() / outputSampleRate.toDouble()
    private var tailSamples: FloatArray = FloatArray(TAIL_FRAME_COUNT * outputChannels)
    private var tailFrames: Int = 0
    private var position: Double = 0.0

    // Reusable scratch buffers to avoid heap allocations per decoded PCM chunk
    private var inputScratch: ByteArray = ByteArray(0)
    private var workSamples: FloatArray = FloatArray(0)
    private var outBytes: ByteArray = ByteArray(0)

    fun reset() {
        tailFrames = 0
        position = 0.0
    }

    fun process(inputBytes: ByteArray, offset: Int = 0, length: Int = inputBytes.size - offset): ByteArray {
        if (length <= 0 || inputSampleRate <= 0 || inputChannels <= 0) return EMPTY_BYTES
        if (isPassthrough) {
            return inputBytes.copyOfRange(offset, offset + length)
        }
        var result = EMPTY_BYTES
        processInternal(inputBytes, offset, length) { buf, len ->
            if (len > 0) {
                result = buf.copyOf(len)
            }
        }
        return result
    }

    fun processInto(
        inputBuffer: ByteBuffer,
        byteOffset: Int,
        byteLength: Int,
        onOutput: (ByteArray, Int) -> Unit
    ) {
        if (byteLength <= 0 || inputSampleRate <= 0 || inputChannels <= 0) return
        ensureInputScratch(byteLength)
        inputBuffer.position(byteOffset)
        inputBuffer.limit(byteOffset + byteLength)
        inputBuffer.get(inputScratch, 0, byteLength)

        if (isPassthrough) {
            onOutput(inputScratch, byteLength)
            return
        }
        processInternal(inputScratch, 0, byteLength, onOutput)
    }

    fun flush(): ByteArray {
        if (isPassthrough || tailFrames <= 0) {
            reset()
            return EMPTY_BYTES
        }
        var result = EMPTY_BYTES
        flushInto { buf, len ->
            if (len > 0) {
                result = buf.copyOf(len)
            }
        }
        return result
    }

    fun flushInto(onOutput: (ByteArray, Int) -> Unit) {
        if (isPassthrough || tailFrames <= 0) {
            reset()
            return
        }
        val outCh = outputChannels
        val estimatedFrames = (((tailFrames - position) / step).toInt() + 2).coerceAtLeast(1)
        ensureOutBytes(estimatedFrames * outCh * 2)

        val tail = tailSamples
        val out = outBytes
        val maxIdx = tailFrames - 1
        var outByteIdx = 0
        var writtenFrames = 0
        var pos = position

        while (pos < tailFrames && writtenFrames < estimatedFrames) {
            val i = pos.toInt().let { if (it < 0) 0 else if (it > maxIdx) maxIdx else it }
            val next = if (i < maxIdx) i + 1 else maxIdx
            val t = (pos - i).toFloat().let { if (it < 0f) 0f else if (it > 1f) 1f else it }

            if (outCh == 2) {
                val baseA = i shl 1
                val baseB = next shl 1
                val left = tail[baseA] + (tail[baseB] - tail[baseA]) * t
                val right = tail[baseA + 1] + (tail[baseB + 1] - tail[baseA + 1]) * t
                outByteIdx = writeSampleLe(out, outByteIdx, left)
                outByteIdx = writeSampleLe(out, outByteIdx, right)
            } else {
                val a = tail[i]
                val b = tail[next]
                outByteIdx = writeSampleLe(out, outByteIdx, a + (b - a) * t)
            }
            writtenFrames++
            pos += step
        }
        reset()
        if (outByteIdx > 0) {
            onOutput(out, outByteIdx)
        }
    }

    private fun processInternal(
        inputBytes: ByteArray,
        offset: Int,
        length: Int,
        onOutput: (ByteArray, Int) -> Unit
    ) {
        val inCh = inputChannels
        val outCh = outputChannels
        val bytesPerInputFrame = inCh * 2
        val newFrames = length / bytesPerInputFrame
        if (newFrames <= 0) return

        val totalFrames = tailFrames + newFrames
        val requiredSamples = totalFrames * outCh
        ensureWorkSamples(requiredSamples)
        val combined = workSamples

        if (tailFrames > 0) {
            tailSamples.copyInto(combined, destinationOffset = 0, startIndex = 0, endIndex = tailFrames * outCh)
        }

        // Convert incoming interleaved 16-bit LE PCM into float samples (downmixing >2 ch to stereo)
        var byteIdx = offset
        var outSampleIdx = tailFrames * outCh
        if (inCh == 2 && outCh == 2) {
            for (f in 0 until newFrames) {
                combined[outSampleIdx++] = readShortLe(inputBytes, byteIdx).toFloat()
                combined[outSampleIdx++] = readShortLe(inputBytes, byteIdx + 2).toFloat()
                byteIdx += 4
            }
        } else if (outCh == 1) {
            for (f in 0 until newFrames) {
                combined[outSampleIdx++] = readShortLe(inputBytes, byteIdx).toFloat()
                byteIdx += bytesPerInputFrame
            }
        } else {
            val extraCount = (inCh - 2).coerceAtLeast(1).toFloat()
            val extraScale = 0.25f / extraCount
            for (f in 0 until newFrames) {
                val left = readShortLe(inputBytes, byteIdx).toFloat()
                val right = if (inCh >= 2) readShortLe(inputBytes, byteIdx + 2).toFloat() else left
                if (inCh > 2) {
                    var extraSum = 0f
                    for (ch in 2 until inCh) {
                        extraSum += readShortLe(inputBytes, byteIdx + ch * 2).toFloat()
                    }
                    val extraMix = extraSum * extraScale
                    combined[outSampleIdx++] = clampFloatSample(left + extraMix)
                    combined[outSampleIdx++] = clampFloatSample(right + extraMix)
                } else {
                    combined[outSampleIdx++] = left
                    combined[outSampleIdx++] = right
                }
                byteIdx += bytesPerInputFrame
            }
        }

        // Keep at least 2 lookahead frames for cubic Hermite continuity
        val maxUsablePosition = (totalFrames - 2).toDouble()
        if (totalFrames < 4 || position >= maxUsablePosition) {
            saveTail(combined, totalFrames)
            return
        }

        val estimatedFrames = (((maxUsablePosition - position) / step).toInt() + 2).coerceAtLeast(1)
        ensureOutBytes(estimatedFrames * outCh * 2)
        val out = outBytes
        var outByteIdx = 0
        var writtenFrames = 0
        var pos = position
        val stepLocal = step

        if (outCh == 2) {
            // Unrolled stereo hot loop: shares Catmull-Rom basis weights across L/R and writes LE bytes directly
            while (pos < maxUsablePosition && writtenFrames < estimatedFrames) {
                val i = pos.toInt()
                val t = (pos - i).toFloat()
                val t2 = t * t
                val t3 = t2 * t
                val w0 = -0.5f * t + t2 - 0.5f * t3
                val w1 = 1f - 2.5f * t2 + 1.5f * t3
                val w2 = 0.5f * t + 2f * t2 - 1.5f * t3
                val w3 = -0.5f * t2 + 0.5f * t3

                val b0 = (if (i > 0) i - 1 else 0) shl 1
                val b1 = i shl 1
                val b2 = (i + 1) shl 1
                val b3 = (i + 2) shl 1

                val left = w0 * combined[b0] + w1 * combined[b1] + w2 * combined[b2] + w3 * combined[b3]
                val right = w0 * combined[b0 + 1] + w1 * combined[b1 + 1] + w2 * combined[b2 + 1] + w3 * combined[b3 + 1]

                outByteIdx = writeSampleLe(out, outByteIdx, left)
                outByteIdx = writeSampleLe(out, outByteIdx, right)
                writtenFrames++
                pos += stepLocal
            }
        } else {
            // Unrolled mono hot loop
            while (pos < maxUsablePosition && writtenFrames < estimatedFrames) {
                val i = pos.toInt()
                val t = (pos - i).toFloat()
                val t2 = t * t
                val t3 = t2 * t
                val w0 = -0.5f * t + t2 - 0.5f * t3
                val w1 = 1f - 2.5f * t2 + 1.5f * t3
                val w2 = 0.5f * t + 2f * t2 - 1.5f * t3
                val w3 = -0.5f * t2 + 0.5f * t3

                val i0 = if (i > 0) i - 1 else 0
                val sample = w0 * combined[i0] + w1 * combined[i] + w2 * combined[i + 1] + w3 * combined[i + 2]
                outByteIdx = writeSampleLe(out, outByteIdx, sample)
                writtenFrames++
                pos += stepLocal
            }
        }

        val keptFrames = min(totalFrames, TAIL_FRAME_COUNT)
        val consumedFrames = totalFrames - keptFrames
        position = pos - consumedFrames
        saveTail(combined, totalFrames)

        if (outByteIdx > 0) {
            onOutput(out, outByteIdx)
        }
    }

    private fun saveTail(combined: FloatArray, totalFrames: Int) {
        val kept = min(totalFrames, TAIL_FRAME_COUNT)
        val startFrame = totalFrames - kept
        val outCh = outputChannels
        combined.copyInto(
            destination = tailSamples,
            destinationOffset = 0,
            startIndex = startFrame * outCh,
            endIndex = totalFrames * outCh
        )
        tailFrames = kept
    }

    private fun ensureInputScratch(size: Int) {
        if (inputScratch.size < size) {
            inputScratch = ByteArray(maxOf(size, inputScratch.size * 2, 16 * 1024))
        }
    }

    private fun ensureWorkSamples(size: Int) {
        if (workSamples.size < size) {
            workSamples = FloatArray(maxOf(size, workSamples.size * 2, 8 * 1024))
        }
    }

    private fun ensureOutBytes(size: Int) {
        if (outBytes.size < size) {
            outBytes = ByteArray(maxOf(size, outBytes.size * 2, 16 * 1024))
        }
    }

    private fun clampFloatSample(v: Float): Float =
        if (v > 32767f) 32767f else if (v < -32768f) -32768f else v

    private fun readShortLe(data: ByteArray, index: Int): Short {
        val lo = data[index].toInt() and 0xFF
        val hi = data[index + 1].toInt() and 0xFF
        return ((hi shl 8) or lo).toShort()
    }

    private fun writeSampleLe(dest: ByteArray, index: Int, value: Float): Int {
        var iv = if (value >= 0f) (value + 0.5f).toInt() else (value - 0.5f).toInt()
        if (iv > 32767) iv = 32767
        else if (iv < -32768) iv = -32768
        dest[index] = (iv and 0xFF).toByte()
        dest[index + 1] = ((iv shr 8) and 0xFF).toByte()
        return index + 2
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 48_000
        private const val TAIL_FRAME_COUNT = 3
        private val EMPTY_BYTES = ByteArray(0)
    }
}
