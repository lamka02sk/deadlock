package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.Change
import io.github.lamka02sk.deadlock.remote.Column
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.NullableText
import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.PendingCell
import io.github.lamka02sk.deadlock.remote.PendingRow
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.RowId
import io.github.lamka02sk.deadlock.remote.Rows
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.remote.View
import io.github.lamka02sk.deadlock.ui.components.RowEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditTest {
    private fun rows(from: Int, n: Int) = Rows(from, List(n) { listOf((from + it).toString(), "a", "b") }, emptyList(), from + n, false, false)

    private fun cell(column: Int, value: String?, default: Boolean = false) = PendingCell(column, NullableText(value), default)

    /** The fixture's shape: row 3 deleted, row 12 modified (one value, one NULL), one added row. */
    private val pending = Pending(
        3, "One update, one delete and one insert.",
        listOf(
            PendingRow(RowId.loaded(3), "D", emptyList()),
            PendingRow(RowId.loaded(12), "M", listOf(cell(1, "rush order"), cell(2, null))),
            PendingRow(RowId.added(0), "A", listOf(cell(0, null, default = true), cell(1, "new"), cell(2, null))),
        ),
    )

    @Test
    fun pendingIsLaidOverTheRows() {
        val w = Window.of(rows(0, 20))
        val o = Overlay(pending, base = 20)
        assertEquals(21, o.count)
        assertNull(o.mark(0))
        assertEquals(listOf("0", "a", "b"), o.cells(w, 0, 3))
        assertEquals(RowEdit("D"), o.mark(3))
        // A modified row shows its edited values, NULL included, and marks only those cells.
        assertEquals(RowEdit("M", changed = setOf(1, 2)), o.mark(12))
        assertEquals(listOf("12", "rush order", null), o.cells(w, 12, 3))
        // The added row follows the table's rows, with the desktop's default where it fills one.
        assertEquals(RowEdit("A", defaults = setOf(0)), o.mark(20))
        assertEquals(listOf(null, "new", null), o.cells(w, 20, 3))
        assertEquals(RowId.added(0), o.id(20))
        assertEquals(RowId.loaded(5), o.id(5))
        assertNull(o.id(21))
    }

    @Test
    fun aTrimmedWindowKeepsItsMarks() {
        var w = Window()
        for (from in 0 until 2500 step 100) w = merge(w, rows(from, 100), from, from + 15)
        assertNull(w.row(12)) // dropped with the head
        val o = Overlay(pending, base = 2520)
        assertEquals("M", o.mark(12)!!.mark)
        assertNull(o.cells(w, 12, 3)) // a skeleton until it loads again
        w = merge(w, rows(0, 100), 10, 25)
        assertEquals("rush order", o.cells(w, 12, 3)!![1])
        // Added rows move with the table's end, the mark with them.
        assertEquals("A", o.mark(2520)!!.mark)
    }

    @Test
    fun recordFieldsHoldThePendingValueElseTheLoadedOne() {
        val r = RecordView(RowId.loaded(12), 13, listOf("12", "old", "x"), full = mapOf(0 to "12 whole"))
        val edit = pending.rows[1]
        assertEquals(cell(1, "rush order"), r.value(1, edit))
        assertEquals(cell(2, null), r.value(2, edit)) // set to NULL stays NULL
        assertEquals("12 whole", r.value(0, edit).value.text) // a cut cell's loaded whole text
        assertEquals("x", r.value(2, null).value.text)
    }

    private val view = View(
        5, listOf(Column("id", "int", false, true, false, false)), listOf(0), sql = "",
        rows = rows(0, 1), pending = NoPending,
    )

    @Test
    fun submitFlow() {
        // Submit in the sheet on production sends `confirmed`; the dock's never does.
        assertTrue(confirmSubmit("production", inSheet = true))
        assertFalse(confirmSubmit("production", inSheet = false))
        assertFalse(confirmSubmit("staging", inSheet = true))

        val before = TableState(view = view, pending = pending)
        // The dock's Submit on production: the sheet opens as the review, nothing lost.
        val confirm = before.submitFailed(RemoteException(ErrorCode.ConfirmRequired, "confirm"), "confirm")
        assertEquals(ChangesView(), confirm.changes)
        assertEquals(pending, confirm.pending)
        // A database error shows in the sheet and keeps the edits and the statements.
        val sheet = before.copy(changes = ChangesView(listOf(Change("update", "update t set a = 1")), submitting = true))
        val failed = sheet.submitFailed(RemoteException(ErrorCode.BadSql, "Duplicate entry"), "Duplicate entry")
        assertEquals("Duplicate entry", failed.changes!!.error)
        assertFalse(failed.changes!!.submitting)
        assertEquals(1, failed.changes!!.statements!!.size)
        assertEquals(pending, failed.pending)
        // Success: the returned view resets rows and pending and closes the sheets; its transaction goes to the session.
        val done = failed.copy(record = RecordView(RowId.loaded(1), 2, emptyList())).opened(view.copy(tx = Tx(manual = true, open = true)))
        assertEquals(0, done.pending.count)
        assertNull(done.changes)
        assertNull(done.record)
        // Only Manual with an open transaction shows the Tx strip.
        assertTrue(Tx(manual = true, open = true).uncommitted)
        assertFalse(Tx(manual = false, open = true).uncommitted)
        assertFalse((null as Tx?).uncommitted)
    }

    @Test
    fun tabDirtyLabel() {
        val tab = OpenTab("t", TabKind.Table, "orders", "shop", "production")
        val label = { n: Int -> "$n pending changes" }
        assertEquals("4 pending changes", tab.withPending(4, label).dirty)
        assertNull(tab.withPending(4, label).withPending(0, label).dirty)
    }

    @Test
    fun aCommitIsSentOnceWhileTheSameTextIsOnItsWay() {
        val row = RowId.loaded(0)
        val r = RecordView(row, 1, listOf("1", "Ada"), drafts = mapOf(1 to "Ada L."))
        assertEquals("Ada L.", r.toSend(1, null))
        // Leaving the field sent it; the keyboard's Done right after must not send it again.
        assertNull(r.copy(sending = mapOf(1 to "Ada L.")).toSend(1, null))
        // Typed on while it went: the new text goes.
        assertEquals("Ada Lo", r.copy(drafts = mapOf(1 to "Ada Lo"), sending = mapOf(1 to "Ada L.")).toSend(1, null))
        // Equal to the value: nothing to send.
        assertNull(r.copy(drafts = mapOf(1 to "Ada")).toSend(1, null))
        val edited = PendingRow(row, "edited", listOf(PendingCell(1, NullableText("Ada L."), false)))
        assertNull(r.toSend(1, edited))
    }
}
