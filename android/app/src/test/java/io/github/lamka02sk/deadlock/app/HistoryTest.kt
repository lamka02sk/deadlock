package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.FailedOutcome
import io.github.lamka02sk.deadlock.remote.HistoryEntry
import io.github.lamka02sk.deadlock.remote.Outcome
import io.github.lamka02sk.deadlock.remote.RowsOutcome
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HistoryTest {
    private val zone = ZoneId.of("Europe/Bratislava")

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toEpochSecond()

    private fun entry(id: Long, at: Long) = HistoryEntry(id, at, "w", "warehouse", "select 1", 1, Outcome(affected = 0))

    @Test
    fun groupsByTodayYesterdayAndDate() {
        val now = at(2026, 11, 22, 16, 45) * 1000
        val entries = listOf(
            entry(5, at(2026, 11, 22, 16, 42)), entry(4, at(2026, 11, 22, 0, 1)),
            entry(3, at(2026, 11, 21, 23, 59)), entry(2, at(2026, 11, 21, 11, 5)),
            entry(1, at(2026, 11, 14, 9, 0)),
        )
        val groups = byDay(entries, now, zone)
        assertEquals(listOf(Day.Today, Day.Yesterday, Day.On(LocalDate.of(2026, 11, 14))), groups.map { it.first })
        assertEquals(listOf(listOf(5L, 4L), listOf(3L, 2L), listOf(1L)), groups.map { g -> g.second.map { it.id } })
        // Just after midnight, the evening before is yesterday.
        assertEquals(Day.Yesterday, dayOf(at(2026, 11, 22, 23, 50), at(2026, 11, 23, 0, 5) * 1000, zone))
    }

    @Test
    fun resultLineOfEachOutcome() {
        val r = RuntimeEnvironment.getApplication().resources
        assertEquals("5 rows in 12 ms", historyResult(Outcome(rows = RowsOutcome(5, false)), 12, r))
        assertEquals("1 row in 4 ms", historyResult(Outcome(rows = RowsOutcome(1, false)), 4, r))
        assertEquals("500+ rows in 38 ms", historyResult(Outcome(rows = RowsOutcome(500, true)), 38, r))
        assertEquals("${grouped(1902)} rows affected in 210 ms", historyResult(Outcome(affected = 1902), 210, r))
        assertEquals("Error 1142", historyResult(Outcome(failed = FailedOutcome("Error 1142", "UPDATE command denied")), 2, r))
        assertEquals("Error 1064", historyResult(Outcome(failed = FailedOutcome(message = "ERROR 1064 (42000): syntax")), 2, r))
        assertEquals("Error", historyResult(Outcome(failed = FailedOutcome(message = "connection reset")), 2, r))
    }
}
