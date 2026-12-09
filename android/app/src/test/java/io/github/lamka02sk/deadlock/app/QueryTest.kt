package io.github.lamka02sk.deadlock.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.remote.Capabilities
import io.github.lamka02sk.deadlock.remote.Confirm
import io.github.lamka02sk.deadlock.remote.RemoteClient
import io.github.lamka02sk.deadlock.remote.ResultColumn
import io.github.lamka02sk.deadlock.remote.ResultSet
import io.github.lamka02sk.deadlock.remote.Rows
import io.github.lamka02sk.deadlock.remote.Run
import io.github.lamka02sk.deadlock.remote.Session
import io.github.lamka02sk.deadlock.remote.Statement
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.ui.components.colourLines
import io.github.lamka02sk.deadlock.ui.components.colourWindow
import io.github.lamka02sk.deadlock.ui.theme.LightColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryTest {
    @Test
    fun utf8OffsetsOfNonAsciiText() {
        // a (1 byte), č (2), € (3), 😀 (a surrogate pair: 2 UTF-16 units, 4 bytes)
        val text = "ač€😀b"
        assertEquals(listOf(0, 1, 3, 6, 10, 11), listOf(0, 1, 2, 3, 5, 6).map { utf8Offset(text, it) })
        for ((index, bytes) in listOf(0 to 0, 1 to 1, 2 to 3, 3 to 6, 5 to 10, 6 to 11)) assertEquals(index, utf16Index(text, bytes))
        // Inside a character: its start.
        assertEquals(1, utf16Index(text, 2))
        assertEquals(3, utf16Index(text, 8))
        // The second statement of a line with Slovak text before it.
        val sql = "select 'Žltý kôň';\nselect 2;"
        val caret = sql.indexOf("select 2")
        assertEquals(sql.toByteArray().size - "select 2;".length, utf8Offset(sql, caret))
        assertEquals(caret, utf16Index(sql, utf8Offset(sql, caret)))
    }

    @Test
    fun runSendsTheSelectionOrTheCaret() {
        val sql = "select 'ň';\nselect 2;"
        assertEquals(sql to utf8Offset(sql, 14), runInput(TextFieldValue(sql, TextRange(14))))
        assertEquals("select 2;" to null, runInput(TextFieldValue(sql, TextRange(sql.length, 12))))
    }

    @Test
    fun colourOnASmallBuffer() {
        val sql = "-- note\nselect 'a', 42 from t where id = 1.5;"
        val spans = colourLines(sql, 0..10, LightColors).spanStyles.map { sql.substring(it.start, it.end) }
        assertEquals(listOf("-- note", "select", "'a'", "42", "from", "where", "1.5"), spans)
        // Names with digits stay plain; Redis colours the command and upper-case words.
        val redis = "HGETALL user:1002\nscan 0 MATCH user:* COUNT 100"
        val r = colourLines(redis, 0..10, LightColors, redis = true).spanStyles.map { redis.substring(it.start, it.end) }
        assertEquals(listOf("HGETALL", "scan", "0", "MATCH", "COUNT", "100"), r)
    }

    @Test
    fun colourIsWindowedOnALargeBuffer() {
        val text = List(5_000) { "select $it from orders where id = 'x';" }.joinToString("\n")
        val starts = lineStarts(text)
        assertEquals(5_000, starts.size)
        assertEquals(2_500, lineOf(starts, starts[2_500] + 3))
        val window = colourWindow(2_530)
        assertEquals(2_400 until 2_700, window)
        val spans = colourLines(text, window, LightColors).spanStyles
        assertTrue(spans.isNotEmpty())
        assertTrue(spans.all { it.start >= starts[window.first] && it.end <= starts[window.last + 1] })
        assertEquals(300 * 5, spans.size) // select, the number, from, where and the string, per line
        assertEquals(0 until 200, colourWindow(0))
    }

    private val cols = listOf(ResultColumn("id", "LONG"), ResultColumn("email", "VAR_STRING"))
    private fun rows(n: Int, end: Boolean) = Rows(0, List(n) { listOf(it.toString(), "a$it@example.com") }, emptyList(), n, end, false)
    private val select = Statement("select id, email from customers", 38, null, listOf(ResultSet(9, cols, rows = rows(3, end = true))), emptyList())
    private val update = Statement("update orders set status = 'shipped'", 12, null, listOf(ResultSet(columns = emptyList(), affected_rows = 3)), emptyList())
    private val failed = Statement("delete from orders where id = 48190", 1, "ERROR 1451 (23000): Cannot delete", emptyList(), emptyList())

    @Test
    fun aFileTabShowsItsTextWithoutASession() {
        for (conn in listOf(ConnState.NotConnected, ConnState.Connecting, ConnState.Failed("refused"))) {
            assertTrue(showsText(TabKind.File, conn))
            assertFalse(showsText(TabKind.Console, conn))
            assertFalse(showsText(TabKind.Query, conn))
        }
    }

    @Test
    fun keywordChipsBeforeASession() {
        val keywords = setOf("SELECT", "SET", "SESSION", "FROM", "S")
        // The word before the caret, in UTF-8 bytes; cased as it was typed.
        val text = "é se"
        val a = keywordAnswer(text, text.encodeToByteArray().size, keywords)
        assertEquals(listOf(3, 5), a.replace)
        assertEquals(listOf("select", "session", "set"), a.items.map { it.insert })
        assertEquals("keyword", a.items[0].kind)
        assertEquals(listOf("SELECT", "SESSION", "SET"), keywordAnswer("SE", 2, keywords).items.map { it.insert })
        // No word, a word that is a number, or the word typed whole: nothing more to offer.
        assertTrue(keywordAnswer("select ", 7, keywords).items.isEmpty())
        assertTrue(keywordAnswer("1", 1, keywords).items.isEmpty())
        assertTrue(keywordAnswer("from", 4, keywords).items.isEmpty())
    }

    @Test
    fun bindValuesAreAskedAndRemembered() {
        // The desktop names the values: nothing ran; the fields hold the tab's last values, empty for new names.
        val asked = QueryState().started(0).ran(
            Run(null, emptyList(), Tx(false, false), binds = listOf("$1", "ID")), 10, false, "null", "Stopped.",
            lastBinds = mapOf("ID" to "7", "OTHER" to "x"),
        )
        assertFalse(asked.running)
        assertTrue(asked.messages.isEmpty())
        assertEquals(listOf("$1" to "", "ID" to "7"), asked.binds!!.fields)
        // An empty field binds NULL; every name is sent.
        val edited = asked.binds!!.edit(0, "42").edit(1, "")
        assertEquals(mapOf("$1" to "42", "ID" to null), edited.values)
        assertEquals("$1", bindLabel("$1"))
        assertEquals(":ID", bindLabel("ID"))
        // Sending again closes the dialog; the answer with statements leaves it closed.
        assertNull(asked.started(20).binds)
    }

    @Test
    fun runStateMachine() {
        val idle = QueryState()
        val running = idle.started(1_000)
        assertTrue(running.running)
        // Confirm: nothing ran; the dialog is built from it, the panel is untouched.
        val confirm = Confirm("This DELETE has no WHERE.", listOf("delete from sessions"), danger = true)
        val asked = running.ran(Run(confirm, emptyList(), Tx(false, false)), 1_200, inline = false, "null", "Stopped.")
        assertFalse(asked.running)
        assertEquals(confirm, asked.confirm)
        assertTrue(asked.messages.isEmpty())
        // Confirmed: results. Two statements, the last one's set in the panel, both in Messages.
        val done = asked.started(2_000).ran(Run(null, listOf(update, select), Tx(true, true)), 2_100, inline = false, "null", "Stopped.")
        assertNull(done.confirm)
        assertEquals(1, done.sets.size)
        assertEquals(select, done.shownSet!!.statement)
        assertEquals(3, done.page!!.endAt)
        assertEquals(9L, done.page!!.result)
        assertEquals(listOf(update, select), done.messages.map { it.statement })
        assertEquals(listOf(2_100L - 38, 2_100L), done.messages.map { it.at })
        // Stopped: what ran, and "Stopped." in Messages.
        val stopped = done.started(3_000).ran(Run(null, listOf(update), Tx(true, true), stopped = true), 3_050, false, "null", "Stopped.")
        assertEquals(Message(3_050, note = "Stopped."), stopped.messages.last())
        assertNull(stopped.shownSet)
        assertEquals(update, stopped.last)
        // Busy and a lost link end the run with their text; what was shown stays.
        val busy = done.started(4_000).runFailed("A statement is still running in this tab.", 4_001)
        assertFalse(busy.running)
        assertEquals("A statement is still running in this tab.", busy.runError)
        assertEquals(done.page, busy.page)
        val lost = busy.started(5_000).runFailed("The connection to your computer was lost.", 5_002)
        assertNull(lost.started(6_000).runError)
        assertEquals(Message(5_002, note = "The connection to your computer was lost.", error = true), lost.messages.last())
    }

    @Test
    fun severalResultSetsAndTheirPages() {
        val second = select.copy(text = "select 2", results = listOf(ResultSet(10, cols, rows = rows(100, end = false))))
        val s = QueryState().ran(Run(null, listOf(select, update, second), Tx(false, false)), 0, false, "null", "Stopped.")
        assertEquals(2, s.sets.size)
        assertEquals(1, s.shown)
        assertNull(s.page!!.endAt) // still paging
        assertFalse(s.page!!.stopped)
        // A result the desktop dropped keeps its rows and says so.
        assertTrue(s.page!!.copy(gone = true, endAt = 100).stopped)
        assertEquals(Pair("Error 1451", "Cannot delete"), errorCode(failed.error!!))
        assertEquals(Pair("ORA-00942", "table or view does not exist"), errorCode("ORA-00942: table or view does not exist"))
        assertNull(errorCode("Lost connection"))
    }

    @Test
    fun inlineBlocksKeepRunOrder() {
        var s = QueryState()
        for (r in listOf(listOf(select), listOf(update, failed))) s = s.started(0).ran(Run(null, r, Tx(false, false)), 0, inline = true, "null", "Stopped.")
        assertEquals(listOf(select, update, failed), s.blocks)
        assertNull(s.page) // the panel stays closed
        val opened = s.openBlock(select, "null")
        assertTrue(opened.panel)
        assertEquals(select, opened.shownSet!!.statement)
        val cleared = opened.cleared()
        assertTrue(cleared.blocks.isEmpty())
        assertFalse(cleared.panel)
        assertEquals(s.messages, cleared.messages)
        repeat(MAX_BLOCKS) { s = s.ran(Run(null, listOf(update), Tx(false, false)), 0, true, "null", "Stopped.") }
        assertEquals(MAX_BLOCKS, s.blocks.size)
        assertEquals(update, s.blocks.first())
    }

    private fun session(n: Long) = Session(
        n, "/p", "shop", "shop", "mysql", "MySQL 8.4", false, "production", Capabilities(true, true, true, true, true, true), manual = true,
    )

    @Test
    fun transactionStateIsPerSessionAndShared() {
        val txs = Transactions()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val client = RemoteClient(scope)
        fun tab(name: String) = TableTab(
            OpenTab(name, TabKind.Table, name, "shop", "production"), client, scope, { it.message ?: "" }, {}, {}, { "$it" }, txs,
        )
        val orders = tab("orders")
        val items = tab("order_items")
        orders.show(session(1)) // the browsing session both table tabs share
        items.show(session(1))
        txs[1] = Tx(manual = true, open = true) // a submit in one tab
        assertEquals(Tx(manual = true, open = true), orders.tx)
        assertEquals(orders.tx, items.tx)
        txs[2] = Tx(manual = false, open = false) // another session (a console's) does not touch them
        assertTrue(orders.tx.uncommitted)
        txs.drop(1)
        assertNull(items.tx)
        assertEquals(Tx(false, false), txs[2])
    }
}
