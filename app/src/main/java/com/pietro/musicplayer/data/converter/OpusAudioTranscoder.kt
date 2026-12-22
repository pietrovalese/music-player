package com.pietro.musicplayer.data.converter

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class OpusQualityPreset(
    val bitrateKbps: Int,
    val label: String,
    val subtitle: String,
    val estimatedRatio: Float
) {
    BALANCED(
        bitrateKbps = 128,
        label = "128 kbps",
        subtitle = "Bilanciato • ~60% spazio in meno",
        estimatedRatio = 0.42f
    ),
    HIGH_FIDELITY(
        bitrateKbps = 160,
        label = "160 kbps",
        subtitle = "Alta fedeltà • Consigliato",
        estimatedRatio = 0.52f
    ),
    MAXIMUM(
        bitrateKbps = 192,
        label = "192 kbps",
        subtitle = "Massima fedeltà • Quasi lossless",
        estimatedRatio = 0.62f
    )
}

/**
 * Native zero-dependency audio transcoder (API 29+) using Android's hardware/software
 * MediaCodec pipeline + Catmull-Rom 48 kHz resampling + Ogg/Opus VorbisComment tagging.
 */
@Singleton
class OpusAudioTranscoder @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    suspend fun transcodeToOpus(
        sourceUri: Uri,
        outputFile: File,
        preset: OpusQualityPreset,
        tags: OpusTagMetadata
    ): Result<File> {
        if (!isSupported()) {
            return Result.failure(
                UnsupportedOperationException("La conversione nativa in Opus richiede Android 10 o superiore.")
            )
        }

        val rawMuxedFile = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.raw.ogg")
        if (rawMuxedFile.exists()) rawMuxedFile.delete()
        if (outputFile.exists()) outputFile.delete()
        outputFile.parentFile?.mkdirs()

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var wroteSample = false

        try {
            extractor.setDataSource(context, sourceUri, null)
            val audioTrackIndex = findAudioTrackIndex(extractor)
            if (audioTrackIndex < 0) {
                return Result.failure(IllegalArgumentException("Nessuna traccia audio trovata nel file."))
            }
            extractor.selectTrack(audioTrackIndex)
            val inputFormat = extractor.getTrackFormat(audioTrackIndex)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: return Result.failure(IllegalArgumentException("Formato audio non supportato."))

            val initialSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                PcmResampler.TARGET_SAMPLE_RATE
            }
            val initialChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }

            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var resampler = PcmResampler(initialSampleRate, initialChannels)
            var currentEncoderChannels = resampler.outputChannels
            var activeEncoder: MediaCodec? = null
            var activeMuxer: MediaMuxer? = null
            var muxerTrackIndex = -1
            val encBufferInfo = MediaCodec.BufferInfo()
            val decBufferInfo = MediaCodec.BufferInfo()

            var encoderInputPtsUs = 0L
            val targetRate = PcmResampler.TARGET_SAMPLE_RATE

            fun ensureEncoderInitialized(sampleRate: Int, channels: Int): MediaCodec {
                activeEncoder?.let { return it }
                resampler = PcmResampler(sampleRate, channels)
                currentEncoderChannels = resampler.outputChannels

                val encFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_OPUS,
                    targetRate,
                    currentEncoderChannels
                ).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                    setInteger(
                        MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                    )
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
                }

                val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
                enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                encoder = enc
                activeEncoder = enc

                val mux = MediaMuxer(
                    rawMuxedFile.absolutePath,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                )
                muxer = mux
                activeMuxer = mux
                return enc
            }

            fun drainEncoder(endOfStream: Boolean) {
                val enc = activeEncoder ?: return
                val mux = activeMuxer ?: return
                while (true) {
                    val outIndex = enc.dequeueOutputBuffer(encBufferInfo, CODEC_TIMEOUT_US)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerTrackIndex = mux.addTrack(enc.outputFormat)
                                mux.start()
                                muxerStarted = true
                            }
                        }
                        outIndex >= 0 -> {
                            val outBuf = enc.getOutputBuffer(outIndex)
                            val isConfig = (encBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && encBufferInfo.size > 0 && outBuf != null && muxerStarted) {
                                outBuf.position(encBufferInfo.offset)
                                outBuf.limit(encBufferInfo.offset + encBufferInfo.size)
                                mux.writeSampleData(muxerTrackIndex, outBuf, encBufferInfo)
                                wroteSample = true
                            }
                            enc.releaseOutputBuffer(outIndex, false)
                            if ((encBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                break
                            }
                        }
                    }
                }
            }

            fun queuePcmToEncoder(pcmBytes: ByteArray) {
                if (pcmBytes.isEmpty()) return
                val enc = ensureEncoderInitialized(initialSampleRate, initialChannels)
                val bytesPerFrame = (currentEncoderChannels * 2).coerceAtLeast(2)
                var offset = 0
                while (offset < pcmBytes.size) {
                    val inIndex = enc.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = enc.getInputBuffer(inIndex) ?: continue
                        inBuf.clear()
                        val chunkLen = (pcmBytes.size - offset).coerceAtMost(inBuf.remaining())
                        val alignedLen = chunkLen - (chunkLen % bytesPerFrame)
                        val bytesToCopy = if (alignedLen > 0) alignedLen else chunkLen
                        inBuf.put(pcmBytes, offset, bytesToCopy)
                        val frames = bytesToCopy / bytesPerFrame
                        enc.queueInputBuffer(inIndex, 0, bytesToCopy, encoderInputPtsUs, 0)
                        encoderInputPtsUs += (frames * 1_000_000L) / targetRate
                        offset += bytesToCopy
                    }
                    drainEncoder(endOfStream = false)
                }
            }

            fun sendEncoderEos() {
                val enc = activeEncoder ?: return
                val residual = resampler.flush()
                if (residual.isNotEmpty()) {
                    queuePcmToEncoder(residual)
                }
                while (true) {
                    val inIndex = enc.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        enc.queueInputBuffer(
                            inIndex,
                            0,
                            0,
                            encoderInputPtsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        break
                    }
                    drainEncoder(endOfStream = false)
                }
                drainEncoder(endOfStream = true)
            }

            var extractorDone = false
            var decoderDone = false
            var decodedSampleRate = initialSampleRate
            var decodedChannels = initialChannels

            while (!decoderDone) {
                currentCoroutineContext().ensureActive()

                if (!extractorDone) {
                    val inIndex = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = decoder.getInputBuffer(inIndex)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(
                                    inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                extractorDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inIndex, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = decoder.dequeueOutputBuffer(decBufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = decoder.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            decodedSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            decodedChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (activeEncoder == null) {
                            ensureEncoderInitialized(decodedSampleRate, decodedChannels)
                        }
                    }
                    outIndex >= 0 -> {
                        val outBuf = decoder.getOutputBuffer(outIndex)
                        if (decBufferInfo.size > 0 && outBuf != null) {
                            if (activeEncoder == null) {
                                ensureEncoderInitialized(decodedSampleRate, decodedChannels)
                            }
                            outBuf.position(decBufferInfo.offset)
                            outBuf.limit(decBufferInfo.offset + decBufferInfo.size)
                            val pcmChunk = ByteArray(decBufferInfo.size)
                            outBuf.get(pcmChunk)
                            val resampled = resampler.process(pcmChunk)
                            queuePcmToEncoder(resampled)
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if ((decBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true
                        }
                    }
                }
            }

            sendEncoderEos()

            if (muxerStarted && wroteSample) {
                activeMuxer?.stop()
                muxerStarted = false
            }
            activeMuxer?.release()
            muxer = null

            if (!rawMuxedFile.exists() || rawMuxedFile.length() <= MIN_VALID_OPUS_BYTES) {
                return Result.failure(IllegalStateException("File Opus generato vuoto o non valido."))
            }

            OggOpusTagWriter.injectTags(rawMuxedFile, outputFile, tags)

            if (!isValidOpusFile(outputFile)) {
                return Result.failure(IllegalStateException("Verifica integrità Opus fallita."))
            }

            return Result.success(outputFile)
        } catch (e: kotlinx.coroutines.CancellationException) {
            outputFile.delete()
            throw e
        } catch (e: Exception) {
            outputFile.delete()
            return Result.failure(e)
        } finally {
            runCatching { extractor.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            if (rawMuxedFile.exists()) {
                rawMuxedFile.delete()
            }
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun isValidOpusFile(file: File): Boolean {
        if (!file.exists() || file.length() <= MIN_VALID_OPUS_BYTES) return false
        val checkExtractor = MediaExtractor()
        return try {
            checkExtractor.setDataSource(file.absolutePath)
            val idx = findAudioTrackIndex(checkExtractor)
            if (idx < 0) return false
            val mime = checkExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)
            mime == MediaFormat.MIMETYPE_AUDIO_OPUS
        } catch (_: Exception) {
            false
        } finally {
            runCatching { checkExtractor.release() }
        }
    }

    private companion object {
        const val CODEC_TIMEOUT_US = 10_000L
        const val ENCODER_MAX_INPUT_SIZE = 64 * 1024
        const val MIN_VALID_OPUS_BYTES = 1_024L
    }
}
