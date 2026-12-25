package com.auradj.ai.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.min

/**
 * Decodes local Android audio files (MP3, WAV, M4A, AAC, FLAC, OGG) into stereo 44.1 kHz PCM.
 *
 * Phase 1.1 & 1.10 design notes:
 * - [readTrackMetadata] returns strictly raw file metadata with [AnalysisState.PENDING] and
 *   `analysis = null` (never injects fictional BPM, key, vocal score, or cue points).
 * - Uses chunked ShortArray accumulation with a single reusable scratch ByteArray to eliminate
 *   per-frame allocations and ByteArrayOutputStream doubling copies.
 * - KNOWN LIMITATION (deferred to Phase 2 streaming decoder): decoded PCM is capped at 6 minutes
 *   ([MAX_DECODE_FRAMES] = 15,876,000 stereo frames ≈ 63.5 MB) to remain memory-safe on JVM heap.
 */
object AudioDecoder {

    const val TARGET_SAMPLE_RATE = 44100
    const val MAX_DECODE_MINUTES = 6
    const val MAX_DECODE_FRAMES = TARGET_SAMPLE_RATE * 60 * MAX_DECODE_MINUTES

    suspend fun readTrackMetadata(context: Context, uri: Uri): TrackInfo = withContext(Dispatchers.IO) {
        val (displayName, sizeBytes) = queryDisplayNameAndSize(context, uri)
        var title = displayName?.substringBeforeLast('.') ?: "Track Local"
        var artist = "Biblioteca Local"
        var genre = ""
        var durationMs = 0L

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
                ?.takeIf { it.isNotBlank() }?.let { genre = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0 }?.let { durationMs = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }

        val uriStr = uri.toString()
        val stableKey = com.auradj.ai.data.FolderLibraryDeduplicator.computeStableFileKey(
            displayName = displayName ?: title,
            fileSizeBytes = sizeBytes,
            lastModifiedMs = 0L,
            fallbackUri = uriStr
        )

        TrackInfo(
            id = "local_${UUID.nameUUIDFromBytes(uriStr.toByteArray())}",
            title = title,
            artist = artist,
            genre = genre,
            durationMs = durationMs,
            source = TrackSource.LocalUri(uriStr),
            isDemo = false,
            analysisState = AnalysisState.PENDING,
            analysis = null,
            analysisError = null,
            folderId = null,
            fileSizeBytes = sizeBytes,
            lastModifiedMs = 0L,
            stableKey = stableKey,
            isIndividualImport = true
        )
    }

