package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.FilesState
import io.github.lamka02sk.deadlock.app.HistoryMode
import io.github.lamka02sk.deadlock.app.HistoryState
import io.github.lamka02sk.deadlock.app.NameEdit
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.QueryAsk
import io.github.lamka02sk.deadlock.app.QueryState
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.TabList
import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.FailedOutcome
import io.github.lamka02sk.deadlock.remote.FileEntry
import io.github.lamka02sk.deadlock.remote.HistoryEntry
import io.github.lamka02sk.deadlock.remote.Outcome
import io.github.lamka02sk.deadlock.remote.RowsOutcome
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.SettingsResult
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.ui.screens.CloseUnsavedDialog
import io.github.lamka02sk.deadlock.ui.screens.ComputerInfo
import io.github.lamka02sk.deadlock.ui.screens.FilesActions
import io.github.lamka02sk.deadlock.ui.screens.FilesScreen
import io.github.lamka02sk.deadlock.ui.screens.HistoryActions
import io.github.lamka02sk.deadlock.ui.screens.HistoryScreen
import io.github.lamka02sk.deadlock.ui.screens.QueryActions
import io.github.lamka02sk.deadlock.ui.screens.QueryLook
import io.github.lamka02sk.deadlock.ui.screens.QueryScreen
import io.github.lamka02sk.deadlock.ui.screens.SettingsScreen
import io.github.lamka02sk.deadlock.ui.screens.TabsScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.time.ZonedDateTime

