package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.Change
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.CountResult
import io.github.lamka02sk.deadlock.remote.NullableText
import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.PendingCell
import io.github.lamka02sk.deadlock.remote.PendingRow
import io.github.lamka02sk.deadlock.remote.RowId
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.Hit
import io.github.lamka02sk.deadlock.remote.ObjectNode
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.View
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

// The state screens read, and the pure logic around it (unit-tested without Android).

/** The fields of the Pair form, as typed. */
data class PairForm(
    val address: String = "",
    val port: String = "47600",
    val code: String = "",
    val name: String = "",
    val invalid: Set<PairField> = emptySet(),
    val error: PairError? = null,
    val busy: Boolean = false,
)

enum class PairField { Address, Port, Code, Name }

fun PairForm.validate(): Set<PairField> = buildSet {
    if (!validHost(address.trim())) add(PairField.Address)
    if (port.toIntOrNull() !in 1..65535) add(PairField.Port)
    if (!Regex("\\d{6}").matches(code)) add(PairField.Code)
    if (name.isBlank()) add(PairField.Name)
}

private val ipv4 = Regex("""((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)""")
private val label = Regex("""[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?""")

/** An IPv4 or IPv6 address, or a host name (MagicDNS names like `desk.tail1234.ts.net` included). */
fun validHost(s: String): Boolean = when {
    s.isEmpty() || s.length > 253 -> false
    ':' in s -> Regex("[0-9A-Fa-f:.]+").matches(s) && s.count { it == ':' } in 2..7
    s.all { it.isDigit() || it == '.' } -> ipv4.matches(s)
    else -> s.trimEnd('.').split('.').all { label.matches(it) }
}

sealed interface PairError {
    data object Wrong : PairError
    data object Closed : PairError
    data object Unreachable : PairError
    data class Other(val message: String) : PairError
}

/** What a failed `pair()` means to the person holding the phone. */
fun pairError(e: Throwable): PairError = when {
    e is RemoteException && e.code == ErrorCode.BadCode -> PairError.Wrong
    e is RemoteException && e.code == ErrorCode.PairingClosed -> PairError.Closed
    e is RemoteException -> PairError.Other(e.message ?: e.code.wire)
    e is IOException || e is TimeoutCancellationException -> PairError.Unreachable
    else -> PairError.Other(e.message ?: e.toString())
}

/** One database connection's state on this phone. */
sealed interface ConnState {
    data object NotConnected : ConnState
    data object Connecting : ConnState
    data class Connected(val session: Session) : ConnState
    data class Failed(val message: String) : ConnState
}

/**
 * After a reconnect: the desktop's `session.list` is the truth for what is connected. Sessions it dropped
 * (the phone was away over 60 s) become not connected; ones it still has show as connected; rows that are
 * connecting or failed stay as they are.
 */
fun reconcile(states: Map<String, ConnState>, project: String, sessions: List<Session>): Map<String, ConnState> {
    val live = sessions.filter { it.project == project }.associate { it.connection to ConnState.Connected(it) }
    return states.filterValues { it !is ConnState.Connected } + live
}

/** The user in `mysql://user@host…`, or null. */
fun userOf(c: Connection): String? =
    c.address.substringAfter("://", "").substringBefore('/').takeIf { '@' in it }?.substringBefore('@')?.takeIf { it.isNotEmpty() }

/** A project path without the desktop user's home folder, as the canvas shows it. */
fun shortPath(path: String) = path.replace(Regex("""^(/home/[^/]+/|/Users/[^/]+/|[A-Za-z]:\\Users\\[^\\]+\\)"""), "")

fun engineLabel(engine: String) = when (engine) {
    "mysql" -> "MySQL"
    "mariadb" -> "MariaDB"
    "postgres" -> "PostgreSQL"
    "oracle" -> "Oracle"
    "redis" -> "Redis"
    else -> engine
}

