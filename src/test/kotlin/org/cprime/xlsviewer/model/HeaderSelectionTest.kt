package org.cprime.xlsviewer.model

import org.cprime.xlsviewer.model.HeaderSelection.Axis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HeaderSelectionTest {

    private fun assertInvariants(selection: HeaderSelection) {
        assertFalse(selection.ranges.isEmpty(), "selection must not be empty")
        var previousLast = Int.MIN_VALUE
        for (range in selection.ranges) {
            assertTrue(range.first <= range.last, "inverted range $range")
            if (previousLast != Int.MIN_VALUE) {
                assertTrue(range.first > previousLast + 1, "ranges overlap or are adjacent: ${selection.ranges}")
            }
            previousLast = range.last
        }
    }

    @Test
    fun `single selects one index`() {
        val selection = HeaderSelection.single(Axis.ROWS, 4)
        assertEquals(listOf(4..4), selection.ranges)
        assertEquals(4, selection.start)
        assertEquals(4, selection.end)
        assertEquals(1, selection.count)
        assertTrue(selection.isSingle)
        assertInvariants(selection)
    }

    @Test
    fun `span selects contiguous range in either order`() {
        val forward = HeaderSelection.span(Axis.ROWS, 2, 5)
        assertEquals(listOf(2..5), forward.ranges)
        assertEquals(2, forward.start)
        assertEquals(5, forward.end)
        assertEquals(4, forward.count)
        assertFalse(forward.isSingle)

        val backward = HeaderSelection.span(Axis.COLUMNS, 5, 2)
        assertEquals(listOf(2..5), backward.ranges)
        assertEquals(Axis.COLUMNS, backward.axis)
        assertInvariants(backward)
    }

    @Test
    fun `span of one index is single`() {
        val selection = HeaderSelection.span(Axis.ROWS, 3, 3)
        assertEquals(listOf(3..3), selection.ranges)
        assertTrue(selection.isSingle)
    }

    @Test
    fun `toggle starts a single selection`() {
        val selection = HeaderSelection.toggle(null, Axis.ROWS, 2)
        assertEquals(HeaderSelection.single(Axis.ROWS, 2), selection)
        assertInvariants(selection)
    }

    @Test
    fun `toggle adds indexes at the beginning, in the middle and at the end`() {
        var selection = HeaderSelection.toggle(null, Axis.ROWS, 2)
        selection = HeaderSelection.toggle(selection, Axis.ROWS, 5)
        assertEquals(listOf(2..2, 5..5), selection.ranges)
        assertInvariants(selection)

        selection = HeaderSelection.toggle(selection, Axis.ROWS, 0)
        assertEquals(listOf(0..0, 2..2, 5..5), selection.ranges)
        assertInvariants(selection)

        selection = HeaderSelection.toggle(selection, Axis.ROWS, 3)
        assertEquals(listOf(0..0, 2..3, 5..5), selection.ranges)
        assertInvariants(selection)
    }

    @Test
    fun `toggle merges adjacent ranges on both sides`() {
        val before = HeaderSelection(Axis.ROWS, listOf(0..0, 2..2, 5..6))
        val middle = HeaderSelection.toggle(before, Axis.ROWS, 1)
        assertEquals(listOf(0..2, 5..6), middle.ranges)
        assertInvariants(middle)

        val bridged = HeaderSelection.toggle(middle, Axis.ROWS, 3)
        assertEquals(listOf(0..3, 5..6), bridged.ranges)
        assertInvariants(bridged)

        val bridgingBoth = HeaderSelection.toggle(HeaderSelection(Axis.ROWS, listOf(0..0, 2..2)), Axis.ROWS, 1)
        assertEquals(listOf(0..2), bridgingBoth.ranges)
        assertInvariants(bridgingBoth)

        val append = HeaderSelection.toggle(HeaderSelection.single(Axis.ROWS, 2), Axis.ROWS, 3)
        assertEquals(listOf(2..3), append.ranges)
        assertInvariants(append)

        val prepend = HeaderSelection.toggle(HeaderSelection.single(Axis.ROWS, 2), Axis.ROWS, 1)
        assertEquals(listOf(1..2), prepend.ranges)
        assertInvariants(prepend)
    }

    @Test
    fun `toggle removes an index from the middle and splits the range`() {
        val selection = HeaderSelection.toggle(HeaderSelection.span(Axis.ROWS, 1, 5), Axis.ROWS, 3)
        assertEquals(listOf(1..2, 4..5), selection.ranges)
        assertEquals(4, selection.count)
        assertInvariants(selection)
    }

    @Test
    fun `toggle removes range boundaries`() {
        val fromStart = HeaderSelection.toggle(HeaderSelection.span(Axis.ROWS, 1, 5), Axis.ROWS, 1)
        assertEquals(listOf(2..5), fromStart.ranges)
        assertInvariants(fromStart)

        val fromEnd = HeaderSelection.toggle(HeaderSelection.span(Axis.ROWS, 1, 5), Axis.ROWS, 5)
        assertEquals(listOf(1..4), fromEnd.ranges)
        assertInvariants(fromEnd)

        val fromMiddleRange = HeaderSelection.toggle(HeaderSelection(Axis.ROWS, listOf(1..1, 3..4)), Axis.ROWS, 3)
        assertEquals(listOf(1..1, 4..4), fromMiddleRange.ranges)
        assertInvariants(fromMiddleRange)
    }

    @Test
    fun `toggle keeps the only selected index`() {
        val current = HeaderSelection.single(Axis.ROWS, 3)
        val selection = HeaderSelection.toggle(current, Axis.ROWS, 3)
        assertEquals(current, selection)
        assertInvariants(selection)
    }

    @Test
    fun `toggle on another axis starts over`() {
        val rows = HeaderSelection(Axis.ROWS, listOf(1..2, 4..4))
        val columns = HeaderSelection.toggle(rows, Axis.COLUMNS, 2)
        assertEquals(HeaderSelection.single(Axis.COLUMNS, 2), columns)
        assertInvariants(columns)
    }

    @Test
    fun `the constructor rejects an empty or malformed range list`() {
        assertThrows(IllegalArgumentException::class.java) { HeaderSelection(Axis.ROWS, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { HeaderSelection(Axis.ROWS, listOf(3..1)) }
        assertThrows(IllegalArgumentException::class.java) { HeaderSelection(Axis.ROWS, listOf(3..3, 1..1)) }
        assertThrows(IllegalArgumentException::class.java) { HeaderSelection(Axis.ROWS, listOf(1..3, 2..4)) }
        assertThrows(IllegalArgumentException::class.java) { HeaderSelection(Axis.ROWS, listOf(1..2, 3..4)) }
        assertThrows(IllegalArgumentException::class.java) {
            HeaderSelection(Axis.ROWS, listOf(1..1, 3..3)).copy(ranges = listOf(1..2, 3..3))
        }
    }

    @Test
    fun `count contains and indices cover all ranges`() {
        val selection = HeaderSelection(Axis.COLUMNS, listOf(1..2, 5..5))
        assertEquals(3, selection.count)
        assertEquals(1, selection.start)
        assertEquals(5, selection.end)
        assertFalse(selection.isSingle)
        assertTrue(selection.contains(1))
        assertTrue(selection.contains(2))
        assertTrue(selection.contains(5))
        assertFalse(selection.contains(0))
        assertFalse(selection.contains(3))
        assertFalse(selection.contains(4))
        assertEquals(listOf(1, 2, 5), selection.indices().toList())
        assertInvariants(selection)
    }
}
