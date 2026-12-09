package io.github.lamka02sk.deadlock.app

import android.content.res.Resources
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.remote.HistoryEntry
import io.github.lamka02sk.deadlock.remote.HistoryFilter
import io.github.lamka02sk.deadlock.remote.Outcome
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// The History root: the state its screen reads, and the pure logic around it.

/** The filter chips; one is on at a time, as the canvas draws them. */
enum class HistoryMode { All, This, Failed }

/**
 * What the History root shows. [search] is null while the search field is closed. [from] is the query tab
 * the user came from (Insert at caret goes there), [connection] the connection of the tab or browser they came
 * from ("This connection"); both null when they came from elsewhere.
 */
data class HistoryState(
    val entries: List<HistoryEntry> = emptyList(),
    val more: Boolean = false,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val mode: HistoryMode = HistoryMode.All,
    val search: String? = null,
    val from: String? = null,
    val connection: String? = null,
    val detail: HistoryEntry? = null,
) {
    val filter get() = HistoryFilter(
        text = search?.trim().orEmpty(),
        connection = connection.takeIf { mode == HistoryMode.This },
        failed = mode == HistoryMode.Failed,
    )
}

/** A group heading: today, yesterday, or a date. */
sealed interface Day {
    data object Today : Day
    data object Yesterday : Day
    data class On(val date: LocalDate) : Day
}

fun dayOf(at: Long, now: Long, zone: ZoneId): Day {
    val date = Instant.ofEpochSecond(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (date) {
        today -> Day.Today
        today.minusDays(1) -> Day.Yesterday
        else -> Day.On(date)
    }
}

/** Entries (newest first, `at` in Unix seconds) under their day, at wall-clock [now] in [zone]. */
fun byDay(entries: List<HistoryEntry>, now: Long, zone: ZoneId): List<Pair<Day, List<HistoryEntry>>> =
    entries.groupBy { dayOf(it.at, now, zone) }.toList()

/** The meta line's result: "5 rows in 12 ms", "1 902 rows affected in 210 ms", "Error 1142". */
fun historyResult(o: Outcome, ms: Long, r: Resources): String {
    val t = ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    o.failed?.let { f -> return f.code ?: errorCode(f.message)?.first ?: r.getString(R.string.query_error) }
    o.rows?.let { rows ->
        return if (rows.more) r.getString(R.string.query_rows_more_in, grouped(rows.count), t)
        else r.getQuantityString(R.plurals.query_rows_in, rows.count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), grouped(rows.count), t)
    }
    val n = o.affected ?: 0
    return r.getQuantityString(R.plurals.query_affected_in, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), grouped(n), t)
}
