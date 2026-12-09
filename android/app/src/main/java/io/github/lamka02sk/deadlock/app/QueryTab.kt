package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.remote.CompleteItem
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.Requests
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.Statement
import io.github.lamka02sk.deadlock.remote.Tx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * One query or console tab: its own session on the desktop (a result still paging stops as soon as anything
 * else uses its session), the editor text, runs and their results, the transaction and, for a console, the
 * desktop's console buffer, or for a file tab the project's file. [onPrompt] asks for a password (`ssh`, the password given before it); [onSaved]
 * persists the tab (query text, connection, schema).
 */
class QueryTab(
    tab: OpenTab,
    private val project: String,
    private val client: RemoteClient,
    private val scope: CoroutineScope,
    private val txs: Transactions,
    private val failure: (Throwable) -> String,
    private val str: (Int) -> String,
    private val settings: () -> PhoneSettings,
    private val onSaved: (OpenTab) -> Unit,
    private val onPrompt: (ssh: Boolean, password: String?) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var tab by mutableStateOf(tab)
        private set
    var state by mutableStateOf(QueryState(loaded = tab.kind == TabKind.Query || (tab.kind == TabKind.File && tab.base != null)))
        private set
    var text by mutableStateOf(TextFieldValue(tab.text))
        private set

    val console get() = tab.kind == TabKind.Console
    val file get() = tab.kind == TabKind.File

    /** A file's text as read or last saved; null until read. */
    private var base: String? = tab.base

    /** The text differs from the file on the computer (as far as the phone knows). */
    val dirty get() = file && base.let { it != null && it != text.text }

    /** A console always shows results inline; a query tab follows the setting. */
    val inline get() = console || settings().results == ResultsPlace.Inline

    val session: Session? get() = state.session

    /** The session's transaction, shared with every tab on it. */
    val tx: Tx? get() = txs[session?.session]

    private var closed = false
    private var reading = false
    private var unsaved = false
    private var modified: Long? = tab.modified
    private var saving: Job? = null
    private val writing = Mutex()
    private var fetching: Job? = null
    private var visible = 0..0

    /** The last run sent, for its confirmation or bind values: text, `at`, and whether it was confirmed. */
    private var asked: Triple<String, Int?, Boolean>? = null

    /** Each bind variable's last value in this tab, as the desktop remembers them; empty is NULL. */
    private val lastBinds = mutableMapOf<String, String>()

    /** The key strip is up (the editor has focus, the keyboard is shown): suggestions are asked for. */
    private var typing = false

    val steps = Undo()

    /** The desktop's suggestions for the caret; none on a Redis tab. */
    val suggest = Suggester(scope) { t, offset ->
        // Before a session (a file tab offline), keywords only; names come with the session.
        val s = session ?: return@Suggester keywordAnswer(t, offset, keywords)
        lost { client.call(Requests.complete(s.session, t, offset)) }
    }

    /** The engine's keywords, for [suggest] before the session: the screen sets them from `words`. */
    var keywords: Set<String> = emptySet()

    private val completes get() = typing && session?.engine != "redis"

    // ---- session

    /** The screen is showing: load the console's or file's text and open the session, unless they are. */
    fun show() {
        if ((console || file) && !state.loaded && !reading) read()
        if (state.conn == ConnState.NotConnected) open()
    }

    /** Leaving the screen: what was typed is saved now. */
    fun hide() {
        if (saving?.isActive == true) {
            saving?.cancel()
            scope.launch { save() }
        }
    }

    fun open(password: String? = null, sshSecret: String? = null) {
        if (state.conn == ConnState.Connecting || closed) return
        state = state.copy(conn = ConnState.Connecting, barError = null)
        scope.launch {
            val next = try {
                var s = client.call(Requests.sessionOpen(project, tab.connection, password, sshSecret))
                if (closed) {
                    client.call(Requests.sessionClose(s.session))
                    return@launch
                }
                txs[s.session] = Tx(s.manual, false)
                // The schema the tab had, after a restart or a connection switch.
                if (tab.schema.isNotEmpty() && s.schema != tab.schema) {
                    s = try {
                        client.call(Requests.sessionUse(s.session, tab.schema))
                    } catch (e: RemoteException) {
                        state = state.copy(barError = failure(e))
                        s
                    }
                }
                ConnState.Connected(s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                when (e.code) {
                    ErrorCode.PasswordRequired -> ConnState.NotConnected.also { onPrompt(false, null) }
                    ErrorCode.SshSecretRequired -> ConnState.NotConnected.also { onPrompt(true, password) }
                    ErrorCode.TooManySessions -> ConnState.Failed(str(R.string.query_too_many))
                    else -> ConnState.Failed(failure(e))
                }
            } catch (e: Exception) {
                ConnState.Failed(failure(e))
            }
            state = state.copy(conn = next)
        }
    }

    /** The desktop no longer has the session (it said `no_session`, or left it out of `session.list`). */
    private fun dropped() {
        session?.let { txs.drop(it.session) }
        state = state.copy(conn = ConnState.NotConnected)
    }

    /** After a reconnect: [sessions] are the ones the desktop still has. */
    fun reconcile(sessions: List<Session>) {
        val s = session ?: return
        if (sessions.none { it.session == s.session }) dropped()
    }

    /** The desktop lost the database connection behind [id]. */
    fun linkLost(id: Long, message: String) {
        if (session?.session != id) return
        txs.drop(id)
        state = state.copy(conn = ConnState.Failed(message))
    }

    private suspend fun <T> lost(call: suspend () -> T): T = try {
        call()
    } catch (e: RemoteException) {
        if (e.code == ErrorCode.NoSession) dropped()
        throw e
    }

    /** The sheet's schema on this connection: `session.use`. */
    fun use(schema: String) {
        val s = session ?: return
        bar {
            val next = lost { client.call(Requests.sessionUse(s.session, schema)) }
            state = state.copy(conn = ConnState.Connected(next))
            saved(tab.copy(schema = schema))
        }
    }

    /** After `USE x` (Redis `SELECT n`): the chip and the saved tab take the schema `session.list` reports. */
    private suspend fun followSchema(id: Long) {
        val now = client.call(Requests.sessionList()).sessions.firstOrNull { it.session == id } ?: return
        if (session?.session != id) return
        state = state.copy(conn = ConnState.Connected(now))
        if (now.schema.orEmpty() != tab.schema) saved(tab.copy(schema = now.schema.orEmpty()))
    }

    /** The sheet's other connection: this session closes and one opens there. */
    fun switchTo(c: Connection, schema: String?) {
        if (c.id == tab.connection) return schema?.let(::use) ?: Unit
        closeSession()
        saved(tab.copy(connection = c.id, environment = c.environment, schema = schema.orEmpty()))
        open()
    }

    private fun closeSession() {
        val s = session ?: return
        fetching?.cancel()
        txs.drop(s.session)
        state = state.copy(conn = ConnState.NotConnected)
        scope.launch { runCatching { client.call(Requests.sessionClose(s.session)) } }
    }

    /** Closing the tab: what was typed is saved, the session closes. */
    fun close() {
        closed = true
        saving?.cancel()
        fetching?.cancel()
        val s = session
        s?.let { txs.drop(it.session) }
        scope.launch {
            if (unsaved) save()
            if (s != null) runCatching { client.call(Requests.sessionClose(s.session)) }
        }
    }

    // ---- text

    /** Typing, a caret move, a key of the strip. */
    fun edit(v: TextFieldValue) = change(v, Step.Typing)

    private enum class Step { Typing, Single, Restore }

    private fun change(v: TextFieldValue, step: Step, now: Boolean = false) {
        val changed = v.text != text.text
        if (step != Step.Restore) steps.changed(text, v, step == Step.Single)
        text = v
        if (completes) suggest.changed(v, now)
        if (!changed) return
        split()
        unsaved = true
        saving?.cancel()
        saving = scope.launch {
            delay(if (console) CONSOLE_SAVE_MS else QUERY_SAVE_MS)
            save()
        }
    }

    /**
     * A query's text goes to the phone's tab list, and so does a file's until Save; a console's to the desktop,
     * unless it changed there.
     */
    private suspend fun save() {
        if (file) return keep()
        if (!console) {
            unsaved = false
            saved(tab.copy(text = text.text))
            return
        }
        if (!state.loaded || state.ask == QueryAsk.Stale) return
        write()
    }

    /** A file tab's text and what it was read as, into the phone's tab list. */
    private fun keep() {
        val b = base ?: return
        unsaved = false
        saved(tab.fileState(text.text, b, modified, str(R.string.unsaved_changes)))
    }

    /**
     * Writes the console or file; true when the computer took it. One write at a time, each with the time the
     * last one returned, and never cancelled once sent: typing on cancels the next save, not one the computer
     * is already writing, whose new time the following save needs. [overwrite]: whatever the computer has.
     */
    private suspend fun write(overwrite: Boolean = false): Boolean = withContext(NonCancellable) { writing.withLock { writeNow(if (overwrite) null else modified) } }

    private suspend fun writeNow(stamp: Long?): Boolean {
        val t = text.text
        return try {
            unsaved = false
            modified = client.call(
                if (file) Requests.filesWrite(project, tab.path, t, stamp) else Requests.consoleWrite(project, tab.connection, t, stamp),
            ).modified
            if (file) {
                base = t
                keep()
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteException) {
            unsaved = true
            state = when {
                e.code == ErrorCode.Stale -> state.copy(ask = QueryAsk.Stale)
                // Renamed or deleted on the computer since it was read.
                file && e.code == ErrorCode.NotFound -> state.copy(ask = QueryAsk.Gone)
                e.code == ErrorCode.TooLarge -> state.copy(barError = str(R.string.file_too_large_save))
                else -> state.copy(barError = failure(e))
            }
            false
        } catch (e: Exception) {
            unsaved = true
            state = state.copy(barError = failure(e))
            false
        }
    }

    /** The Save icon: `files.write` with the time it was read; [then] hears whether the computer took it. */
    fun saveFile(then: (Boolean) -> Unit = {}) {
        if (!file || !state.loaded || state.ask == QueryAsk.Stale) return then(false)
        saving?.cancel()
        scope.launch { then(write()) }
    }

    private fun read() {
        reading = true
        scope.launch {
            try {
                val r = client.call(if (file) Requests.filesRead(project, tab.path) else Requests.consoleRead(project, tab.connection))
                text = TextFieldValue(r.text)
                steps.clear()
                modified = r.modified
                unsaved = false
                if (file) {
                    base = r.text
                    keep()
                }
                state = state.copy(loaded = true, ask = null, barError = null, readError = null, gone = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                state = when {
                    file && e.code == ErrorCode.TooLarge -> state.copy(readError = str(R.string.file_too_large))
                    file && e.code == ErrorCode.NotFound -> state.copy(readError = str(R.string.file_gone), gone = true)
                    else -> state.copy(barError = failure(e))
                }
            } catch (e: Exception) {
                state = state.copy(barError = failure(e))
            } finally {
                reading = false
            }
        }
    }

    /** The stale question's Reload: the desktop's text replaces the phone's. */
    fun reload() {
        state = state.copy(ask = null, loaded = false)
        read()
    }

    /** The stale question's Overwrite: the phone's text replaces the desktop's. */
    fun overwrite() {
        state = state.copy(ask = null)
        scope.launch { write(overwrite = true) }
    }

    /** The open tab follows a rename in the Files root. */
    fun moved(path: String) = saved(tab.copy(path = path, name = nameOf(path)))

    // ---- Save as file…, Format, Insert at caret

    /** "Save as file…": the name dialog, the file's own name when it has one. */
    fun askSaveAs() {
        state = state.copy(ask = null, saveAs = NameEdit("", dir = false, text = if (file) nameOf(tab.path).removeSuffix(".sql") else ""))
    }

    fun editSaveAs(text: String) {
        state.saveAs?.let { state = state.copy(saveAs = it.copy(text = text, error = null)) }
    }

    fun cancelSaveAs() {
        state = state.copy(saveAs = null)
    }

    /** `files.create` at the project's root, then `files.write`; the tab becomes that file's tab. */
    fun saveAs() {
        val n = state.saveAs?.takeIf { !it.busy && it.text.isNotBlank() } ?: return
        val path = sqlName(n.text)
        val t = text.text
        state = state.copy(saveAs = n.copy(busy = true, error = null))
        scope.launch {
            try {
                client.call(Requests.filesCreate(project, path))
                modified = client.call(Requests.filesWrite(project, path, t)).modified
                saved(tab.copy(kind = TabKind.File, name = nameOf(path), path = path))
                base = t
                keep()
                state = state.copy(saveAs = null, loaded = true, readError = null, gone = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(saveAs = n.copy(busy = false, error = nameError(e, failure, str)))
            }
        }
    }

    /** Format: the selection, else the whole buffer, replaced by the desktop's `format` as one edit. */
    fun format(engine: String) {
        val v = text
        val range = formatRange(v)
        val src = v.text.substring(range.first, range.last + 1)
        if (src.isBlank()) return
        bar {
            val r = client.call(Requests.format(src, engine))
            if (text.text == v.text) change(formatted(text, range, r.text), Step.Single) // typed meanwhile: the answer is stale
        }
    }

    /** History's Insert at caret. */
    fun insert(s: String) = change(inserted(text, s), Step.Single)

    // ---- key strip

    /** The strip came up or went away. */
    fun typing(on: Boolean) {
        typing = on
        if (!on) strip = false
        if (completes) suggest.changed(text, now = true) else suggest.stop()
    }

    /** Asked for with Complete on a hardware keyboard, where no soft keyboard brings the strip up. */
    var strip by mutableStateOf(false)
        private set

    /** The Complete shortcut: the strip up and suggestions asked for now. */
    fun complete() {
        if (session?.engine == "redis") return
        strip = true
        if (typing) suggest.changed(text, now = true)
    }

    /** A chip: its `insert` over the word typed, the caret after it, and the next suggestions at once. */
    fun suggestion(item: CompleteItem) {
        val (range, _) = chips(suggest.answer, text) ?: return
        change(replaced(text, range, item.insert), Step.Single, now = true)
    }

    /** A key: Tab the indent setting, the rest their text. */
    fun key(k: SqlKey) = edit(keyed(text, if (k.text == "\t") SqlKey(k.label, indentText(settings().indent)) else k))

    fun undo() {
        steps.undo(text)?.let { change(it, Step.Restore) }
    }

    fun redo() {
        steps.redo(text)?.let { change(it, Step.Restore) }
    }

    private fun saved(next: OpenTab) {
        tab = next
        onSaved(next)
    }

    // ---- runs

    /** Where the desktop says the statements are, as index ranges into [splitOf]; behind while typing. */
    var statements by mutableStateOf<List<IntRange>>(emptyList())
        private set
    private var splitOf = ""
    private var splitting: Job? = null

    /** Asks the desktop for the statements 300 ms after the last change; also when the session opens. */
    fun split() {
        splitting?.cancel()
        splitting = scope.launch {
            delay(300)
            val s = session ?: return@launch
            val t = text.text
            val r = runCatching { client.call(Requests.querySplit(s.session, t)) }.getOrNull() ?: return@launch
            if (t != text.text) return@launch
            splitOf = t
            statements = r.statements.map { utf16Index(t, it[0]) until utf16Index(t, it[1]) }
        }
    }

    /** The run button beside statement [index]: that statement alone. */
    fun runAt(index: Int) {
        val s = session ?: return
        val range = statements.getOrNull(index) ?: return
        if (state.running || splitOf != text.text) return
        send(s, text.text.substring(range.first, range.last + 1), null, confirmed = false)
    }

    /** Run: the selection, else the statement under the caret; [file] runs the whole buffer. */
    fun run(file: Boolean = false) {
        val s = session ?: return
        if (state.running) return
        // With the statements known, the one at the caret is cut here: the last that starts before it, else the first.
        val caret = this.text.selection
        if (!file && caret.collapsed && statements.isNotEmpty() && splitOf == this.text.text) {
            val i = statements.indexOfLast { it.first <= caret.start }.coerceAtLeast(0)
            return runAt(i)
        }
        val (text, at) = if (file) this.text.text to null else runInput(this.text)
        if (text.isBlank()) return
        send(s, text, at, confirmed = false)
    }

    /** The confirm dialog's yes: the same call with `confirmed`. */
    fun confirmRun() {
        val s = session ?: return
        val (text, at) = asked ?: return
        send(s, text, at, confirmed = true)
    }

    fun dismissConfirm() {
        asked = null
        state = state.copy(confirm = null)
    }

    fun editBind(i: Int, value: String) {
        state = state.copy(binds = state.binds?.edit(i, value))
    }

    /** The bind dialog's Run: the same call with the values, which the tab keeps for the next run. */
    fun runBinds() {
        val s = session ?: return
        val ask = state.binds ?: return
        val (text, at, confirmed) = asked ?: return
        lastBinds += ask.fields
        send(s, text, at, confirmed, ask.values)
    }

    /** Cancel: nothing runs. */
    fun dismissBinds() {
        asked = null
        state = state.copy(binds = null)
    }

    /** `binds` is `{}` until the desktop names the values it needs; then the dialog's. */
    private fun send(s: Session, text: String, at: Int?, confirmed: Boolean, binds: Map<String, String?> = emptyMap()) {
        asked = Triple(text, at, confirmed)
        fetching?.cancel()
        state = state.started(now())
        scope.launch {
            state = try {
                val r = lost { client.call(Requests.queryRun(s.session, text, at, confirmed, binds)) }
                txs[s.session] = r.tx
                // New or dropped tables and columns: the desktop's catalog for this session is stale.
                if (r.statements.any { isDdl(it.text) }) scope.launch { runCatching { client.call(Requests.completeRefresh(s.session)) } }
                if (r.statements.any { changesSchema(it.text, s.engine) }) scope.launch { runCatching { followSchema(s.session) } }
                state.ran(r, now(), inline, settings().nullText, str(R.string.query_stopped), lastBinds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                state.runFailed(str(R.string.query_lost), now())
            } catch (e: Exception) {
                state.runFailed(failure(e), now())
            }
            fetch()
        }
    }

    /** Stop: `query.cancel`; the run answers with what ran, `stopped` set. */
    fun stop() {
        val s = session ?: return
        scope.launch {
            try {
                client.call(Requests.queryCancel(s.session))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (state.running) state = state.copy(runError = failure(e))
            }
        }
    }

    // ---- results

    fun showMessages(on: Boolean) {
        state = state.copy(messagesTab = on)
    }

    /** The selector: another result set of the run. */
    fun pick(i: Int) {
        val set = state.sets.getOrNull(i) ?: return
        fetching?.cancel()
        state = state.copy(shown = i, page = pageOf(set.set, settings().nullText), cell = null)
        fetch()
    }

    fun openBlock(s: Statement) {
        fetching?.cancel()
        state = state.openBlock(s, settings().nullText)
        fetch()
    }

    fun closePanel() {
        state = state.copy(panel = false, cell = null)
    }

    fun clear() {
        fetching?.cancel()
        state = state.cleared()
    }

    /** The grid shows rows [first]..[last]. */
    fun visible(first: Int, last: Int) {
        visible = first..last
        fetch()
    }

    /** `query.rows` until the visible rows are loaded; `no_result` keeps what is shown and says so. */
    private fun fetch() {
        val result = state.page?.result ?: return
        if (fetching?.isActive == true) return
        fetching = scope.launch {
            while (true) {
                val p = state.page?.takeIf { it.result == result && !it.gone } ?: break
                val want = nextSlice(visible.first, visible.last, p.window, p.endAt) ?: break
                val r = try {
                    lost { client.call(Requests.queryRows(result, want.first, want.last - want.first + 1)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteException) {
                    state = if (e.code == ErrorCode.NoResult) state.copy(page = p.copy(gone = true, endAt = p.window.to))
                    else state.copy(runError = failure(e))
                    break
                } catch (e: Exception) {
                    state = state.copy(runError = failure(e))
                    break
                }
                val cur = state.page?.takeIf { it.result == result } ?: break
                state = state.copy(
                    page = cur.copy(
                        window = merge(cur.window, r, visible.first, visible.last),
                        endAt = (if (r.end || r.rows.isEmpty()) r.from + r.rows.size else null) ?: cur.endAt,
                        extent = maxOf(cur.extent, r.from + r.rows.size),
                        capped = r.capped,
                    ),
                )
            }
        }
    }

    /** The cell viewer on a loaded cell; a cut one loads its first piece at once. */
    fun openCell(row: Int, column: Int) {
        val p = state.page ?: return
        val text = p.window.row(row)?.getOrNull(column)
        state = state.copy(cell = CellView(row, column, text, bytes = text?.toByteArray()?.size ?: 0))
        if (text != null && (row to column) in p.window.cut) piece(replace = true)
    }

    fun moreCell() = piece(replace = false)

    private fun piece(replace: Boolean) {
        val c = state.cell ?: return
        val result = state.page?.result ?: return
        if (c.loading) return
        val offset = if (replace) 0 else c.bytes
        state = state.copy(cell = c.copy(loading = true, error = null))
        scope.launch {
            val next = try {
                val p = lost { client.call(Requests.queryCell(result, c.row, c.column, offset)) }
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

    // ---- transaction

    /** Runs [block]; a failure shows under the second row. */
    private fun bar(block: suspend () -> Unit) = scope.launch {
        try {
            block()
            state = state.copy(barError = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state = state.copy(barError = failure(e))
        }
    }

    /** The Tx sheet: `tx.mode`; Auto with changes pending asks to commit or roll back first. */
    fun setMode(manual: Boolean) {
        val s = session ?: return
        scope.launch {
            try {
                txs[s.session] = lost { client.call(Requests.txMode(s.session, manual)) }
                session?.let { state = state.copy(conn = ConnState.Connected(it.copy(manual = manual)), barError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                state = if (e.code == ErrorCode.TransactionOpen) state.copy(ask = QueryAsk.SwitchAuto) else state.copy(barError = failure(e))
            } catch (e: Exception) {
                state = state.copy(barError = failure(e))
            }
        }
    }

    fun ask(a: QueryAsk?) {
        state = state.copy(ask = a)
    }

    fun commit() = end(commit = true)

    /** The roll back question's yes. */
    fun rollback() = end(commit = false)

    /** The switch-to-Auto question: commit or roll back, then Auto. */
    fun settle(commit: Boolean) = end(commit, then = { setMode(false) })

    /** Closing the tab with a transaction open: commit or roll back first; [then] hears whether it ended. */
    fun finish(commit: Boolean, then: (Boolean) -> Unit) {
        val s = session ?: return then(true)
        scope.launch {
            val ok = try {
                txs[s.session] = lost { client.call(if (commit) Requests.txCommit(s.session) else Requests.txRollback(s.session)) }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(barError = failure(e))
                false
            }
            then(ok)
        }
    }

    private fun end(commit: Boolean, then: () -> Unit = {}) {
        val s = session ?: return
        state = state.copy(ask = null)
        bar {
            txs[s.session] = lost { client.call(if (commit) Requests.txCommit(s.session) else Requests.txRollback(s.session)) }
            then()
        }
    }

    private companion object {
        const val QUERY_SAVE_MS = 500L
        const val CONSOLE_SAVE_MS = 1_000L
    }
}
