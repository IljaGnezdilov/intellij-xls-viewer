package org.cprime.xlsviewer.model

/**
 * Multi-selection of whole rows or columns made through the grid headers.
 *
 * [ranges] holds inclusive zero-based indexes of the selected axis, sorted by ascending index,
 * disjoint and non-adjacent (adjacent indexes always form one range), with `first <= last`.
 * A selection is never empty.
 */
data class HeaderSelection(val axis: Axis, val ranges: List<IntRange>) {

    init {
        require(ranges.isNotEmpty()) { "a header selection needs at least one range" }
        var previousLast = Int.MIN_VALUE
        for (range in ranges) {
            require(range.first <= range.last) { "inverted range $range" }
            if (previousLast != Int.MIN_VALUE) {
                require(range.first.toLong() > previousLast.toLong() + 1) {
                    "ranges overlap or are adjacent: $ranges"
                }
            }
            previousLast = range.last
        }
    }

    /** Axis the selection applies to. */
    enum class Axis {
        /** Whole rows, selected through their row headers. */
        ROWS,

        /** Whole columns, selected through their column headers. */
        COLUMNS,
    }

    /** Smallest selected index. */
    val start: Int get() = ranges.first().first

    /** Largest selected index. */
    val end: Int get() = ranges.last().last

    /** Number of selected indexes across all ranges. */
    val count: Int get() = ranges.sumOf { it.last - it.first + 1 }

    /** True when exactly one index is selected. */
    val isSingle: Boolean get() = ranges.size == 1 && ranges[0].first == ranges[0].last

    /** True when [index] belongs to one of the selected ranges. */
    fun contains(index: Int): Boolean = ranges.any { index in it }

    /** Selected indexes in ascending order. */
    fun indices(): Sequence<Int> = ranges.asSequence().flatMap { it.asSequence() }

    companion object {
        /** Selection of the single [index] on [axis]. */
        fun single(axis: Axis, index: Int): HeaderSelection = HeaderSelection(axis, listOf(index..index))

        /** Contiguous selection from [from] to [to] in either order; the smaller index becomes [start]. */
        fun span(axis: Axis, from: Int, to: Int): HeaderSelection =
            HeaderSelection(axis, listOf(minOf(from, to)..maxOf(from, to)))

        /**
         * Toggles [index] on [axis] in [current]:
         * - `current == null` or another axis yields a new single selection on [axis];
         * - an unselected index is added and merged with adjacent ranges;
         * - a selected index is removed, splitting its range; removing the only selected
         *   index returns [current] unchanged because an empty selection is not representable.
         */
        fun toggle(current: HeaderSelection?, axis: Axis, index: Int): HeaderSelection {
            if (current == null || current.axis != axis) return single(axis, index)
            val contained = current.ranges.firstOrNull { index in it }
            if (contained != null) {
                val result = ArrayList<IntRange>(current.ranges.size + 1)
                for (range in current.ranges) {
                    if (range != contained) {
                        result += range
                    } else {
                        if (range.first <= index - 1) result += range.first..(index - 1)
                        if (index + 1 <= range.last) result += (index + 1)..range.last
                    }
                }
                if (result.isEmpty()) return current
                return HeaderSelection(axis, result)
            }
            val merged = ArrayList<IntRange>(current.ranges.size + 1)
            var pending = index..index
            for (range in current.ranges) {
                if (range.last < pending.first - 1) {
                    merged += range
                } else if (range.first > pending.last + 1) {
                    merged += pending
                    pending = range
                } else {
                    pending = minOf(pending.first, range.first)..maxOf(pending.last, range.last)
                }
            }
            merged += pending
            return HeaderSelection(axis, merged)
        }
    }
}
