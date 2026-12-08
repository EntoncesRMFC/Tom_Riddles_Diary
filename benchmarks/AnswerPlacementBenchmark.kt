package com.notebook.parchmentai.ui

import kotlin.random.Random

// Compile together with AnswerPlacement.kt. The main method also runs on Android ART.
private data class Interval(val top: Int, val bottom: Int)

private fun original(tops: IntArray, heights: IntArray, margin: Int, gap: Int): IntArray {
    val occupied = mutableListOf<Interval>()
    return IntArray(tops.size) { i ->
        var top = maxOf(margin, tops[i])
        val height = heights[i]
        while (true) {
            val bottom = top + height
            val collision = occupied.firstOrNull { top < it.bottom + gap && bottom > it.top - gap }
                ?: break
            top = collision.bottom + gap
        }
        occupied.add(Interval(top, top + height))
        top
    }
}

private fun optimized(tops: IntArray, heights: IntArray, margin: Int, gap: Int): IntArray {
    val page = AnswerPlacement(margin, gap)
    return IntArray(tops.size) { i -> page.place(tops[i], heights[i]) }
}

@Volatile private var sink: IntArray? = null

private fun measure(count: Int, run: () -> IntArray): Long {
    val start = System.nanoTime()
    repeat(count) { sink = run() }
    return (System.nanoTime() - start) / count
}

private fun batchSize(run: () -> IntArray): Int {
    var count = 1
    while (measure(count, run) * count < 15_000_000 && count < 8192) count *= 2
    return count
}

fun main() {
    val random = Random(20261207)
    repeat(2000) {
        val n = random.nextInt(65)
        val tops = IntArray(n) { random.nextInt(-20, 2400) }
        val heights = IntArray(n) { random.nextInt(0, 160) }
        val margin = random.nextInt(1, 32)
        val gap = random.nextInt(1, 24)
        check(original(tops, heights, margin, gap).contentEquals(optimized(tops, heights, margin, gap)))
    }
    println("2000 randomized pages matched")
    for (n in listOf(1, 10, 50, 100, 200)) {
        val tops = IntArray(n) { random.nextInt(48, 1280) }
        val heights = IntArray(n) { random.nextInt(60, 180) }
        val old = { original(tops, heights, 28, 18) }
        val new = { optimized(tops, heights, 28, 18) }
        check(old().contentEquals(new()))
        val oldBatch = batchSize(old)
        val newBatch = batchSize(new)
        val before = LongArray(9)
        val after = LongArray(9)
        for (i in before.indices) {
            if (i % 2 == 0) {
                before[i] = measure(oldBatch, old)
                after[i] = measure(newBatch, new)
            } else {
                after[i] = measure(newBatch, new)
                before[i] = measure(oldBatch, old)
            }
        }
        println("entries=$n original_ns=${before.sorted()[4]} optimized_ns=${after.sorted()[4]}")
    }
}
