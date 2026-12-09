package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.PendingRow
import io.github.lamka02sk.deadlock.remote.RowId
import io.github.lamka02sk.deadlock.remote.Rows
import io.github.lamka02sk.deadlock.ui.components.RowEdit

// The data grid's pure logic: which rows to ask for, which to keep, how wide a column is.

/** Rows asked for at a time. */
const val PAGE = 100

/** Rows kept on the phone at most; the desktop holds the rest, so asking again is cheap. */
const val KEEP = 2_000

/** Skeleton rows shown after the last loaded row while the end is not known. */
const val SKELETON = 20

/** Rows loaded beyond the visible ones in each direction, so a slow scroll never sees a skeleton. */
private const val MARGIN = PAGE / 2

/** The loaded rows `[from, from + rows.size)` and their cut cells as (row, column), both absolute. */
data class Window(
    val from: Int = 0,
    val rows: List<List<String?>> = emptyList(),
    val cut: Set<Pair<Int, Int>> = emptySet(),
) {
    val to get() = from + rows.size

    fun row(i: Int): List<String?>? = rows.getOrNull(i - from)

    companion object {
        fun of(s: Rows) = Window(s.from, s.rows, s.cut.map { (r, c) -> s.from + r to c }.toSet())
    }
}

/**
 * The slice to ask for so the visible rows `[first, last]` and a margin around them are loaded,
 * or null when they are (or nothing follows [endAt]). Below the window it continues from its end, above it
 * fills back to its start, and after a jump past both it starts afresh at the visible rows.
 */
fun nextSlice(first: Int, last: Int, w: Window, endAt: Int?): IntRange? {
    val lo = (first - MARGIN).coerceAtLeast(0)
    var hi = last + MARGIN
    if (endAt != null) hi = hi.coerceAtMost(endAt - 1)
    if (hi < lo) return null
    val jumped = w.rows.isEmpty() || lo > w.to || hi < w.from
    return when {
        jumped -> lo until lo + PAGE
        hi >= w.to && (endAt == null || w.to < endAt) -> w.to until w.to + PAGE
        lo < w.from -> (w.from - PAGE).coerceAtLeast(0) until w.from
        else -> null
    }
}

/**
 * [s] joined to [w] when they touch or overlap (the slice wins), else [s] alone; then trimmed to [KEEP]
 * rows around the visible centre, dropping the far side.
 */
fun merge(w: Window, s: Rows, first: Int, last: Int): Window {
    val add = Window.of(s)
    val joined = if (w.rows.isEmpty() || add.from > w.to || add.to < w.from) add else {
        val from = minOf(w.from, add.from)
        val to = maxOf(w.to, add.to)
        Window(
            from,
            List(to - from) { i -> add.row(from + i) ?: w.row(from + i)!! },
            w.cut.filter { (r, _) -> r < add.from || r >= add.to }.toSet() + add.cut,
        )
    }
    if (joined.rows.size <= KEEP) return joined
    val centre = (first + last) / 2
    val from = (centre - KEEP / 2).coerceIn(joined.from, joined.to - KEEP)
    return Window(
        from,
        joined.rows.subList(from - joined.from, from - joined.from + KEEP).toList(),
        joined.cut.filter { (r, _) -> r >= from && r < from + KEEP }.toSet(),
    )
}

/** Items in the grid: every row up to the end when it is known, else the furthest seen plus skeletons. */
fun gridCount(w: Window, endAt: Int?, extent: Int) = endAt ?: (maxOf(extent, w.to) + SKELETON)

/**
 * The desktop's pending edits laid over the grid. Loaded rows are keyed by their absolute index, so a mark
 * outlives the window dropping and reloading the row; added rows follow the [base] table rows in the desktop's order.
 */
class Overlay(pending: Pending, val base: Int) {
    private val loaded = pending.rows.mapNotNull { r -> r.row.loaded?.let { it to r } }.toMap()
    val added = pending.rows.filter { it.row.added != null }
    val count get() = base + added.size

    fun edit(i: Int): PendingRow? = if (i >= base) added.getOrNull(i - base) else loaded[i]

    fun edit(id: RowId): PendingRow? = id.loaded?.let { loaded[it] } ?: added.firstOrNull { it.row == id }

    fun id(i: Int): RowId? = if (i >= base) added.getOrNull(i - base)?.row else RowId.loaded(i)

    /** Item [i]'s cells: an added row's own, a loaded row's with its edits in, null while it is not loaded. */
    fun cells(w: Window, i: Int, columns: Int): List<String?>? {
        val p = edit(i)
        if (i >= base) return p?.let { r -> List(columns) { c -> r.cells.firstOrNull { it.column == c }?.value?.text } }
        val row = w.row(i) ?: return null
        if (p == null || p.cells.isEmpty()) return row
        return row.mapIndexed { c, t -> p.cells.firstOrNull { it.column == c }.let { if (it != null) it.value.text else t } }
    }

    /** How the grid marks item [i]: changed cells only on a modified row, `default` wherever the desktop fills it. */
    fun mark(i: Int): RowEdit? = edit(i)?.let { r ->
        RowEdit(
            r.mark,
            if (r.mark == "M") r.cells.map { it.column }.toSet() else emptySet(),
            r.cells.filter { it.default }.map { it.column }.toSet(),
        )
    }
}

// shortcut: widths from character counts at the default font scale, not measured text; measure with
// TextMeasurer if real devices show clipped headers.
private const val CELL_CHAR_DP = 7.5f // JetBrains Mono at 12.5 sp: 0.6 em per character
private const val HEAD_CHAR_DP = 7f // Inter 500 at 12 sp, an average character
private const val CELL_PAD_DP = 20

const val MIN_COLUMN_DP = 72
const val MAX_COLUMN_DP = 280

/** A column's width in dp from its header and the first slice's cells, clamped to [MIN_COLUMN_DP]..[MAX_COLUMN_DP]. */
fun columnWidth(header: String, key: Boolean, cells: List<String?>, nullText: String): Int {
    val head = header.length * HEAD_CHAR_DP + if (key) 20 else 0
    val body = cells.maxOfOrNull { (it ?: nullText).length } ?: 0
    return (maxOf(head, body * CELL_CHAR_DP) + CELL_PAD_DP).toInt().coerceIn(MIN_COLUMN_DP, MAX_COLUMN_DP)
}

private val numeric = Regex(
    """^((tiny|small|medium|big)?int|integer|(small|big)?serial|dec|decimal|numeric|fixed|float|double|real|number|binary_float|binary_double|""" +
        """long|longlong|newdecimal|tiny|short|int24|int[248]|float[48]|serial[248]|oid|money)\b""",
)

/**
 * Integer, decimal and float types are right-aligned; MySQL's wire names (`LONG`, `NEWDECIMAL`) and PostgreSQL's
 * (`int4`, `float8`, `numeric`) too, but not arrays of them (`int4[]`).
 */
fun isNumeric(type: String) = type.trim().lowercase().let { !it.endsWith("]") && numeric.containsMatchIn(it) }

/** A column name as the engine quotes it in an `order by`. */
fun quoteIdent(engine: String, name: String) =
    if (engine == "oracle" || engine == "postgres") "\"" + name.replace("\"", "\"\"") + "\"" else "`" + name.replace("`", "``") + "`"
