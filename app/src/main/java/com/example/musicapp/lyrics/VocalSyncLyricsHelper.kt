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

    fun parseLrcOrPlainText(rawLyrics: String, durationMs: Long): List<LyricLineItem> {
        val cleanLines = rawLyrics.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (cleanLines.isEmpty()) return emptyList()

        val timeRegex = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
        val parsed = mutableListOf<LyricLineItem>()

        for (line in cleanLines) {
            val matches = timeRegex.findAll(line).toList()
            val textOnly = timeRegex.replace(line, "").trim()
            if (textOnly.isEmpty()) continue

            if (matches.isNotEmpty()) {
                for (m in matches) {
                    val min = m.groupValues[1].toLongOrNull() ?: 0L
                    val sec = m.groupValues[2].toLongOrNull() ?: 0L
                    val fracRaw = m.groupValues[3]
                    val msPart = when (fracRaw.length) {
                        0 -> 0L
                        1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                        else -> (fracRaw.take(3).toLongOrNull() ?: 0L)
                    }
                    val totalMs = (min * 60_000L) + (sec * 1_000L) + msPart
                    parsed.add(LyricLineItem(timeMs = totalMs, text = textOnly))
                }
            } else {
                parsed.add(LyricLineItem(timeMs = -1L, text = textOnly))
            }
        }

        if (parsed.isEmpty()) return emptyList()

        val hasRealTimestamps = parsed.any { it.timeMs >= 0L }
        if (hasRealTimestamps) {
            return parsed.filter { it.timeMs >= 0L }.sortedBy { it.timeMs }
        }

        // Jika teks lirik tidak memiliki timestamp LRC, distribusikan waktu secara alami mengikuti durasi lagu
        val safeTotalMs = durationMs.coerceAtLeast(150_000L)
        val estimatedStepMs = (safeTotalMs / parsed.size).coerceIn(1_700L, 4_000L)
        return parsed.mapIndexed { idx, item ->
            item.copy(timeMs = idx * estimatedStepMs)
        }
    }

    fun findActiveIndex(
        lines: List<LyricLineItem>,
        positionMs: Long,
        userOffsetMs: Long = 0L
    ): Int {
        if (lines.isEmpty()) return 0

        // +180 ms look-ahead agar perpindahan baris pas dengan ketukan vokal penyanyi
        val syncedTimeMs = (positionMs + userOffsetMs + 180L).coerceAtLeast(0L)

        var activeIndex = 0
        for (i in lines.indices) {
            if (syncedTimeMs >= lines[i].timeMs) {
                activeIndex = i
            } else {
                break
            }
        }
        return activeIndex
    }

    fun startVocalSyncLoop(
        scope: CoroutineScope,
        linesProvider: () -> List<LyricLineItem>,
        positionMsProvider: () -> Long,
        isPlayingProvider: () -> Boolean,
        offsetMsProvider: () -> Long = { 0L },
        onActiveLineChanged: (Int) -> Unit
    ): Job {
        var lastIndex = -1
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
                        if (idx != lastIndex) {
                            lastIndex = idx
                            onActiveLineChanged(idx)
                        }
                    }
                }
                delay(100L)
            }
        }
    }
}
