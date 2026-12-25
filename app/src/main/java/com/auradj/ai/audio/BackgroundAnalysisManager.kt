package com.auradj.ai.audio

import com.auradj.ai.model.AnalysisProgressState
import com.auradj.ai.model.AnalysisState
import com.auradj.ai.model.MusicalAnalysis
import com.auradj.ai.model.TrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * Priority tiers for background musical analysis (Phase 1.2):
 * 1. Currently active / selected track
 * 2. User-requested next track
 * 3. Top 4 candidates in queue
 * 4. Potential auxiliary Deck C candidate
 * 5. Rest of library
 */
enum class AnalysisPriority(val weight: Int) {
    CURRENT_ACTIVE(100),
    USER_REQUESTED_NEXT(85),
    QUEUE_TOP_FOUR(70),
    AUX_CANDIDATE(55),
    LIBRARY_BACKGROUND(20)
}

data class AnalysisOutcome(
    val trackId: String,
    val analysis: MusicalAnalysis,
    val durationMs: Long,
    val queueGeneration: Long
)

/**
 * Concurrency-limited, deduplicated, generation-aware background musical analysis scheduler.
 *
 * - Never decodes the entire library concurrently.
 * - Keeps lightweight [MusicalAnalysis] results separate from heavy PCM buffers.
 * - Supports dynamic re-prioritization and stale-result rejection via monotonic queue generations.
 * - Propagates [CancellationException] faithfully (never swallowed).
 */
