package com.pietro.musicplayer.data.converter

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

enum class OpusQualityPreset(
    val bitrateKbps: Int,
    val complexity: Int,
    val label: String,
    val subtitle: String,
    val estimatedRatio: Float
) {
    BALANCED(
        bitrateKbps = 128,
        complexity = 4,
        label = "128 kbps",
        subtitle = "Bilanciato • ~60% spazio in meno",
        estimatedRatio = 0.42f
    ),
    HIGH_FIDELITY(
        bitrateKbps = 160,
        complexity = 5,
        label = "160 kbps",
        subtitle = "Alta fedeltà • Consigliato",
        estimatedRatio = 0.52f
    ),
    MAXIMUM(
        bitrateKbps = 192,
        complexity = 6,
        label = "192 kbps",
        subtitle = "Massima fedeltà • Quasi lossless",
        estimatedRatio = 0.62f
    )
}

/**
 * High-speed, zero-dependency 2-thread pipelined audio transcoder (API 29+) using Android's
 * MediaCodec pipeline with tuned Opus complexity, 80 ms batched 48 kHz frames, zero-allocation
 * Catmull-Rom resampling, and buffered Ogg/Opus VorbisComment tagging.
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
        var encoderThread: Thread? = null
        val abortFlag = AtomicBoolean(false)
        val encoderError = AtomicReference<Throwable?>(null)
        val muxerStartedRef = AtomicBoolean(false)
        val wroteSampleRef = AtomicBoolean(false)
        val priorPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()

        try {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }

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

            val activeDecoder = configureDecoder(inputMime, inputFormat)
            decoder = activeDecoder

            val targetRate = PcmResampler.TARGET_SAMPLE_RATE
            var resampler = PcmResampler(initialSampleRate, initialChannels)
            var currentEncoderChannels = resampler.outputChannels
            var opusFrameBytes = OPUS_FRAME_SAMPLES * currentEncoderChannels * 2
            var batchBytes = opusFrameBytes * BATCH_FRAMES

            // Reusable accumulator buffer for batched 20 ms-aligned PCM chunks
            var accBuf = ByteArray(maxOf(batchBytes * 2, INITIAL_ACCUMULATOR_BYTES))
            var accLen = 0

            val pcmQueue = ArrayBlockingQueue<ByteArray>(PCM_QUEUE_CAPACITY)
            val decBufferInfo = MediaCodec.BufferInfo()
            var pipelineStarted = false

            fun checkEncoderError() {
                encoderError.get()?.let { err ->
                    throw err
                }
            }

            fun enqueueChunk(chunk: ByteArray) {
                while (true) {
                    coroutineCtx.ensureActive()
                    checkEncoderError()
                    if (abortFlag.get()) return
                    if (pcmQueue.offer(chunk, QUEUE_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        return
                    }
                }
            }

            fun drainAccumulator(padPartialTail: Boolean) {
                while (accLen >= batchBytes) {
                    val batch = accBuf.copyOfRange(0, batchBytes)
                    val remaining = accLen - batchBytes
                    if (remaining > 0) {
                        accBuf.copyInto(accBuf, destinationOffset = 0, startIndex = batchBytes, endIndex = accLen)
                    }
                    accLen = remaining
                    enqueueChunk(batch)
                }

                if (padPartialTail && accLen > 0) {
                    val fullLen = accLen - (accLen % opusFrameBytes)
                    if (fullLen > 0) {
                        val aligned = accBuf.copyOfRange(0, fullLen)
                        val remaining = accLen - fullLen
                        if (remaining > 0) {
                            accBuf.copyInto(accBuf, destinationOffset = 0, startIndex = fullLen, endIndex = accLen)
                        }
                        accLen = remaining
                        enqueueChunk(aligned)
                    }
                    if (accLen > 0) {
                        val padded = ByteArray(opusFrameBytes)
                        accBuf.copyInto(padded, destinationOffset = 0, startIndex = 0, endIndex = accLen)
                        accLen = 0
                        enqueueChunk(padded)
                    }
                }
            }

            fun appendToAccumulator(bytes: ByteArray, length: Int) {
                if (length <= 0) return
                val needed = accLen + length
                if (accBuf.size < needed) {
                    val grown = ByteArray(maxOf(needed, accBuf.size * 2))
                    accBuf.copyInto(grown, destinationOffset = 0, startIndex = 0, endIndex = accLen)
                    accBuf = grown
                }
                bytes.copyInto(accBuf, destinationOffset = accLen, startIndex = 0, endIndex = length)
                accLen = needed
                if (accLen >= batchBytes) {
                    drainAccumulator(padPartialTail = false)
                }
            }

            fun ensurePipelineStarted(sampleRate: Int, channels: Int) {
                if (pipelineStarted) return
                resampler = PcmResampler(sampleRate, channels)
                currentEncoderChannels = resampler.outputChannels
                opusFrameBytes = OPUS_FRAME_SAMPLES * currentEncoderChannels * 2
                batchBytes = opusFrameBytes * BATCH_FRAMES
                if (accBuf.size < batchBytes * 2) {
                    accBuf = ByteArray(batchBytes * 2)
                }

                val enc = configureOpusEncoder(targetRate, currentEncoderChannels, preset)
                val mux = MediaMuxer(
                    rawMuxedFile.absolutePath,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                )
                encoder = enc
                muxer = mux
                pipelineStarted = true

                val frameBytes = opusFrameBytes
                val bytesPerFrame = (currentEncoderChannels * 2).coerceAtLeast(2)

                val consumer = Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                    val encBufferInfo = MediaCodec.BufferInfo()
                    var muxerTrackIndex = -1
                    var encoderInputPtsUs = 0L

                    fun drainEncoder(endOfStream: Boolean): Boolean {
                        var drainedAny = false
                        var eosTries = 0
                        while (!abortFlag.get()) {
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
                                    if (!muxerStartedRef.get()) {
                                        muxerTrackIndex = mux.addTrack(enc.outputFormat)
                                        mux.start()
                                        muxerStartedRef.set(true)
                                    }
                                }
                                outIndex >= 0 -> {
                                    eosTries = 0
                                    drainedAny = true
                                    val outBuf = enc.getOutputBuffer(outIndex)
                                    val isConfig = (encBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                                    if (!isConfig && encBufferInfo.size > 0 && outBuf != null && muxerStartedRef.get()) {
                                        outBuf.position(encBufferInfo.offset)
                                        outBuf.limit(encBufferInfo.offset + encBufferInfo.size)
                                        mux.writeSampleData(muxerTrackIndex, outBuf, encBufferInfo)
                                        wroteSampleRef.set(true)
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

                    fun queueChunk(chunk: ByteArray) {
                        var offset = 0
                        var waitRetries = 0
                        val totalLen = chunk.size
                        while (offset < totalLen && !abortFlag.get()) {
                            val inIndex = enc.dequeueInputBuffer(0L)
                            if (inIndex >= 0) {
                                waitRetries = 0
                                val inBuf = enc.getInputBuffer(inIndex) ?: continue
                                inBuf.clear()
                                val maxChunk = minOf(
                                    totalLen - offset,
                                    inBuf.remaining(),
                                    frameBytes * MAX_FRAMES_PER_INPUT_BUFFER
                                )
                                val alignedLen = maxChunk - (maxChunk % frameBytes)
                                val bytesToCopy = if (alignedLen > 0) alignedLen else maxChunk
                                inBuf.put(chunk, offset, bytesToCopy)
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
                                            totalLen - offset,
                                            inBuf.remaining(),
                                            frameBytes * MAX_FRAMES_PER_INPUT_BUFFER
                                        )
                                        val alignedLen = maxChunk - (maxChunk % frameBytes)
                                        val bytesToCopy = if (alignedLen > 0) alignedLen else maxChunk
                                        inBuf.put(chunk, offset, bytesToCopy)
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

                    try {
                        while (!abortFlag.get()) {
                            val chunk = pcmQueue.poll(QUEUE_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            if (chunk == null) {
                                drainEncoder(endOfStream = false)
                                continue
                            }
                            if (chunk.isEmpty()) {
                                // EOS sentinel received
                                var waitRetries = 0
                                while (!abortFlag.get()) {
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
                                break
                            }
                            queueChunk(chunk)
                        }
                    } catch (e: InterruptedException) {
                        abortFlag.set(true)
                    } catch (t: Throwable) {
                        encoderError.compareAndSet(null, t)
                        abortFlag.set(true)
                    }
                }, "OpusEnc-${outputFile.nameWithoutExtension}")

                encoderThread = consumer
                consumer.start()
            }

            var extractorDone = false
            var decoderDone = false
            var decodedSampleRate = initialSampleRate
            var decodedChannels = initialChannels

            fun handleDecoderOutput(outIndex: Int) {
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = activeDecoder.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            decodedSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            decodedChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (!pipelineStarted) {
                            ensurePipelineStarted(decodedSampleRate, decodedChannels)
                        }
                    }
                    outIndex >= 0 -> {
                        val outBuf = activeDecoder.getOutputBuffer(outIndex)
                        if (decBufferInfo.size > 0 && outBuf != null) {
                            if (!pipelineStarted) {
                                ensurePipelineStarted(decodedSampleRate, decodedChannels)
                            }
                            resampler.processInto(outBuf, decBufferInfo.offset, decBufferInfo.size) { resBuf, resLen ->
                                appendToAccumulator(resBuf, resLen)
                            }
                            reportProgress(decBufferInfo.presentationTimeUs)
                        }
                        activeDecoder.releaseOutputBuffer(outIndex, false)
                        if ((decBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true
                        }
                    }
                }
            }

            while (!decoderDone) {
                coroutineCtx.ensureActive()
                checkEncoderError()
                var didWork = false

                // Saturate all available decoder input buffers
                while (!extractorDone) {
                    val inIndex = activeDecoder.dequeueInputBuffer(0L)
                    if (inIndex < 0) break
                    didWork = true
                    val inBuf = activeDecoder.getInputBuffer(inIndex) ?: break
                    val sampleSize = extractor.readSampleData(inBuf, 0)
                    if (sampleSize < 0) {
                        activeDecoder.queueInputBuffer(
                            inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        extractorDone = true
                    } else {
                        activeDecoder.queueInputBuffer(
                            inIndex, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), 0
                        )
                        extractor.advance()
                    }
                }

                // Drain all available decoder output buffers
                while (!decoderDone) {
                    val outIndex = activeDecoder.dequeueOutputBuffer(decBufferInfo, 0L)
                    if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    didWork = true
                    handleDecoderOutput(outIndex)
                }

                if (!didWork && !decoderDone) {
                    val waitIndex = activeDecoder.dequeueOutputBuffer(decBufferInfo, IDLE_WAIT_US)
                    if (waitIndex != MediaCodec.INFO_TRY_AGAIN_LATER) {
                        handleDecoderOutput(waitIndex)
                    }
                }
            }

            // Flush resampler and remaining buffered frames, then signal EOS to encoder thread
            if (pipelineStarted) {
                resampler.flushInto { resBuf, resLen ->
                    appendToAccumulator(resBuf, resLen)
                }
                drainAccumulator(padPartialTail = true)
                enqueueChunk(EOS_SENTINEL)

                val consumer = encoderThread
                while (consumer != null && consumer.isAlive) {
                    coroutineCtx.ensureActive()
                    consumer.join(QUEUE_POLL_TIMEOUT_MS)
                }
                checkEncoderError()
            }

            reportProgress(totalDurationUs, force = true)

            if (muxerStartedRef.get() && wroteSampleRef.get()) {
                muxer?.stop()
                muxerStartedRef.set(false)
            }
            muxer?.release()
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
            abortFlag.set(true)
            outputFile.delete()
            throw e
        } catch (e: Exception) {
            abortFlag.set(true)
            outputFile.delete()
            return Result.failure(e)
        } finally {
            abortFlag.set(true)
            encoderThread?.let { consumer ->
                if (consumer.isAlive) {
                    consumer.interrupt()
                    runCatching { consumer.join(ENCODER_JOIN_TIMEOUT_MS) }
                }
            }
            val consumerExited = encoderThread?.isAlive != true
            runCatching { extractor.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            if (consumerExited) {
                runCatching { encoder?.stop() }
                runCatching { encoder?.release() }
                if (muxerStartedRef.get()) {
                    runCatching { muxer?.stop() }
                }
                runCatching { muxer?.release() }
            }
            if (rawMuxedFile.exists()) {
                rawMuxedFile.delete()
            }
            if (priorPriority != null) {
                runCatching { Process.setThreadPriority(priorPriority) }
            }
        }
    }

    private fun configureDecoder(inputMime: String, inputFormat: MediaFormat): MediaCodec {
        val decoder = MediaCodec.createDecoderByType(inputMime)
        inputFormat.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
        inputFormat.setInteger(MediaFormat.KEY_PRIORITY, 0)
        return try {
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()
            decoder
        } catch (_: Exception) {
            runCatching { decoder.release() }
            inputFormat.removeKey(MediaFormat.KEY_OPERATING_RATE)
            inputFormat.removeKey(MediaFormat.KEY_PRIORITY)
            val fallback = MediaCodec.createDecoderByType(inputMime)
            fallback.configure(inputFormat, null, null, 0)
            fallback.start()
            fallback
        }
    }

    private fun configureOpusEncoder(
        targetRate: Int,
        channels: Int,
        preset: OpusQualityPreset
    ): MediaCodec {
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val candidates = listOf(
            // 1) VBR + tuned complexity + max operating rate + high priority
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, targetRate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger(MediaFormat.KEY_COMPLEXITY, preset.complexity)
                setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
            },
            // 2) VBR + tuned complexity
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, targetRate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger(MediaFormat.KEY_COMPLEXITY, preset.complexity)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
            },
            // 3) VBR only
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, targetRate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
            },
            // 4) Basic bitrate only (OEM fallback)
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, targetRate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, ENCODER_MAX_INPUT_SIZE)
            }
        )

        var lastError: Exception? = null
        for (format in candidates) {
            try {
                enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                return enc
            } catch (e: Exception) {
                lastError = e
                runCatching { enc.reset() }
            }
        }
        runCatching { enc.release() }
        throw lastError ?: IllegalStateException("Impossibile configurare l'encoder Opus.")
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
        val EOS_SENTINEL = ByteArray(0)
        const val IDLE_WAIT_US = 500L
        const val EOS_DRAIN_WAIT_US = 3_000L
        const val MAX_EOS_DRAIN_RETRIES = 200
        const val MAX_INPUT_WAIT_RETRIES = 400
        const val QUEUE_POLL_TIMEOUT_MS = 50L
        const val ENCODER_JOIN_TIMEOUT_MS = 2_000L
        const val PCM_QUEUE_CAPACITY = 16
        const val OPUS_FRAME_SAMPLES = 960 // 20 ms at 48 kHz
        const val BATCH_FRAMES = 4 // 80 ms per IPC batch (within Opus 120 ms limit)
        const val MAX_FRAMES_PER_INPUT_BUFFER = 4
        const val ENCODER_MAX_INPUT_SIZE = 64 * 1024
        const val INITIAL_ACCUMULATOR_BYTES = 32 * 1024
        const val MIN_VALID_OPUS_BYTES = 1_024L
        const val PROGRESS_EMIT_INTERVAL_MS = 120L
    }
}
