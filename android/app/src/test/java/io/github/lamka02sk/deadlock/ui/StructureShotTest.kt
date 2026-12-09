package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.lamka02sk.deadlock.app.BrowserState
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.NewTableDraft
import io.github.lamka02sk.deadlock.app.NodeLoad
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.Plan
import io.github.lamka02sk.deadlock.app.StructureForm
import io.github.lamka02sk.deadlock.app.StructureState
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.TableAsk
import io.github.lamka02sk.deadlock.app.TableState
import io.github.lamka02sk.deadlock.app.action
import io.github.lamka02sk.deadlock.app.after
import io.github.lamka02sk.deadlock.app.blankColumn
import io.github.lamka02sk.deadlock.app.dropAction
import io.github.lamka02sk.deadlock.app.items
import io.github.lamka02sk.deadlock.app.tableTabId
import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.ForeignKey
import io.github.lamka02sk.deadlock.remote.IndexPart
import io.github.lamka02sk.deadlock.remote.ListsResult
import io.github.lamka02sk.deadlock.remote.NewColumn
import io.github.lamka02sk.deadlock.remote.ObjectNode
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.StructureColumn
import io.github.lamka02sk.deadlock.remote.StructureResult
import io.github.lamka02sk.deadlock.remote.TableFacts
import io.github.lamka02sk.deadlock.remote.TableIndex
import io.github.lamka02sk.deadlock.remote.TableName
import io.github.lamka02sk.deadlock.ui.screens.BrowserActions
import io.github.lamka02sk.deadlock.ui.screens.BrowserScreen
import io.github.lamka02sk.deadlock.ui.screens.NewTableActions
import io.github.lamka02sk.deadlock.ui.screens.NewTableScreen
import io.github.lamka02sk.deadlock.ui.screens.StructureView
import io.github.lamka02sk.deadlock.ui.screens.TableActions
import io.github.lamka02sk.deadlock.ui.screens.TableAskDialog
import io.github.lamka02sk.deadlock.ui.screens.TableScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 31b's states, light and dark, at the canvas's 412×915: the Structure tab, its forms, New table, the table dialogs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class StructureShotTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun structure() = rule.shots(
        "structure_columns" to { tab(StructureState(ORDERS, lists = LISTS)) },
        "structure_keys" to { tab(StructureState(ORDERS, lists = LISTS), section = 2) },
        "structure_view" to { tab(StructureState(VIEW, lists = LISTS), name = "open_orders") },
        "structure_menu" to { tab(StructureState(ORDERS, lists = LISTS, menu = "drop_index" to "orders_status_idx")) },
        "structure_drop" to {
            tab(
                StructureState(ORDERS, lists = LISTS), Plan(listOf("alter table `warehouse`.`orders` drop index `orders_status_idx`"), listOf("Drops index orders_status_idx."), confirming = true),
                dropAction("drop_index", "orders_status_idx"),
            )
        },
    )

    @Test
    fun column() = rule.shots(
        "column_add" to {
            val f = StructureForm.Column(blankColumn("varchar").copy(name = "note", length = "500", position = after("total")))
            form(f, Plan(listOf("alter table `warehouse`.`orders`\n  add column `note` varchar(500) null\n  after `total`")))
        },
        "column_edit" to { form(EDIT, CHANGE) },
        "column_invalid" to { form(StructureForm.Column(UPDATED, edit = "updated_at", base = UPDATED), Plan(invalid = "change something first")) },
        "column_confirm" to { form(EDIT, CHANGE.copy(confirming = true), EDIT.action()) },
    )

    @Test
    fun keys() = rule.shots(
        "index_form" to { form(INDEX, Plan(listOf("create index `orders_status_created_idx`\n  on `warehouse`.`orders` (`status`, `created_at`)"))) },
        "index_picker" to { form(INDEX.copy(picking = true), Plan(listOf("create index `orders_status_created_idx`\n  on `warehouse`.`orders` (`status`, `created_at`)"))) },
        "fk_form" to {
            form(
                StructureForm.ForeignKey("orders_customer_id_fk", TableName("warehouse", "customers"), listOf("customer_id" to "id"), "restrict", "cascade"),
                Plan(
                    listOf("alter table `warehouse`.`orders`\n  add constraint `orders_customer_id_fk`\n  foreign key (`customer_id`)\n  references `warehouse`.`customers` (`id`)\n  on delete restrict on update cascade"),
                    listOf("customer_id is int unsigned and customers.id is bigint unsigned. MySQL refuses a key whose column types differ (error 3780): edit column customer_id first."),
                ),
                state = { it.copy(tables = listOf("customers", "order_items", "payments", "products"), refs = mapOf("customers" to CUSTOMERS)) },
            )
        },
        "check_form" to { form(CHECK, CHECK_PLAN) },
        "check_failed" to { form(CHECK, CHECK_PLAN.copy(failed = "Check constraint 'orders_total_positive' is violated.")) },
    )

    @Test
    fun newTable() = rule.shots(
        "new_table" to { newTable(NEW_TABLE, Plan(listOf("create table `warehouse`.`orders` (…)"))) },
        "new_table_review" to {
            newTable(
                NEW_TABLE.copy(review = true),
                Plan(listOf("create table `warehouse`.`orders` (\n  `id` bigint unsigned not null auto_increment,\n  `customer_id` int unsigned not null,\n  `note` varchar(500) null,\n  primary key (`id`)\n) engine = InnoDB comment 'Customer orders'")),
            )
        },
        "new_table_column" to { newTable(NEW_TABLE.copy(editing = 2, column = NEW_TABLE.columns[2]), Plan()) },
    )

    @Test
    fun browser() = rule.shots(
        "browser_new" to { BrowserScreen(BROWSER, 5, false, null, null, BrowserActions(), newSheet = true) },
        "browser_menu" to { BrowserScreen(BROWSER, 5, false, BROWSER.items().first { it.node.name == "orders" }, null, BrowserActions()) },
        "browser_rename" to {
            ask(
                TableAsk("warehouse", 2, "warehouse", "orders", "rename_table", "customer_orders"),
                Plan(
                    listOf("rename table `warehouse`.`orders`\n  to `warehouse`.`customer_orders`"),
                    listOf("Views and routines that name orders stop working: MySQL does not rewrite them. Open editors still use the old name."),
                ),
            )
        },
        "browser_truncate" to {
            ask(
                TableAsk("warehouse", 2, "warehouse", "order_items", "truncate_table"),
                Plan(listOf("truncate table `warehouse`.`order_items`"), listOf("Deletes all rows, about 182400, and resets auto_increment. It commits at once and cannot be rolled back.")),
            )
        },
        "browser_drop" to {
            ask(
                TableAsk("warehouse", 2, "warehouse", "orders", "drop_table"),
                Plan(
                    listOf("drop table `warehouse`.`orders`"),
                    listOf(
                        "Deletes the table, its indexes and about 48200 rows. It cannot be undone.",
                        "3 foreign keys point here. MySQL refuses the drop while they exist.",
                        "order_items.order_id: on delete cascade", "payments.order_id: on delete restrict", "shipments.order_id: on delete restrict",
                    ),
                ),
            )
        },
    )

    /** PostgreSQL: no position, collation or ON UPDATE; identity; whole-column indexes; Cascade on drop. */
    @Test
    fun postgres() = rule.shots(
        "pg_column_add" to {
            pg(StructureForm.Column(blankColumn("integer").copy(name = "quantity", nullable = false)), Plan(listOf("alter table \"public\".\"orders\" add column \"quantity\" integer not null")))
        },
        "pg_column_edit" to {
            val base = PG_ORDERS.forms[4]
            pg(StructureForm.Column(base.copy(data_type = "timestamp with time zone"), edit = "created_at", base = base), Plan(listOf("alter table \"public\".\"orders\"\n  alter column \"created_at\" type timestamp with time zone")))
        },
        "pg_index_form" to { pg(INDEX.copy(name = "orders_status_idx", parts = listOf(part("status"), part("created_at", desc = true))), Plan(listOf("create index \"orders_status_idx\" on \"public\".\"orders\" (\"status\", \"created_at\" desc)"))) },
        "pg_fk_form" to {
            pg(
                StructureForm.ForeignKey("orders_customer_id_fk", TableName("public", "customers"), listOf("customer_id" to "id"), "no action", "cascade"),
                Plan(listOf("alter table \"public\".\"orders\"\n  add constraint \"orders_customer_id_fk\"\n  foreign key (\"customer_id\")\n  references \"public\".\"customers\" (\"id\")\n  on update cascade")),
                state = { it.copy(tables = listOf("customers", "order_items"), refs = mapOf("customers" to PG_ORDERS.copy(columns = listOf(col("id", "integer", pk = true))))) },
            )
        },
        "pg_new_table" to { NewTableScreen(PG_NEW_TABLE, PG_LISTS, "development", false, Plan(listOf("create table \"public\".\"orders\" (…)")), null, NewTableActions(), postgres = true) },
        "pg_new_table_column" to {
            NewTableScreen(PG_NEW_TABLE.copy(editing = 0, column = PG_NEW_TABLE.columns[0]), PG_LISTS, "development", false, Plan(), null, NewTableActions(), postgres = true)
        },
        "pg_drop" to {
            ask(
                TableAsk("shop", 2, "public", "orders", "drop_table", engine = "postgres", cascade = true),
                Plan(
                    listOf("drop table \"public\".\"orders\" cascade"),
                    listOf(
                        "Deletes the table, its indexes and every row. With cascade, the views on it and the other tables' keys that point here go too.",
                        "1 foreign key points here. PostgreSQL refuses the drop while they exist, unless cascade.",
                        "order_items.order_id: on delete cascade",
                    ),
                ),
            )
        },
    )

    @Composable
    private fun pg(f: StructureForm, plan: Plan, state: (StructureState) -> StructureState = { it }) =
        tab(state(StructureState(PG_ORDERS, lists = PG_LISTS, form = f)), plan)

    @Composable
    private fun tab(state: StructureState, plan: Plan = Plan(), wanted: io.github.lamka02sk.deadlock.remote.StructureAction? = null, section: Int = 0, name: String = "orders") =
        TableScreen(
            TAB.copy(name = name), TableState(), CONN, "null", 5, false, TableActions(),
            structure = StructureView(state, plan, wanted, section),
        )

    @Composable
    private fun form(f: StructureForm, plan: Plan, wanted: io.github.lamka02sk.deadlock.remote.StructureAction? = null, state: (StructureState) -> StructureState = { it }) =
        tab(state(StructureState(ORDERS, lists = LISTS, form = f)), plan, wanted)

    @Composable
    private fun newTable(t: NewTableDraft, plan: Plan) = NewTableScreen(t, LISTS, "production", false, plan, null, NewTableActions())

    @Composable
    private fun ask(a: TableAsk, plan: Plan) = Box(Modifier.fillMaxSize()) {
        BrowserScreen(BROWSER, 5, false, null, null, BrowserActions())
        TableAskDialog(a, true, plan, {}, {}, {})
    }

    private companion object {
        val WAREHOUSE = Connection("warehouse", "warehouse", "mysql", "mysql://app@db.internal/warehouse", "production", null, false, true, false)
        val SESSION = Session(
            2, "/home/me/Documents/Code/shop-backend", "warehouse", "warehouse", "mysql", "MySQL 8.4", false, "production",
            Capabilities(true, true, true, true, true, true), manual = false, schema = "warehouse",
        )
        val CONN = ConnState.Connected(SESSION)
        val TAB = OpenTab(tableTabId("warehouse", "warehouse", "orders"), TabKind.Table, "orders", "warehouse", "production", schema = "warehouse")

        fun col(
            name: String, type: String, nullable: Boolean = false, default: String? = null, extra: String = "", pk: Boolean = false,
            fk: Boolean = false, onUpdate: String? = null, comment: String = "",
        ) = StructureColumn(
            name, type, nullable, OrNull(default), OrNull(null), extra, comment, pk, fk, OrNull(null), OrNull(null), OrNull(onUpdate),
            OrNull(null), OrNull(null),
        )

        fun ix(name: String, vararg parts: IndexPart, unique: Boolean = false, primary: Boolean = false) =
            TableIndex(name, parts.toList(), "BTREE", unique, primary, OrNull(null))

        fun part(column: String, desc: Boolean = false, prefix: Int? = null) = IndexPart(column, false, desc, OrNull(prefix))

        fun fk(name: String, from: String, fromCol: String, to: String, toCol: String, onDelete: String) =
            ForeignKey(name, TableName("warehouse", from), listOf(fromCol), TableName("warehouse", to), listOf(toCol), onDelete, "restrict")

        val COLUMNS = listOf(
            col("id", "bigint unsigned", extra = "auto_increment", pk = true),
            col("customer_id", "int unsigned", fk = true),
            col("status", "enum('pending','paid','shipped','cancelled')", default = "'pending'"),
            col("total", "decimal(12,2)"),
            col("note", "varchar(500)", nullable = true, comment = "Free text from checkout"),
            col("created_at", "timestamp", default = "CURRENT_TIMESTAMP"),
            col("updated_at", "timestamp", default = "CURRENT_TIMESTAMP", onUpdate = "CURRENT_TIMESTAMP"),
        )

        fun form(c: StructureColumn, i: Int): NewColumn {
            val type = c.column_type.substringBefore('(')
            val length = c.column_type.substringAfter('(', "").substringBefore(')')
            return blankColumn(type).copy(
                name = c.name, length = length, nullable = c.nullable, default = c.default.value.orEmpty(),
                auto_increment = "auto_increment" in c.extra, comment = c.comment, on_update = c.on_update.value != null,
                position = if (i == 0) io.github.lamka02sk.deadlock.app.FIRST else after(COLUMNS[i - 1].name),
            )
        }

        val DDL = """
            |CREATE TABLE `orders` (
            |  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
            |  `customer_id` int unsigned NOT NULL,
            |  `status` enum('pending','paid','shipped','cancelled') NOT NULL DEFAULT 'pending',
            |  `total` decimal(12,2) NOT NULL,
            |  `note` varchar(500) DEFAULT NULL COMMENT 'Free text from checkout',
            |  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
            |  `updated_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
            |  PRIMARY KEY (`id`),
            |  KEY `orders_customer_id_idx` (`customer_id`),
            |  CONSTRAINT `orders_customer_id_fk` FOREIGN KEY (`customer_id`) REFERENCES `customers` (`id`)
            |) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Customer orders'
        """.trimMargin()

        val ORDERS = StructureResult(
            view = false,
            columns = COLUMNS,
            indexes = listOf(
                ix("PRIMARY", part("id"), unique = true, primary = true),
                ix("orders_customer_id_idx", part("customer_id")),
                ix("orders_created_at_idx", part("created_at", desc = true)),
                ix("orders_status_idx", part("status"), part("note", prefix = 16)),
            ),
            foreign_keys = listOf(fk("orders_customer_id_fk", "orders", "customer_id", "customers", "id", "restrict")),
            referenced_by = listOf(
                fk("order_items_order_id_fk", "order_items", "order_id", "orders", "id", "cascade"),
                fk("payments_order_id_fk", "payments", "order_id", "orders", "id", "restrict"),
                fk("shipments_order_id_fk", "shipments", "order_id", "orders", "id", "restrict"),
            ),
            facts = TableFacts(OrNull("InnoDB"), OrNull("utf8mb4_0900_ai_ci"), OrNull(48_200), OrNull(188_743_680), OrNull(35_651_584), "Customer orders", OrNull(null)),
            checks = emptyList(),
            checks_unsupported = false,
            ddl = DDL,
            backslash_escapes = true,
            oracle = false,
            mariadb = false,
            forms = COLUMNS.mapIndexed { i, c -> form(c, i) },
        )

        val VIEW = ORDERS.copy(
            view = true,
            columns = listOf(col("id", "bigint unsigned"), col("status", "enum('pending','paid')"), col("total", "decimal(12,2)"), col("created_at", "timestamp")),
            indexes = emptyList(), foreign_keys = emptyList(), referenced_by = emptyList(),
            facts = TableFacts(OrNull(null), OrNull(null), OrNull(null), OrNull(null), OrNull(null), "", OrNull(null)),
            ddl = "CREATE VIEW `open_orders` AS select `id`, `status`, `total`, `created_at`\nfrom `orders` where `status` in ('pending','paid')",
        )

        val CUSTOMERS = ORDERS.copy(columns = listOf(col("id", "bigint unsigned", pk = true), col("email", "varchar(255)")))

        val LISTS = ListsResult(
            listOf("int", "int unsigned", "bigint", "bigint unsigned", "decimal", "varchar", "text", "enum", "date", "datetime", "timestamp", "json"),
            listOf("InnoDB", "MyISAM", "MEMORY", "ARCHIVE", "CSV"),
            listOf(listOf("utf8mb4_0900_ai_ci", "utf8mb4"), listOf("utf8mb4_general_ci", "utf8mb4"), listOf("utf8mb4_bin", "utf8mb4")),
            listOf("index", "unique", "fulltext", "spatial", "primary key"),
            listOf("restrict", "cascade", "set null", "no action"),
        )

        val PG_COLUMNS = listOf(
            col("id", "integer", extra = "generated by default as identity", pk = true),
            col("customer_id", "integer", fk = true),
            col("status", "character varying(20)", default = "'pending'::character varying"),
            col("total", "numeric(12,2)"),
            col("created_at", "timestamp without time zone", default = "now()"),
        )

        val PG_ORDERS = ORDERS.copy(
            columns = PG_COLUMNS,
            indexes = listOf(ix("orders_pkey", part("id"), unique = true, primary = true)),
            foreign_keys = emptyList(),
            facts = TableFacts(OrNull(null), OrNull(null), OrNull(48_200), OrNull(188_743_680), OrNull(35_651_584), "Customer orders", OrNull(null)),
            ddl = "CREATE TABLE public.orders (\n    id integer GENERATED BY DEFAULT AS IDENTITY,\n    ...\n);",
            backslash_escapes = false, postgres = true,
            forms = PG_COLUMNS.map { c ->
                blankColumn(c.column_type.substringBefore('(')).copy(
                    name = c.name, length = c.column_type.substringAfter('(', "").substringBefore(')'), nullable = c.nullable,
                    default = c.default.value.orEmpty(), auto_increment = "identity" in c.extra,
                )
            },
        )

        val PG_LISTS = ListsResult(
            listOf("integer", "bigint", "smallint", "numeric", "real", "double precision", "boolean", "character varying", "text", "date", "timestamp without time zone", "timestamp with time zone", "uuid", "jsonb"),
            emptyList(), emptyList(),
            listOf("index", "unique", "primary key"),
            listOf("no action", "restrict", "cascade", "set null", "set default"),
        )

        val PG_NEW_TABLE = NewTableDraft(
            "shop", "public", name = "orders",
            columns = listOf(
                blankColumn("integer").copy(name = "id", nullable = false, auto_increment = true),
                blankColumn("character varying").copy(name = "note", length = "500"),
                blankColumn("timestamp with time zone").copy(name = "created_at", nullable = false, default = "now()"),
            ),
            primaryKey = listOf("id"), comment = "Customer orders",
        )

        val UPDATED = ORDERS.forms[6]
        val EDIT = StructureForm.Column(
            UPDATED.copy(data_type = "datetime", length = "3", default = "CURRENT_TIMESTAMP(3)", comment = "Last change to the row"),
            edit = "updated_at", base = UPDATED,
        )
        val CHANGE = Plan(
            listOf("alter table `warehouse`.`orders`\n  change column `updated_at` `updated_at`\n  datetime(3) not null\n  default CURRENT_TIMESTAMP(3)\n  on update current_timestamp(3)\n  comment 'Last change to the row'\n  after `created_at`"),
            listOf("The type changes on a table with rows. Existing values may be truncated or rejected."),
        )

        val INDEX = StructureForm.Index("orders_status_created_idx", "index", listOf(part("status"), part("created_at")))

        val CHECK = StructureForm.Check("orders_total_positive", "total >= 0")
        val CHECK_PLAN = Plan(listOf("alter table `warehouse`.`orders`\n  add constraint `orders_total_positive`\n  check (total >= 0)"))

        val NEW_TABLE = NewTableDraft(
            "warehouse", "warehouse", name = "orders",
            columns = listOf(
                blankColumn("bigint unsigned").copy(name = "id", nullable = false, auto_increment = true),
                blankColumn("int unsigned").copy(name = "customer_id", nullable = false),
                blankColumn("varchar").copy(name = "note", length = "500"),
            ),
            primaryKey = listOf("id"), engine = "InnoDB", collation = "utf8mb4_0900_ai_ci", comment = "Customer orders",
        )

        val TABLES = listOf("customers", "order_items", "orders", "payments", "products", "stock").map { ObjectNode(it, "table", children = emptyList()) }

        val BROWSER = BrowserState(
            WAREHOUSE, SESSION,
            loads = mapOf(
                emptyList<String>() to NodeLoad.Loaded(listOf(ObjectNode("shop", "database"), ObjectNode("warehouse", "database"))),
                listOf("warehouse") to NodeLoad.Loaded(listOf(ObjectNode("Tables", "group", children = TABLES), ObjectNode("Views", "group", children = listOf(ObjectNode("open_orders", "view"))))),
            ),
            open = setOf(listOf("warehouse", "Tables")),
            schema = "warehouse",
        )
    }
}
