package com.notebook.parchmentai.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HandwritingTimingTest {
    @Test
    fun adaptsOnlyAfterObservingSeveralPenLifts() {
        for ((isEnglish, expected) in listOf(false to 520L, true to 450L)) {
            val timing = HandwritingTiming()
            assertEquals(680L, timing.penUp(1_000L, isEnglish))
            repeat(3) { i ->
                timing.penDown(1_100L + i * 200L)
                val pause = timing.penUp(1_200L + i * 200L, isEnglish)
                assertEquals(if (i < 2) 680L else expected, pause)
            }
            timing.reset()
            assertEquals(680L, timing.penUp(2_000L, isEnglish))
        }
    }

    @Test
    fun slowerWriterKeepsTimeToStartTheNextStroke() {
        val timing = HandwritingTiming()
        var releasedAt = 1_000L
        var pause = timing.penUp(releasedAt, isEnglish = false)
        for (gap in listOf(140L, 570L, 630L, 840L)) {
            assertTrue(gap < pause)
            timing.penDown(releasedAt + gap)
            releasedAt += gap + 100L
            pause = timing.penUp(releasedAt, isEnglish = false)
        }
        assertEquals(900L, pause)
    }
}