/** A password (or SSH secret) the desktop asked for before it can open [connection]; for [tab]'s own session when set. */
data class Prompt(val connection: Connection, val ssh: Boolean, val password: String? = null, val tab: String? = null)

// Phone-only settings. Defaults are the canvas's selected values.
@Serializable
enum class ThemeMode { System, Light, Dark }

@Serializable
enum class Indent { Two, Four, Tab }

@Serializable
enum class KeywordCase { Lower, Upper, AsTyped }

@Serializable
enum class ResultsPlace { Inline, Panel }

@Serializable
data class PhoneSettings(
    val theme: ThemeMode = ThemeMode.System,
    val editorSize: Int = 13,
    val indent: Indent = Indent.Two,
    val keywords: KeywordCase = KeywordCase.Lower,
    val wrap: Boolean = false,
    val results: ResultsPlace = ResultsPlace.Panel,
    val rowsPerPage: Int = 500,
    val nullText: String = "null",
    /** Lock with fingerprint or screen lock: asked when the app opens and after [LOCK_AFTER_MS] away. */
    val lock: Boolean = false,
    /** Shortcuts the user rebound, by [Shortcut] name; the rest keep their defaults. */
    val keys: Map<String, Chord> = emptyMap(),
)

@Serializable
enum class TabKind { File, Table, Console, Object, Query }

/** One column to order a table by. */
@Serializable
data class Sort(val column: String, val desc: Boolean)

/**
 * An open work item. [dirty] is the change dot's label; a file's dot is grey, every other kind's amber.
 * A table tab also keeps its [schema], [filter] and [sort], so it opens the same after a restart; a query tab
 * its [schema] and [text], the scratch buffer kept on the phone. A file tab is a query tab bound to [path] in
 * the project; while it has unsaved changes it keeps them in [text], with [base] and [modified] as read.
 * An object tab keeps the object [ref] it edits (the template's for a [fresh] one, not created yet) and its
 * [draft] while it differs from the loaded definition. A table tab of a view or materialized view, opened from
 * its object tab's Data, is a [view]: it has no rename, truncate or drop.
 */
@Serializable
data class OpenTab(
    val id: String,
    val kind: TabKind,
    val name: String,
    val connection: String,
    val environment: String,
    val dirty: String? = null,
    val schema: String = "",
    val filter: String = "",
    val sort: Sort? = null,
    val text: String = "",
    val path: String = "",
    val base: String? = null,
    val modified: Long? = null,
    val ref: io.github.lamka02sk.deadlock.remote.ObjectRef? = null,
    val draft: io.github.lamka02sk.deadlock.remote.ObjectDraft? = null,
    val fresh: Boolean = false,
    val view: Boolean = false,
)

/** One table tab per connection, schema and table. */
fun tableTabId(connection: String, schema: String, table: String) = "table:$connection/$schema/$table"

@Serializable
data class TabList(val tabs: List<OpenTab> = emptyList(), val current: String? = null) {
    /** Adds [tab] unless one with its id is open, and makes it current either way. */
    fun open(tab: OpenTab) = TabList(if (tabs.any { it.id == tab.id }) tabs else tabs + tab, tab.id)

    fun close(id: String) = TabList(tabs.filter { it.id != id }, current.takeIf { it != id })

    fun update(id: String, change: (OpenTab) -> OpenTab) = copy(tabs = tabs.map { if (it.id == id) change(it) else it })
}

// ---- Table data

/** A cell open in the viewer: [text] so far (null for NULL), [more] while the desktop has the rest. */
data class CellView(
    val row: Int,
    val column: Int,
    val text: String?,
    val more: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    /** Bytes of [text] in UTF-8: the next piece's offset. */
    val bytes: Int = 0,
)

/**
 * The record sheet on one row. [cells] is the loaded row as it was when the sheet opened (all null for an
 * added row); [full] the editable text of cut and binary cells once `table.cell { edit }` loaded it.
 * [drafts] is text typed and not sent yet; [errors] a refused `table.set` per column, typed text kept.
 */