class BackgroundAnalysisManager(
    private val scope: CoroutineScope,
    private val analyzerFn: suspend (TrackInfo) -> Pair<MusicalAnalysis, Long>,
    private val onStateUpdate: (trackId: String, state: AnalysisState, analysis: MusicalAnalysis?, durationMs: Long?, error: String?) -> Unit,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val maxConcurrency: Int = 1
) {
    private data class QueuedItem(
        val track: TrackInfo,
        val priority: AnalysisPriority,
        val generation: Long,
        val seq: Long
    ) : Comparable<QueuedItem> {
        override fun compareTo(other: QueuedItem): Int {
            val byPrio = other.priority.weight.compareTo(this.priority.weight)
            if (byPrio != 0) return byPrio
            return this.seq.compareTo(other.seq)
        }
    }

    private val mutex = Mutex()
    private val queue = PriorityQueue<QueuedItem>()
    private val pendingById = HashMap<String, QueuedItem>()
    private val inFlightIds = HashSet<String>()
    private val inFlightGenerations = HashMap<String, Long>()
    private val analysisCache = HashMap<String, MusicalAnalysis>()
    private val seqCounter = AtomicLong(0L)
    private val generationCounter = AtomicLong(1L)

    private var workerJobs = mutableListOf<Job>()
    private var completedInBatch = 0
    private var totalInBatch = 0

    private val _progress = MutableStateFlow(AnalysisProgressState())
    val progress: StateFlow<AnalysisProgressState> = _progress.asStateFlow()

    fun currentGeneration(): Long = generationCounter.get()

    /**
     * Increments the queue generation (e.g. when queue order or library changes).
     * Low-priority stale background work from older generations can be discarded cleanly.
     */
    fun bumpGeneration(): Long = generationCounter.incrementAndGet()

    suspend fun getCachedAnalysis(trackId: String): MusicalAnalysis? = mutex.withLock {
        analysisCache[trackId]
    }

    suspend fun putCachedAnalysis(trackId: String, analysis: MusicalAnalysis) = mutex.withLock {
        analysisCache[trackId] = analysis
    }

    /**
     * Enqueues or dynamically re-prioritizes a list of (TrackInfo, AnalysisPriority) items.
     * Deduplicates against already-queued, in-flight, and already-READY tracks.
     */
    fun schedule(items: List<Pair<TrackInfo, AnalysisPriority>>, generation: Long = currentGeneration()) {
        if (items.isEmpty()) return
        scope.launch(dispatcher) {
            var addedOrUpdated = false
            mutex.withLock {
                for ((track, priority) in items) {
                    if (track.isAnalysisReady) {
                        track.analysis?.let { analysisCache[track.id] = it }
                        continue
                    }
                    val cached = analysisCache[track.id]
                    if (cached != null) {
                        onStateUpdate(track.id, AnalysisState.READY, cached, track.durationMs, null)
                        continue
                    }
                    if (track.id in inFlightIds) {
                        // Update generation tag so result remains valid for latest queue state
                        inFlightGenerations[track.id] = maxOf(inFlightGenerations[track.id] ?: 0L, generation)
                        continue
                    }
                    val existing = pendingById[track.id]
                    if (existing != null) {
                        if (priority.weight > existing.priority.weight || generation > existing.generation) {
                            queue.remove(existing)
                            val upgraded = QueuedItem(track, priority, generation, seqCounter.getAndIncrement())
                            pendingById[track.id] = upgraded
                            queue.add(upgraded)
                            addedOrUpdated = true
                        }
                    } else {
                        val entry = QueuedItem(track, priority, generation, seqCounter.getAndIncrement())
                        pendingById[track.id] = entry
                        queue.add(entry)
                        totalInBatch++
                        addedOrUpdated = true
                    }
                }
                if (addedOrUpdated) {
                    ensureWorkersLocked()
                    publishProgressLocked(currentTitle = pendingById.values.maxByOrNull { it.priority.weight }?.track?.title ?: "")
                }
            }
        }
    }

    /**
     * Cancels queued pending items from older generations (used when queue changes drastically).
     */
    fun pruneOlderThan(minGeneration: Long) {
        scope.launch(dispatcher) {
            mutex.withLock {
                val iter = queue.iterator()
                while (iter.hasNext()) {
                    val item = iter.next()
                    if (item.generation < minGeneration && item.priority.weight < AnalysisPriority.CURRENT_ACTIVE.weight) {
                        iter.remove()
                        pendingById.remove(item.track.id)
                    }
                }
                publishProgressLocked()
            }
        }
    }

    fun stopAll() {
        workerJobs.forEach { it.cancel() }
        workerJobs.clear()
        _progress.value = AnalysisProgressState()
    }

    private fun ensureWorkersLocked() {
        workerJobs.removeAll { !it.isActive }
        val needed = maxConcurrency.coerceAtLeast(1) - workerJobs.size
        repeat(needed.coerceAtLeast(0)) {
            val job = scope.launch(dispatcher) { runWorkerLoop() }
            workerJobs.add(job)
        }
    }

    private suspend fun runWorkerLoop() {
        while (scope.isActive) {
            val nextItem: QueuedItem? = mutex.withLock {
                val polled = queue.poll()
                if (polled != null) {
                    pendingById.remove(polled.track.id)
                    inFlightIds.add(polled.track.id)
                    inFlightGenerations[polled.track.id] = polled.generation
                    publishProgressLocked(currentTitle = polled.track.title)
                } else if (inFlightIds.isEmpty()) {
                    completedInBatch = 0
                    totalInBatch = 0
                    _progress.value = AnalysisProgressState()
                }
                polled
            }

            if (nextItem == null) break

            onStateUpdate(nextItem.track.id, AnalysisState.ANALYZING, null, null, null)

            try {
                val (analysis, decodedDurMs) = analyzerFn(nextItem.track)
                val shouldApply = mutex.withLock {
                    inFlightIds.remove(nextItem.track.id)
                    val latestGenForTrack = inFlightGenerations.remove(nextItem.track.id) ?: nextItem.generation
                    val currentGen = generationCounter.get()
                    // Discard obsolete low-priority analysis if queue generation moved past it
                    val isStaleBackground = nextItem.priority == AnalysisPriority.LIBRARY_BACKGROUND &&
                        latestGenForTrack < currentGen
                    if (!isStaleBackground) {
                        analysisCache[nextItem.track.id] = analysis
                    }
                    completedInBatch++
                    publishProgressLocked()
                    !isStaleBackground
                }
                if (shouldApply) {
                    onStateUpdate(
                        nextItem.track.id,
                        AnalysisState.READY,
                        analysis,
                        decodedDurMs.takeIf { it > 0L } ?: nextItem.track.durationMs,
                        null
                    )
                }
            } catch (e: CancellationException) {
                mutex.withLock {
                    inFlightIds.remove(nextItem.track.id)
                    inFlightGenerations.remove(nextItem.track.id)
                    publishProgressLocked()
                }
                throw e
            } catch (e: Throwable) {
                mutex.withLock {
                    inFlightIds.remove(nextItem.track.id)
                    inFlightGenerations.remove(nextItem.track.id)
                    completedInBatch++
                    publishProgressLocked()
                }
                onStateUpdate(
                    nextItem.track.id,
                    AnalysisState.FAILED,
                    null,
                    null,
                    e.message ?: "Error al analizar pista"
                )
            }
        }
    }

    private fun publishProgressLocked(currentTitle: String = _progress.value.currentTrackTitle) {
        val activeCount = inFlightIds.size + pendingById.size
        _progress.value = if (activeCount > 0) {
            AnalysisProgressState(
                isActive = true,
                analyzingCount = activeCount,
                completedCount = completedInBatch,
                totalCount = maxOf(totalInBatch, completedInBatch + activeCount),
                currentTrackTitle = currentTitle
            )
        } else {
            AnalysisProgressState()
        }
    }
}