    /**
     * Decodes a local URI to 44.1 kHz stereo ShortArray without duplicating full ByteArray buffers.
     * Supports cooperative coroutine cancellation between decoder frames.
     */
    suspend fun decodeToStereo44100(context: Context, uriString: String): ShortArray = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
        } catch (e: CancellationException) {
            extractor.release()
            throw e
        } catch (e: Throwable) {
            extractor.release()
            throw IllegalStateException("URI inaccesible o archivo no soportado: ${e.message}", e)
        }

        var audioTrackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                format = f
                break
            }
        }

        if (audioTrackIndex < 0 || format == null) {
            extractor.release()
            error("No se encontró pista de audio válida en el archivo")
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
        var srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val bufferInfo = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false
        var maxSrcShorts = ((MAX_DECODE_FRAMES.toLong() * srcSampleRate) / TARGET_SAMPLE_RATE) * srcChannels

        // Chunked ShortArray accumulation avoids ByteArrayOutputStream doubling & extra full byte[] copy
        val chunks = ArrayList<ShortArray>(256)
        var totalSrcShorts = 0L
        var scratchBytes = ByteArray(16384)
        var loopCount = 0

        try {
            while (!sawOutputEos && totalSrcShorts < maxSrcShorts) {
                if ((loopCount++ and 31) == 0) {
                    coroutineContext.ensureActive()
                }
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size >= 2) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val byteCount = bufferInfo.size and -2
                            if (scratchBytes.size < byteCount) {
                                scratchBytes = ByteArray(byteCount)
                            }
                            outBuf.get(scratchBytes, 0, byteCount)
                            val shortCount = byteCount / 2
                            val chunkShorts = ShortArray(shortCount)
                            java.nio.ByteBuffer.wrap(scratchBytes, 0, byteCount)
                                .order(ByteOrder.LITTLE_ENDIAN)
                                .asShortBuffer()
                                .get(chunkShorts)
                            chunks.add(chunkShorts)
                            totalSrcShorts += shortCount
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                        }
                        if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        maxSrcShorts = ((MAX_DECODE_FRAMES.toLong() * srcSampleRate) / TARGET_SAMPLE_RATE) * srcChannels
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Throwable) {}
            try { codec.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }

        coroutineContext.ensureActive()
        if (totalSrcShorts <= 0L) {
            error("El archivo no contiene muestras de audio decodificables")
        }

        val cappedSrcShorts = min(totalSrcShorts, maxSrcShorts).toInt()
        val srcShorts = ShortArray(cappedSrcShorts)
        var offset = 0
        for (chunk in chunks) {
            val toCopy = min(chunk.size, cappedSrcShorts - offset)
            if (toCopy <= 0) break
            System.arraycopy(chunk, 0, srcShorts, offset, toCopy)
            offset += toCopy
        }
        chunks.clear()

        convertToStereo44100(srcShorts, srcSampleRate, srcChannels)
    }

    /**
     * Decodes AND analyzes a local track, returning both PCM buffer and READY [TrackInfo].
     * If [existingAnalysis] is already provided and valid, skips redundant DSP analysis.
     */
    suspend fun decodeAndAnalyze(
        context: Context,
        baseInfo: TrackInfo,
        existingAnalysis: MusicalAnalysis? = null
    ): PcmAudioTrack = withContext(Dispatchers.IO) {
        val uriStr = (baseInfo.source as? TrackSource.LocalUri)?.uriString
            ?: error("Expected LocalUri track source")

        val stereo44k = decodeToStereo44100(context, uriStr)
        coroutineContext.ensureActive()

        val analysis = existingAnalysis ?: TrackAnalyzer.analyze(stereo44k, TARGET_SAMPLE_RATE)
        val durationMs = ((stereo44k.size / 2) * 1000L) / TARGET_SAMPLE_RATE

        val analyzedInfo = baseInfo.copy(
            durationMs = durationMs,
            analysisState = AnalysisState.READY,
            analysis = analysis,
            analysisError = null
        )

        PcmAudioTrack(analyzedInfo, stereo44k, TARGET_SAMPLE_RATE)
    }

    /**
     * Decodes a local track strictly for musical analysis and immediately discards the PCM buffer
     * once [MusicalAnalysis] is extracted (keeps memory footprint low during library pre-analysis).
     */
    suspend fun analyzeOnly(context: Context, baseInfo: TrackInfo): Pair<MusicalAnalysis, Long> = withContext(Dispatchers.IO) {
        val uriStr = (baseInfo.source as? TrackSource.LocalUri)?.uriString
            ?: error("Expected LocalUri track source")
        val stereo44k = decodeToStereo44100(context, uriStr)
        coroutineContext.ensureActive()
        val analysis = TrackAnalyzer.analyze(stereo44k, TARGET_SAMPLE_RATE)
        val durationMs = ((stereo44k.size / 2) * 1000L) / TARGET_SAMPLE_RATE
        analysis to durationMs
    }

    private fun convertToStereo44100(src: ShortArray, srcRate: Int, srcChannels: Int): ShortArray {
        val ch = srcChannels.coerceAtLeast(1)
        val srcFrames = src.size / ch
        if (srcFrames <= 0) return ShortArray(0)

        if (srcRate == TARGET_SAMPLE_RATE && ch == 2) {
            return if (srcFrames > MAX_DECODE_FRAMES) src.copyOf(MAX_DECODE_FRAMES * 2) else src
        }

        val dstFrames = min(MAX_DECODE_FRAMES, ((srcFrames.toLong() * TARGET_SAMPLE_RATE) / srcRate).toInt())
        val dst = ShortArray(dstFrames * 2)
        val ratio = srcRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()

        for (i in 0 until dstFrames) {
            val pos = i * ratio
            val f0 = pos.toInt().coerceAtMost(srcFrames - 1)
            val f1 = min(f0 + 1, srcFrames - 1)
            val frac = (pos - f0).toFloat()

            val l0 = src[f0 * ch].toFloat()
            val r0 = if (ch >= 2) src[f0 * ch + 1].toFloat() else l0
            val l1 = src[f1 * ch].toFloat()
            val r1 = if (ch >= 2) src[f1 * ch + 1].toFloat() else l1

            dst[i * 2] = (l0 + (l1 - l0) * frac).toInt().coerceIn(-32768, 32767).toShort()
            dst[i * 2 + 1] = (r0 + (r1 - r0) * frac).toInt().coerceIn(-32768, 32767).toShort()
        }
        return dst
    }

    private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String?, Long> {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    val size = if (!cursor.isNull(1)) cursor.getLong(1) else 0L
                    name to size
                } else null to 0L
            } ?: (null to 0L)
        } catch (_: Throwable) {
            null to 0L
        }
    }
}