/** Phase 29b-2: Files, file tabs, History and Settings → Safety, light and dark, at 412×915. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class FilesHistoryShotTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun files() = rule.shots(
        "files_tree" to { files(FILES) },
        "files_filter" to { files(FILES.copy(filter = "order")) },
        "files_menu" to { files(FILES.copy(menu = TOP)) },
        "files_rename" to { files(FILES.copy(rename = NameEdit(TOP.path, false, "top_customers"))) },
        "files_delete" to { files(FILES.copy(delete = TOP)) },
        "files_name_taken" to { files(FILES.copy(create = NameEdit("reports", false, "daily_revenue", error = "That name is taken."))) },
        "files_empty" to { files(FilesState(entries = emptyList())) },
    )

    @Test
    fun fileTab() = rule.shots(
        "file_unsaved" to { file(QUERY) },
        "file_stale" to { file(QUERY.copy(ask = QueryAsk.Stale)) },
        "file_offline" to { file(QueryState(conn = ConnState.Failed("database 127.0.0.1:5432: connection refused"))) },
        "file_close_unsaved" to {
            Box(Modifier.fillMaxSize()) {
                TabsScreen("shop-backend", TabList(listOf(FILE_TAB.copy(dirty = "Unsaved changes")), FILE_TAB.id), {}, {})
                CloseUnsavedDialog(FILE_TAB.name, {}, {}, {})
            }
        },
    )

    @Test
    fun history() = rule.shots(
        "history_list" to { history(HISTORY) },
        "history_search" to { history(HISTORY.copy(search = "stock", entries = ENTRIES.filter { "stock" in it.statement })) },
        "history_failed" to { history(HISTORY.copy(mode = HistoryMode.Failed, entries = ENTRIES.filter { it.outcome.failed != null })) },
        "history_detail" to { history(HISTORY.copy(detail = ENTRIES[3])) },
        "history_empty" to { history(HistoryState(loaded = true)) },
    )

    @Test
    fun settings() = rule.shots(
        "settings_safety" to {
            SettingsScreen(
                PhoneSettings(), ComputerInfo("100.64.0.5:47600", true, "Connected · Deadlock 0.1.6"), 5, false,
                {}, {}, {}, {}, {}, remember { ScrollState(Int.MAX_VALUE) },
                safety = SettingsResult(tx_manual = true, ask_dangerous = true, keep_history = true),
            )
        },
        "settings_clear_history" to {
            SettingsScreen(
                PhoneSettings(), ComputerInfo("100.64.0.5:47600", true, "Connected · Deadlock 0.1.6"), 5, false,
                {}, {}, {}, {}, {}, remember { ScrollState(Int.MAX_VALUE) },
                safety = SettingsResult(tx_manual = false, ask_dangerous = true, keep_history = true), askClear = true,
            )
        },
    )

    @Composable
    private fun files(state: FilesState) = FilesScreen(
        "shop-backend", state, setOf("reports/recent_orders.sql", "reports/top_customers.sql"), setOf("reports/recent_orders.sql"),
        "reports/recent_orders.sql", 5, null, FilesActions(),
    )

    @Composable
    private fun file(state: QueryState) = QueryScreen(
        FILE_TAB, state, Tx(true, false), { TextFieldValue(SQL, TextRange(SQL.indexOf("limit"))) },
        QueryLook(PhoneSettings(), inline = false, redis = false, dirty = true), 5, emptyList(), false, false, 0, null, QueryActions(),
    )

    @Composable
    private fun history(state: HistoryState) =
        HistoryScreen(state, mapOf("warehouse" to "production", "shop_prod" to "production"), canInsert = true, 5, null, HistoryActions(), now = NOW)

    private companion object {
        fun dir(p: String) = FileEntry(p, true, 0)
        fun file(p: String) = FileEntry(p, false, 0)

        val TOP = file("reports/top_customers.sql")

        val FILES = FilesState(
            entries = listOf(
                dir("migrations"), file("migrations/2026-11-01_add_refunds.sql"), file("migrations/2026-11-14_order_status.sql"),
                dir("reports"), file("reports/daily_revenue.sql"), file("reports/recent_orders.sql"), TOP,
                dir("scratch"), file("scratch/cleanup_sessions.sql"), file("scratch/seed.sql"), file("scratch/try.sql"),
            ),
            collapsed = setOf("scratch"),
        )

        val SQL = """
            |-- Paid and shipped orders from the last 7 days
            |select o.id, c.email, o.status,
            |       o.total, o.currency,
            |       o.created_at, o.shipped_at
            |from orders o
            |  join customers c on c.id = o.customer_id
            |where o.created_at >= now() - interval '7 days'
            |  and o.status in ('paid', 'shipped')
            |order by o.created_at desc
            |limit 500;
        """.trimMargin()

        val FILE_TAB = OpenTab("file:1", TabKind.File, "recent_orders.sql", "shop_prod", "production", schema = "public", path = "reports/recent_orders.sql")

        val SESSION = Session(
            1, "/home/me/Documents/Code/shop-backend", "shop_prod", "shop_prod", "mysql", "MySQL 8.4", false, "production",
            Capabilities(true, true, true, true, true, true), manual = true, schema = "public",
        )

        val QUERY = QueryState(conn = ConnState.Connected(SESSION))

        val zone: ZoneId = ZoneId.systemDefault()
        fun at(d: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 11, d, h, m, 0, 0, zone).toEpochSecond()
        val NOW = at(22, 16, 50) * 1000

        val ENTRIES = listOf(
            HistoryEntry(
                6, at(22, 16, 42), "warehouse", "warehouse",
                "select p.id, p.sku, p.name, s.quantity from products p join stock s on s.product_id = p.id where s.quantity < 10",
                12, Outcome(rows = RowsOutcome(5, false)),
            ),
            HistoryEntry(
                5, at(22, 16, 40), "warehouse", "warehouse", "update stock set quantity = 25 where product_id = 318", 2,
                Outcome(failed = FailedOutcome("Error 1142", "UPDATE command denied to user 'readonly' for table 'stock'")),
            ),
            HistoryEntry(4, at(22, 16, 39), "warehouse", "warehouse", "select count(*) from stock_moves where moved_at >= curdate()", 4, Outcome(rows = RowsOutcome(1, false))),
            HistoryEntry(
                3, at(21, 15, 42), "shop_prod", "shop_prod",
                "select o.id, c.email, o.status, o.total\nfrom orders o\n  join customers c on c.id = o.customer_id\nwhere o.status in ('paid', 'shipped')",
                38, Outcome(rows = RowsOutcome(214, false)),
            ),
            HistoryEntry(2, at(21, 11, 5), "shop_prod", "shop_prod", "delete from sessions where expires_at < now()", 210, Outcome(affected = 1902)),
            HistoryEntry(1, at(14, 9, 12), "shop_prod", "shop_prod", "select * from refunds order by created_at desc limit 50", 17, Outcome(rows = RowsOutcome(50, true))),
        )

        val HISTORY = HistoryState(entries = ENTRIES, loaded = true, connection = "warehouse")
    }
}