data class RecordView(
    val row: RowId,
    val number: Int,
    val cells: List<String?>,
    val focus: Int? = null,
    val drafts: Map<Int, String> = emptyMap(),
    val errors: Map<Int, String> = emptyMap(),
    val full: Map<Int, String> = emptyMap(),
    val loading: Set<Int> = emptySet(),
    val error: String? = null,
    /** Text a `table.set` is on its way with, per column, until it answers. */
    val sending: Map<Int, String> = emptyMap(),
) {
    /** What column [col] holds now: the pending edit, else the loaded text. */
    fun value(col: Int, edit: PendingRow?): PendingCell =
        edit?.cells?.firstOrNull { it.column == col }
            ?: PendingCell(col, NullableText(full[col] ?: cells.getOrNull(col)), false)

    /**
     * The draft of [col] still to send: not when it equals the value, nor when the same text is on its way
     * (leaving the field and the keyboard's Done both commit, so a second commit must not set it twice).
     */
    fun toSend(col: Int, edit: PendingRow?): String? =
        drafts[col]?.takeIf { it != value(col, edit).value.text && it != sending[col] }
}

/** The changes sheet: [statements] from `table.preview` (null while loading), a failed submit's [error]. */
data class ChangesView(
    val statements: List<Change>? = null,
    val error: String? = null,
    val submitting: Boolean = false,
)

/** A question the table tab asks before it acts. */
sealed interface Ask {
    /** Drop the pending changes; when [query], run the filter with [sort] after. */
    data class Discard(val query: Boolean = false, val sort: Sort? = null) : Ask
    data object Rollback : Ask
}

val NoPending = Pending(0, "", emptyList())

/** What a table tab shows. [view] is null until `table.open` answers. */
data class TableState(
    val view: View? = null,
    val opening: Boolean = false,
    val error: String? = null,
    val window: Window = Window(),
    val endAt: Int? = null,
    val extent: Int = 0,
    val capped: Boolean = false,
    val widths: List<Int> = emptyList(),
    val filter: String = "",
    val filterError: String? = null,
    val count: CountResult? = null,
    val counting: Boolean = false,
    val cell: CellView? = null,
    /** The desktop's pending edits, laid over the rows by [Overlay]; never inside [window]. */
    val pending: Pending = NoPending,
    val record: RecordView? = null,
    val changes: ChangesView? = null,
    val ask: Ask? = null,
    /** The desktop dropped the session with edits pending; said once, until the next edit or query. */
    val lost: Boolean = false,
) {
    /** Items in the grid's table part; added rows follow them. */
    val base get() = gridCount(window, endAt, extent)
    val overlay get() = Overlay(pending, base)
}

/**
 * The state after a new view answer (open, query, submit): rows, widths and pending start over, sheets close.
 * The transaction it may bring (only `table.apply`'s does) goes to the session's [Transactions] entry.
 */
fun TableState.opened(v: View): TableState {
    val r = v.rows
    return copy(
        view = v, opening = false, error = null,
        window = Window.of(r), endAt = if (r.end || r.rows.isEmpty()) r.from + r.rows.size else null,
        extent = r.from + r.rows.size, capped = r.capped,
        widths = v.columns.mapIndexed { i, c -> columnWidth(c.name, i in v.key, r.rows.map { it.getOrNull(i) }, "null") },
        count = null, counting = false, cell = null,
        pending = v.pending, record = null, changes = null, ask = null, lost = false,
    )
}

/** Whether Submit sends `confirmed`: the changes sheet is the review, so only Submit pressed there, on production. */
fun confirmSubmit(environment: String, inSheet: Boolean) = inSheet && environment == "production"

/**
 * The state after `table.apply` failed. `confirm_required` (Submit in the dock, on production) opens the sheet
 * as the review; any other failure shows its message there. The pending edits stay either way.
 */
