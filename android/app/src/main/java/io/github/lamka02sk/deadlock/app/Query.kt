package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.remote.Confirm
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.ResultSet
import io.github.lamka02sk.deadlock.remote.Run
import io.github.lamka02sk.deadlock.remote.Statement
import io.github.lamka02sk.deadlock.remote.Tx

// Query and console tabs: the state their screen reads, and the pure logic around it.

/** UTF-16 units and UTF-8 bytes of the character at [i]: a surrogate pair is 2 units and 4 bytes. */
private fun charAt(text: String, i: Int): Pair<Int, Int> {
    val ch = text[i]
    return when {
        ch.code < 0x80 -> 1 to 1
        ch.code < 0x800 -> 1 to 2
        Character.isHighSurrogate(ch) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> 2 to 4
        else -> 1 to 3
    }
}

/** The UTF-8 byte offset of UTF-16 index [index] in [text]: `query.run`'s `at`. */
fun utf8Offset(text: String, index: Int): Int {
    val end = index.coerceIn(0, text.length)
    var bytes = 0
    var i = 0
    while (i < end) {
        val (units, size) = charAt(text, i)
        bytes += size
        i += units
    }
    return bytes
}

/** The UTF-16 index of UTF-8 byte offset [bytes] in [text]; an offset inside a character gives that character's start. */
fun utf16Index(text: String, bytes: Int): Int {
    var at = 0
    var i = 0
    while (i < text.length) {
        val (units, size) = charAt(text, i)
        if (at + size > bytes) return i
        at += size
        i += units
    }
    return text.length
}

/** What Run sends: the selection when there is one, else the whole text and the caret's byte offset. */
fun runInput(value: TextFieldValue): Pair<String, Int?> {
    val s = value.selection
    return if (s.collapsed) value.text to utf8Offset(value.text, s.start)
    else value.text.substring(s.min, s.max) to null
}

/** Each session's transaction as its last answer told it; every tab on one session reads the same entry. */
class Transactions {
    private val bySession = mutableStateMapOf<Long, Tx>()

    operator fun get(session: Long?): Tx? = session?.let { bySession[it] }

    operator fun set(session: Long, tx: Tx) {
        bySession[session] = tx
    }

    fun drop(session: Long) {
        bySession.remove(session)
    }
}

/** Submitted or run in Manual mode and not committed yet. */
val Tx?.uncommitted get() = this != null && manual && open

/** A result set with the statement that made it. */
data class PanelSet(val statement: Statement, val set: ResultSet)

/** The panel's grid: [result] pages with `query.rows`; [gone] when the desktop stopped it (`no_result`). */
data class ResultPage(
    val result: Long?,
    val window: Window,
    val endAt: Int?,
    val extent: Int,
    val capped: Boolean,
    val widths: List<Int>,
    val gone: Boolean = false,
) {
    /** The rows shown are all there will be: say "Run again to load more rows." */
    val stopped get() = gone || (capped && endAt != null)
}

fun pageOf(set: ResultSet, nullText: String): ResultPage {
    val r = set.rows
    val rows = r?.rows.orEmpty()
    val window = r?.let { Window.of(it) } ?: Window()
    return ResultPage(
        set.result, window,
        endAt = if (r == null || r.end || rows.isEmpty()) window.to else null,
        extent = window.to, capped = r?.capped == true,
        widths = set.columns.mapIndexed { i, c -> columnWidth(c.name, false, rows.map { it.getOrNull(i) }, nullText) },
    )
}

/** One line of Messages: a statement that ran (with the time it finished), or a note: "Stopped.", or an [error]. */
data class Message(val at: Long, val statement: Statement? = null, val note: String? = null, val error: Boolean = false)

/** A question the tab asks before it acts. */
sealed interface QueryAsk {
    data object Rollback : QueryAsk

    /** `tx.mode` to Auto answered `transaction_open`: commit or roll back first. */
    data object SwitchAuto : QueryAsk

    /** `console.write` or `files.write` answered `stale`. */
    data object Stale : QueryAsk

    /** `files.write` answered `not_found`: the file was renamed or deleted on the computer. */
    data object Gone : QueryAsk
}

const val MAX_BLOCKS = 100
const val MAX_MESSAGES = 200

/**
 * What a query or console tab shows. [conn] is the tab's own session. The panel shows [sets] (the last one
 * by default) and [last], the run's last statement, for the summary; inline tabs keep [blocks] instead.
 */
data class QueryState(
    val conn: ConnState = ConnState.NotConnected,
    val running: Boolean = false,
    /** When the run started, on the clock the tab was given. */
    val startedAt: Long = 0,
    val confirm: Confirm? = null,
    /** The bind-variable dialog, asked after [confirm]. */
    val binds: BindAsk? = null,
    val sets: List<PanelSet> = emptyList(),
    val shown: Int = -1,
    val page: ResultPage? = null,
    val last: Statement? = null,
    val blocks: List<Statement> = emptyList(),
    val messages: List<Message> = emptyList(),
    /** A run that could not start or did not finish: `busy`, the lost link. */
    val runError: String? = null,
    /** A failed transaction or schema call, under the second row. */
    val barError: String? = null,
    val cell: CellView? = null,
    val messagesTab: Boolean = false,
    /** An inline tab showing a block in the panel. */
    val panel: Boolean = false,
    val ask: QueryAsk? = null,
    /** The console's or file's text came from the desktop. */
    val loaded: Boolean = true,
    /** The file could not be opened: too large, or [gone]. */
    val readError: String? = null,
    val gone: Boolean = false,
    /** The "Save as file…" name dialog. */
    val saveAs: NameEdit? = null,
) {
    val session get() = (conn as? ConnState.Connected)?.session
    val shownSet get() = sets.getOrNull(shown)
}

