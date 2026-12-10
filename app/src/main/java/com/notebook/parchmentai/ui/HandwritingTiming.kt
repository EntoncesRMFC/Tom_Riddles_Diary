package com.notebook.parchmentai.ui

internal class HandwritingTiming {
    private val gaps = ArrayDeque<Long>(4)
    private var lastPenUp: Long? = null

    fun penDown(atMillis: Long) {
        val gap = lastPenUp?.let { atMillis - it }
        lastPenUp = null
        if (gap == null || gap !in 0L..900L) return
        if (gaps.size == 4) gaps.removeFirst()
        gaps.addLast(gap)
    }

    fun penUp(atMillis: Long, isEnglish: Boolean): Long {
        lastPenUp = atMillis
        if (gaps.size < 3) return 680L
        val minimum = if (isEnglish) 450L else 520L
        return (gaps.max() + 240L).coerceIn(minimum, 900L)
    }

    fun reset() {
        lastPenUp = null
        gaps.clear()
    }
}
