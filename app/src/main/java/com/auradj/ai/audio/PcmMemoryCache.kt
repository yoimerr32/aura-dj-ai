package com.auradj.ai.audio

import com.auradj.ai.model.PcmAudioTrack
import com.auradj.ai.model.TrackInfo

/**
 * Byte-budgeted LRU cache for decoded [PcmAudioTrack] buffers.
 *
 * Replaces arbitrary fixed track-count caching (v3 held 7 full songs regardless of size)
 * with explicit memory budgeting, active-deck pinning, and deduplicated single-buffer references.
 */
class PcmMemoryCache(
    val maxBytes: Long = DEFAULT_MAX_BYTES
) {
    companion object {
        /** 128 MB default PCM budget (holds ~2–3 full 4-min songs + active preloads cleanly). */
        const val DEFAULT_MAX_BYTES: Long = 128L * 1024L * 1024L
    }

    private val entries = LinkedHashMap<String, PcmAudioTrack>(8, 0.75f, true)
    private val pinnedIds = HashSet<String>()
    private var currentBytes: Long = 0L
    private var totalEvictions: Int = 0

    @Synchronized
    fun get(trackId: String): PcmAudioTrack? = entries[trackId]

    @Synchronized
    fun contains(trackId: String): Boolean = entries.containsKey(trackId)

    @Synchronized
    fun put(track: PcmAudioTrack, protectedIds: Set<String> = emptySet()) {
        val existing = entries.remove(track.info.id)
        if (existing != null) {
            currentBytes -= existing.sizeBytes
        }
        entries[track.info.id] = track
        currentBytes += track.sizeBytes
        evictIfNeeded(protectedIds + track.info.id)
    }

    /** Updates metadata of a cached PCM buffer in-place without duplicating the ShortArray. */
    @Synchronized
    fun updateInfo(updatedInfo: TrackInfo) {
        val existing = entries[updatedInfo.id] ?: return
        entries[updatedInfo.id] = PcmAudioTrack(updatedInfo, existing.pcmStereo, existing.sampleRate)
    }

    @Synchronized
    fun setPinnedIds(ids: Set<String>) {
        pinnedIds.clear()
        pinnedIds.addAll(ids)
        evictIfNeeded(emptySet())
    }

    @Synchronized
    fun remove(trackId: String) {
        val removed = entries.remove(trackId)
        if (removed != null) {
            currentBytes -= removed.sizeBytes
        }
    }

    @Synchronized
    fun clearUnpinned() {
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (e.key !in pinnedIds) {
                currentBytes -= e.value.sizeBytes
                iter.remove()
                totalEvictions++
            }
        }
    }

    @Synchronized
    fun usedBytes(): Long = currentBytes

    @Synchronized
    fun entryCount(): Int = entries.size

    @Synchronized
    fun evictionCount(): Int = totalEvictions

    private fun evictIfNeeded(extraProtected: Set<String>) {
        if (currentBytes <= maxBytes) return
        val iter = entries.entries.iterator()
        while (iter.hasNext() && currentBytes > maxBytes) {
            val e = iter.next()
            if (e.key !in pinnedIds && e.key !in extraProtected) {
                currentBytes -= e.value.sizeBytes
                iter.remove()
                totalEvictions++
            }
        }
    }
}