fun TableState.submitFailed(e: Throwable, message: String): TableState {
    val confirm = e is RemoteException && e.code == ErrorCode.ConfirmRequired
    return copy(changes = ChangesView(changes?.statements, if (confirm) null else message))
}

/** The tab's change dot: "N pending changes" while edits are pending. */
fun OpenTab.withPending(count: Int, label: (Int) -> String) = copy(dirty = if (count > 0) label(count) else null)

/** "48 213" with the canvas's thin grouping. */
fun grouped(n: Long): String = "%,d".format(java.util.Locale.US, n).replace(',', ' ')

/** A size as the cell viewer's header shows it: 1.2 KB, 2.1 MB. */
fun byteSize(n: Int): String = byteSize(n.toLong())

fun byteSize(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> oneDecimal(n / 1024.0) + " KB"
    n < 1024L * 1024 * 1024 -> oneDecimal(n / (1024.0 * 1024)) + " MB"
    else -> oneDecimal(n / (1024.0 * 1024 * 1024)) + " GB"
}

private fun oneDecimal(x: Double) = "%.1f".format(java.util.Locale.US, x).removeSuffix(".0")

/**
 * A JSON object or array, pretty-printed with two-space indent and short arrays of plain values on one line,
 * as the canvas draws them; null for anything else (shown as text). Numbers keep their text: 2.50 stays 2.50.
 */
fun prettyJson(text: String): String? {
    val t = text.trim()
    if (!(t.startsWith("{") || t.startsWith("["))) return null
    val e = runCatching { Json.parseToJsonElement(t) }.getOrNull() ?: return null
    return if (e is JsonObject || e is JsonArray) buildString { pretty(e, "") } else null
}

// A JsonPrimitive prints as sent: strings quoted and escaped, numbers and literals verbatim.
private fun StringBuilder.pretty(e: JsonElement, indent: String) {
    val inner = "$indent  "
    when (e) {
        is JsonObject -> if (e.isEmpty()) append("{}") else {
            append("{\n")
            e.entries.forEachIndexed { i, (k, v) ->
                append(inner).append(JsonPrimitive(k)).append(": ")
                pretty(v, inner)
                append(if (i < e.size - 1) ",\n" else "\n")
            }
            append(indent).append('}')
        }
        is JsonArray -> {
            val flat = e.joinToString(", ", "[", "]")
            if (e.all { it is JsonPrimitive } && flat.length <= 60) append(flat) else {
                append("[\n")
                e.forEachIndexed { i, v ->
                    append(inner)
                    pretty(v, inner)
                    append(if (i < e.size - 1) ",\n" else "\n")
                }
                append(indent).append(']')
            }
        }
        else -> append(e.toString())
    }
}

// ---- Object browser

sealed interface NodeLoad {
    data object Loading : NodeLoad
    data class Failed(val message: String) : NodeLoad
    data class Loaded(val nodes: List<ObjectNode>) : NodeLoad
}

/**
 * One connection's object tree. [loads] holds what `tree.children` answered per path; nodes that came with
 * their children need no call. When the root lists schemas the chip picks [schema] and the tree starts there.
 */
data class BrowserState(
    val connection: Connection,
    val session: Session,
    val loads: Map<List<String>, NodeLoad> = emptyMap(),
    val open: Set<List<String>> = emptySet(),
    val schema: String? = null,
) {
    val root get() = loads[emptyList()]

    /** The schemas, or null when the root is something else (Redis keys) or not loaded. */
    val schemas: List<ObjectNode>?
        get() = (root as? NodeLoad.Loaded)?.nodes?.takeIf { n -> n.isNotEmpty() && n.all { it.kind == "database" } }

    /** Where the tree starts: the chosen schema, or the root. */
    val top: List<String> get() = if (schemas != null && schema != null) listOf(schema) else emptyList()

    fun children(path: List<String>, node: ObjectNode?): NodeLoad? =
        node?.children?.let { NodeLoad.Loaded(it) } ?: loads[path]
}

