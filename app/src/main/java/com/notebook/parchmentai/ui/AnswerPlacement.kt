package com.notebook.parchmentai.ui

import java.util.TreeMap

/** Places answers in writing order, in the first gap that fits at or below the pen. */
internal class AnswerPlacement(private val topMargin: Int, private val gap: Int) {
    // Each entry permits a top >= its key and a bottom <= its value.
    private val free = TreeMap<Int, Int>()
    private var nextTop = topMargin
    var maxBottom = 0
        private set

    fun place(desiredTop: Int, height: Int): Int {
        var top = desiredTop.coerceAtLeast(topMargin)
        if (top < nextTop) {
            var slot = free.floorEntry(top)
            if (slot == null || height > slot.value - top) {
                slot = free.higherEntry(top)
                while (slot != null && height > slot.value - slot.key) {
                    slot = free.higherEntry(slot.key)
                }
                if (slot != null) top = slot.key
            }
            if (slot != null) {
                val start = slot.key
                val end = slot.value
                free.remove(start)
                keepGap(start, top - gap)
                keepGap(top + height + gap, end)
                return top
            }
        }

        top = maxOf(top, nextTop)
        keepGap(nextTop, top - gap)
        maxBottom = top + height
        nextTop = maxBottom + gap
        return top
    }

    private fun keepGap(start: Int, end: Int) {
        if (start <= end) free[start] = end
    }
}
