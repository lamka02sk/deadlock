package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.lamka02sk.deadlock.app.BindAsk
import io.github.lamka02sk.deadlock.app.BrowserState
import io.github.lamka02sk.deadlock.app.CellView
import io.github.lamka02sk.deadlock.app.ConnSearch
import io.github.lamka02sk.deadlock.app.NodeLoad
import io.github.lamka02sk.deadlock.app.SearchState
import io.github.lamka02sk.deadlock.app.items
import io.github.lamka02sk.deadlock.remote.Hit
import io.github.lamka02sk.deadlock.remote.ObjectNode
import io.github.lamka02sk.deadlock.ui.screens.BrowserActions
import io.github.lamka02sk.deadlock.ui.screens.BrowserScreen
import io.github.lamka02sk.deadlock.ui.screens.SearchScreen
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.Sort
import io.github.lamka02sk.deadlock.app.TableState
import io.github.lamka02sk.deadlock.app.Window
import io.github.lamka02sk.deadlock.app.columnWidth
import io.github.lamka02sk.deadlock.app.tableTabId
import io.github.lamka02sk.deadlock.remote.Column
import io.github.lamka02sk.deadlock.remote.Pending
import io.github.lamka02sk.deadlock.remote.PendingCell
import io.github.lamka02sk.deadlock.remote.PendingRow
import io.github.lamka02sk.deadlock.remote.NullableText
import io.github.lamka02sk.deadlock.remote.RowId
import io.github.lamka02sk.deadlock.remote.Change
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.app.Ask
import io.github.lamka02sk.deadlock.app.ChangesView
import io.github.lamka02sk.deadlock.app.NoPending
import io.github.lamka02sk.deadlock.app.RecordView
import io.github.lamka02sk.deadlock.remote.Rows
import io.github.lamka02sk.deadlock.remote.View
import io.github.lamka02sk.deadlock.ui.screens.TableActions
import io.github.lamka02sk.deadlock.ui.screens.TableScreen
import io.github.lamka02sk.deadlock.app.PairError
import io.github.lamka02sk.deadlock.app.PairForm
import io.github.lamka02sk.deadlock.app.PhoneSettings
import io.github.lamka02sk.deadlock.app.Prompt
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.TabList
import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.Project
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.ui.components.LocalReconnecting
import io.github.lamka02sk.deadlock.ui.screens.ComputerInfo
import io.github.lamka02sk.deadlock.ui.screens.ConnectionsActions
import io.github.lamka02sk.deadlock.ui.screens.ConnectionsScreen
import io.github.lamka02sk.deadlock.ui.screens.OfflineScreen
import io.github.lamka02sk.deadlock.ui.screens.PairScreen
import io.github.lamka02sk.deadlock.ui.screens.ProjectsScreen
import io.github.lamka02sk.deadlock.ui.screens.SettingsScreen
import io.github.lamka02sk.deadlock.ui.screens.TabsScreen
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.app.Message
import io.github.lamka02sk.deadlock.app.PanelSet
import io.github.lamka02sk.deadlock.app.QueryState
import io.github.lamka02sk.deadlock.app.SheetConn
import io.github.lamka02sk.deadlock.app.consoleTabId
import io.github.lamka02sk.deadlock.app.pageOf
import io.github.lamka02sk.deadlock.app.panelSets
import io.github.lamka02sk.deadlock.app.showing
import io.github.lamka02sk.deadlock.remote.Confirm
import io.github.lamka02sk.deadlock.remote.ResultColumn
import io.github.lamka02sk.deadlock.remote.ResultSet
import io.github.lamka02sk.deadlock.remote.Statement
import io.github.lamka02sk.deadlock.ui.screens.QueryActions
import io.github.lamka02sk.deadlock.ui.screens.QueryLook
import io.github.lamka02sk.deadlock.ui.screens.QueryScreen
import androidx.compose.foundation.layout.fillMaxSize
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every screen state of Phase 26b, light and dark, at the canvas's 412×915. PNGs land in [SHOTS]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class ScreensShotTest {
    @get:Rule val rule = createComposeRule()

    private val filled = PairForm(address = "100.64.0.5", code = "482913", name = "Pixel 9")

    @Test
    fun pair() = rule.shots(
        "pair_form" to { PairScreen(PairForm(name = "Pixel 9"), {}, {}) },
        "pair_wrong" to { PairScreen(filled.copy(error = PairError.Wrong), {}, {}) },
        "pair_closed" to { PairScreen(filled.copy(error = PairError.Closed), {}, {}) },
        "pair_unreachable" to { PairScreen(filled.copy(error = PairError.Unreachable), {}, {}) },
        "pair_pairing" to { PairScreen(filled.copy(busy = true), {}, {}) },
    )

    @Test
    fun offline() = rule.shots(
        "offline_retrying" to { OfflineScreen(false, "100.64.0.5:47600", 8, {}, {}) },
        "offline_unpaired" to { OfflineScreen(true, "100.64.0.5:47600", 0, {}, {}) },
    )

    @Test
    fun projects() = rule.shots(
        "projects_some" to { ProjectsScreen(PROJECTS, PROJECTS[0].path, "100.64.0.5", null, {}, {}) },
        "projects_none" to { ProjectsScreen(emptyList(), null, "100.64.0.5", null, {}, {}) },
    )

    @Test
    fun connections() = rule.shots(
        "connections_normal" to { conns(STATES) },
        "connections_reconnecting" to {
            CompositionLocalProvider(LocalReconnecting provides true) { conns(STATES) }
        },
        "connections_password" to { conns(STATES, prompt = Prompt(CONNECTIONS[4], ssh = false)) },
        "connections_connecting" to {
            conns(
                STATES + mapOf(
                    "shop_staging" to ConnState.Failed("Access denied for user 'app'@'10.0.3.14'"),
                    "erp" to ConnState.Connecting,
                ),
            )
        },
        "connections_disconnect" to { conns(STATES, disconnecting = CONNECTIONS[2]) },
    )

    @Test
    fun settings() = rule.shots(
        "settings_top" to { settingsAt() },
        "settings_end" to { settingsAt(remember { ScrollState(Int.MAX_VALUE) }) },
    )

    @Test
    fun tabs() = rule.shots(
        "tabs_populated" to { TabsScreen("shop-backend", TABS, {}, {}) },
        "tabs_empty" to { TabsScreen("shop-backend", TabList(), {}, {}) },
    )

    @Test
    fun browser() = rule.shots(
        "browser_tree" to { BrowserScreen(BROWSER, 5, false, null, null, BrowserActions()) },
        "browser_nodes" to {
            val views = listOf("warehouse", "Views")
            val events = listOf("warehouse", "Events")
            val groups = GROUPS.map { if (it.name == "Views" || it.name == "Events") it.copy(children = null) else it }
            BrowserScreen(
                BROWSER.copy(
                    loads = BROWSER.loads + mapOf(
                        listOf("warehouse") to NodeLoad.Loaded(groups),
                        views to NodeLoad.Failed("Lost connection to MySQL server during query"),
                        events to NodeLoad.Loading,
                    ),
                    open = BROWSER.open + setOf(views, events),
                ),
                5, false, null, null, BrowserActions(),
            )
        },
        "browser_actions" to {
            val orders = BROWSER.items().first { it.node.name == "orders" }
            BrowserScreen(BROWSER, 5, false, orders, null, BrowserActions())
        },
        "browser_schema" to { BrowserScreen(BROWSER, 5, true, null, null, BrowserActions()) },
        "browser_copied" to { BrowserScreen(BROWSER, 5, false, null, "Copied", BrowserActions()) },
    )

    @Test
    fun search() = rule.shots(
        "search_results" to { SearchScreen(SEARCH, CONNECTIONS, VERSIONS, {}, {}, { _, _, _ -> }) },
        "search_none" to {
            SearchScreen(
                SEARCH.copy(text = "invoice", results = SEARCH.results.mapValues { ConnSearch.Done(emptyList(), false) }),
                CONNECTIONS, VERSIONS, {}, {}, { _, _, _ -> },
            )
        },
        "search_short" to { SearchScreen(SearchState(text = "o"), CONNECTIONS, VERSIONS, {}, {}, { _, _, _ -> }) },
    )

    @Test
    fun table() = rule.shots(
        "table_grid" to { table(TABLE) },
        "table_loading" to { table(TABLE.copy(window = Window(0, SAMPLE.rows.take(6)), extent = 6)) },
        "table_filter_error" to {
            table(
                TABLE.copy(
                    filter = "created_at >= now() - interval 7 dayz",
                    filterError = "You have an error in your SQL syntax; check the manual that corresponds to your MySQL server version for the right syntax to use near 'dayz' at line 1",
                ),
            )
        },
        "table_not_connected" to { table(TABLE, conn = ConnState.NotConnected) },
        "table_order" to { table(TABLE, sorting = true) },
        "table_cell" to { table(TABLE.copy(cell = CellView(4, 7, JSON_CELL, bytes = 1229))) },
        "table_cell_large" to {
            table(TABLE.copy(cell = CellView(4, 7, JSON_CELL.take(180), more = true, bytes = 262_144)))
        },
    )

    @Test
    fun editing() = rule.shots(
        "edit_grid" to { table(EDIT, MANUAL) },
        "edit_record" to { table(EDIT.copy(view = EDIT_VIEW.copy(columns = LOCKED), record = record(0)), MANUAL) },
        "edit_record_changed" to { table(EDIT.copy(record = record(4, focus = 3)), MANUAL) },
        "edit_record_error" to {
            table(
                EDIT.copy(
                    record = record(4, focus = 3).copy(
                        drafts = mapOf(3 to "32,520"), errors = mapOf(3 to "total: '32,520' is not a number."),
                    ),
                ),
                MANUAL,
            )
        },
        "edit_record_read_only" to {
            table(EDIT.copy(view = EDIT_VIEW.copy(read_only = "orders has no primary key, so its rows cannot be edited."), record = record(0)), MANUAL)
        },
        "edit_changes" to { table(EDIT.copy(changes = ChangesView(STATEMENTS)), MANUAL) },
        "edit_changes_failed" to {
            table(
                EDIT.copy(
                    changes = ChangesView(
                        STATEMENTS,
                        "Cannot add or update a child row: a foreign key constraint fails (`shop`.`orders`, CONSTRAINT `orders_customer_fk` FOREIGN KEY (`customer_id`) REFERENCES `customers` (`id`))",
                    ),
                ),
                MANUAL,
            )
        },
        "edit_uncommitted" to { table(EDIT.copy(pending = NoPending), MANUAL, tx = Tx(manual = true, open = true)) },
        "edit_discard" to { table(EDIT.copy(ask = Ask.Discard(query = true)), MANUAL) },
        "edit_lost" to { table(EDIT.copy(pending = NoPending, lost = true), MANUAL) },
    )

    @Test
    fun query() = rule.shots(
        "query_panel" to { query(MAIN) },
        "query_schema" to { query(MAIN, schemaSheet = true) },
        "query_confirm" to {
            query(
                MAIN.copy(
                    confirm = Confirm(
                        "This DELETE has no WHERE, so it removes every row of sessions. The transaction mode is Auto: it commits at once and cannot be undone.",
                        listOf("delete from sessions;"), danger = true,
                    ),
                ),
                tx = Tx(false, false), text = MAIN_SQL + "\ndelete from sessions;",
            )
        },
        "query_binds" to {
            query(
                MAIN.copy(binds = BindAsk(listOf("ID" to "48190", "STATUS" to "", "SINCE" to "2026-12-01"))),
                text = "select * from orders o\nwhere o.id = :id or o.status = :status and o.created > :since;",
            )
        },
        "query_running" to { query(MAIN.copy(running = true), seconds = 3) },
        "query_tx" to { query(MAIN, txSheet = true) },
        "query_messages" to { query(MAIN.copy(messagesTab = true, messages = MESSAGES), tx = Tx(true, true)) },
        "query_failed" to {
            query(MAIN.copy(sets = emptyList(), shown = -1, page = null, last = DELETE_FAILED, messages = MESSAGES))
        },
        "query_sets" to {
            val sets = listOf(PanelSet(COUNT, COUNT.results[0]), PanelSet(PRODUCTS, PRODUCTS.results[0]), MAIN.sets[0])
            query(MAIN.copy(sets = sets, shown = 1, page = pageOf(PRODUCTS.results[0], "null")))
        },
        "query_not_connected" to { query(QueryState(conn = ConnState.NotConnected)) },
    )

    /** `KeyStrip` docked under the editor; a grey box stands where the keyboard would be. */
    @Test
    fun strip() = rule.shots(
        "query_strip" to { typing(STRIP_ITEMS) },
        "query_strip_keys" to { typing(emptyList()) },
    )

    @androidx.compose.runtime.Composable
    private fun typing(items: List<io.github.lamka02sk.deadlock.remote.CompleteItem>) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) {
                val text = "select o.id, o.created_at\n  from ord"
                QueryScreen(
                    QUERY_TAB, MAIN, Tx(true, false), { TextFieldValue(text, TextRange(text.length)) },
                    QueryLook(PhoneSettings(), inline = false, redis = false, keyboard = true), 5, SHEET, false, false, 0, null, QueryActions(),
                    strip = { io.github.lamka02sk.deadlock.ui.components.StripState(items, canUndo = true) },
                )
            }
            KeyboardPlaceholder()
        }
    }

    @Test
    fun console() = rule.shots(
        "console_inline" to {
            QueryScreen(
                CONSOLE_TAB, CONSOLE, Tx(false, false), { TextFieldValue(CONSOLE_SQL, TextRange(CONSOLE_SQL.length)) },
                QueryLook(PhoneSettings(), inline = true, redis = false), 5, emptyList(), false, false, 0, null, QueryActions(),
                // A run button beside each statement: wherever a line starts after a `;`.
                statements = Regex(";\\s*\\n").findAll(CONSOLE_SQL).map { it.range.last + 1 }.toList().let { listOf(0) + it },
            )
        },
        "console_redis" to {
            QueryScreen(
                REDIS_TAB, REDIS, null, { TextFieldValue(REDIS_TEXT, TextRange(REDIS_TEXT.length)) },
                QueryLook(PhoneSettings(), inline = true, redis = true), 5, emptyList(), false, false, 0, null, QueryActions(),
            )
        },
    )

    @androidx.compose.runtime.Composable
    private fun query(
        state: QueryState,
        tx: Tx? = Tx(true, false),
        text: String = MAIN_SQL,
        schemaSheet: Boolean = false,
        txSheet: Boolean = false,
        seconds: Int = 0,
    ) = QueryScreen(
        QUERY_TAB, state, tx, { TextFieldValue(text, TextRange(text.lastIndexOf("delete").takeIf { it >= 0 } ?: text.indexOf("where o."))) },
        QueryLook(PhoneSettings(), inline = false, redis = false), 5, SHEET, schemaSheet, txSheet, seconds, null, QueryActions(),
    )

    private fun record(i: Int, focus: Int? = null) =
        RecordView(RowId.loaded(i), i + 1, EDIT_ROWS.rows[i], focus = focus)

    @androidx.compose.runtime.Composable
    private fun table(state: TableState, conn: ConnState = STATES.getValue("shop_prod"), sorting: Boolean = false, tx: Tx? = null) =
        TableScreen(TABLE_TAB, state, conn, "null", 5, sorting, TableActions(), tx)

    @androidx.compose.runtime.Composable
    private fun conns(states: Map<String, ConnState>, prompt: Prompt? = null, disconnecting: Connection? = null) =
        ConnectionsScreen("shop-backend", CONNECTIONS, states, null, 5, prompt, disconnecting, ConnectionsActions())

    @androidx.compose.runtime.Composable
    private fun settingsAt(scroll: ScrollState = remember { ScrollState(0) }) = SettingsScreen(
        PhoneSettings(), ComputerInfo("100.64.0.5:47600", true, "Connected · Deadlock 0.1.6"), 5, false,
        {}, {}, {}, {}, {}, scroll,
    )

    private companion object {
        val PROJECTS = listOf(
            Project("/home/me/Documents/Code/shop-backend", "shop-backend"),
            Project("/home/me/Documents/Code/warehouse-etl", "warehouse-etl"),
            Project("/home/me/Documents/Work/analytics-reports", "analytics-reports"),
            Project("/home/me/Documents/Work/clients/fernhill/billing-migration", "billing-migration"),
            Project("/home/me/Documents/sql/scratch", "scratch"),
        )

        fun conn(id: String, engine: String, env: String, user: String = "app") =
            Connection(id, id, engine, "$engine://$user@db.internal/$id", env, null, false, true, false)

        val CONNECTIONS = listOf(
            conn("shop_prod", "mysql", "production"),
            conn("shop_staging", "mysql", "staging"),
            conn("warehouse", "mysql", "production"),
            conn("billing", "mariadb", "staging"),
            conn("erp", "oracle", "development", user = "app_reader"),
            conn("cache_prod", "redis", "production"),
        )

        fun session(n: Long, c: Connection, version: String) = Session(
            n, "/home/me/Documents/Code/shop-backend", c.id, c.name, c.engine, version, false, c.environment,
            Capabilities(true, true, true, true, true, true), manual = false,
        )

        val STATES = mapOf(
            "shop_prod" to ConnState.Connected(session(1, CONNECTIONS[0], "PostgreSQL 16")),
            "warehouse" to ConnState.Connected(session(2, CONNECTIONS[2], "MySQL 8.4")),
            "billing" to ConnState.Connected(session(3, CONNECTIONS[3], "MariaDB 11.4")),
            "cache_prod" to ConnState.Connected(session(4, CONNECTIONS[5], "Redis 8.0")),
        )

        fun col(name: String, type: String, nullable: Boolean = false) = Column(name, type, nullable, false, false, false)

        val COLUMNS = listOf(
            col("id", "bigint"), col("customer_id", "bigint"), col("status", "order_status"), col("total", "numeric(12,2)"),
            col("currency", "char(3)"), col("created_at", "timestamptz"), col("shipped_at", "timestamptz", true), col("metadata", "jsonb"),
        )

        val JSON_CELL = """{"channel":"web","coupon":null,"gift":false,"items_count":3,"shipping":{"carrier":"DHL Express",""" +
            """"service":"next_day","weight_kg":2.4},"tags":["first_order","eu"],"utm":{"source":"newsletter","campaign":"nov-sale"}}"""

        /** 1 000 rows in the artboard's shape: every third order not shipped yet. */
        val SAMPLE = Rows(
            0,
            List(1000) { i ->
                val id = 48213 - i * 3
                listOf(
                    id.toString(), (9131 - i * 7 % 5000).toString(), if (i % 3 == 0) "paid" else "shipped",
                    "%.2f".format(java.util.Locale.US, 12.5 + (i * 37 % 2900)), listOf("EUR", "USD", "GBP")[i % 3],
                    "2026-11-22 %02d:%02d:07+01".format(23 - i % 24, 59 - i % 60),
                    if (i % 3 == 0) null else "2026-11-22 %02d:%02d:00+01".format(23 - i % 24, 5 + i % 50),
                    JSON_CELL.take(60),
                )
            },
            List(1000) { listOf(it, 7) }, 1000, true, false,
        )

        val VIEW = View(9, COLUMNS, listOf(0), estimated_rows = 48_200, sql = "", rows = SAMPLE, pending = Pending(0, "", emptyList()))

        val TABLE = TableState(
            view = VIEW,
            window = Window.of(SAMPLE),
            endAt = 1000,
            widths = COLUMNS.mapIndexed { i, c -> columnWidth(c.name, i == 0, SAMPLE.rows.take(100).map { it[i] }, "null") },
            filter = "created_at >= now() - interval '7 days'",
        )

        fun cell(column: Int, value: String?, default: Boolean = false) = PendingCell(column, NullableText(value), default)

        /** The artboard's 12 rows: the table ends there, so the added row shows as row 13. */
        val EDIT_ROWS = SAMPLE.copy(rows = SAMPLE.rows.take(12), cut = emptyList(), end = true)

        val PENDING = Pending(
            4, "Two updates, one delete and one insert.",
            listOf(
                PendingRow(RowId.loaded(1), "M", listOf(cell(2, "shipped"), cell(6, "2026-11-22 16:05:00+01"))),
                PendingRow(RowId.loaded(4), "M", listOf(cell(3, "325.20"))),
                PendingRow(RowId.loaded(8), "D", emptyList()),
                PendingRow(
                    RowId.added(0), "A",
                    listOf(
                        cell(0, null, true), cell(1, "9127"), cell(2, "paid"), cell(3, "49.00"), cell(4, "EUR"),
                        cell(5, null, true), cell(6, null), cell(7, null),
                    ),
                ),
            ),
        )

        val EDIT_VIEW = View(9, COLUMNS, listOf(0), estimated_rows = 12, sql = "", rows = EDIT_ROWS, pending = PENDING)

        val LOCKED = COLUMNS.mapIndexed { i, c -> if (i == 5) c.copy(locked = "Set by the database when the row is added.") else c }

        val EDIT = TableState(
            view = EDIT_VIEW,
            window = Window.of(EDIT_ROWS),
            endAt = 12,
            extent = 12,
            widths = COLUMNS.mapIndexed { i, c -> columnWidth(c.name, i == 0, EDIT_ROWS.rows.map { it[i] }, "null") },
            filter = "created_at >= now() - interval '7 days'",
            pending = PENDING,
        )

        val STATEMENTS = listOf(
            Change("update", "update `orders` set `status` = 'shipped', `shipped_at` = '2026-11-22 16:05:00+01' where `id` = 48210"),
            Change("update", "update `orders` set `total` = 325.20 where `id` = 48201"),
            Change("delete", "delete from `orders` where `id` = 48189"),
            Change("insert", "insert into `orders` (`customer_id`, `status`, `total`, `currency`) values (9127, 'paid', 49.00, 'EUR')"),
        )

        val TABLE_TAB = OpenTab(
            tableTabId("shop_prod", "public", "orders"), TabKind.Table, "orders", "shop_prod", "production",
            schema = "public", filter = TABLE.filter, sort = Sort("created_at", desc = true),
        )

        val WAREHOUSE = session(2, CONNECTIONS[2], "MySQL 8.4").copy(schema = "warehouse")

        fun leaf(name: String, kind: String, detail: String = "") = ObjectNode(name, kind, detail)
        fun group(name: String, vararg nodes: ObjectNode) = ObjectNode(name, "group", children = nodes.toList())

        val GROUPS = listOf(
            group(
                "Tables",
                *listOf("customers", "order_items", "orders", "payments", "products", "stock", "stock_moves", "suppliers")
                    .map { ObjectNode(it, "table", children = emptyList()) }.toTypedArray(),
            ),
            group("Views", leaf("open_orders", "view"), leaf("stock_low", "view")),
            group("Procedures", leaf("restock", "routine"), leaf("close_day", "routine"), leaf("archive_orders", "routine")),
            group("Functions", leaf("order_total", "routine")),
            group("Triggers", leaf("orders_audit_bu", "routine", "orders"), leaf("orders_touch_bu", "routine", "orders"), leaf("stock_guard_bi", "routine", "stock")),
            group("Events", leaf("nightly_cleanup", "routine", "every 1 day")),
        )

        val BROWSER = BrowserState(
            CONNECTIONS[2], WAREHOUSE,
            loads = mapOf(
                emptyList<String>() to NodeLoad.Loaded(
                    listOf(ObjectNode("shop", "database"), ObjectNode("warehouse", "database"), ObjectNode("information_schema", "database", system = true)),
                ),
                listOf("warehouse") to NodeLoad.Loaded(GROUPS),
            ),
            open = setOf(listOf("warehouse", "Tables"), listOf("warehouse", "Triggers")),
            schema = "warehouse",
        )

        fun hit(schema: String, name: String, kind: String, column: List<String>? = null) =
            Hit(if (column != null) "columns" else "objects", schema, name, if (column != null) "column" else kind, column)

        val SEARCH = SearchState(
            text = "ord",
            results = mapOf(
                "shop_prod" to ConnSearch.Done(
                    listOf(hit("public", "order_items", "table"), hit("public", "order_items", "", listOf("order_id", "bigint")), hit("public", "orders", "table")),
                    false,
                ),
                "warehouse" to ConnSearch.Done(
                    listOf(
                        hit("warehouse", "order_items", "table"), hit("warehouse", "orders", "table"),
                        hit("warehouse", "orders_audit_bu", "trigger"), hit("warehouse", "orders_touch_bu", "trigger"),
                    ),
                    false,
                ),
                "billing" to ConnSearch.Done(emptyList(), false),
            ),
        )

        val MANUAL = ConnState.Connected(STATES.getValue("shop_prod").session.copy(manual = true))

        val VERSIONS = STATES.mapValues { it.value.session.server_version }

        val MAIN_SQL = """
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
            |
        """.trimMargin()

        fun rc(name: String, type: String) = ResultColumn(name, type)

        val MAIN_ROWS = listOf(
            listOf("48213", "mira.kovac@example.com", "paid", "184.90", "EUR", "2026-11-22 15:42:07+01", null),
            listOf("48212", "j.lindqvist@example.org", "paid", "39.00", "EUR", "2026-11-22 15:31:55+01", null),
            listOf("48209", "orders@fernhill.example", "shipped", "1 240.00", "GBP", "2026-11-22 14:58:12+01", "2026-11-22 15:20:41+01"),
            listOf("48207", "tomas.havel@example.com", "paid", "72.45", "EUR", "2026-11-22 14:40:03+01", null),
            listOf("48204", "aiko.tanaka@example.net", "shipped", "315.20", "USD", "2026-11-22 13:17:48+01", "2026-11-22 14:02:09+01"),
            listOf("48201", "buyer@northquay.example", "shipped", "58.99", "USD", "2026-11-22 12:05:30+01", "2026-11-22 13:44:57+01"),
            listOf("48198", "elena.marin@example.com", "paid", "12.50", "EUR", "2026-11-22 11:49:21+01", null),
            listOf("48195", "p.okafor@example.org", "shipped", "449.00", "GBP", "2026-11-22 10:22:16+01", "2026-11-22 12:10:33+01"),
            listOf("48190", "sofia.berg@example.net", "shipped", "96.10", "EUR", "2026-11-22 09:03:44+01", "2026-11-22 10:15:02+01"),
        )

        val ORDERS = Statement(
            "select o.id, c.email, o.status, …", 38, null,
            listOf(
                ResultSet(
                    9,
                    listOf(
                        rc("id", "LONG"), rc("email", "VAR_STRING"), rc("status", "STRING"), rc("total", "NEWDECIMAL"),
                        rc("currency", "STRING"), rc("created_at", "TIMESTAMP"), rc("shipped_at", "TIMESTAMP"),
                    ),
                    rows = Rows(0, List(214) { MAIN_ROWS[it % MAIN_ROWS.size] }, emptyList(), 214, true, false),
                ),
            ),
            emptyList(),
        )

        val UPDATE = Statement(
            "update orders set status = 'shipped' where id in (48209, 48204, 48201)", 12, null,
            listOf(ResultSet(columns = emptyList(), affected_rows = 3)), emptyList(),
        )

        val DELETE_FAILED = Statement(
            "delete from orders where id = 48190", 4,
            "ERROR: update or delete on table \"orders\" violates foreign key constraint \"payments_order_id_fkey\" on table \"payments\"",
            emptyList(), emptyList(),
        )

        // 16:42:07, 16:42:31 and 16:42:58 on the canvas, in the test machine's time zone.
        val MESSAGES = listOf(
            Message(1_795_797_727_000, ORDERS), Message(1_795_797_751_000, UPDATE), Message(1_795_797_778_000, DELETE_FAILED),
        )

        val PROD_SESSION = STATES.getValue("shop_prod").session.copy(manual = true, schema = "public")

        val MAIN = QueryState(conn = ConnState.Connected(PROD_SESSION)).showing(panelSets(listOf(ORDERS)), ORDERS, "null")

        val STRIP_ITEMS = listOf(
            io.github.lamka02sk.deadlock.remote.CompleteItem("orders", "orders", "", "table"),
            io.github.lamka02sk.deadlock.remote.CompleteItem("order_items", "order_items", "", "table"),
            io.github.lamka02sk.deadlock.remote.CompleteItem("o.created_at", "o.created_at", "timestamp", "column"),
            io.github.lamka02sk.deadlock.remote.CompleteItem("order by", "order by", "", "keyword"),
        )

        val QUERY_TAB = OpenTab("query:1", TabKind.Query, "Query 1", "shop_prod", "production", schema = "public")

        val SHEET = listOf(
            SheetConn(CONNECTIONS[0], "PostgreSQL 16", NodeLoad.Loaded(listOf(ObjectNode("public", "database"), ObjectNode("analytics", "database"))), "public"),
            SheetConn(CONNECTIONS[2], "MySQL 8.4", NodeLoad.Loaded(emptyList())),
            SheetConn(CONNECTIONS[5], "Redis 8.0", NodeLoad.Loaded(emptyList())),
            SheetConn(CONNECTIONS[3], "MariaDB 11.4", NodeLoad.Loaded(emptyList())),
            SheetConn(CONNECTIONS[4], null, null),
        )

        val COUNT = Statement(
            "select count(*) from stock_moves where moved_at >= curdate()", 4, null,
            listOf(ResultSet(21, listOf(rc("count(*)", "LONGLONG")), rows = Rows(0, listOf(listOf("1 284")), emptyList(), 1, true, false))),
            emptyList(),
        )

        val PRODUCTS = Statement(
            "select p.id, p.sku, p.name, s.quantity from products p join stock s on s.product_id = p.id where s.quantity < 10 …", 12, null,
            listOf(
                ResultSet(
                    22, listOf(rc("id", "LONG"), rc("sku", "VAR_STRING"), rc("name", "VAR_STRING"), rc("quantity", "LONG")),
                    rows = Rows(
                        0,
                        listOf(
                            listOf("318", "KB-ISO-75", "Keyboard 75%", "0"), listOf("77", "CBL-USBC-2M", "USB-C cable 2 m", "2"),
                            listOf("402", "MNT-ARM-S", "Monitor arm", "3"), listOf("129", "HUB-7P", "USB hub 7-port", "6"),
                            listOf("256", "PAD-XL", "Desk pad XL", "9"),
                        ),
                        emptyList(), 5, true, false,
                    ),
                ),
            ),
            emptyList(),
        )

        val DENIED = Statement(
            "update stock set quantity = 25 where product_id = 318", 2,
            "ERROR 1142 (42000): UPDATE command denied to user 'readonly' for table 'stock'", emptyList(), emptyList(),
        )

        val CONSOLE_SQL = """
            |select count(*) from stock_moves
            |where moved_at >= curdate();
            |
            |select p.id, p.sku, p.name, s.quantity
            |from products p
            |  join stock s on s.product_id = p.id
            |where s.quantity < 10
            |order by s.quantity;
            |
            |update stock set quantity = 25
            |where product_id = 318;
            |
            |select * from suppliers limit 50;
        """.trimMargin()

        val CONSOLE_TAB = OpenTab(consoleTabId("warehouse"), TabKind.Console, "warehouse console", "warehouse", "production")

        val CONSOLE = QueryState(conn = ConnState.Connected(WAREHOUSE), blocks = listOf(COUNT, PRODUCTS, DENIED))

        fun reply(text: String, vararg lines: String) = Statement(
            text, 1, null, listOf(ResultSet(null, listOf(rc("reply", "")), rows = Rows(0, lines.map { listOf(it) }, emptyList(), lines.size, true, false))),
            emptyList(),
        )

        val HASH = Statement(
            "HGETALL user:1002", 1, null,
            listOf(
                ResultSet(
                    30, listOf(rc("Field", ""), rc("Value", "")),
                    rows = Rows(
                        0,
                        listOf(
                            listOf("email", "j.lindqvist@example.org"), listOf("name", "Jonas Lindqvist"), listOf("plan", "pro"),
                            listOf("locale", "sv-SE"), listOf("last_login", "2026-11-22T15:31:55Z"), listOf("trial_ends", "2026-11-30"),
                            listOf("prefs", "{\"theme\":\"dark\",\"digest\":\"weekly\"}"),
                        ),
                        emptyList(), 7, true, false,
                    ),
                ),
            ),
            emptyList(),
        )

        val REDIS_TEXT = "HGETALL user:1002\n\nTTL user:1002\n\nHSET user:1002 plan \"pro\"\n\nDBSIZE\n\nSCAN 0 MATCH user:* COUNT 100"

        val REDIS_TAB = OpenTab(consoleTabId("cache_prod"), TabKind.Console, "cache_prod console", "cache_prod", "production")

        val REDIS = QueryState(
            conn = ConnState.Connected(
                STATES.getValue("cache_prod").session.copy(schema = "db0", capabilities = Capabilities(false, false, false, false, false, false)),
            ),
            blocks = listOf(HASH, reply("TTL user:1002", "(integer) 85260"), reply("HSET user:1002 plan \"pro\"", "(integer) 0"), reply("DBSIZE", "(integer) 12480")),
        )

        val TABS = TabList(
            listOf(
                OpenTab("1", TabKind.File, "recent_orders.sql", "shop_prod", "production", "Unsaved changes"),
                OpenTab("2", TabKind.Table, "orders", "shop_prod", "production", "4 pending changes"),
                OpenTab("3", TabKind.Console, "warehouse console", "warehouse", "production"),
                OpenTab("4", TabKind.Object, "orders_audit_bu", "warehouse", "production", "Unapplied changes", ref = io.github.lamka02sk.deadlock.remote.ObjectRef("warehouse", "orders_audit_bu", "trigger")),
                OpenTab("5", TabKind.Object, "restock_product", "billing", "staging", "Unapplied changes", ref = io.github.lamka02sk.deadlock.remote.ObjectRef("billing", "restock_product", "procedure")),
            ),
            current = "1",
        )
    }
}
