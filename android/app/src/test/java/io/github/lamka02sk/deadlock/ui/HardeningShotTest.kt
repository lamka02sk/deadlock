package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.lamka02sk.deadlock.app.CellView
import io.github.lamka02sk.deadlock.app.Chord
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.QueryState
import io.github.lamka02sk.deadlock.app.Refusal
import io.github.lamka02sk.deadlock.app.Shortcut
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.TableState
import io.github.lamka02sk.deadlock.app.Window
import io.github.lamka02sk.deadlock.app.columnWidth
import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.Column
import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.Rows
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.remote.View
import io.github.lamka02sk.deadlock.ui.components.CloseTxDialog
import io.github.lamka02sk.deadlock.ui.screens.ComputerInfo
import io.github.lamka02sk.deadlock.ui.screens.LockScreen
import io.github.lamka02sk.deadlock.ui.screens.QueryActions
import io.github.lamka02sk.deadlock.ui.screens.QueryLook
import io.github.lamka02sk.deadlock.ui.screens.QueryScreen
import io.github.lamka02sk.deadlock.ui.screens.SettingsScreen
import io.github.lamka02sk.deadlock.ui.screens.ShortcutsScreen
import io.github.lamka02sk.deadlock.ui.screens.TableActions
import io.github.lamka02sk.deadlock.ui.screens.TableScreen
import io.github.lamka02sk.deadlock.ui.screens.TabsScreen
import io.github.lamka02sk.deadlock.app.TabList
import io.github.lamka02sk.deadlock.ui.theme.DeadlockTheme
import io.github.lamka02sk.deadlock.ui.theme.Dl
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 34: the lock, its switch, Shortcuts, the close question, and the large inputs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class HardeningShotTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun lock() = rule.shots(
        "lock" to { LockScreen(null) {} },
        "lock_failed" to { LockScreen("Too many attempts. Try again later.") {} },
        "settings_lock_on" to { settings(PhoneSettings(lock = true)) },
        "settings_lock_none" to { settings(PhoneSettings(), canLock = false) },
    )

    @Test
    fun shortcuts() = rule.shots(
        "shortcuts_list" to { ShortcutsScreen(PhoneSettings(), null, null, {}, {}, {}) },
        "shortcuts_rebinding" to { ShortcutsScreen(PhoneSettings(), Shortcut.OpenConsole, null, {}, {}, {}) },
        "shortcuts_taken" to {
            val s = PhoneSettings(keys = mapOf(Shortcut.Format.name to Chord(40, ctrl = true, shift = true)))
            ShortcutsScreen(s, Shortcut.OpenConsole, Refusal.Taken(Shortcut.Save), {}, {}, {})
        },
        "shortcuts_end" to { ShortcutsScreen(PhoneSettings(), null, null, {}, {}, {}, remember { ScrollState(Int.MAX_VALUE) }) },
    )

    @Test
    fun closeWithTransaction() = rule.shots(
        "tabs_close_tx" to {
            Box(Modifier.fillMaxSize()) {
                TabsScreen("shop-backend", TabList(listOf(QUERY, FILE), QUERY.id), {}, {}, {}, onConsole = {}, onNewQuery = {})
                CloseTxDialog(QUERY.name, {}, {}, {})
            }
        },
    )

    /** 100 columns, scrolled to the far right: the grid's one horizontal scroll, the row numbers pinned. */
    @Test
    fun wideGrid() = scrolled("grid_100_columns", x = 1_000_000f) {
        TableScreen(TABLE_TAB, WIDE, ConnState.Connected(SESSION), "null", 5, false, TableActions())
    }

    /** A 5 000-line file, scrolled to its last line, the caret there. */
    @Test
    fun longFile() = scrolled("file_5000_lines_end", y = 100_000_000f) {
        QueryScreen(
            FILE, QueryState(conn = ConnState.Connected(SESSION)), Tx(false, false), { TextFieldValue(LONG, TextRange(LONG.length)) },
            QueryLook(PhoneSettings(), inline = false, redis = false), 5, emptyList(), false, false, 0, null, QueryActions(),
        )
    }

    /** A 256 KB piece of a cell in the viewer, more to load. */
    @Test
    fun bigCell() {
        val started = System.nanoTime()
        rule.shots(
            "cell_256_kb" to {
                val text = BIG.take(256 * 1024)
                TableScreen(TABLE_TAB, WIDE.copy(cell = CellView(0, 3, text, more = true, bytes = text.length)), ConnState.Connected(SESSION), "null", 5, false, TableActions())
            },
        )
        // Two renders (light, dark) of a quarter megabyte: slow would mean the viewer must page the text.
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 60_000_000_000)
    }

    /** One state, light and dark, after a scroll by [x] and [y] on every scrollable node (each takes what it can). */
    private fun scrolled(name: String, x: Float = 0f, y: Float = 0f, content: @Composable () -> Unit) {
        var dark by mutableStateOf(false)
        rule.setContent {
            key(dark) { DeadlockTheme(dark) { Box(Modifier.fillMaxSize().background(Dl.colors.bg)) { content() } } }
        }
        for (d in listOf(false, true)) {
            dark = d
            rule.waitForIdle()
            val nodes = rule.onAllNodes(hasScrollAction())
            for (i in nodes.fetchSemanticsNodes().indices) {
                runCatching { nodes[i].performSemanticsAction(SemanticsActions.ScrollBy) { it(x, y) } }
            }
            rule.waitForIdle()
            rule.onRoot().captureRoboImage("$SHOTS/${name}_${if (d) "dark" else "light"}.png")
        }
    }

    @Composable
    private fun settings(s: PhoneSettings, canLock: Boolean = true) = SettingsScreen(
        s, ComputerInfo("100.64.0.5:47600", true, "Connected · Deadlock 0.1.6"), 5, false, {}, {}, {}, {}, {},
        remember { ScrollState(0) }, canLock = canLock,
    )

    private companion object {
        val SESSION = Session(
            1, "/home/me/Documents/Code/shop-backend", "warehouse", "warehouse", "mysql", "MySQL 8.4", false, "production",
            Capabilities(true, true, true, true, true, true), manual = true,
        )
        val TABLE_TAB = OpenTab("table:warehouse/warehouse/sensor_readings", TabKind.Table, "sensor_readings", "warehouse", "production", schema = "warehouse")
        val QUERY = OpenTab("query:1", TabKind.Query, "Query 1", "warehouse", "production", "Uncommitted")
        val FILE = OpenTab("file:1", TabKind.File, "nightly_load.sql", "warehouse", "production", path = "etl/nightly_load.sql", base = "")

        val COLUMNS = List(100) { i -> Column(if (i == 0) "id" else "reading_%02d".format(i), if (i == 0) "bigint" else "decimal(10,3)", i > 0, false, false, false) }
        val ROWS = Rows(0, List(200) { r -> List(100) { c -> if (c == 0) "${r + 1}" else "%.3f".format(java.util.Locale.US, (r * 31 + c * 7) % 1000 / 7.0) } }, emptyList(), 200, true, false)
        val WIDE = TableState(
            view = View(3, COLUMNS, listOf(0), estimated_rows = 200, sql = "", rows = ROWS, pending = Pending(0, "", emptyList())),
            window = Window.of(ROWS), endAt = 200,
            widths = COLUMNS.mapIndexed { i, c -> columnWidth(c.name, i == 0, ROWS.rows.take(100).map { it[i] }, "null") },
        )

        val LONG = (1..5000).joinToString("\n") { n ->
            when (n % 5) {
                0 -> "-- batch $n"
                1 -> "insert into readings (sensor_id, value, taken_at) values ($n, ${n % 97}.5, '2026-11-27 10:00:00');"
                2 -> "update sensors set last_seen = now() where id = $n;"
                3 -> "select count(*) from readings where sensor_id = $n;"
                else -> "delete from staging where batch = $n;"
            }
        }

        val BIG = buildString { var i = 0; while (length < 256 * 1024) append("line ${i++}: The quick brown fox jumps over the lazy dog. ") }
    }
}
