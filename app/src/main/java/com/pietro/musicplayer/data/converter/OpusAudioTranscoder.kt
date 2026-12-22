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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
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
 * MediaCodec pipeline with non-blocking drain loops, 20 ms-aligned 48 kHz Opus framing,
 * Catmull-Rom resampling, and Ogg/Opus VorbisComment tagging.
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
        tags: OpusTagMetadata,
        onProgress: (Float) -> Unit = {}
    ): Result<File> {
        if (!isSupported()) {
            return Result.failure(
                UnsupportedOperationException("La conversione nativa in Opus richiede Android 10 o superiore.")
            )
        }

        val coroutineCtx = currentCoroutineContext()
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

            val totalDurationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else {
                0L
            }
            var lastProgressEmitMs = 0L
            fun reportProgress(ptsUs: Long, force: Boolean = false) {
                if (totalDurationUs <= 0L) return
                val now = System.currentTimeMillis()
                if (!force && now - lastProgressEmitMs < PROGRESS_EMIT_INTERVAL_MS) return
                lastProgressEmitMs = now
                onProgress((ptsUs.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 1f))
            }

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
            var opusFrameBytes = OPUS_FRAME_SAMPLES * currentEncoderChannels * 2
            val pcmAccumulator = ByteArrayOutputStream(opusFrameBytes * 8)

            var activeEncoder: MediaCodec? = null
            var activeMuxer: MediaMuxer? = null
            var muxerTrackIndex = -1
            val encBufferInfo = MediaCodec.BufferInfo()
            val decBufferInfo = MediaCodec.BufferInfo()

            var encoderInputPtsUs = 0L
            val targetRate = PcmResampler.TARGET_SAMPLE_RATE

            fun configureOpusEncoder(channels: Int): MediaCodec {
                val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
                val vbrFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_OPUS,
                    targetRate,
                    channels
                ).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                    setInteger(
                        MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                    )
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
                }
                try {
                    enc.configure(vbrFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                } catch (_: Exception) {
                    // Fallback for OEM Codec2 encoders rejecting explicit KEY_BITRATE_MODE
                    val basicFormat = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_OPUS,
                        targetRate,
                        channels
                    ).apply {
                        setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
                    }
                    enc.configure(basicFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
                enc.start()
                return enc
            }

            fun ensureEncoderInitialized(sampleRate: Int, channels: Int): MediaCodec {
                activeEncoder?.let { return it }
                resampler = PcmResampler(sampleRate, channels)
                currentEncoderChannels = resampler.outputChannels
                opusFrameBytes = OPUS_FRAME_SAMPLES * currentEncoderChannels * 2

                val enc = configureOpusEncoder(currentEncoderChannels)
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

            // Returns true if any output buffer or format change was consumed.
            fun drainEncoder(endOfStream: Boolean): Boolean {
                val enc = activeEncoder ?: return false
                val mux = activeMuxer ?: return false
                var drainedAny = false
                var eosTries = 0

                while (true) {
                    coroutineCtx.ensureActive()
                    val timeoutUs = if (endOfStream) EOS_DRAIN_WAIT_US else 0L
                    val outIndex = enc.dequeueOutputBuffer(encBufferInfo, timeoutUs)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                            eosTries++
                            if (eosTries >= MAX_EOS_DRAIN_RETRIES) break
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            eosTries = 0
                            drainedAny = true
                            if (!muxerStarted) {
                                muxerTrackIndex = mux.addTrack(enc.outputFormat)
                                mux.start()
                                muxerStarted = true
                            }
                        }
                        outIndex >= 0 -> {
                            eosTries = 0
                            drainedAny = true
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
                return drainedAny
            }

            fun queueAlignedBytesToEncoder(alignedBytes: ByteArray) {
                if (alignedBytes.isEmpty()) return
                val enc = ensureEncoderInitialized(initialSampleRate, initialChannels)
                val bytesPerFrame = (currentEncoderChannels * 2).coerceAtLeast(2)
                var offset = 0
                var waitRetries = 0

                while (offset < alignedBytes.size) {
                    coroutineCtx.ensureActive()
                    val inIndex = enc.dequeueInputBuffer(0L)
                    if (inIndex >= 0) {
                        waitRetries = 0
                        val inBuf = enc.getInputBuffer(inIndex) ?: continue
                        inBuf.clear()
                        val maxChunk = minOf(
                            alignedBytes.size - offset,
                            inBuf.remaining(),
                            opusFrameBytes * MAX_FRAMES_PER_INPUT_BUFFER
                        )
                        val alignedLen = maxChunk - (maxChunk % opusFrameBytes)
                        val bytesToCopy = if (alignedLen > 0) alignedLen else maxChunk
                        inBuf.put(alignedBytes, offset, bytesToCopy)
                        val frames = bytesToCopy / bytesPerFrame
                        enc.queueInputBuffer(inIndex, 0, bytesToCopy, encoderInputPtsUs, 0)
                        encoderInputPtsUs += (frames * 1_000_000L) / targetRate
                        offset += bytesToCopy
                        drainEncoder(endOfStream = false)
                    } else {
                        val drained = drainEncoder(endOfStream = false)
                        if (drained) {
                            waitRetries = 0
                        } else {
                            waitRetries++
                            if (waitRetries >= MAX_INPUT_WAIT_RETRIES) {
                                throw IllegalStateException("Encoder Opus bloccato (timeout input).")
                            }
                            val retryIndex = enc.dequeueInputBuffer(IDLE_WAIT_US)
                            if (retryIndex >= 0) {
                                waitRetries = 0
                                val inBuf = enc.getInputBuffer(retryIndex) ?: continue
                                inBuf.clear()
                                val maxChunk = minOf(
                                    alignedBytes.size - offset,
                                    inBuf.remaining(),
                                    opusFrameBytes * MAX_FRAMES_PER_INPUT_BUFFER
                                )
                                val alignedLen = maxChunk - (maxChunk % opusFrameBytes)
                                val bytesToCopy = if (alignedLen > 0) alignedLen else maxChunk
                                inBuf.put(alignedBytes, offset, bytesToCopy)
                                val frames = bytesToCopy / bytesPerFrame
                                enc.queueInputBuffer(retryIndex, 0, bytesToCopy, encoderInputPtsUs, 0)
                                encoderInputPtsUs += (frames * 1_000_000L) / targetRate
                                offset += bytesToCopy
                                drainEncoder(endOfStream = false)
                            }
                        }
                    }
                }
            }

            fun flushAccumulator(padPartialTail: Boolean) {
                if (pcmAccumulator.size() <= 0) return
                val available = pcmAccumulator.toByteArray()
                val usableLen = available.size - (available.size % opusFrameBytes)

                if (usableLen > 0) {
                    val aligned = available.copyOfRange(0, usableLen)
                    pcmAccumulator.reset()
                    if (usableLen < available.size) {
                        pcmAccumulator.write(available, usableLen, available.size - usableLen)
                    }
                    queueAlignedBytesToEncoder(aligned)
                }

                if (padPartialTail && pcmAccumulator.size() > 0) {
                    val remainder = pcmAccumulator.toByteArray()
                    pcmAccumulator.reset()
                    val padded = ByteArray(opusFrameBytes)
                    remainder.copyInto(padded, destinationOffset = 0)
                    queueAlignedBytesToEncoder(padded)
                }
            }

            fun sendEncoderEos() {
                val enc = activeEncoder ?: return
                val residual = resampler.flush()
                if (residual.isNotEmpty()) {
                    pcmAccumulator.write(residual)
                }
                flushAccumulator(padPartialTail = true)

                var waitRetries = 0
                while (true) {
                    coroutineCtx.ensureActive()
                    val inIndex = enc.dequeueInputBuffer(IDLE_WAIT_US)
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
                    val drained = drainEncoder(endOfStream = false)
                    waitRetries = if (drained) 0 else waitRetries + 1
                    if (waitRetries >= MAX_INPUT_WAIT_RETRIES) {
                        break
                    }
                }
                drainEncoder(endOfStream = true)
            }

            var extractorDone = false
            var decoderDone = false
            var decodedSampleRate = initialSampleRate
            var decodedChannels = initialChannels

            fun handleDecoderOutput(outIndex: Int) {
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
                            if (resampled.isNotEmpty()) {
                                pcmAccumulator.write(resampled)
                                if (pcmAccumulator.size() >= opusFrameBytes) {
                                    flushAccumulator(padPartialTail = false)
                                }
                            }
                            reportProgress(decBufferInfo.presentationTimeUs)
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if ((decBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true
                        }
                    }
                }
            }

            while (!decoderDone) {
                coroutineCtx.ensureActive()
                var didWork = false

                if (!extractorDone) {
                    val inIndex = decoder.dequeueInputBuffer(0L)
                    if (inIndex >= 0) {
                        didWork = true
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

                val outIndex = decoder.dequeueOutputBuffer(decBufferInfo, 0L)
                if (outIndex != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    didWork = true
                    handleDecoderOutput(outIndex)
                }

                if (!didWork && !decoderDone) {
                    val waitIndex = decoder.dequeueOutputBuffer(decBufferInfo, IDLE_WAIT_US)
                    if (waitIndex != MediaCodec.INFO_TRY_AGAIN_LATER) {
                        handleDecoderOutput(waitIndex)
                    } else if (activeEncoder != null) {
                        drainEncoder(endOfStream = false)
                    }
                }
            }

            sendEncoderEos()
            reportProgress(totalDurationUs, force = true)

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

            onProgress(1f)
            return Result.success(outputFile)
        } catch (e: CancellationException) {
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
        const val IDLE_WAIT_US = 2_000L
        const val EOS_DRAIN_WAIT_US = 5_000L
        const val MAX_EOS_DRAIN_RETRIES = 120
        const val MAX_INPUT_WAIT_RETRIES = 200
        const val OPUS_FRAME_SAMPLES = 960 // 20 ms at 48 kHz
        const val MAX_FRAMES_PER_INPUT_BUFFER = 4
        const val ENCODER_MAX_INPUT_SIZE = 64 * 1024
        const val MIN_VALID_OPUS_BYTES = 1_024L
        const val PROGRESS_EMIT_INTERVAL_MS = 120L
    }
}
