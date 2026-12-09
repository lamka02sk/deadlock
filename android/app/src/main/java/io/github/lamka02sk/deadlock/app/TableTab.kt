package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.Requests
import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.RowId
import io.github.lamka02sk.deadlock.remote.Rows
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.remote.View
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * One table tab's view on the desktop: opens it in the tab's session, loads the rows the grid shows, and
 * runs filter, order, count, the cell viewer and row editing. The pending edits live on the desktop: every
 * edit answers the whole [Pending], kept in [TableState.pending]. [onLost] tells the app the desktop dropped
 * the session; [onSaved] persists a filter or order that worked, and the tab's change dot ([pendingLabel]).
 */
class TableTab(
    tab: OpenTab,
    private val client: RemoteClient,
    private val scope: CoroutineScope,
    private val failure: (Throwable) -> String,
    private val onLost: () -> Unit,
    private val onSaved: (OpenTab) -> Unit,
    private val pendingLabel: (Int) -> String,
    private val txs: Transactions,
) {
    var tab by mutableStateOf(tab)
        private set
    var state by mutableStateOf(TableState(filter = tab.filter))
        private set

    private var session: Session? = null

    /** The session's transaction, shared with every tab on it. */
    val tx: Tx? get() = txs[session?.session]

    /** Bumped by every new view answer, so a slice of the old one is dropped. */
    private var generation = 0
    private var fetching: Job? = null
    private var visible = 0..0
    private val cells = Semaphore(2)

    /** Shown in [s]: opens the view unless it is already open in that session. */
    fun show(s: Session) {
        if (session?.session == s.session && (state.view != null || state.opening)) return
        session = s
        fetching?.cancel()
        // The old session's pending edits went with it.
        state = state.copy(view = null, opening = true, error = null)
        scope.launch {
            try {
                reopened(open())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(opening = false, error = failure(e))
            }
        }
    }

    /** After a structure change: the view opens again, as its columns may have changed. */
    fun reopen() {
        val s = session ?: return
        close()
        session = null
        show(s)
    }

    private suspend fun open(): View {
        val s = session ?: throw IllegalStateException("no session")
        return lost { client.call(Requests.tableOpen(s.session, tab.schema, tab.name, tab.filter, orderText(tab.sort))) }
    }

    private fun orderText(sort: Sort?) =
        sort?.let { quoteIdent(session?.engine.orEmpty(), it.column) + if (it.desc) " desc" else " asc" }.orEmpty()

    private fun apply(v: View) {
        generation++
        state = state.opened(v)
        v.tx?.let { t -> session?.let { txs[it.session] = t } }
        dirty(v.pending.count)
        fetch()
    }

    /** A view opened again after the desktop lost the old one: edits the tab had are gone, which it says once. */
    private fun reopened(v: View) {
        val had = tab.dirty != null
        apply(v)
        if (had && v.pending.count == 0) state = state.copy(lost = true)
    }

    private fun dirty(count: Int) {
        val next = tab.withPending(count, pendingLabel)
        if (next != tab) {
            tab = next
            onSaved(next)
        }
    }

    /** Where the rows end, when [r] says so; an empty slice also ends them, so the grid never asks forever. */
    private fun endOf(r: Rows) = if (r.end || r.rows.isEmpty()) r.from + r.rows.size else null

    /** The desktop dropped the session: tell the app, which shows "Not connected". */
    private suspend fun <T> lost(call: suspend () -> T): T = try {
        call()
    } catch (e: RemoteException) {
        if (e.code == ErrorCode.NoSession) {
            session = null
            onLost()
        }
        throw e
    }

    /** [call] on the view; when the desktop dropped it (`no_view`), reopens it once, silently, and calls again. */
    private suspend fun <T> onView(call: suspend (Long) -> T): T {
        val v = state.view ?: throw IllegalStateException("no view")
        return try {
            lost { call(v.view) }
        } catch (e: RemoteException) {
            if (e.code != ErrorCode.NoView) throw e
            val fresh = open()
            reopened(fresh)
            lost { call(fresh.view) }
        }
    }

    /** The grid shows rows [first]..[last]. */
    fun visible(first: Int, last: Int) {
        visible = first..last
        fetch()
    }

    private fun fetch() {
        if (fetching?.isActive == true || state.view == null) return
        fetching = scope.launch {
            while (true) {
                val want = nextSlice(visible.first, visible.last, state.window, state.endAt) ?: break
                val g = generation
                val s = try {
                    onView { client.call(Requests.tableRows(it, want.first, want.last - want.first + 1)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    state = state.copy(error = failure(e))
                    break
                }
                if (g != generation) continue
                val st = state
                state = st.copy(
                    window = merge(st.window, s, visible.first, visible.last),
                    endAt = endOf(s) ?: st.endAt,
                    extent = maxOf(st.extent, s.from + s.rows.size),
                    capped = s.capped,
                    error = null,
                )
            }
        }
    }

    fun editFilter(text: String) {
        state = state.copy(filter = text)
    }

    /**
     * `table.query` with [filter] and [sort]; `bad_sql` shows under the field and keeps the rows, and with edits
     * pending (`pending_changes`) it asks to discard them first.
     */
    fun query(sort: Sort? = tab.sort, filter: String = state.filter.trim()) {
        scope.launch {
            try {
                val v = onView { client.call(Requests.tableQuery(it, filter, orderText(sort))) }
                tab = tab.copy(filter = filter, sort = sort)
                onSaved(tab)
                apply(v)
                state = state.copy(filterError = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                state = if (e.code == ErrorCode.PendingChanges) state.copy(ask = Ask.Discard(query = true, sort = sort))
                else state.copy(filterError = failure(e))
            } catch (e: Exception) {
                state = state.copy(filterError = failure(e))
            }
        }
    }

    fun count() {
        if (state.counting) return
        state = state.copy(counting = true)
        scope.launch {
            state = try {
                state.copy(count = onView { client.call(Requests.tableCount(it)) }, counting = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.copy(counting = false, error = failure(e))
            }
        }
    }

    /**
     * Opens the viewer on a loaded cell, its pending value when edited; a cut one loads its first piece at once.
     * An added row has nothing on the desktop to view yet, so its cells open the record sheet.
     */
    fun openCell(row: Int, column: Int) {
        val o = state.overlay
        if (row >= o.base) return openRecord(row, column)
        val edited = o.edit(row)?.cells?.any { it.column == column } == true
        val text = o.cells(state.window, row, state.view?.columns?.size ?: 0)?.getOrNull(column)
        val cut = !edited && text != null && (row to column) in state.window.cut
        state = state.copy(cell = CellView(row, column, text, bytes = text?.toByteArray()?.size ?: 0))
        if (cut) piece(replace = true)
    }

    fun moreCell() = piece(replace = false)

    /** The next piece of the open cell: from the start when [replace] (the grid's text is only its head). */
    private fun piece(replace: Boolean) {
        val c = state.cell ?: return
        if (c.loading) return
        val offset = if (replace) 0 else c.bytes
        state = state.copy(cell = c.copy(loading = true, error = null))
        scope.launch {
            val next = try {
                val p = onView { client.call(Requests.tableCell(it, c.row, c.column, offset)) }
                val text = if (replace) p.text else c.text.orEmpty() + p.text
                c.copy(text = text, more = p.more, loading = false, bytes = offset + p.text.toByteArray().size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                c.copy(loading = false, error = failure(e))
            }
            if (state.cell?.let { it.row == c.row && it.column == c.column } == true) state = state.copy(cell = next)
        }
    }

    fun closeCell() {
        state = state.copy(cell = null)
    }

    // ---- editing

    /** An edit call on the view: its answer is the whole pending state. [done] adjusts the state after it. */
    private suspend fun edit(call: suspend (Long) -> Pending, done: (TableState) -> TableState = { it }): Boolean {
        val p = onView(call)
        state = done(state.copy(pending = p, lost = false, error = null))
        dirty(p.count)
        return true
    }

    /** Runs [block]; a failure goes where [failed] puts it. */
    private fun launch(failed: (TableState, String) -> TableState, block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state = failed(state, failure(e))
        }
    }

    private val onRecord: (TableState, String) -> TableState = { s, m -> s.copy(record = s.record?.copy(error = m)) }
    private val onTable: (TableState, String) -> TableState = { s, m -> s.copy(error = m) }

    /** Opens the record sheet on grid item [i], [focus] on one column; cut and binary cells load their editable text. */
    fun openRecord(i: Int, focus: Int? = null) {
        val v = state.view ?: return
        val id = state.overlay.id(i) ?: return
        val cells = if (id.loaded != null) state.window.row(i) ?: return else List(v.columns.size) { null }
        state = state.copy(record = RecordView(id, i + 1, cells, focus = focus), cell = null)
        if (id.loaded != null) for (c in v.columns.indices) {
            if ((i to c) in state.window.cut || v.columns[c].binary) loadEditable(id, i, c)
        }
    }

    /** The cell viewer's Edit: the record sheet on that row, focused on that column. */
    fun editCell() {
        val c = state.cell ?: return
        openRecord(c.row, c.column)
    }

    /** A cut or binary cell's whole editable text (`table.cell { edit: true }`, piece by piece). */
    private fun loadEditable(id: RowId, row: Int, col: Int) {
        fun update(f: (RecordView) -> RecordView) {
            state.record?.takeIf { it.row == id }?.let { state = state.copy(record = f(it)) }
        }
        update { it.copy(loading = it.loading + col) }
        launch({ s, m -> s.copy(record = s.record?.takeIf { it.row == id }?.let { it.copy(loading = it.loading - col, errors = it.errors + (col to m)) }) }) {
            val text = StringBuilder()
            var offset = 0
            // A wide row has many cut cells: a few load at once, as the desktop stops reading at 8 calls.
            cells.withPermit {
                while (true) {
                    val p = onView { client.call(Requests.tableCell(it, row, col, offset, edit = true)) }
                    text.append(p.text)
                    offset += p.text.toByteArray().size
                    if (!p.more || p.text.isEmpty()) break
                }
            }
            update { it.copy(loading = it.loading - col, full = it.full + (col to text.toString())) }
        }
    }

    fun focusField(col: Int) {
        state.record?.let { state = state.copy(record = it.copy(focus = col)) }
    }

    fun typeField(col: Int, text: String) {
        state.record?.let { state = state.copy(record = it.copy(drafts = it.drafts + (col to text))) }
    }

    /** Leaving a field, or its keyboard action: sends what was typed, when it differs from the value. */
    fun commitField(col: Int) {
        var r = state.record ?: return
        if (r.focus == col) {
            r = r.copy(focus = null)
            state = state.copy(record = r)
        }
        val draft = r.drafts[col] ?: return
        if (draft == r.value(col, state.overlay.edit(r.row)).value.text) {
            state = state.copy(record = r.copy(drafts = r.drafts - col))
            return
        }
        if (r.toSend(col, state.overlay.edit(r.row)) == null) return // the same text is on its way
        scope.launch { set(r.row, col, draft, false) }
    }

    fun setNull(col: Int) {
        val r = state.record ?: return
        scope.launch { set(r.row, col, null, false) }
    }

    fun useDefault(col: Int) {
        val r = state.record ?: return
        scope.launch { set(r.row, col, null, true) }
    }

    /** `table.set`; `bad_value` and the rest show under the field and keep what was typed. */
    private suspend fun set(row: RowId, col: Int, value: String?, default: Boolean): Boolean {
        fun sending(f: (Map<Int, String>) -> Map<Int, String>) {
            state = state.copy(record = state.record?.let { if (it.row == row) it.copy(sending = f(it.sending)) else it })
        }
        if (value != null) sending { it + (col to value) }
        return try {
            edit({ client.call(Requests.tableSet(it, row, col, value, default)) }) { s ->
                s.copy(record = s.record?.takeIf { it.row == row }?.let { r ->
                    // Text typed while the call ran stays a draft.
                    r.copy(drafts = if (r.drafts[col] == value || value == null) r.drafts - col else r.drafts, errors = r.errors - col, error = null)
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val m = failure(e)
            state = state.copy(record = state.record?.takeIf { it.row == row }?.let { it.copy(errors = it.errors + (col to m)) })
            false
        } finally {
            if (value != null) sending { it - col }
        }
    }

    /** Done, back or the scrim: sends the drafts left, and closes unless one was refused. */
    fun closeRecord() {
        val r = state.record ?: return
        val edit = state.overlay.edit(r.row)
        val open = r.drafts.filter { (c, _) -> r.toSend(c, edit) != null }
        if (open.isEmpty()) {
            state = state.copy(record = null)
            return
        }
        scope.launch {
            var ok = true
            for ((c, t) in open) ok = set(r.row, c, t, false) && ok
            if (ok && state.record?.row == r.row) state = state.copy(record = null)
        }
    }

    fun deleteRow() {
        val r = state.record ?: return
        launch(onRecord) { edit({ client.call(Requests.tableDelete(it, listOf(r.row))) }) { it.copy(record = null) } }
    }

    fun revertRow() {
        val r = state.record ?: return
        launch(onRecord) {
            edit({ client.call(Requests.tableRevert(it, r.row)) }) { s ->
                s.copy(record = s.record?.copy(drafts = emptyMap(), errors = emptyMap(), error = null))
            }
        }
    }

    /** `table.add`, then the record sheet on the new row (the last added one). */
    fun addRow() {
        launch(onTable) {
            edit({ client.call(Requests.tableAdd(it)) }) { s ->
                val o = s.overlay
                val new = o.added.lastOrNull() ?: return@edit s
                s.copy(record = RecordView(new.row, o.base + o.added.size, List(s.view?.columns?.size ?: 0) { null }))
            }
        }
    }

    fun undo() {
        launch(onTable) { edit({ client.call(Requests.tableUndo(it)) }) }
    }

    // ---- changes, submit, transaction

    /** The changes sheet with the statements `table.preview` builds. */
    fun openChanges() {
        state = state.copy(changes = ChangesView())
        loadPreview()
    }

    private fun loadPreview() = launch({ s, m -> s.copy(changes = s.changes?.copy(error = m)) }) {
        val p = onView { client.call(Requests.tablePreview(it)) }
        state.changes?.let { state = state.copy(changes = it.copy(statements = p.statements)) }
    }

    fun closeChanges() {
        state = state.copy(changes = null)
    }

    /**
     * `table.apply`. Production asks for `confirmed`: Submit in the sheet sends it (the sheet is the review);
     * Submit in the dock opens the sheet instead. A failure shows in the sheet and keeps the edits pending.
     */
    fun submit(inSheet: Boolean) {
        if (state.changes?.submitting == true) return
        val env = session?.environment.orEmpty()
        state.changes?.let { state = state.copy(changes = it.copy(submitting = true, error = null)) }
        scope.launch {
            try {
                apply(onView { client.call(Requests.tableApply(it, confirmSubmit(env, inSheet))) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.submitFailed(e, failure(e))
                if (state.changes?.statements == null) loadPreview()
            }
        }
    }

    fun ask(a: Ask?) {
        state = state.copy(ask = a)
    }

    /** The confirm dialog's yes. */
    fun confirm() {
        when (val a = state.ask) {
            is Ask.Discard -> {
                state = state.copy(ask = null)
                launch(onTable) {
                    edit({ client.call(Requests.tableDiscard(it)) }) { it.copy(changes = null, record = null) }
                    if (a.query) query(a.sort)
                }
            }
            Ask.Rollback -> tx { client.call(Requests.txRollback(it)) }
            null -> {}
        }
    }

    fun commit() {
        tx { client.call(Requests.txCommit(it)) }
    }

    /** `tx.commit` or `tx.rollback`, then the rows again with the saved filter and order. */
    private fun tx(call: suspend (Long) -> Tx) {
        val s = session ?: return
        state = state.copy(ask = null)
        launch(onTable) {
            txs[s.session] = lost { call(s.session) }
            query(tab.sort, tab.filter)
        }
    }

    /** Closing the tab: the desktop drops the view. */
    fun close() {
        fetching?.cancel()
        val v = state.view ?: return
        scope.launch { runCatching { client.call(Requests.tableClose(v.view)) } }
    }
}
