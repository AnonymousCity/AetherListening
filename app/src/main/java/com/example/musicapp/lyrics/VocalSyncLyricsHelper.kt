package com.example.musicapp.lyrics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class LyricLineItem(
    val timeMs: Long,
    val text: String
)

object VocalSyncLyricsHelper {

    private val timeRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]""")
    private val inlineTagRegex = Regex("""<[^>]+>|\(\d{1,8},\d{1,8}(?:,\d{1,8})?\)""")

    fun parseLrcOrPlainText(rawLyrics: String, durationMs: Long): List<LyricLineItem> {
        val rows = rawLyrics.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (rows.isEmpty()) return emptyList()

        val timed = mutableListOf<LyricLineItem>()
        val untimed = mutableListOf<String>()

        for (row in rows) {
            val matches = timeRegex.findAll(row).toList()
            val cleanText = timeRegex.replace(row, "")
                .replace(inlineTagRegex, "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleanText.isEmpty()) continue

            if (matches.isNotEmpty()) {
                for (m in matches) {
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = m.groupValues[2].toLongOrNull()?.takeIf { it in 0L..59L } ?: continue
                    val frac = m.groupValues[3]
                    val ms = when (frac.length) {
                        0 -> 0L
                        1 -> (frac.toLongOrNull() ?: 0L) * 100L
                        2 -> (frac.toLongOrNull() ?: 0L) * 10L
                        else -> (frac.take(3).toLongOrNull() ?: 0L)
                    }
                    timed += LyricLineItem(
                        timeMs = min * 60_000L + sec * 1_000L + ms,
                        text = cleanText
                    )
                }
            } else {
                untimed += cleanText
            }
        }

        if (timed.isNotEmpty()) {
            return timed.sortedBy { it.timeMs }
        }
        if (untimed.isEmpty()) return emptyList()

        val safeDur = durationMs.coerceAtLeast(150_000L)
        val step = (safeDur / untimed.size).coerceIn(1_800L, 4_000L)
        return untimed.mapIndexed { i, text ->
            LyricLineItem(timeMs = i * step, text = text)
        }
    }

    fun findActiveIndex(
        lines: List<LyricLineItem>,
        positionMs: Long,
        userOffsetMs: Long = 0L,
        leadMs: Long = 200L
    ): Int {
        if (lines.isEmpty()) return 0
        val target = (positionMs + userOffsetMs + leadMs).coerceAtLeast(0L)

        var low = 0
        var high = lines.lastIndex
        while (low <= high) {
            val mid = (low + high).ushr(1)
            if (lines[mid].timeMs < target) {
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return high.coerceIn(0, lines.lastIndex)
    }

    fun startVocalSyncLoop(
        scope: CoroutineScope,
        linesProvider: () -> List<LyricLineItem>,
        positionMsProvider: () -> Long,
        isPlayingProvider: () -> Boolean,
        offsetMsProvider: () -> Long = { 0L },
        onActiveLineChanged: (Int) -> Unit
    ): Job {
        var lastIdx = -1
        return scope.launch {
            while (isActive) {
                if (isPlayingProvider()) {
                    val lines = linesProvider()
                    if (lines.isNotEmpty()) {
                        val idx = findActiveIndex(
                            lines = lines,
                            positionMs = positionMsProvider(),
                            userOffsetMs = offsetMsProvider()
                        )
                        if (idx != lastIdx) {
                            lastIdx = idx
                            onActiveLineChanged(idx)
                        }
                    }
                }
                delay(100L)
            }
        }
    }
}
