package de.yf.paint

internal fun weightFromRenderMs(renderMs: Long, msPerWeight: Long, maxWeight: Int): Int =
    maxOf(1, (renderMs / msPerWeight).toInt().coerceAtMost(maxWeight))

// Chooses which replay indices should snapshot a checkpoint, keeping only the tail that survives maxCount so a deep
// replay of heavy ops never allocates and immediately recycles throwaway full-size bitmaps.
internal fun planCheckpointIndices(weights: List<Int>, start: Int, threshold: Int, maxCount: Int): Set<Int> {
    if (maxCount <= 0 || start >= weights.size) return emptySet()
    val indices = ArrayList<Int>()
    var acc = 0
    for (i in start until weights.size) {
        acc += weights[i]
        if (acc >= threshold) {
            indices.add(i)
            acc = 0
        }
    }
    return if (indices.size <= maxCount) indices.toHashSet()
    else indices.subList(indices.size - maxCount, indices.size).toHashSet()
}
