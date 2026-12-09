package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import io.github.lamka02sk.deadlock.R
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import io.github.lamka02sk.deadlock.ui.components.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class ComponentsShotTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun components() = rule.shots("components" to {
        Column {
            AppBar("Connections", "shop-backend", onTitle = {}, tabs = 5) {
                DlIconButton(DlIcons.Search, "Search", {})
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DlButton("Primary", {})
                    DlButton("Outlined", {}, kind = ButtonKind.Outlined)
                    DlButton("Text", {}, kind = ButtonKind.Text)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DlButton("Drop", {}, kind = ButtonKind.Destructive)
                    DlButton("Clear", {}, kind = ButtonKind.DestructiveOutlined)
                    Pill("PROD", prod = true); Pill("STAGE"); StatusDot(true); StatusDot(false)
                    ChangeDot(true, "x"); Spinner()
                }
                DlTextField("100.64.0.5", {}, "Computer's VPN address", mono = true, hint = "A hint")
                DlTextField("", {}, "Password", placeholder = "Enter password", error = "That code is not right.")
                SwitchRow("Wrap long lines", true, {}, hint = "Off scrolls sideways instead.")
                Segmented("Theme", listOf("System", "Light", "Dark"), 0, {})
                Select("Keywords", listOf("lower case", "UPPER CASE"), 0, {})
                Band("Views and routines that name orders stop working.")
                Band("Cannot reach 100.64.0.5:47600.", kind = BandKind.Danger)
                // The launcher icon's layers as the AppIcon artboard shows them: circle mask, then themed.
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Image(
                        painterResource(R.drawable.ic_launcher_foreground), null,
                        Modifier.size(72.dp).clip(CircleShape).background(Color(0xFF0A0A0A)),
                    )
                    Image(
                        painterResource(R.drawable.ic_launcher_monochrome), null,
                        Modifier.size(72.dp).clip(CircleShape).background(Color(0xFFD9E2F7)),
                        colorFilter = ColorFilter.tint(Color(0xFF12284F)),
                    )
                }
            }
            BottomNav(Root.Connections) {}
        }
    })

    @Test
    fun editor() = rule.shots(
        "components_editor" to {
            val scroll = androidx.compose.runtime.remember { androidx.compose.foundation.ScrollState(0) }
            Column(Modifier.verticalScroll(scroll)) {
                SqlEditor(
                    androidx.compose.ui.text.input.TextFieldValue(EDITOR_SQL, androidx.compose.ui.text.TextRange(EDITOR_SQL.indexOf("where"))),
                    {}, 13, false, scroll, "SQL",
                )
                SqlEditor(
                    androidx.compose.ui.text.input.TextFieldValue("HGETALL user:1002\n\nSCAN 0 MATCH user:* COUNT 100\nHSET user:1002 plan \"pro\""),
                    {}, 16, true, scroll, "Redis", redis = true,
                )
            }
        },
    )

    /** Phase 30b: a comment opened 450 lines above the screen, and MySQL's quoting with the desktop's words. */
    @Test
    fun highlighting() = rule.shots(
        "components_editor_comment" to {
            // Line 450 at the top: lines 22 px apart at 13, after the 10 px pad.
            val scroll = androidx.compose.runtime.remember { androidx.compose.foundation.ScrollState(10 + 450 * 22) }
            Column(Modifier.verticalScroll(scroll)) {
                SqlEditor(androidx.compose.ui.text.input.TextFieldValue(LONG_COMMENT), {}, 13, false, scroll, "SQL")
            }
        },
        "components_editor_mysql" to {
            val scroll = androidx.compose.runtime.remember { androidx.compose.foundation.ScrollState(0) }
            Column(Modifier.verticalScroll(scroll)) {
                SqlEditor(
                    androidx.compose.ui.text.input.TextFieldValue(MYSQL_SQL), {}, 13, true, scroll, "SQL",
                    syntax = io.github.lamka02sk.deadlock.app.sqlSyntax("mysql", MYSQL_WORDS),
                )
                SqlEditor(
                    androidx.compose.ui.text.input.TextFieldValue(ORACLE_SQL), {}, 13, true, scroll, "SQL",
                    syntax = io.github.lamka02sk.deadlock.app.sqlSyntax("oracle", ORACLE_WORDS),
                )
            }
        },
    )

    @Test
    fun browseComponents() = rule.shots("components_browse" to {
        Column {
            TabBar(listOf("Data", "Structure"), 0, {}, enabled = { it == 0 })
            SecondRow {
                WhereField("status = 'paid'", {}, {}, "Where filter", "where", Modifier.weight(1f))
                Chip("created_at", {}, "Order", icon = DlIcons.SortDesc)
            }
            TreeRow("Tables", 8.dp, open = true, label = "8", bold = true)
            TreeRow("orders", 40.dp, icon = DlIcons.Table, label = "48 200") { DlIconButton(DlIcons.Kebab, "Actions", {}) }
            TreeRow("order_items", 76.dp, icon = DlIcons.Table, match = "ord")
            TreeRow("Views", 8.dp, open = false, bold = true) { Spinner() }
            SheetRow(DlIcons.Copy, "Copy name", {})
            SheetSeparator()
            SheetRow(DlIcons.Trash, "Drop table…", {}, enabled = false, danger = true)
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("warehouse", {}, "Schema", icon = DlIcons.Database, chevron = true)
                Chip("on", {}, "On", on = true)
                Notice("Copied")
            }
            CodeBox(
                jsonColours("{\n  \"tags\": [\"eu\"],\n  \"gift\": false,\n  \"n\": 3\n}", io.github.lamka02sk.deadlock.ui.theme.Dl.colors),
                "Value", Modifier.padding(horizontal = 16.dp),
            )
            DataGrid(
                listOf(GridColumn("id", 80, true, true), GridColumn("status", 100, false, false, sort = true), GridColumn("note", 140, false, false)),
                6, { i -> if (i < 3) listOf((i + 1).toString(), "paid", if (i == 1) null else "first order") else null }, "null",
                Modifier.padding(top = 16.dp).height(280.dp),
            )
        }
    })

    private companion object {
        val LONG_COMMENT = (
            listOf("-- Monthly revenue, rewritten in November", "/* The old version, kept for reference:") +
                List(498) { "select sum(total) from orders where id = $it and status = 'paid';" } +
                listOf("*/", "select date_format(created_at, '%Y-%m') as month,", "       sum(total) as revenue", "from orders", "group by 1;")
            ).joinToString("\n")

        // A subset of the desktop's lists (`complete::keywords` / `functions`), upper case as `words` sends them.
        val MYSQL_WORDS = io.github.lamka02sk.deadlock.remote.WordsResult(
            listOf("SELECT", "FROM", "WHERE", "AND", "AS", "IN", "NOT", "NULL", "ORDER", "BY", "DESC", "LIMIT", "GROUP", "INTERVAL", "LIKE"),
            listOf("CONCAT", "COALESCE", "DATE_FORMAT", "NOW", "COUNT", "SUM"),
        )
        val ORACLE_WORDS = io.github.lamka02sk.deadlock.remote.WordsResult(
            listOf("SELECT", "FROM", "WHERE", "AND", "AS", "FETCH", "FIRST", "ROWS", "ONLY"),
            listOf("NVL", "TO_CHAR", "SYSDATE"),
        )

        val MYSQL_SQL = """
            |-- MySQL: backtick names, a backslash escape, functions plain
            |select `o`.`id`, concat(c.first_name, ' ', c.last_name) as `name`,
            |       coalesce(o.note, 'customer\'s note') as note,
            |       date_format(now(), "%Y-%m-%d") as today
            |from `order` o
            |where o.status not in ('it''s', "done") and o.total > 99.5
            |limit 20;
        """.trimMargin()

        val ORACLE_SQL = """
            |/* Oracle: "quoted" names, no backslash escapes */
            |select "Order Id", nvl(note, 'C:\temp\') as path, to_char(sysdate, 'YYYY')
            |from "orders" where rownum < 10
            |fetch first 5 rows only;
        """.trimMargin()

        val EDITOR_SQL = """
            |-- Paid and shipped orders from the last 7 days
            |select o.id, c.email, o.status,
            |       o.total, o.currency,
            |       o.created_at, o.shipped_at
            |from orders o
            |  join customers c on c.id = o.customer_id
            |where o.created_at >= now() - interval '7 days'
            |  and o.status in ('paid', 'shipped')
            |order by o.created_at desc
            |limit 500; -- a long line that runs past the edge of the phone so it scrolls sideways
            |
        """.trimMargin()
    }
}
