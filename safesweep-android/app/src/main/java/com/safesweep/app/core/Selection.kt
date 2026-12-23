package com.safesweep.app.core

/**
 * Which scan results are ticked. A phone can have 100,000+ results, so the screen must never have to walk
 * the whole list: totals are kept up to date as ticks change, and ticking a whole category is one flag flip.
 * Build it off the main thread; after that, use it from the main thread only.
 */
class Selection(items: List<JunkItem>, isTicked: (JunkItem) -> Boolean = { it.preselected }) {

    class Group internal constructor(val category: Category, val items: List<JunkItem>, isTicked: (JunkItem) -> Boolean) {
        val totalBytes: Long = items.sumOf { it.size }

        // Ticked = allTicked XOR path is in exceptions.
        private var allTicked = false
        private var exceptions = HashSet<String>()
        var tickedCount = 0; private set
        var tickedBytes = 0L; private set

        init {
            for (i in items) if (isTicked(i)) { exceptions.add(i.path); tickedCount++; tickedBytes += i.size }
        }

        val isAllTicked get() = tickedCount == items.size
        fun isTicked(item: JunkItem) = allTicked != (item.path in exceptions)

        fun setAll(ticked: Boolean) {
            allTicked = ticked
            exceptions = HashSet()
            tickedCount = if (ticked) items.size else 0
            tickedBytes = if (ticked) totalBytes else 0
        }

        fun set(item: JunkItem, ticked: Boolean) {
            if (isTicked(item) == ticked) return
            if (!exceptions.remove(item.path)) exceptions.add(item.path)
            tickedCount += if (ticked) 1 else -1
            tickedBytes += if (ticked) item.size else -item.size
        }
    }

    val groups: List<Group> = items.groupBy { it.category }.toSortedMap(compareBy { it.ordinal })
        .map { (cat, list) -> Group(cat, list, isTicked) }
    val itemCount = items.size
    val totalBytes = groups.sumOf { it.totalBytes }

    val tickedCount get() = groups.sumOf { it.tickedCount }
    val tickedBytes get() = groups.sumOf { it.tickedBytes }

    /** Walks every item: call off the main thread. */
    fun tickedItems(): List<JunkItem> = groups.flatMap { g -> g.items.filter { g.isTicked(it) } }
}
