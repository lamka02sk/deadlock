package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.Rows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridTest {
    private fun rows(from: Int, n: Int, end: Boolean = false, cut: List<List<Int>> = emptyList()) =
        Rows(from, List(n) { listOf((from + it).toString()) }, cut, from + n, end, false)

    private fun window(from: Int, n: Int) = Window.of(rows(from, n))

    @Test
    fun asksForTheRowsAboutToBeVisible() {
        // The first slice covers the screen and the margin: nothing to ask.
        assertNull(nextSlice(0, 15, window(0, 100), null))
        // Scrolling down to within the margin of the end continues from the window's end.
        assertEquals(100 until 200, nextSlice(40, 55, window(0, 100), null))
        // The end is known: nothing follows it.
        assertNull(nextSlice(80, 99, window(0, 100), 100))
        // A jump past the window starts afresh at the visible rows, less the margin.
        assertEquals(4950 until 5050, nextSlice(5000, 5015, window(0, 100), null))
        // Above a window that dropped its head, it fills back to the window's start.
        assertEquals(2900 until 3000, nextSlice(2960, 2975, window(3000, 2000), null))
        assertEquals(0 until 100, nextSlice(10, 25, window(100, 2000), null))
        // Nothing loaded yet.
        assertEquals(0 until 100, nextSlice(0, 15, Window(), null))
        // An empty table.
        assertNull(nextSlice(0, 0, Window(), 0))
    }

    @Test
    fun mergesTouchingSlicesAndReplacesFarOnes() {
        val w = merge(window(0, 100), rows(100, 100), 150, 165)
        assertEquals(0, w.from)
        assertEquals(200, w.to)
        assertEquals(listOf("150"), w.row(150))
        // A short slice (byte bound) still joins; the next ask continues where it stopped.
        val short = merge(w, rows(200, 30), 190, 205)
        assertEquals(230, short.to)
        assertEquals(230 until 330, nextSlice(200, 215, short, null))
        // Prepending fills back.
        val back = merge(window(100, 100), rows(0, 100), 10, 25)
        assertEquals(0, back.from)
        assertEquals(200, back.rows.size)
        // A far slice replaces the window.
        val far = merge(window(0, 100), rows(5000, 100), 5000, 5015)
        assertEquals(5000, far.from)
        assertEquals(100, far.rows.size)
    }

    @Test
    fun keepsAtMostTwoThousandRowsAroundTheVisibleOnes() {
        var w = Window()
        for (from in 0 until 2500 step 100) w = merge(w, rows(from, 100), from, from + 15)
        assertEquals(KEEP, w.rows.size)
        // Scrolled down: the head went.
        assertEquals(2500, w.to)
        assertNull(w.row(0))
        // Scrolling back up asks for what was dropped; the far tail goes this time.
        val up = nextSlice(540, 555, w, null)!!
        assertEquals(400 until 500, up)
        w = merge(w, rows(400, 100), 540, 555)
        assertEquals(KEEP, w.rows.size)
        assertEquals(400, w.from)
        assertNull(w.row(2450))
    }

    @Test
    fun cutCellsAreAbsoluteAndDroppedWithTheirRows() {
        val w = Window.of(rows(300, 100, cut = listOf(listOf(2, 0))))
        assertTrue((302 to 0) in w.cut)
        val replaced = merge(w, rows(5000, 100), 5000, 5010)
        assertFalse((302 to 0) in replaced.cut)
    }

    @Test
    fun countGrowsWithSkeletonsUntilTheEndIsKnown() {
        assertEquals(120, gridCount(window(0, 100), null, 100))
        assertEquals(2520, gridCount(window(500, 2000), null, 2500))
        assertEquals(840, gridCount(window(0, 100), 840, 840))
    }

    @Test
    fun columnWidthsAreClamped() {
        assertEquals(MIN_COLUMN_DP, columnWidth("id", false, listOf("1", "2"), "null"))
        assertEquals(MAX_COLUMN_DP, columnWidth("note", false, listOf("x".repeat(200)), "null"))
        val mid = columnWidth("created_at", false, listOf("2026-11-22 15:42:07+01"), "null")
        assertTrue(mid in (MIN_COLUMN_DP + 1) until MAX_COLUMN_DP)
        // NULL counts as its shown text; the key icon widens the header.
        assertTrue(columnWidth("a", false, listOf(null), "<null value here>") > MIN_COLUMN_DP)
        assertTrue(columnWidth("customer_id", true, emptyList(), "null") > columnWidth("customer_id", false, emptyList(), "null"))
    }

    @Test
    fun numbersAndQuoting() {
        for (t in listOf("int", "int unsigned", "bigint", "decimal(10,2)", "numeric(12,2)", "float", "double precision", "NUMBER(10)", "binary_double", "tinyint(1)")) {
            assertTrue(t, isNumeric(t))
        }
        for (t in listOf("varchar(20)", "interval", "point", "timestamptz", "integration")) assertFalse(t, isNumeric(t))
        assertEquals("`created_at`", quoteIdent("mysql", "created_at"))
        assertEquals("`we``ird`", quoteIdent("mariadb", "we`ird"))
        assertEquals("\"CREATED\"", quoteIdent("oracle", "CREATED"))
        assertEquals("\"we\"\"ird\"", quoteIdent("postgres", "we\"ird"))
    }
}
