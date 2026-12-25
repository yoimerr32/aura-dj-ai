package com.auradj.ai

import com.auradj.ai.audio.MediaLibraryFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLibraryFilterTest {

    @Test
    fun blocksWhatsappVoiceNotesAndForwardedAudios() {
        // WhatsApp Voice Note (PTT .opus)
        assertFalse(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/202652/",
                dataPath = null,
                bucketName = "202652",
                displayName = "PTT-20261225-WA0042.opus",
                title = "PTT-20261225-WA0042",
                artist = "<unknown>",
                mimeType = "audio/opus",
                durationMs = 95_000L
            )
        )

        // WhatsApp Audio (.mp3 / .m4a forwarded in WhatsApp Audio folder)
        assertFalse(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio/",
                dataPath = null,
                bucketName = "WhatsApp Audio",
                displayName = "AUD-20261225-WA0019.mp3",
                title = "AUD-20261225-WA0019",
                artist = "<unknown>",
                mimeType = "audio/mpeg",
                durationMs = 190_000L
            )
        )

        // WhatsApp audio moved to Download but keeping AUD-*-WA* filename
        assertFalse(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Download/",
                dataPath = null,
                bucketName = "Download",
                displayName = "AUD-20261220-WA0007.m4a",
                title = "AUD-20261220-WA0007",
                artist = "<unknown>",
                mimeType = "audio/mp4",
                durationMs = 130_000L
            )
        )

        // Spanish voice recorder & Telegram & short clips (< 60s)
        assertFalse(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Recordings/Voice Recorder/",
                dataPath = null,
                bucketName = "Voice Recorder",
                displayName = "Grabación de voz 003.m4a",
                title = "Grabación de voz 003",
                artist = "<unknown>",
                mimeType = "audio/mp4",
                durationMs = 120_000L
            )
        )
        assertFalse(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Music/",
                dataPath = null,
                bucketName = "Music",
                displayName = "ShortClip.mp3",
                title = "Short Clip",
                artist = "DJ",
                mimeType = "audio/mpeg",
                durationMs = 35_000L
            )
        )
    }

    @Test
    fun acceptsRealSongsAndRanksMusicFoldersAboveDownloads() {
        assertTrue(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "Music/Reggaeton/",
                dataPath = null,
                bucketName = "Reggaeton",
                displayName = "Feid - Normal.mp3",
                title = "Normal",
                artist = "Feid",
                mimeType = "audio/mpeg",
                durationMs = 171_000L
            )
        )

        // SnapTube Audio / Download MP3s (common on Android in Colombia) must be accepted!
        assertTrue(
            MediaLibraryFilter.isMusicCandidate(
                relativePath = "snaptube/download/SnapTube Audio/",
                dataPath = null,
                bucketName = "SnapTube Audio",
                displayName = "Fictor - Guaracha Mix.mp3",
                title = "Fictor - Guaracha Mix",
                artist = "<unknown>",
                mimeType = "audio/mpeg",
                durationMs = 215_000L
            )
        )

        val musicRank = MediaLibraryFilter.musicRelevanceRank("Music/Salsa/", null, "Grupo Niche", "Cielo de Tambores")
        val downloadRank = MediaLibraryFilter.musicRelevanceRank("Download/", null, "<unknown>", "Download")
        assertTrue("Music/ with real artist must rank above untagged Download/ ($musicRank > $downloadRank)", musicRank > downloadRank)
    }
}
