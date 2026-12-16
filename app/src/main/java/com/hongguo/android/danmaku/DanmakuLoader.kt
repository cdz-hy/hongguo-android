// SPDX-License-Identifier: GPL-3.0-only
// Ported from hongguoTV (HGPlayer) core/src/main/kotlin/com/hongguotv/core/DanmakuLoader.kt.
package com.hongguo.android.danmaku

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Buffers official comments for one episode ahead of the playback position. Call [loadUpTo]
 * from a background thread as playback advances (it is cheap and re-entrant); read visible
 * comments with [between] from the UI thread. Failures back off silently — comments are a
 * decoration and must never interrupt playback.
 */
internal class DanmakuLoader(
    private val repository: DanmakuRepository,
    private val seriesId: String,
    private val vid: String,
    @Volatile var durationMs: Long,
    private val leadMs: Long = 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Reports failed windows; the host logs them, tests stay silent. */
    private val onFailure: (Throwable) -> Unit = {},
) {
    private val comments = ArrayList<Danmaku>()
    private val seen = HashSet<String>()
    private val fetchedRanges = ArrayList<LongRange>()
    private val loading = AtomicBoolean(false)
    private var gaveUp = false
    private var failures = 0
    private var retryAfter = 0L

    private fun nextUnfetchedStartLocked(positionMs: Long): Long? {
        if (gaveUp || clock() < retryAfter) return null
        val targetEnd = positionMs.coerceAtLeast(0L) + leadMs
        var cursor = (positionMs.coerceAtLeast(0L) / DanmakuRepository.WINDOW_MS) * DanmakuRepository.WINDOW_MS
        while (cursor < durationMs && cursor <= targetEnd) {
            val covering = fetchedRanges.firstOrNull { cursor in it }
            if (covering == null) return cursor
            cursor = covering.last + 1L
        }
        return null
    }

    /** Fetch windows until buffered past [positionMs] + lead. No-op while another load runs. */
    fun loadUpTo(positionMs: Long) {
        if (durationMs <= 0 || !loading.compareAndSet(false, true)) return
        try {
            while (true) {
                val start = synchronized(this) { nextUnfetchedStartLocked(positionMs) } ?: return
                val window = try {
                    repository.window(seriesId, vid, durationMs, start)
                } catch (failed: Exception) {
                    synchronized(this) {
                        failures++
                        // Back off instead of retrying in a tight loop: the first request can trip
                        // risk control and a retry a second later usually goes through. Ten consecutive
                        // failures mean something is really wrong, so stop instead of hammering the API.
                        retryAfter = clock() + backoffMs(failures)
                        if (failures >= MAX_FAILURES) gaveUp = true
                    }
                    onFailure(failed)
                    return
                }
                synchronized(this) {
                    failures = 0
                    var needsSort = false
                    for (comment in window.comments) {
                        val key = if (comment.id.isNotEmpty()) "id:${comment.id}" else "anonymous:${comment.offsetMs}:${comment.text}"
                        if (seen.add(key)) {
                            if (comments.isNotEmpty() && comment.offsetMs < comments.last().offsetMs) {
                                needsSort = true
                            }
                            comments.add(comment)
                        }
                    }
                    // Windows normally arrive in order; backward seeks can interleave offsets.
                    if (needsSort) {
                        comments.sortBy { it.offsetMs }
                    }
                    val nextStart = if (window.nextStartMs > start) window.nextStartMs else start + DanmakuRepository.WINDOW_MS
                    fetchedRanges.add(start until nextStart)
                }
            }
        } finally {
            loading.set(false)
        }
    }

    /** Comments anchored in [fromMs, [toMs]); the list is sorted by offset. UI-thread safe. */
    fun between(fromMs: Long, toMs: Long): List<Danmaku> = synchronized(this) {
        if (fromMs >= toMs || comments.isEmpty()) return@synchronized emptyList()
        comments.filter { it.offsetMs >= fromMs && it.offsetMs < toMs }
    }

    /** Total distinct comments buffered so far; mainly for diagnostics and tests. */
    val buffered: Int get() = synchronized(this) { comments.size }

    companion object {
        /** Ten consecutive failures before the loader gives up on this episode. */
        private const val MAX_FAILURES = 10
        /** 1 s, 4 s, then 15 s for every further consecutive failure. */
        internal fun backoffMs(failures: Int): Long = when {
            failures <= 1 -> 1_000L
            failures == 2 -> 4_000L
            else -> 15_000L
        }
    }
}
