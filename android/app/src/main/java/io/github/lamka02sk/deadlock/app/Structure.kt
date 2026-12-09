package io.github.lamka02sk.deadlock.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lamka02sk.deadlock.remote.IndexPart
import io.github.lamka02sk.deadlock.remote.NewColumn
import io.github.lamka02sk.deadlock.remote.NewForeignKey
import io.github.lamka02sk.deadlock.remote.NewIndex
import io.github.lamka02sk.deadlock.remote.NewTable
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.StructureAction
import io.github.lamka02sk.deadlock.remote.StructureColumn
import io.github.lamka02sk.deadlock.remote.StructurePreview
import io.github.lamka02sk.deadlock.remote.StructureResult
import io.github.lamka02sk.deadlock.remote.TableName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ---- Preview, then apply: one flow for every change the desktop builds into SQL.

/**
 * What a change will run, as its form shows it: the desktop's [statements] and [hints] (null statements while
 * the first preview loads), or [invalid] in their place (a `bad_value`, or why the preview failed).
 * [failed] is a refused apply (`bad_sql` with the database's message); the form stays.
 */
data class Plan(
    val statements: List<String>? = null,
    val hints: List<String> = emptyList(),
    val invalid: String? = null,
    val loading: Boolean = false,
    val failed: String? = null,
    val applying: Boolean = false,
    /** The confirm dialog is open. */
    val confirming: Boolean = false,
) {
    val ready get() = statements != null && invalid == null && !loading && !applying
}

/**
 * A statement as a plan shows it, ended with a semicolon. An object's preview is a whole script that already
 * ends with one (or with a PL/SQL block's `/`) and a newline: it gets no second one on a line of its own.
 */
fun terminated(sql: String): String = sql.trimEnd().let { if (it.endsWith(';') || it.endsWith('/')) it else "$it;" }

/**
 * Previews the change a form builds ([changed], [DEBOUNCE_MS] after the last edit; an answer for an older
 * change is dropped) and applies it: [submit] asks first when [ask] says so, [confirm] runs it. [apply]
 * handles the answer; a failure stays in [plan]. Time is the scope's clock. Phase 32b's editors reuse it with
 * their own calls.
 */
