package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.app.BrowserState
import io.github.lamka02sk.deadlock.app.ConnState
import io.github.lamka02sk.deadlock.app.NodeLoad
import io.github.lamka02sk.deadlock.app.ObjectAsk
import io.github.lamka02sk.deadlock.app.ObjectPage
import io.github.lamka02sk.deadlock.app.ObjectState
import io.github.lamka02sk.deadlock.app.OpenTab
import io.github.lamka02sk.deadlock.app.Plan
import io.github.lamka02sk.deadlock.app.TabKind
import io.github.lamka02sk.deadlock.app.code
import io.github.lamka02sk.deadlock.app.codeOn
import io.github.lamka02sk.deadlock.app.firstPage
import io.github.lamka02sk.deadlock.app.pages
import io.github.lamka02sk.deadlock.app.saveChange
import io.github.lamka02sk.deadlock.remote.ApplyOutcome
import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.ChangePlan
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.Elapsed
import io.github.lamka02sk.deadlock.remote.EventProps
import io.github.lamka02sk.deadlock.remote.Every
import io.github.lamka02sk.deadlock.remote.FinalState
import io.github.lamka02sk.deadlock.remote.KindInfo
import io.github.lamka02sk.deadlock.remote.MatViewProps
import io.github.lamka02sk.deadlock.remote.ObjectDefinition
import io.github.lamka02sk.deadlock.remote.ObjectDraft
import io.github.lamka02sk.deadlock.remote.ObjectError
import io.github.lamka02sk.deadlock.remote.ObjectNode
import io.github.lamka02sk.deadlock.remote.ObjectPlan
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.Param
import io.github.lamka02sk.deadlock.remote.PartStatus
import io.github.lamka02sk.deadlock.remote.Properties
import io.github.lamka02sk.deadlock.remote.RoutineProps
import io.github.lamka02sk.deadlock.remote.Schedule
import io.github.lamka02sk.deadlock.remote.SequenceProps
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.SourceProps
import io.github.lamka02sk.deadlock.remote.Step
import io.github.lamka02sk.deadlock.remote.StepResult
import io.github.lamka02sk.deadlock.remote.SynonymProps
import io.github.lamka02sk.deadlock.remote.TriggerProps
import io.github.lamka02sk.deadlock.remote.ViewProps
import io.github.lamka02sk.deadlock.ui.screens.BrowserActions
import io.github.lamka02sk.deadlock.ui.screens.BrowserScreen
import io.github.lamka02sk.deadlock.ui.screens.ObjectActions
import io.github.lamka02sk.deadlock.ui.screens.ObjectAskDialog
import io.github.lamka02sk.deadlock.ui.screens.ObjectScreen
import io.github.lamka02sk.deadlock.ui.screens.ObjectView
import io.github.lamka02sk.deadlock.ui.components.StripState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Phase 32b's object editors, light and dark, at the canvas's 412×915. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class ObjectShotTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun trigger() = rule.shots(
        "trigger_edit" to { edit(TRIGGER, TRIGGER_DRAFT, TRIGGER_PLAN, tables = TABLES) },
        "trigger_loading" to { obj(OpenTab("t", TabKind.Object, "orders_audit_bu", "warehouse", "production", ref = TRIGGER.`object`), null, null, ObjectState(loading = true)) },
        "trigger_new" to {
            fresh(TRIGGER.draft().copy(`object` = TRIGGER.`object`.copy(name = ""), props = NEW_TRIGGER), "To finish: name, table.", "orders_audit_bi", tables = TABLES)
        },
        "trigger_statements" to { edit(TRIGGER, TRIGGER_DRAFT, TRIGGER_PLAN, tables = TABLES) { it.copy(statements = true) } },
        "trigger_confirm" to { edit(TRIGGER, TRIGGER_DRAFT, TRIGGER_PLAN, tables = TABLES, confirming = true) },
        "object_gone" to { obj(OpenTab("t", TabKind.Object, "orders_audit_bu", "warehouse", "production", ref = TRIGGER.`object`), null, null, ObjectState(gone = true)) },
    )

    @Test
    fun outcome() = rule.shots(
        "outcome_changed" to { edit(TRIGGER, TRIGGER.draft(), null, tables = TABLES) { it.copy(outcome = outcome("changed", step("replace", "Replace orders_audit_bu", "done"))) } },
        "outcome_restored" to {
            edit(TRIGGER, TRIGGER_DRAFT, TRIGGER_PLAN, tables = TABLES) {
                it.copy(outcome = outcome("restored", step("check", "Check the new definition on an empty copy of orders", "done"), step("swap", "Drop orders_audit_bu and create it again", "failed", SYNTAX), step("restore", "Restore the original", "done")))
            }
        },
        "outcome_missing" to {
            edit(TRIGGER, TRIGGER_DRAFT, TRIGGER_PLAN, tables = TABLES) {
                it.copy(
                    outcome = ApplyOutcome(
                        listOf(step("swap", "Drop and create the trigger", "failed", SYNTAX), step("restore", "Restore the original", "failed", SYNTAX)),
                        FinalState("missing", TRIGGER.source + ";\n", OrNull("/home/me/shop/.deadlock/backups/warehouse-warehouse-trigger-orders_audit_bu-20261127-101500.sql")),
                        emptyList(), listOf(SYNTAX), emptyList(),
                    ),
                )
            }
        },
        // The outcome sheet closed: the object is gone, the backup stays in sight and the draft can create it again.
        "object_vanished" to {
            val missing = ApplyOutcome(
                emptyList(),
                FinalState("missing", TRIGGER.source + ";\n", OrNull("/home/me/shop/.deadlock/backups/warehouse-warehouse-trigger-orders_audit_bu-20261127-101500.sql")),
                emptyList(), emptyList(), emptyList(),
            )
            obj(
                OpenTab("t", TabKind.Object, "orders_audit_bu", "warehouse", "production", ref = TRIGGER.`object`), null, TRIGGER_DRAFT,
                ObjectState(tables = TABLES, missing = missing, vanished = true), Plan(listOf(TRIGGER_PLAN.preview), TRIGGER_PLAN.hints), TRIGGER_PLAN,
            )
        },
    )

    @Test
    fun view() = rule.shots(
        "view_edit" to { edit(VIEW, VIEW.draft().copy(props = VIEW_PROPS.copy(algorithm = "merge")), VIEW_PLAN) },
        "view_new" to { fresh(ObjectDraft(ObjectRef("warehouse", "", "view"), VIEW_PROPS.copy(check = "none", query = "SELECT\n  -- columns\nFROM -- table")), "To finish: name.", "paid_orders") },
    )

    @Test
    fun routine() = rule.shots(
        "routine_edit" to { edit(ROUTINE, ROUTINE_DRAFT, ROUTINE_PLAN, env = "staging", conn = "billing") },
        "routine_new" to { fresh(ObjectDraft(ObjectRef("billing", "", "procedure"), ROUTINE_PROPS.copy(params = emptyList(), comment = "", body = "BEGIN\n  -- …\nEND")), "To finish: name.", "adjust_stock", env = "staging", conn = "billing") },
        "routine_source" to {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { edit(ROUTINE, ROUTINE_DRAFT, ROUTINE_PLAN, env = "staging", conn = "billing", page = ObjectPage.Source, keyboard = true, caret = 120) }
                KeyboardPlaceholder()
            }
        },
        "function_edit" to { edit(FUNCTION, FUNCTION_DRAFT, FUNCTION_PLAN) },
        "function_new" to { fresh(ObjectDraft(ObjectRef("warehouse", "", "function"), FUNCTION_PROPS.copy(params = emptyList(), returns = "", comment = "", deterministic = false, security = "definer", data_access = OrNull(null))), "To finish: name, returns.", "order_tax") },
        "read_only" to { edit(READ_ONLY, READ_ONLY.draft(), null) },
    )

    @Test
    fun event() = rule.shots(
        "event_edit" to { edit(EVENT, EVENT.draft().copy(props = EVENT_PROPS.copy(schedule = Schedule(every = Every("1", "day", "2026-11-25 02:00:00", "")))), EVENT_PLAN) },
        "event_new" to { fresh(ObjectDraft(ObjectRef("warehouse", "", "event"), EVENT_PROPS.copy(schedule = Schedule(every = Every("1", "day", "", "")), preserve = false, comment = "", body = "-- statement to run")), "To finish: name, body.", "hourly_cleanup") },
        "sequence_edit" to { edit(SEQUENCE, SEQUENCE.draft().copy(props = SEQUENCE_PROPS.copy(cache = "500")), SEQUENCE_PLAN, env = "staging", conn = "billing") },
    )

    @Test
    fun oracle() = rule.shots(
        "ora_trigger" to { edit(ORA_TRIGGER, ORA_TRIGGER.draft().copy(props = ORA_TRIGGER_PROPS.copy(enabled = false)), plan("ALTER", "ALTER TRIGGER BILLING.AUDIT_INVOICES_BIU DISABLE;\n", "1 change: Enabled"), env = "development", conn = "erp", tables = listOf("INVOICES", "PAYMENTS")) },
        "ora_function" to { edit(ORA_FUNCTION, ORA_FUNCTION.draft().copy(props = ORA_FUNCTION_PROPS), ORA_FUNCTION_PLAN, env = "development", conn = "erp") },
        "ora_sequence" to { edit(ORA_SEQUENCE, ORA_SEQUENCE.draft().copy(props = ORA_SEQUENCE_PROPS.copy(cache = "100")), plan("ALTER", "ALTER SEQUENCE BILLING.INVOICE_SEQ CACHE 100;\n", "1 change: Cache"), env = "development", conn = "erp") },
        "synonym" to { edit(SYNONYM, SYNONYM.draft().copy(props = SYNONYM_PROPS), plan("CREATE OR REPLACE", "CREATE OR REPLACE SYNONYM\n  BILLING.INVOICES_REMOTE\n  FOR FINANCE.INVOICES@FIN_LINK;\n", "1 change: DB link"), env = "development", conn = "erp") },
        "mat_view" to { edit(MAT_VIEW, MAT_VIEW.draft().copy(props = MAT_VIEW_PROPS), MAT_VIEW_PLAN, env = "development", conn = "erp") },
        "object_type" to { edit(TYPE, TYPE.draft(), null, env = "development", conn = "erp") },
        "package_errors" to { edit(PACKAGE, PACKAGE.draft().copy(props = PACKAGE_PROPS.copy(body = PACKAGE_PROPS.body.replace("tax_rate", "tax_rate "))), plan("CREATE OR REPLACE", "CREATE OR REPLACE PACKAGE BODY BILLING.INVOICE_PKG AS …\n", "1 change: Body"), env = "development", conn = "erp", page = ObjectPage.Body) },
    )

    @Test
    fun postgres() = rule.shots(
        "pg_trigger" to {
            edit(PG_TRIGGER, PG_TRIGGER.draft().copy(props = PG_TRIGGER_PROPS.copy(events = listOf("insert", "update"))), pgPlan("DROP TRIGGER \"audit\" ON \"public\".\"orders\";\nCREATE TRIGGER \"audit\" …", "1 change: Events"), env = "development", conn = "shop_pg", tables = listOf("customers", "orders"))
        },
        "pg_trigger_new" to {
            fresh(ObjectDraft(ObjectRef("public", "", "trigger"), PG_TRIGGER_PROPS.copy(table = "", body = "")), "To finish: name, pick a table, body.", "new_trigger", env = "development", conn = "shop_pg", postgres = true)
        },
        "pg_function" to { edit(PG_FUNCTION, PG_FUNCTION.draft(), null, env = "development", conn = "shop_pg") },
        "pg_view" to { edit(PG_VIEW, PG_VIEW.draft().copy(props = PG_VIEW_PROPS.copy(check = "local")), pgPlan("CREATE OR REPLACE VIEW \"public\".\"open_orders\" AS …", "1 change: Check option"), env = "development", conn = "shop_pg") },
        "pg_mat_view_new" to {
            fresh(ObjectDraft(ObjectRef("public", "", "materialized_view"), PG_MAT_VIEW_PROPS), "To finish: name.", "new_materialized_view", env = "development", conn = "shop_pg", postgres = true)
        },
        "pg_sequence" to { edit(PG_SEQUENCE, PG_SEQUENCE.draft().copy(props = PG_SEQUENCE_PROPS.copy(cache = "20")), pgPlan("ALTER SEQUENCE \"public\".\"orders_id_seq\" CACHE 20", "1 change: Cache"), env = "development", conn = "shop_pg") },
        "pg_type" to { edit(PG_TYPE, PG_TYPE.draft(), null, env = "development", conn = "shop_pg") },
        "pg_rename" to {
            ask(
                ObjectAsk("shop_pg", 2, ObjectRef("public", "add(integer, integer)", "function"), "rename", "plus"),
                Plan(listOf("ALTER FUNCTION \"public\".\"add\"(integer, integer) RENAME TO \"plus\"")),
            )
        },
    )

    @Test
    fun browser() = rule.shots(
        "browser_new_kinds" to { BrowserScreen(BROWSER, 5, false, null, null, BrowserActions(), newSheet = true, kinds = KINDS) },
        "object_rename" to {
            ask(
                ObjectAsk("warehouse", 2, ObjectRef("warehouse", "open_orders", "view"), "rename", "paid_orders"),
                Plan(listOf("RENAME TABLE `warehouse`.`open_orders` TO `warehouse`.`paid_orders`")),
            )
        },
        "object_drop" to {
            ask(
                ObjectAsk("warehouse", 2, ObjectRef("warehouse", "open_orders", "view"), "drop"),
                Plan(listOf("DROP VIEW `warehouse`.`open_orders`"), listOf("The view is gone at once. Copy its CREATE statement first to run it again.")),
            )
        },
    )

    // ---- how a state is drawn

    @Composable
    private fun obj(
        tab: OpenTab,
        def: ObjectDefinition?,
        draft: ObjectDraft?,
        state: ObjectState,
        plan: Plan = Plan(),
        planned: ObjectPlan? = null,
        oracle: Boolean = false,
        placeholder: String = "",
        page: ObjectPage? = null,
        keyboard: Boolean? = null,
        caret: Int = 0,
        postgres: Boolean = false,
    ) {
        val shown = draft?.let { d -> page ?: firstPage(pages(d.`object`.kind, d.props, oracle, postgres)) }
        val field = shown?.let { p -> draft.props.let { codeOn(p, it, oracle, postgres) } }
        val text = field?.let { draft.props.code(it) }.orEmpty()
        val wanted = draft?.let { saveChange(def, it) }
        ObjectScreen(
            ObjectView(
                tab, state.copy(definition = def), draft, shown, { TextFieldValue(text, TextRange(caret.coerceAtMost(text.length))) }, plan, wanted, planned,
                ConnState.Connected(SESSION), oracle, placeholder, canRename = def?.`object`?.kind == "view", keyboard = keyboard,
                postgres = postgres, syntax = if (postgres) io.github.lamka02sk.deadlock.app.sqlSyntax("postgres", null) else io.github.lamka02sk.deadlock.app.SqlSyntax.Default,
            ),
            5, ObjectActions(),
            strip = { StripState(emptyList(), canUndo = true) },
        )
    }

    @Composable
    private fun edit(
        def: ObjectDefinition,
        draft: ObjectDraft,
        planned: ObjectPlan?,
        env: String = "production",
        conn: String = "warehouse",
        tables: List<String>? = null,
        page: ObjectPage? = null,
        confirming: Boolean = false,
        keyboard: Boolean? = null,
        caret: Int = 0,
        state: (ObjectState) -> ObjectState = { it },
    ) {
        val tab = OpenTab("t", TabKind.Object, def.`object`.name, conn, env, schema = def.`object`.schema, ref = def.`object`)
        val p = when {
            planned != null -> Plan(listOf(planned.preview), planned.hints, confirming = confirming)
            draft == def.draft() -> Plan()
            else -> Plan(emptyList(), emptyList())
        }
        obj(tab, def, draft, state(ObjectState(tables = tables)), p, planned, def.flavor == "oracle", page = page, keyboard = keyboard, caret = caret, postgres = def.flavor == "postgres")
    }

    @Composable
    private fun fresh(
        draft: ObjectDraft, invalid: String, placeholder: String, env: String = "production", conn: String = "warehouse", tables: List<String>? = null,
        postgres: Boolean = false,
    ) {
        val tab = OpenTab("t", TabKind.Object, "New ${draft.`object`.kind}", conn, env, schema = draft.`object`.schema, ref = draft.`object`, fresh = true)
        obj(tab, null, draft, ObjectState(tables = tables), Plan(invalid = invalid), placeholder = placeholder, postgres = postgres)
    }

    @Composable
    private fun ask(a: ObjectAsk, plan: Plan) = Box(Modifier.fillMaxSize()) {
        BrowserScreen(BROWSER, 5, false, null, null, BrowserActions(), kinds = KINDS)
        ObjectAskDialog(a, true, plan, {}, {}, {})
    }

    private companion object {
        val SESSION = Session(
            2, "/home/me/Documents/Code/shop-backend", "warehouse", "warehouse", "mysql", "MySQL 8.4", false, "production",
            Capabilities(true, true, true, true, true, true), manual = false, schema = "warehouse",
        )
        val TABLES = listOf("customers", "orders", "stock")

        fun pgPlan(preview: String, vararg hints: String) = ObjectPlan(
            ChangePlan("postgres", ObjectRef("", "", "view"), OrNull(null), emptyList(), true, listOf("x"), emptyList(), "", false),
            preview, "CREATE OR REPLACE", 1, null, hints.toList(),
        )

        val PG_TRIGGER_PROPS = TriggerProps("orders", "", "after", listOf("insert"), emptyList(), true, "", OrNull(null), "", true, "audit_row()")
        val PG_TRIGGER = def("public", "audit on orders", "trigger", PG_TRIGGER_PROPS, "CREATE TRIGGER audit AFTER INSERT ON public.orders FOR EACH ROW EXECUTE FUNCTION audit_row()", "postgres")
        val PG_FUNCTION = def(
            "public", "add(integer, integer)", "function",
            SourceProps(
                "FUNCTION public.add(a integer, b integer)\n RETURNS integer\n LANGUAGE plpgsql\n IMMUTABLE\nAS \$function\$\nBEGIN\n  -- the sum, or null\n  RETURN a + b;\nEND;\n\$function\$",
                "",
            ),
            "CREATE OR REPLACE FUNCTION public.add(a integer, b integer) …", "postgres",
            facts = listOf(listOf("Language", "plpgsql"), listOf("Owner", "app"), listOf("Returns", "integer"), listOf("Volatility", "immutable")),
        )
        val PG_VIEW_PROPS = ViewProps("undefined", "", "definer", "none", false, "", "SELECT id, status, total\n  FROM orders\n WHERE status = 'pending'")
        val PG_VIEW = def("public", "open_orders", "view", PG_VIEW_PROPS, "CREATE OR REPLACE VIEW public.open_orders AS …", "postgres")
        val PG_MAT_VIEW_PROPS = MatViewProps("complete", "on_demand", "", "", false, true, "SELECT 1 AS one")
        val PG_SEQUENCE_PROPS = SequenceProps("1", "1", "1", "2147483647", "1", false, false, "", "48210")
        val PG_SEQUENCE = def("public", "orders_id_seq", "sequence", PG_SEQUENCE_PROPS, "CREATE SEQUENCE public.orders_id_seq …", "postgres")
        val PG_TYPE = def("public", "mood", "type", SourceProps("TYPE public.mood AS ENUM ('sad', 'ok', 'happy')", ""), "CREATE TYPE public.mood AS ENUM ('sad', 'ok', 'happy');", "postgres")

        fun def(
            schema: String, name: String, kind: String, props: Properties, source: String, flavor: String = "mysql",
            status: List<PartStatus> = emptyList(), errors: List<ObjectError> = emptyList(), facts: List<List<String>> = emptyList(),
            siblings: List<String> = emptyList(), readOnly: String? = null,
        ) = ObjectDefinition(
            ObjectRef(schema, name, kind), flavor, props, source, emptyList(), OrNull(readOnly), status, errors, emptyList(), facts, siblings, emptyList(), false,
        )

        fun plan(verb: String, preview: String, vararg hints: String, statements: Int = 1, warning: String? = null, steps: List<Step> = emptyList(), changes: List<String> = listOf("x")) =
            ObjectPlan(
                ChangePlan("mysql", ObjectRef("", "", "view"), OrNull(null), steps, warning == null, changes, emptyList(), "", false),
                preview, verb, statements, warning, hints.toList(),
            )

        fun step(kind: String, description: String, status: String, error: ObjectError? = null) =
            StepResult(kind, description, status, Elapsed(0, if (status == "not_run") 0 else 12_000_000), OrNull(error))

        fun outcome(state: String, vararg steps: StepResult) = ApplyOutcome(steps.toList(), FinalState(state), emptyList(), emptyList(), emptyList())

        val SYNTAX = ObjectError("1064 (42000)", "You have an error in your SQL syntax near 'THEN' at line 4", OrNull(7), OrNull(null), OrNull(4), "", false)

        // MySQL trigger (`Trigger`)
        val BODY = "BEGIN\n  IF NEW.status <> OLD.status\n  THEN\n    INSERT INTO order_audit (order_id, old_status, new_status, changed_at)\n    VALUES (OLD.id, OLD.status, NEW.status, NOW());\n  END IF;\nEND"
        val TRIGGER_PROPS = TriggerProps("orders", "", "before", listOf("update"), emptyList(), true, "", OrNull(listOf("follows", "orders_touch_bu")), "shop_admin@%", true, BODY)
        val TRIGGER = def(
            "warehouse", "orders_audit_bu", "trigger", TRIGGER_PROPS,
            "CREATE DEFINER=`shop_admin`@`%` TRIGGER `orders_audit_bu` BEFORE UPDATE ON `orders` FOR EACH ROW FOLLOWS `orders_touch_bu`\n$BODY",
            siblings = listOf("orders_touch_bu", "orders_audit_bu"),
        )
        val TRIGGER_DRAFT = TRIGGER.draft().copy(props = TRIGGER_PROPS.copy(body = BODY.replace("OLD.status\n", "OLD.status\n     AND NEW.status <> 'draft'\n")))
        val NEW_TRIGGER = TriggerProps("", "", "before", listOf("insert"), emptyList(), true, "", OrNull(null), "", true, "BEGIN\n  -- NEW.column = …;\nEND")
        val TRIGGER_PLAN = plan(
            "DROP + CREATE",
            """
            |-- Check the new definition on an empty copy of orders (nothing fires)
            |CREATE TABLE _dl_check_orders LIKE orders;
            |CREATE TRIGGER _dl_check_bu BEFORE UPDATE
            |  ON _dl_check_orders FOR EACH ROW
            |BEGIN
            |  IF NEW.status <> OLD.status
            |     AND NEW.status <> 'draft'
            |  THEN
            |    INSERT INTO order_audit
            |      (order_id, old_status, new_status, changed_at)
            |    VALUES (OLD.id, OLD.status, NEW.status, NOW());
            |  END IF;
            |END;
            |DROP TABLE _dl_check_orders;
            |
            |-- Drop orders_audit_bu and create it again
            |DROP TRIGGER warehouse.orders_audit_bu;
            |CREATE DEFINER=`shop_admin`@`%`
            |  TRIGGER warehouse.orders_audit_bu
            |  BEFORE UPDATE ON orders FOR EACH ROW
            |  FOLLOWS orders_touch_bu
            |BEGIN
            |  …
            |END;
            |
            |-- Only if the step before fails: restore the original
            |-- CREATE DEFINER=`shop_admin`@`%` TRIGGER …;
            """.trimMargin(),
            "1 change: Body", "1 more only to restore",
            statements = 5,
            warning = "MySQL commits DDL immediately; the original is restored automatically if the new definition fails. Between the DROP and the CREATE, updates to orders run without this trigger for a few milliseconds.",
            steps = listOf(
                Step("check", "Check the new definition on an empty copy of orders", listOf("a", "b", "c"), emptyList(), true),
                Step("swap", "Drop orders_audit_bu and create it again", listOf("a", "b"), emptyList(), false),
                Step("restore", "Only if step 2 fails: restore the original", listOf("a"), emptyList(), false),
            ),
            changes = listOf("Body"),
        )

        // MySQL view (`ViewForm`)
        val VIEW_PROPS = ViewProps("undefined", "shop_admin@%", "definer", "cascaded", false, "", "SELECT id, customer_id, status, total, created_at\nFROM orders\nWHERE status IN ('pending', 'paid')")
        val VIEW = def("warehouse", "open_orders", "view", VIEW_PROPS, "CREATE ALGORITHM=UNDEFINED DEFINER=`shop_admin`@`%` SQL SECURITY DEFINER VIEW `open_orders` AS ${VIEW_PROPS.query}")
        val VIEW_PLAN = plan(
            "CREATE OR REPLACE",
            "CREATE OR REPLACE ALGORITHM=MERGE\n  DEFINER=`shop_admin`@`%`\n  SQL SECURITY DEFINER\n  VIEW warehouse.open_orders AS\nSELECT id, customer_id, status, total, created_at\nFROM orders\nWHERE status IN ('pending', 'paid')\nWITH CASCADED CHECK OPTION;\n",
            "1 change: Algorithm", "Grants are kept",
        )

        // MySQL procedure (`Routine`) and function (`FnForm`)
        val ROUTINE_PROPS = RoutineProps(
            listOf(Param("in", "p_product_id", "BIGINT UNSIGNED", "", false), Param("in", "p_qty", "INT", "", false), Param("out", "p_new_stock", "INT", "", false), Param("in", "p_reason", "VARCHAR(64)", "", false)),
            "", false, OrNull("modifies_sql_data"), "definer", "Adds stock", "billing_app@%", false, false,
            "BEGIN\n  UPDATE stock SET quantity = quantity + p_qty\n   WHERE product_id = p_product_id;\n  SELECT quantity INTO p_new_stock FROM stock\n   WHERE product_id = p_product_id;\n  INSERT INTO stock_moves (product_id, qty, reason, moved_at)\n  VALUES (p_product_id, p_qty, p_reason, NOW());\nEND",
        )
        val ROUTINE = def("billing", "restock_product", "procedure", ROUTINE_PROPS.copy(params = ROUTINE_PROPS.params.dropLast(1)), "CREATE PROCEDURE …")
        val ROUTINE_DRAFT = ROUTINE.draft().copy(props = ROUTINE_PROPS.copy(comment = "Adds stock, logs the movement with a reason"))
        val ROUTINE_PLAN = plan("CREATE OR REPLACE", "DROP PROCEDURE billing.restock_product;\nCREATE …;\n", "3 changes: Comment, Parameters, Body", statements = 3)
        val FUNCTION_PROPS = RoutineProps(
            listOf(Param("in", "p_order_id", "BIGINT", "", false)), "DECIMAL(12,2)", true, OrNull("reads_sql_data"), "invoker", "Order total incl. lines and shipping", "", false, false, "BEGIN\n  RETURN 0;\nEND",
        )
        val FUNCTION = def("warehouse", "order_total", "function", FUNCTION_PROPS.copy(data_access = OrNull("contains_sql"), comment = "Order total"), "CREATE FUNCTION …")
        val FUNCTION_DRAFT = FUNCTION.draft().copy(props = FUNCTION_PROPS)
        val FUNCTION_PLAN = plan("ALTER", "ALTER FUNCTION warehouse.order_total\n  READS SQL DATA\n  COMMENT 'Order total incl. lines and shipping';\n", "2 changes: Data access, Comment")
        val READ_ONLY = def(
            "warehouse", "close_period", "procedure", ROUTINE_PROPS.copy(params = emptyList(), comment = "", data_access = OrNull(null), definer = "", body = ""), "CREATE PROCEDURE `close_period`() -- body not visible",
            readOnly = "MySQL returns no body for close_period: you are not its definer and lack SHOW_ROUTINE. Properties are shown read-only; Apply and Drop are off.",
        )

        // MySQL event (`EventForm`) and MariaDB sequence (`SequenceForm`)
        val EVENT_PROPS = EventProps(Schedule(every = Every("1", "day", "2026-11-24 02:00:00", "")), true, "enable", "Daily sales rollup", "", "CALL rebuild_stats(CURRENT_DATE - INTERVAL 1 DAY)")
        val EVENT = def("warehouse", "nightly_rollup", "event", EVENT_PROPS, "CREATE EVENT …")
        val EVENT_PLAN = plan("ALTER", "ALTER EVENT warehouse.nightly_rollup\n  ON SCHEDULE EVERY 1 DAY\n  STARTS '2026-11-25 02:00:00';\n", "1 change: Starts")
        val SEQUENCE_PROPS = SequenceProps("1000", "1", "1", "9223372036854775806", "1000", false, false, "", "24001")
        val SEQUENCE = def("billing", "invoice_no_seq", "sequence", SEQUENCE_PROPS, "CREATE SEQUENCE …", flavor = "mariadb")
        val SEQUENCE_PLAN = plan("ALTER", "ALTER SEQUENCE billing.invoice_no_seq\n  INCREMENT BY 1 CACHE 500;\n", "1 change: Cache")

        // Oracle
        val VALID = listOf(PartStatus("TRIGGER", true))
        val ORA_TRIGGER_PROPS = TriggerProps(
            "INVOICES", "", "before", listOf("insert", "update"), listOf("STATUS", "TOTAL"), true, "new.status <> old.status",
            OrNull(listOf("follows", "INVOICES_STAMP_BIU")), "", true, "BEGIN\n  :new.updated_at := SYSDATE;\nEND;",
        )
        val ORA_TRIGGER = def("BILLING", "AUDIT_INVOICES_BIU", "trigger", ORA_TRIGGER_PROPS, "TRIGGER AUDIT_INVOICES_BIU …", "oracle", VALID, siblings = listOf("INVOICES_STAMP_BIU", "AUDIT_INVOICES_BIU"))
        val ORA_FUNCTION_PROPS = RoutineProps(
            listOf(Param("in", "P_INVOICE_ID", "NUMBER", "", false), Param("in", "P_AS_OF", "DATE", "SYSDATE", false), Param("out", "P_DAYS_LATE", "PLS_INTEGER", "", false)),
            "NUMBER", true, OrNull(null), "definer", "", "", false, false, "  v_days PLS_INTEGER;\nBEGIN\n  RETURN 0;\nEND;",
        )
        val ORA_FUNCTION = def("BILLING", "CALC_LATE_FEE", "function", ORA_FUNCTION_PROPS.copy(params = ORA_FUNCTION_PROPS.params.dropLast(1)), "FUNCTION CALC_LATE_FEE …", "oracle", listOf(PartStatus("FUNCTION", true)))
        val ORA_FUNCTION_PLAN = plan(
            "CREATE OR REPLACE",
            "CREATE OR REPLACE FUNCTION\n  BILLING.CALC_LATE_FEE(\n  P_INVOICE_ID IN NUMBER,\n  P_AS_OF IN DATE DEFAULT SYSDATE,\n  P_DAYS_LATE OUT PLS_INTEGER\n) RETURN NUMBER AUTHID DEFINER DETERMINISTIC\nIS\n  -- body from the editor\n",
            "1 change: Parameters", "Grants are kept",
        )
        val ORA_SEQUENCE_PROPS = SequenceProps("1", "1", "1", "9999999999999999999999999999", "20", false, false, "", "48120")
        val ORA_SEQUENCE = def("BILLING", "INVOICE_SEQ", "sequence", ORA_SEQUENCE_PROPS, "SEQUENCE …", "oracle", listOf(PartStatus("SEQUENCE", true)))
        val SYNONYM_PROPS = SynonymProps(false, "FINANCE", "INVOICES", "FIN_LINK")
        val SYNONYM = def(
            "BILLING", "INVOICES_REMOTE", "synonym", SYNONYM_PROPS.copy(db_link = ""), "SYNONYM …", "oracle", listOf(PartStatus("SYNONYM", true)),
            facts = listOf(listOf("Resolves to a table", "FINANCE.INVOICES@FIN_LINK")),
        )
        val MAT_VIEW_PROPS = MatViewProps("force", "on_demand", "SYSDATE", "TRUNC(SYSDATE) + 1 + 2/24", true, false, "SELECT …")
        val MAT_VIEW = def("BILLING", "MONTHLY_REVENUE_MV", "materialized_view", MAT_VIEW_PROPS.copy(method = "complete", next = "TRUNC(SYSDATE) + 1"), "MATERIALIZED VIEW …", "oracle", listOf(PartStatus("MATERIALIZED VIEW", true)))
        val MAT_VIEW_PLAN = plan("ALTER", "ALTER MATERIALIZED VIEW\n  BILLING.MONTHLY_REVENUE_MV\n  REFRESH FORCE ON DEMAND\n  START WITH SYSDATE\n  NEXT TRUNC(SYSDATE) + 1 + 2/24;\n", "2 changes: Refresh method, Next")
        val TYPE = def(
            "BILLING", "ADDRESS_T", "type", SourceProps("TYPE ADDRESS_T AS OBJECT (\n  STREET VARCHAR2(80),\n  CITY VARCHAR2(40),\n  POSTCODE VARCHAR2(10),\n  MEMBER FUNCTION FORMAT_LINE RETURN VARCHAR2\n);", ""),
            "TYPE ADDRESS_T …", "oracle", listOf(PartStatus("TYPE", true)),
            facts = listOf(listOf("STREET", "VARCHAR2(80)"), listOf("CITY", "VARCHAR2(40)"), listOf("POSTCODE", "VARCHAR2(10)"), listOf("FORMAT_LINE", "member function, returns VARCHAR2")),
        )
        val PACKAGE_PROPS = SourceProps(
            "PACKAGE INVOICE_PKG AS\n  FUNCTION net_total(p_invoice_id IN NUMBER) RETURN NUMBER;\n  FUNCTION gross_total(p_invoice_id IN NUMBER) RETURN NUMBER;\n  PROCEDURE issue(p_invoice_id IN NUMBER);\nEND INVOICE_PKG;",
            "PACKAGE BODY INVOICE_PKG AS\n  FUNCTION net_total(p_invoice_id IN NUMBER) RETURN NUMBER IS\n    v_total NUMBER;\n  BEGIN\n    SELECT SUM(qty * unit_price) INTO v_total\n    FROM invoice_lines\n    WHERE invoice_id = p_invoice_id;\n    RETURN NVL(v_total, 0);\n  END net_total;\n\n  FUNCTION gross_total(p_invoice_id IN NUMBER) RETURN NUMBER IS\n  BEGIN\n    -- tax rate moved to TAX_RATES in 2026.11\n    RETURN net_total(p_invoice_id) * (1 + tax_rate);\n  END gross_total;\n\n  PROCEDURE issue(p_invoice_id IN NUMBER) IS\n  BEGIN\n    UPDATE invoices SET status = 'ISSUED' WHERE id = p_invoice_id;\n  END issue;\nEND INVOICE_PKG;",
        )
        val PACKAGE = def(
            "BILLING", "INVOICE_PKG", "package", PACKAGE_PROPS, "PACKAGE INVOICE_PKG …", "oracle", listOf(PartStatus("PACKAGE", true), PartStatus("PACKAGE BODY", false)),
            errors = listOf(
                ObjectError("PLS-00201", "identifier 'TAX_RATE' must be declared", OrNull(14), OrNull(43), OrNull(14), "PACKAGE BODY", false),
                ObjectError("PL/SQL", "Statement ignored", OrNull(14), OrNull(5), OrNull(14), "PACKAGE BODY", false),
            ),
        )

        // The browser (`Browser`'s `new` sheet; rename and drop of an object)
        val WAREHOUSE = Connection("warehouse", "warehouse", "mysql", "mysql://app@db.internal/warehouse", "production", null, false, true, false)
        val KINDS = listOf("view" to "Views", "procedure" to "Procedures", "function" to "Functions", "trigger" to "Triggers", "event" to "Events")
            .map { (k, g) -> KindInfo(k, k, g, k == "view" || k == "event") }
        val BROWSER = BrowserState(
            WAREHOUSE, SESSION,
            loads = mapOf(
                emptyList<String>() to NodeLoad.Loaded(listOf(ObjectNode("shop", "database"), ObjectNode("warehouse", "database"))),
                listOf("warehouse") to NodeLoad.Loaded(
                    listOf(
                        ObjectNode("Tables", "group", children = TABLES.map { ObjectNode(it, "table", children = emptyList()) }),
                        ObjectNode("Views", "group", children = listOf(ObjectNode("open_orders", "view"))),
                        ObjectNode("Triggers", "group", children = listOf(ObjectNode("orders_audit_bu", "routine"))),
                    ),
                ),
            ),
            open = setOf(listOf("warehouse", "Views"), listOf("warehouse", "Triggers")),
            schema = "warehouse",
        )

    }
}
