package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.Connection
import io.github.lamka02sk.deadlock.remote.Disconnected
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.Hit
import io.github.lamka02sk.deadlock.remote.MatchRange
import io.github.lamka02sk.deadlock.remote.ObjectNode
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.SearchLine
import io.github.lamka02sk.deadlock.remote.Session
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import io.github.lamka02sk.deadlock.ui.components.Root
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ModelTest {
    @Test
    fun pairErrors() {
        assertEquals(PairError.Wrong, pairError(RemoteException(ErrorCode.BadCode, "wrong code")))
        assertEquals(PairError.Closed, pairError(RemoteException(ErrorCode.PairingClosed, "closed")))
        assertEquals(PairError.Other("busy here"), pairError(RemoteException(ErrorCode.Internal, "busy here")))
        for (e in listOf(ConnectException("refused"), SocketTimeoutException(), UnknownHostException("x"), Disconnected())) {
            assertEquals(PairError.Unreachable, pairError(e))
        }
        val timeout = runCatching { runBlocking { withTimeout(1) { delay(1_000) } } }.exceptionOrNull()
        assertTrue(timeout is TimeoutCancellationException)
        assertEquals(PairError.Unreachable, pairError(timeout!!))
        assertEquals(PairError.Other("boom"), pairError(IllegalStateException("boom")))
    }

    @Test
    fun pairValidation() {
        val ok = PairForm(address = "100.64.0.5", port = "47600", code = "482913", name = "Pixel 9")
        assertEquals(emptySet<PairField>(), ok.validate())
        assertEquals(setOf(PairField.Address, PairField.Port, PairField.Code, PairField.Name), PairForm().copy(port = "0").validate())
        assertEquals(setOf(PairField.Port), ok.copy(port = "65536").validate())
        assertEquals(emptySet<PairField>(), ok.copy(port = "1").validate())
        assertEquals(setOf(PairField.Code), ok.copy(code = "48291").validate())
        assertEquals(setOf(PairField.Name), ok.copy(name = "  ").validate())
        for (h in listOf("100.64.0.5", "desk.tail1234.ts.net", "localhost", "fd7a:115c:a1e0::1", "my-pc")) assertTrue(h, validHost(h))
        for (h in listOf("", "100.64.0", "256.1.1.1", "-bad.host", "a b", "host_name")) assertFalse(h, validHost(h))
    }

    private fun session(id: Long, connection: String, project: String = "/p") = Session(
        id, project, connection, connection, "mysql", "MySQL 8.4", false, "development",
        Capabilities(true, true, true, true, true, true), manual = false,
    )

    @Test
    fun reconcileAfterReconnect() {
        val states = mapOf(
            "dropped" to ConnState.Connected(session(1, "dropped")),
            "kept" to ConnState.Connected(session(2, "kept")),
            "opening" to ConnState.Connecting,
            "broken" to ConnState.Failed("refused"),
        )
        val after = reconcile(states, "/p", listOf(session(2, "kept"), session(3, "fresh"), session(4, "other", project = "/q")))
        assertNull("the desktop dropped it: not connected", after["dropped"])
        assertEquals(ConnState.Connected(session(2, "kept")), after["kept"])
        assertEquals(ConnState.Connected(session(3, "fresh")), after["fresh"])
        assertEquals(ConnState.Connecting, after["opening"])
        assertEquals(ConnState.Failed("refused"), after["broken"])
        assertNull("another project's session", after["other"])
    }

    @Test
    fun jsonIsPrettyPrintedOrLeftAsText() {
        assertEquals(
            "{\n  \"a\": 1,\n  \"b\": [true, null],\n  \"c\": {\n    \"d\": \"e\\\"f\"\n  },\n  \"g\": {}\n}",
            prettyJson("""{"a":1,"b":[true,null],"c":{"d":"e\"f"},"g":{}}"""),
        )
        // Numbers keep their text: a database's 2.50 and 12345678901234567890.5 are not rewritten.
        assertEquals("[\"x\", 2.50, 12345678901234567890.5]", prettyJson(""" ["x",2.50,12345678901234567890.5] """))
        assertEquals("[\n  {\n    \"a\": 1\n  }\n]", prettyJson("""[{"a":1}]"""))
        assertNull(prettyJson("""{"a":1"""))
        assertNull(prettyJson("plain text"))
        assertNull(prettyJson("42"))
        assertNull(prettyJson("\"a string\""))
    }

    @Test
    fun searchHitsGroupBySchemaGroupAndObject() {
        val hits = listOf(
            Hit("objects", "shop", "order_items", "table"),
            Hit("columns", "shop", "order_items", "column", listOf("order_id", "bigint")),
            Hit("columns", "shop", "payments", "column", listOf("order_id", "int")),
            Hit("objects", "shop", "orders_audit", "trigger"),
            Hit("objects", "archive", "orders_2024", "table"),
            Hit("code", "shop", "close_order", "procedure", line = SearchLine(2, "update orders", listOf(MatchRange(7, 13)))),
        )
        val g = groupHits(hits)
        assertEquals(listOf("shop", "archive"), g.map { it.schema })
        val shop = g[0].groups
        assertEquals(listOf("Tables", "Triggers", "Procedures"), shop.map { it.label })
        assertEquals(
            listOf(
                ObjectHits("order_items", "table", true, listOf(listOf("order_id", "bigint"))),
                ObjectHits("payments", "table", false, listOf(listOf("order_id", "int"))),
            ),
            shop[0].objects,
        )
        assertEquals("Materialized views", groupLabel("materialized view"))
        assertEquals("Package bodies", groupLabel("package body"))
        assertEquals("shop_staging and erp", joinNames(listOf("shop_staging", "erp")))
        assertEquals("a, b and c", joinNames(listOf("a", "b", "c")))
    }

    @Test
    fun tabsOpenSwitchAndClose() {
        val orders = OpenTab(tableTabId("shop", "public", "orders"), TabKind.Table, "orders", "shop", "production", schema = "public")
        val stock = OpenTab(tableTabId("wh", "wh", "stock"), TabKind.Table, "stock", "wh", "production", schema = "wh")
        var t = TabList().open(orders).open(stock)
        assertEquals(listOf(orders, stock), t.tabs)
        assertEquals(stock.id, t.current)
        // Opening a table that has a tab switches to it and keeps its filter.
        t = t.update(orders.id) { it.copy(filter = "id > 5") }.open(orders)
        assertEquals(2, t.tabs.size)
        assertEquals(orders.id, t.current)
        assertEquals("id > 5", t.tabs[0].filter)
        t = t.close(orders.id)
        assertEquals(listOf(stock), t.tabs)
        assertNull(t.current)
        assertEquals(TabList(listOf(stock), stock.id), t.open(stock).close("nothing"))
    }

    @Test
    fun browserTreeShowsOpenNodesUnderTheChosenSchema() {
        val c = Connection("wh", "wh", "mysql", "mysql://app@db/wh", "production", null, false, true, false)
        val tables = ObjectNode("Tables", "group", children = listOf(ObjectNode("orders", "table", children = emptyList())))
        val triggers = ObjectNode("Triggers", "group", children = listOf(ObjectNode("audit", "routine", "orders")))
        val b = BrowserState(
            c, session(1, "wh"),
            loads = mapOf(
                emptyList<String>() to NodeLoad.Loaded(listOf(ObjectNode("wh", "database"), ObjectNode("sys", "database", system = true))),
                listOf("wh") to NodeLoad.Loaded(listOf(tables, triggers, ObjectNode("Events", "group"))),
                listOf("wh", "Events") to NodeLoad.Loading,
            ),
            open = setOf(listOf("wh", "Tables"), listOf("wh", "Events")),
            schema = "wh",
        )
        assertEquals(listOf("wh", "sys"), b.schemas!!.map { it.name })
        val items = b.items()
        assertEquals(listOf("Tables", "orders", "Triggers", "Events"), items.map { it.node.name })
        assertEquals(listOf(0, 1, 0, 0), items.map { it.depth })
        assertEquals(1, items[0].count)
        assertEquals(1, items[2].count)
        assertEquals(NodeLoad.Loading, items[3].load)
        assertEquals("trigger", definitionKind(TreeItem(listOf("wh", "Triggers", "audit"), triggers.children!![0], 1, false, false, null, null)))
        assertEquals("table", definitionKind(items[1]))
        // A root that is not schemas has no chip and is the tree itself.
        val redis = BrowserState(c, session(1, "wh"), loads = mapOf(emptyList<String>() to NodeLoad.Loaded(listOf(ObjectNode("user:", "namespace")))))
        assertNull(redis.schemas)
        assertEquals(listOf("user:"), redis.items().map { it.node.name })
    }

    @Test
    fun smallHelpers() {
        assertEquals("48 213", grouped(48_213))
        assertEquals("1.2 KB", byteSize(1229))
        assertEquals("2.1 MB", byteSize(2_200_000))
        assertEquals("256 KB", byteSize(262_144))
        val c = Connection("erp", "erp", "oracle", "oracle://app_reader@db:1521/ORCL", "development", null, false, false, false)
        assertEquals("app_reader", userOf(c))
        assertNull(userOf(c.copy(address = "redis://db:6379/0")))
        assertEquals("Documents/Code/shop", shortPath("/home/me/Documents/Code/shop"))
        assertEquals("Code/shop", shortPath("/Users/me/Code/shop"))
        assertEquals("/srv/shop", shortPath("/srv/shop"))
    }

    @Test
    fun closingATabLeavesNoScreenTwiceInARow() {
        val home = Screen.Home(Root.Connections)
        // Open tabs → the console → Open tabs again, then the console is closed there.
        assertEquals(listOf(home, Screen.Tabs), listOf(home, Screen.Tabs, Screen.Query("q"), Screen.Tabs).withoutTab("q"))
        assertEquals(listOf(home, Screen.Browser("my")), listOf(home, Screen.Browser("my"), Screen.Table("t")).withoutTab("t"))
        assertEquals(listOf(home), listOf(Screen.Object("o")).withoutTab("o"))
        assertEquals(listOf(home, Screen.Query("other")), listOf(home, Screen.Query("other")).withoutTab("q"))
    }
}