/** A row of the browser's tree. [count] is a loaded group's size; [load] the state of an open node's children. */
data class TreeItem(
    val path: List<String>,
    val node: ObjectNode,
    val depth: Int,
    val expandable: Boolean,
    val open: Boolean,
    val load: NodeLoad?,
    val count: Int?,
)

private val expandableKinds = setOf("group", "namespace", "database")

/** The tree as the list shows it, open nodes' children under them. */
fun BrowserState.items(): List<TreeItem> = buildList {
    fun walk(parent: List<String>, nodes: List<ObjectNode>, depth: Int) {
        for (n in nodes) {
            val path = parent + n.name
            val expandable = n.kind in expandableKinds
            val load = if (expandable) children(path, n) else null
            val open = expandable && path in open
            add(TreeItem(path, n, depth, expandable, open, if (open) load else null, (load as? NodeLoad.Loaded)?.nodes?.size))
            if (open && load is NodeLoad.Loaded) walk(path, load.nodes, depth + 1)
        }
    }
    (loads[top] as? NodeLoad.Loaded)?.let { walk(top, it.nodes, 0) }
}

/** The `kind` that `tree.definition` takes for a node: its own for tables and views, else its group's, singular. */
fun definitionKind(item: TreeItem): String = when (item.node.kind) {
    "table", "view" -> item.node.kind
    else -> item.path.getOrNull(item.path.size - 2)?.lowercase()?.let { g ->
        if (g.endsWith("ies")) g.dropLast(3) + "y" else g.removeSuffix("s")
    } ?: item.node.kind
}

// ---- Search

/** One connection's search: running, its hits, or why it failed. */
sealed interface ConnSearch {
    data object Running : ConnSearch
    data class Done(val hits: List<Hit>, val capped: Boolean) : ConnSearch
    data class Failed(val message: String) : ConnSearch
}

/** [scope] limits the search to one connection (opened from its browser); null searches every connected one. */
data class SearchState(val scope: String? = null, val text: String = "", val results: Map<String, ConnSearch> = emptyMap())

const val SEARCH_MIN = 2

/** An object with the columns that matched in it. */
data class ObjectHits(val name: String, val kind: String, val matched: Boolean, val columns: List<List<String>>)

data class GroupHits(val label: String, val objects: List<ObjectHits>)

data class SchemaHits(val schema: String, val groups: List<GroupHits>)

/** "Tables", "Views", "Materialized views", "Package bodies". */
fun groupLabel(kind: String): String {
    val k = kind.replaceFirstChar { it.uppercase() }
    return when {
        k.endsWith("y") -> k.dropLast(1) + "ies"
        k.endsWith("s") || k.endsWith("sh") || k.endsWith("ch") || k.endsWith("x") -> k + "es"
        else -> k + "s"
    }
}

/** Hits as the result list groups them: schema → group → object, a column hit under its table, in first-seen order. */
fun groupHits(hits: List<Hit>): List<SchemaHits> =
    hits.groupBy { it.schema }.map { (schema, inSchema) ->
        val byObject = LinkedHashMap<Pair<String, String>, ObjectHits>()
        for (h in inSchema) {
            val kind = if (h.kind == "column") "table" else h.kind
            val key = kind to h.name
            val o = byObject[key] ?: ObjectHits(h.name, kind, false, emptyList())
            byObject[key] = if (h.column != null) o.copy(columns = o.columns + listOf(h.column)) else o.copy(matched = true)
        }
        SchemaHits(schema, byObject.values.groupBy { groupLabel(it.kind) }.map { (label, objects) -> GroupHits(label, objects) })
    }

/** "shop_staging and erp", "a, b and c". */
fun joinNames(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names[0]
    else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
}
