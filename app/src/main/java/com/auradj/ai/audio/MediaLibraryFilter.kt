package com.auradj.ai.audio

import java.util.Locale

/**
 * Filters out messaging voice notes (WhatsApp, Telegram, Messenger), call/voice recordings,
 * ringtones, alarms, notifications, and short clips during automatic Android MediaStore scanning,
 * while prioritizing real music folders (Music/, Download/, SnapTube Audio/, tagged albums).
 *
 * Manual file import ("Importar MP3/WAV") remains unrestricted so the user can load any file.
 */
object MediaLibraryFilter {

    /** Minimum track duration for automatic device scan (60 seconds). */
    const val MIN_AUTO_SCAN_DURATION_MS: Long = 60_000L

    /** Maximum number of real songs collected in an automatic device scan. */
    const val MAX_AUTO_SCAN_TRACKS: Int = 300

    private val blockedPathTokens = listOf(
        "whatsapp",
        "com.whatsapp",
        "whatsapp audio",
        "whatsapp voice",
        "whatsapp business",
        "telegram",
        "org.telegram",
        "messenger",
        "facebook",
        "instagram",
        "snapchat",
        "discord",
        "viber",
        "signal",
        "voice notes",
        "voicenotes",
        "voice_notes",
        "voice recorder",
        "voicerecorder",
        "sound_recorder",
        "soundrecorder",
        "recordings",
        "callrecordings",
        "call_rec",
        "callrecord",
        "miui/sound_recorder",
        "samsung/voice",
        "ringtones",
        "notifications",
        "alarms",
        "podcasts",
        "audiobooks",
        "screenrecord",
        ".thumbnails",
        "/cache/"
    )

    private val blockedNamePatterns = listOf(
        Regex("^ptt[-_]?\\d{6,8}[-_]?wa\\d+.*", RegexOption.IGNORE_CASE),
        Regex("^aud[-_]?\\d{6,8}[-_]?wa\\d+.*", RegexOption.IGNORE_CASE),
        Regex(".*[-_]wa\\d{3,}.*", RegexOption.IGNORE_CASE),
        Regex("^grabaci[oó]n.*", RegexOption.IGNORE_CASE),
        Regex("^(voice|nota|audio)[ _-]?(note|voz|msg|message)?[ _-]?\\d+.*", RegexOption.IGNORE_CASE),
        Regex("^call[ _-]?rec.*", RegexOption.IGNORE_CASE),
        Regex("^record(ing)?[ _-]?\\d+.*", RegexOption.IGNORE_CASE)
    )

    private val blockedVoiceExtensions = setOf("amr", "3gp", "3gpp", "awb", "qcp")

    private val blockedVoiceMimeTypes = setOf(
        "audio/amr",
        "audio/amr-wb",
        "audio/3gpp",
        "audio/3gpp2"
    )

    /**
     * Returns true ONLY if the MediaStore audio entry looks like a real music track rather than
     * a WhatsApp/Telegram audio, voice note, call recording, alarm, notification, or short clip.
     */
    fun isMusicCandidate(
        relativePath: String?,
        dataPath: String?,
        bucketName: String?,
        displayName: String?,
        title: String?,
        artist: String?,
        mimeType: String?,
        durationMs: Long,
        isRingtone: Boolean = false,
        isNotification: Boolean = false,
        isAlarm: Boolean = false,
        isPodcast: Boolean = false
    ): Boolean {
        if (isRingtone || isNotification || isAlarm || isPodcast) return false
        if (durationMs < MIN_AUTO_SCAN_DURATION_MS) return false

        val normalizedPath = buildString {
            if (!relativePath.isNullOrBlank()) append(relativePath).append('/')
            if (!dataPath.isNullOrBlank()) append(dataPath).append('/')
            if (!bucketName.isNullOrBlank()) append(bucketName)
        }.lowercase(Locale.ROOT).replace('\\', '/')

        for (token in blockedPathTokens) {
            if (normalizedPath.contains(token)) return false
        }

        val cleanDisplayName = displayName?.trim().orEmpty()
        val cleanTitle = title?.trim().orEmpty()
        val ext = cleanDisplayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()

        if (ext in blockedVoiceExtensions || mime in blockedVoiceMimeTypes) return false

        for (regex in blockedNamePatterns) {
            if (cleanDisplayName.isNotEmpty() && regex.matches(cleanDisplayName)) return false
            if (cleanTitle.isNotEmpty() && regex.matches(cleanTitle)) return false
        }

        // .opus files outside explicit music folders and without real artist metadata are typically voice notes
        val hasRealArtist = !artist.isNullOrBlank() &&
            !artist.equals("<unknown>", ignoreCase = true) &&
            !artist.equals("unknown", ignoreCase = true)
        val isInMusicFolder = normalizedPath.contains("music/") || normalizedPath.startsWith("music")
        if ((ext == "opus" || mime == "audio/opus") && !hasRealArtist && !isInMusicFolder) {
            return false
        }

        return true
    }

    /**
     * Ranks real music tracks so dedicated Music/ folders and properly tagged songs appear
     * at the top of the library ahead of untagged downloads.
     */
    fun musicRelevanceRank(
        relativePath: String?,
        dataPath: String?,
        artist: String?,
        album: String?
    ): Int {
        val path = ((relativePath ?: "") + "/" + (dataPath ?: "")).lowercase(Locale.ROOT).replace('\\', '/')
        var rank = 0

        if (path.contains("/music/") || path.startsWith("music/")) rank += 40
        else if (path.contains("snaptube") || path.contains("spotify") || path.contains("deezer") || path.contains("mp3")) rank += 25
        else if (path.contains("download")) rank += 15

        val hasRealArtist = !artist.isNullOrBlank() &&
            !artist.equals("<unknown>", ignoreCase = true) &&
            !artist.equals("unknown", ignoreCase = true)
        if (hasRealArtist) rank += 20

        val hasRealAlbum = !album.isNullOrBlank() &&
            !album.equals("<unknown>", ignoreCase = true) &&
            !album.equals("download", ignoreCase = true)
        if (hasRealAlbum) rank += 10

        return rank
    }
}