class Planner<A : Any>(
    private val scope: CoroutineScope,
    private val failure: (Throwable) -> String,
    private val preview: suspend (A) -> StructurePreview,
    private val apply: suspend (A) -> Unit,
    private val ask: (A, List<String>) -> Boolean,
    private val debounce: Long = DEBOUNCE_MS,
) {
    var plan by mutableStateOf(Plan())
        private set

    /** The change last asked about. */
    var wanted by mutableStateOf<A?>(null)
        private set

    private var job: Job? = null

    /** The form now builds [action] (null: nothing to preview yet); [now] skips the wait. */
    fun changed(action: A?, now: Boolean = false) {
        if (action == wanted && !now) return
        wanted = action
        job?.cancel()
        if (action == null) {
            plan = Plan()
            return
        }
        // The old SQL stays shown while the new one loads.
        plan = plan.copy(loading = true, failed = null)
        job = scope.launch {
            if (!now) delay(debounce)
            val next = try {
                val p = preview(action)
                Plan(p.statements, p.hints)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Plan(invalid = failure(e))
            }
            if (wanted == action) plan = next.copy(confirming = plan.confirming)
        }
    }

    /** A dialog that is the review itself (a drop, truncate, rename): preview at once with the dialog open. */
    fun review(action: A) {
        changed(action, now = true)
        plan = plan.copy(confirming = true)
    }

    /** The form's action button: the confirm dialog first when [ask] wants it, else run. */
    fun submit() {
        val a = wanted ?: return
        if (!plan.ready) return
        if (ask(a, plan.hints)) plan = plan.copy(confirming = true) else run(a)
    }

    /** The confirm dialog's action. */
    fun confirm() {
        val a = wanted ?: return
        if (plan.ready) run(a)
    }

    fun dismiss() {
        plan = plan.copy(confirming = false)
    }

    fun clear() {
        job?.cancel()
        wanted = null
        plan = Plan()
    }

    private fun run(a: A) {
        plan = plan.copy(confirming = false, applying = true, failed = null)
        job = scope.launch {
            try {
                apply(a)
                if (wanted == a) plan = plan.copy(applying = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (wanted == a) plan = plan.copy(applying = false, failed = failure(e))
            }
        }
    }

    companion object {
        const val DEBOUNCE_MS = 300L
    }
}

/** A drop or a truncate: the destructive buttons, and always a confirm. */
fun destructive(kind: String) = kind.startsWith("drop_") || kind == "truncate_table"

/** When a change asks before it runs: on Production, for a drop or truncate, and whenever the desktop warns. */
fun mustConfirm(production: Boolean, kind: String, hints: List<String>) = production || destructive(kind) || hints.isNotEmpty()

// ---- Structure actions from form state

/** What the Structure tab's forms hold while open. */
sealed interface StructureForm {
    /** Add column, or Edit column [edit] (its current name) starting from [base], `forms[i]`. */
    data class Column(val draft: NewColumn, val edit: String? = null, val base: NewColumn? = null) : StructureForm
    data class Index(val name: String = "", val kind: String = "index", val parts: List<IndexPart> = emptyList(), val picking: Boolean = false) : StructureForm
    data class ForeignKey(
        val name: String = "",
        val table: TableName? = null,
        val pairs: List<Pair<String, String>> = emptyList(),
        val onDelete: String = "",
        val onUpdate: String = "",
    ) : StructureForm
    data class Check(val name: String = "", val condition: String = "") : StructureForm
}

fun StructureForm.action(): StructureAction? = when (this) {
    is StructureForm.Column ->
        if (edit != null) StructureAction("modify_column", name = edit, column = draft) else StructureAction("add_column", column = draft)
    is StructureForm.Index -> StructureAction("add_index", index = NewIndex(name.trim(), kind, parts))
    is StructureForm.ForeignKey -> table?.let {
        StructureAction("add_foreign_key", key = NewForeignKey(name.trim(), pairs.map { p -> p.first }, it, pairs.map { p -> p.second }, onDelete, onUpdate))
    }
    is StructureForm.Check -> StructureAction("add_check", name = name.trim().ifEmpty { null }, condition = condition)
}

fun dropAction(kind: String, name: String) = StructureAction(kind, name = name)
fun renameAction(to: String) = StructureAction("rename_table", to = to.trim())
val TruncateAction = StructureAction("truncate_table")
val DropTableAction = StructureAction("drop_table")

/** Drop table, with the other tables' keys and the views on it when [cascade] (sent only when true). */
fun dropTableAction(cascade: Boolean) = if (cascade) DropTableAction.copy(cascade = true) else DropTableAction

fun createAction(t: NewTableDraft) = StructureAction(
    "create_table",
    table = NewTable(t.name.trim(), t.columns, t.primaryKey, OrNull(t.engine), OrNull(t.collation), t.comment),
)

/** A new column: [type] (the first of the engine's types), nullable, at the end. */
fun blankColumn(type: String) = NewColumn(
    name = "", data_type = type, length = "", nullable = true, default = "", auto_increment = false, comment = "",
    position = LAST, on_update = false, collation = OrNull(null), generated = OrNull(null), invisible = false,
    srid = OrNull(null), check = OrNull(null),
)

val LAST: JsonElement = JsonPrimitive("last")
val FIRST: JsonElement = JsonPrimitive("first")
fun after(column: String): JsonElement = JsonObject(mapOf("after" to JsonPrimitive(column)))

/** [list] with item [i] moved [by] places, clamped to the ends. */
fun <T> moved(list: List<T>, i: Int, by: Int): List<T> {
    val to = (i + by).coerceIn(0, list.lastIndex)
    if (i !in list.indices || to == i) return list
    return list.toMutableList().apply { add(to, removeAt(i)) }
}

/** The column's place after moving it one up or down in [names] (the table's column order). */
fun movedPosition(names: List<String>, name: String, by: Int): JsonElement? {
    val i = names.indexOf(name)
    val to = i + by
    if (i < 0 || to !in names.indices) return null
    val rest = names - name
    return if (to == 0) FIRST else after(rest[to - 1])
}

// ---- Type families, for the fields the column form shows

private fun base(type: String) = type.trim().lowercase().substringBefore('(').substringBefore(' ')

fun isTextType(type: String) = base(type).let { it.contains("char") || it.contains("text") || it == "enum" || it == "set" }
fun isIntType(type: String) = base(type).let { it.endsWith("int") || it == "integer" }
fun isTimeType(type: String) = base(type) == "datetime" || base(type) == "timestamp"

/** Prefix length applies to string and blob columns. */
fun takesPrefix(type: String) = base(type).let { it.contains("char") || it.contains("text") || it.contains("blob") || it.contains("binary") }

// ---- Structure tab state

/** The table's structure as the tab shows it; [refs] are referenced tables' structures, [tables] the schema's tables. */
data class StructureState(
    val structure: StructureResult? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val lists: io.github.lamka02sk.deadlock.remote.ListsResult? = null,
    val form: StructureForm? = null,
    /** An index, foreign key or check row's actions: its drop kind and name. */
    val menu: Pair<String, String>? = null,
    val tables: List<String>? = null,
    val refs: Map<String, StructureResult> = emptyMap(),
)

/** "not null, default 'new', auto increment" under a column's name. */
fun columnNotes(c: StructureColumn, words: ColumnWords): String = buildList {
    add(if (c.nullable) words.nullable else words.notNull)
    c.default.value?.let { add(words.default(it)) }
    c.generated.value?.let { add(words.generated(it.expression)) }
    val extra = c.extra.lowercase()
    if ("auto_increment" in extra) add(words.autoIncrement)
    // PostgreSQL: `generated by default as identity`.
    if ("identity" in extra) add(words.identity)
    c.on_update.value?.let { add(words.onUpdate(it)) }
    if (c.comment.isNotEmpty()) add(c.comment)
}.joinToString(", ")

/** The words of [columnNotes], from strings.xml. */
class ColumnWords(
    val nullable: String,
    val notNull: String,
    val autoIncrement: String,
    val default: (String) -> String,
    val generated: (String) -> String,
    val onUpdate: (String) -> String,
    val identity: String = autoIncrement,
)

/** "status desc, note(4)": an index's parts. */
fun indexParts(parts: List<IndexPart>) = parts.joinToString(", ") { p ->
    p.column + (p.prefix.value?.let { "($it)" } ?: "") + if (p.descending) " desc" else ""
}

// ---- New table

/** The New table form. [pk] is the primary key in key order; [editing] the column form's row (-1 adds one). */
data class NewTableDraft(
    val connection: String,
    val schema: String,
    val name: String = "",
    val columns: List<NewColumn> = emptyList(),
    val primaryKey: List<String> = emptyList(),
    val engine: String? = null,
    val collation: String? = null,
    val comment: String = "",
    val editing: Int? = null,
    val column: NewColumn? = null,
    val picking: Boolean = false,
    val review: Boolean = false,
)

/** A primary key column added at the end, or taken out. */
fun togglePk(pk: List<String>, name: String) = if (name in pk) pk - name else pk + name

/** The column form's Done: [column] replaces row [i] (or is added), and the key follows a renamed column. */
fun NewTableDraft.saveColumn(i: Int, column: NewColumn): NewTableDraft {
    val c = column.copy(position = LAST) // the list order is the column order
    if (i !in columns.indices) return copy(columns = columns + c, editing = null, column = null)
    val old = columns[i].name
    return copy(
        columns = columns.mapIndexed { j, x -> if (j == i) c else x },
        primaryKey = primaryKey.map { if (it == old) c.name else it },
        editing = null, column = null,
    )
}

fun NewTableDraft.removeColumn(i: Int): NewTableDraft {
    val gone = columns.getOrNull(i) ?: return this
    return copy(columns = columns - gone, primaryKey = primaryKey - gone.name, editing = null, column = null)
}

// ---- What reloads after an apply

/**
 * After a change applied: [structure] takes the answer's structure, [data] reopens the table's Data view (the
 * columns may have changed), [tree] reloads the browser, [close] closes the tab (a drop), [renamed] moves it.
 * `complete.refresh` runs after every kind.
 */
data class Reload(
    val structure: Boolean = true,
    val data: Boolean = true,
    val tree: Boolean = false,
    val close: Boolean = false,
    val renamed: String? = null,
    val open: String? = null,
)

fun reloadAfter(a: StructureAction): Reload = when (a.kind) {
    "drop_table" -> Reload(structure = false, data = false, tree = true, close = true)
    "rename_table" -> Reload(data = false, tree = true, renamed = a.to)
    "create_table" -> Reload(data = false, tree = true, open = a.table?.name?.trim())
    else -> Reload()
}

/**
 * A table's Rename, Truncate or Drop dialog: [kind] is the action's, [to] the new name as typed. [cascade] is the
 * drop's Cascade, offered on PostgreSQL ([engine]).
 */
data class TableAsk(
    val connection: String,
    val session: Long,
    val schema: String,
    val table: String,
    val kind: String,
    val to: String = "",
    val engine: String = "",
    val cascade: Boolean = false,
)

/** How many members an `enum(…)` or `set(…)` type lists (quotes doubled inside), or null for any other type. */
fun members(type: String): Int? {
    val t = type.trim()
    val head = t.substringBefore('(').lowercase()
    if ((head != "enum" && head != "set") || '(' !in t) return null
    var n = 1
    var quoted = false
    var i = t.indexOf('(') + 1
    while (i < t.length) {
        val ch = t[i]
        when {
            ch == '\'' && quoted && t.getOrNull(i + 1) == '\'' -> i++
            ch == '\'' -> quoted = !quoted
            ch == ',' && !quoted -> n++
            ch == ')' && !quoted -> break
        }
        i++
    }
    return n
}
