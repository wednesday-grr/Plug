package com.siw.plug.logic.utils.automix

/**
 * Orders the analysis queue so the playing track is analysed first (its outro grid and loudness are needed
 * for its own transition), then upcoming tracks in playback order.
 */
object AnalysisQueueOrder {
    /**
     * @param next index that plays after the given index, or a negative value when there is none; the
     * caller supplies it so shuffle order is honoured.
     */
    fun indices(current: Int, count: Int, repeatOne: Boolean, next: (Int) -> Int): List<Int> {
        val order = LinkedHashSet<Int>()
        if (current in 0 until count) order.add(current)
        var index = if (repeatOne) current else if (current in 0 until count) next(current) else -1
        while (index in 0 until count && order.add(index)) index = next(index)
        return order.toList()
    }
}
