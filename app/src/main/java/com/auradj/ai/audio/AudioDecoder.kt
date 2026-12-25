package com.auradj.ai.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.SectionType
import com.auradj.ai.model.SongSection
import com.auradj.ai.model.TrackInfo
import com.auradj.ai.model.TrackSource
import com.auradj.ai.model.WaveformColumn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.min

/**
 * Decodes local Android audio files (MP3, WAV, M4A, AAC, FLAC, OGG) into stereo 44.1kHz PCM
 * and runs full TrackAnalyzer musical structure + vocal + BPM/Camelot analysis.
 */
object AudioDecoder {

    private const val TARGET_SAMPLE_RATE = 44100
    // Cap decoded PCM at 6 minutes (~63MB stereo ShortArray) so 3 simultaneous decks stay memory-safe
    private const val MAX_DECODE_FRAMES = TARGET_SAMPLE_RATE * 60 * 6

    suspend fun readTrackMetadata(context: Context, uri: Uri): TrackInfo = withContext(Dispatchers.IO) {
        var title = queryDisplayName(context, uri)?.substringBeforeLast('.') ?: "Track Local"
        var artist = "Biblioteca Local"
        var durationMs = 180_000L

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0 }?.let { durationMs = it }
        } catch (_: Throwable) {
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }

        TrackInfo(
            id = "local_${UUID.nameUUIDFromBytes(uri.toString().toByteArray())}",
            title = title,
            artist = artist,
            genre = "Local Audio",
            bpm = 124.0f,
            camelotKey = "8A",
            musicalKey = "Analizar",
            durationMs = durationMs,
            firstBeatMs = 0L,
            mixInMs = 0L,
            dropMs = durationMs / 4,
            breakdownMs = durationMs / 2,
            grooveLoopMs = durationMs / 3,
            mixOutMs = (durationMs * 3) / 4,
            energy = 0.7f,
            vocalScore = 0.6f,
            sections = listOf(
                SongSection(SectionType.INTRO, 0L, durationMs / 5, 0.45f, 0.2f, 0.5f),
                SongSection(SectionType.DROP, durationMs / 5, durationMs / 2, 0.85f, 0.6f, 0.9f),
                SongSection(SectionType.BREAKDOWN, durationMs / 2, (durationMs * 2) / 3, 0.45f, 0.7f, 0.35f),
                SongSection(SectionType.OUTRO, (durationMs * 2) / 3, durationMs, 0.6f, 0.3f, 0.6f)
            ),
            waveform = List(120) { idx ->
                val v = 0.25f + 0.45f * kotlin.math.abs(kotlin.math.sin(idx * 0.23f))
                WaveformColumn(v, v * 0.8f, v * 0.6f, v, 0.4f)
            },
            hotCues = emptyList(),
            source = TrackSource.LocalUri(uri.toString()),
            isDemo = false
        )
    }

    suspend fun decodeAndAnalyze(context: Context, baseInfo: TrackInfo): PcmAudioTrack = withContext(Dispatchers.IO) {
        val uriStr = (baseInfo.source as? TrackSource.LocalUri)?.uriString
            ?: error("Expected LocalUri track source")
        val uri = Uri.parse(uriStr)

        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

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
        var srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmOut = ByteArrayOutputStream(1024 * 1024)
        val bufferInfo = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false
        val maxSrcBytes = (MAX_DECODE_FRAMES.toLong() * srcSampleRate / TARGET_SAMPLE_RATE) * srcChannels * 2L

        try {
            while (!sawOutputEos && pcmOut.size() < maxSrcBytes) {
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
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        if (newFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Throwable) {}
            try { codec.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }

        val rawBytes = pcmOut.toByteArray()
        val shortBuf = java.nio.ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val srcShorts = ShortArray(shortBuf.remaining())
        shortBuf.get(srcShorts)

        val stereo44k = convertToStereo44100(srcShorts, srcSampleRate, srcChannels)
        val analysis = TrackAnalyzer.analyze(stereo44k, TARGET_SAMPLE_RATE)
        val durationMs = ((stereo44k.size / 2) * 1000L) / TARGET_SAMPLE_RATE

        val analyzedInfo = baseInfo.copy(
            bpm = analysis.bpm,
            camelotKey = analysis.camelotKey,
            musicalKey = analysis.musicalKey,
            durationMs = durationMs,
            firstBeatMs = analysis.firstBeatMs,
            mixInMs = analysis.mixInMs,
            dropMs = analysis.dropMs,
            breakdownMs = analysis.breakdownMs,
            grooveLoopMs = analysis.grooveLoopMs,
            mixOutMs = analysis.mixOutMs,
            energy = analysis.energy,
            vocalScore = analysis.vocalScore,
            sections = analysis.sections,
            waveform = analysis.waveform,
            hotCues = analysis.hotCues
        )

        PcmAudioTrack(analyzedInfo, stereo44k, TARGET_SAMPLE_RATE)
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

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