/** A file tab's text needs no session: it is read, edited and saved through `files.*`. Console and query tabs show their text once connected. */
fun showsText(kind: TabKind, conn: ConnState) = conn is ConnState.Connected || kind == TabKind.File

/** The run sent, waiting for its answer. */
fun QueryState.started(now: Long) = copy(running = true, startedAt = now, confirm = null, binds = null, runError = null)

/** The bind-variable dialog: each name with its value as typed; an empty value binds NULL, as on the desktop. */
data class BindAsk(val fields: List<Pair<String, String>>) {
    /** What `query.run` sends: every name, empty as null. */
    val values: Map<String, String?> get() = fields.associate { (n, v) -> n to v.ifEmpty { null } }

    fun edit(i: Int, value: String) = copy(fields = fields.mapIndexed { j, f -> if (j == i) f.first to value else f })
}

/** The dialog for [names], each filled with the value the tab last ran it with. */
fun bindAsk(names: List<String>, last: Map<String, String>) = BindAsk(names.map { it to (last[it] ?: "") })

/** Oracle's `NAME` reads `:NAME`; PostgreSQL's `$1` as it is. */
fun bindLabel(name: String) = if (name.startsWith("$")) name else ":$name"

/** Result sets with columns, in run order: the panel's selector. */
fun panelSets(statements: List<Statement>) =
    statements.flatMap { s -> s.results.filter { it.columns.isNotEmpty() }.map { PanelSet(s, it) } }

/** The panel on [sets], the last shown. */
fun QueryState.showing(sets: List<PanelSet>, last: Statement?, nullText: String) = copy(
    sets = sets, shown = sets.lastIndex, last = last, page = sets.lastOrNull()?.let { pageOf(it.set, nullText) },
    cell = null, messagesTab = false,
)

/**
 * `query.run`'s answer, at wall-clock [now]. A `confirm` means nothing ran: it is asked. Otherwise each
 * statement goes to Messages (stamped with when it finished) and to the panel, or to the blocks when [inline].
 */
fun QueryState.ran(
    r: Run, now: Long, inline: Boolean, nullText: String, stoppedText: String, lastBinds: Map<String, String> = emptyMap(),
): QueryState {
    r.confirm?.let { return copy(running = false, confirm = it) }
    r.binds?.let { return copy(running = false, binds = bindAsk(it, lastBinds)) }
    var finished = now - r.statements.sumOf { it.elapsed_ms }
    val log = r.statements.map { s -> finished += s.elapsed_ms; Message(finished, s) } +
        if (r.stopped) listOf(Message(now, note = stoppedText)) else emptyList()
    val next = copy(running = false, confirm = null, binds = null, runError = null, messages = (messages + log).takeLast(MAX_MESSAGES))
    return if (inline) next.copy(blocks = (blocks + r.statements).takeLast(MAX_BLOCKS))
    else next.showing(panelSets(r.statements), r.statements.lastOrNull(), nullText)
}

/** The run did not finish: [message] says why (another run is going, the link was lost). */
fun QueryState.runFailed(message: String, now: Long) = copy(
    running = false, runError = message, messages = (messages + Message(now, note = message, error = true)).takeLast(MAX_MESSAGES),
)

/** "Open in panel" on an inline block. */
fun QueryState.openBlock(s: Statement, nullText: String) = showing(panelSets(listOf(s)), s, nullText).copy(panel = true)

/** "Clear results": the blocks, the panel and its cell; Messages stay. */
fun QueryState.cleared() = copy(blocks = emptyList(), sets = emptyList(), shown = -1, page = null, last = null, cell = null, panel = false)

/** `Error 1142`, `ERROR 42P01` and the rest, from a MySQL, PostgreSQL or Oracle message; [null] when it carries no code. */
fun errorCode(message: String): Pair<String, String>? {
    // PostgreSQL: severity, SQLSTATE (five digits or capitals), message, as the desktop writes it.
    Regex("""^((?:ERROR|FATAL|PANIC) [0-9A-Z]{5}):\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(message)?.let { return it.groupValues[1] to it.groupValues[2] }
    val m = Regex("""^(?:ERROR|Error)\s*:?\s*(\d+)(?:\s*\([^)]*\))?\s*:?\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(message)
        ?: Regex("""^(ORA-\d+):\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(message)
        ?: return null
    val code = m.groupValues[1]
    return (if (code.startsWith("ORA")) code else "Error $code") to m.groupValues[2]
}

/** A connection in the Connection and schema sheet: [schemas] null while not loaded; [default] the connection's own. */
data class SheetConn(
    val connection: Connection,
    val version: String?,
    val schemas: NodeLoad?,
    val default: String? = null,
)

/** A query tab's next number: one past the highest "Query N" open. */
fun nextQueryNumber(tabs: List<OpenTab>, prefix: String) =
    (tabs.filter { it.kind == TabKind.Query }.mapNotNull { it.name.removePrefix(prefix).trim().toIntOrNull() }.maxOrNull() ?: 0) + 1

fun consoleTabId(connection: String) = "console:$connection"
