package com.pietro.musicplayer.data.converter

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stateful streaming 16-bit interleaved little-endian PCM resampler targeting Opus's native
 * 48 kHz sample rate. Uses Catmull-Rom cubic Hermite interpolation across consecutive chunks
 * to avoid phase clicks or aliasing artifacts at buffer boundaries.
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
    private var tailSamples: FloatArray = FloatArray(0)
    private var tailFrames: Int = 0
    private var position: Double = 0.0

    fun reset() {
        tailSamples = FloatArray(0)
        tailFrames = 0
        position = 0.0
    }

    fun process(inputBytes: ByteArray, offset: Int = 0, length: Int = inputBytes.size - offset): ByteArray {
        if (length <= 0 || inputSampleRate <= 0 || inputChannels <= 0) return ByteArray(0)
        if (isPassthrough) {
            return inputBytes.copyOfRange(offset, offset + length)
        }

        val bytesPerInputFrame = inputChannels * 2
        val newFrames = length / bytesPerInputFrame
        if (newFrames <= 0) return ByteArray(0)

        val totalFrames = tailFrames + newFrames
        val combined = FloatArray(totalFrames * outputChannels)
        if (tailFrames > 0) {
            tailSamples.copyInto(combined, destinationOffset = 0)
        }

        // Convert incoming interleaved 16-bit LE PCM into float samples (downmixing >2 ch to stereo)
        var byteIdx = offset
        var outSampleIdx = tailFrames * outputChannels
        for (f in 0 until newFrames) {
            if (outputChannels == 1) {
                val sample = readShortLe(inputBytes, byteIdx).toFloat()
                combined[outSampleIdx++] = sample
            } else {
                val left = readShortLe(inputBytes, byteIdx).toFloat()
                val right = if (inputChannels >= 2) {
                    readShortLe(inputBytes, byteIdx + 2).toFloat()
                } else left
                if (inputChannels > 2) {
                    var extraSum = 0f
                    for (ch in 2 until inputChannels) {
                        extraSum += readShortLe(inputBytes, byteIdx + ch * 2).toFloat()
                    }
                    val extraMix = extraSum / (inputChannels - 2).toFloat() * 0.25f
                    combined[outSampleIdx++] = (left + extraMix).coerceIn(-32768f, 32767f)
                    combined[outSampleIdx++] = (right + extraMix).coerceIn(-32768f, 32767f)
                } else {
                    combined[outSampleIdx++] = left
                    combined[outSampleIdx++] = right
                }
            }
            byteIdx += bytesPerInputFrame
        }

        // Keep at least 2 lookahead frames for cubic Hermite continuity
        val maxUsablePosition = (totalFrames - 2).toDouble()
        if (totalFrames < 4 || position >= maxUsablePosition) {
            saveTail(combined, totalFrames)
            return ByteArray(0)
        }

        val estimatedFrames = (((maxUsablePosition - position) / step).toInt() + 2).coerceAtLeast(1)
        val outShorts = ShortArray(estimatedFrames * outputChannels)
        var writtenFrames = 0
        var pos = position

        while (pos < maxUsablePosition && writtenFrames < estimatedFrames) {
            val i = floor(pos).toInt()
            val t = (pos - i).toFloat()
            val i0 = max(0, i - 1)
            val i1 = i.coerceIn(0, totalFrames - 1)
            val i2 = min(totalFrames - 1, i + 1)
            val i3 = min(totalFrames - 1, i + 2)

            for (ch in 0 until outputChannels) {
                val p0 = combined[i0 * outputChannels + ch]
                val p1 = combined[i1 * outputChannels + ch]
                val p2 = combined[i2 * outputChannels + ch]
                val p3 = combined[i3 * outputChannels + ch]
                val interpolated = catmullRom(p0, p1, p2, p3, t)
                outShorts[writtenFrames * outputChannels + ch] =
                    interpolated.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            writtenFrames++
            pos += step
        }

        val keptFrames = min(totalFrames, TAIL_FRAME_COUNT)
        val consumedFrames = totalFrames - keptFrames
        position = pos - consumedFrames
        saveTail(combined, totalFrames)

        return shortsToLeBytes(outShorts, writtenFrames * outputChannels)
    }

    fun flush(): ByteArray {
        if (isPassthrough || tailFrames <= 0) {
            reset()
            return ByteArray(0)
        }
        val estimatedFrames = (((tailFrames - position) / step).toInt() + 2).coerceAtLeast(1)
        val outShorts = ShortArray(estimatedFrames * outputChannels)
        var writtenFrames = 0
        var pos = position

        while (pos < tailFrames && writtenFrames < estimatedFrames) {
            val i = floor(pos).toInt().coerceIn(0, tailFrames - 1)
            val next = min(tailFrames - 1, i + 1)
            val t = (pos - i).toFloat().coerceIn(0f, 1f)
            for (ch in 0 until outputChannels) {
                val a = tailSamples[i * outputChannels + ch]
                val b = tailSamples[next * outputChannels + ch]
                val sample = a + (b - a) * t
                outShorts[writtenFrames * outputChannels + ch] =
                    sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            writtenFrames++
            pos += step
        }
        reset()
        return shortsToLeBytes(outShorts, writtenFrames * outputChannels)
    }

    private fun saveTail(combined: FloatArray, totalFrames: Int) {
        val kept = min(totalFrames, TAIL_FRAME_COUNT)
        val startFrame = totalFrames - kept
        val sampleCount = kept * outputChannels
        val newTail = FloatArray(sampleCount)
        combined.copyInto(
            destination = newTail,
            destinationOffset = 0,
            startIndex = startFrame * outputChannels,
            endIndex = totalFrames * outputChannels
        )
        tailSamples = newTail
        tailFrames = kept
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    private fun readShortLe(data: ByteArray, index: Int): Short {
        val lo = data[index].toInt() and 0xFF
        val hi = data[index + 1].toInt() and 0xFF
        return ((hi shl 8) or lo).toShort()
    }

    private fun shortsToLeBytes(samples: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        var j = 0
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[j++] = (v and 0xFF).toByte()
            out[j++] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    companion object {
        const val TARGET_SAMPLE_RATE = 48_000
        private const val TAIL_FRAME_COUNT = 3
    }
}
