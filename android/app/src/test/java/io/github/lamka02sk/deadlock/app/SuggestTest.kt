package io.github.lamka02sk.deadlock.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.remote.CompleteItem
import io.github.lamka02sk.deadlock.remote.CompleteResult
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SuggestTest {
    private fun at(text: String, caret: Int = text.length) = TextFieldValue(text, TextRange(caret))

    private fun item(label: String, kind: String = "table") = CompleteItem(label, label, "", kind)

    private val tables = listOf(item("orders"), item("order_items"))

    /** `complete`'s answer for the word before the caret of [text]. */
    private fun answer(text: String, offset: Int, items: List<CompleteItem> = tables, loading: Boolean = false): CompleteResult {
        val start = text.substring(0, utf16Index(text, offset)).takeLastWhile { it.isLetterOrDigit() || it == '_' }
        return CompleteResult(listOf(offset - start.toByteArray().size, offset), items, loading)
    }

    private class Calls {
        val asked = mutableListOf<Pair<Long, String>>()
        var outstanding = 0
        var most = 0
    }

    @Test
    fun asksOnce150msAfterTheLastChange() = runTest {
        val calls = Calls()
        val s = Suggester(backgroundScope) { t, o ->
            calls.asked += currentTime to t
            answer(t, o)
        }
        s.changed(at("select * from o"))
        advanceTimeBy(100)
        s.changed(at("select * from or"))
        advanceTimeBy(149)
        runCurrent()
        assertEquals(emptyList<Pair<Long, String>>(), calls.asked)
        advanceTimeBy(2)
        assertEquals(listOf(250L to "select * from or"), calls.asked)
        assertEquals(Answer("select * from or", 14, 16, tables), s.answer)
        // A caret move asks too; the same text and caret again does not.
        s.changed(at("select * from or", 3))
        s.changed(at("select * from or", 3))
        advanceTimeBy(10_000)
        assertEquals(2, calls.asked.size)
    }

    @Test
    fun oneRequestAtATimeAndStaleAnswersAreDropped() = runTest {
        val calls = Calls()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val s = Suggester(backgroundScope) { t, o ->
            calls.asked += currentTime to t
            calls.most = maxOf(calls.most, ++calls.outstanding)
            CompletableDeferred<Unit>().also { gates += it }.await()
            calls.outstanding--
            answer(t, o)
        }
        s.changed(at("select * from o"))
        advanceTimeBy(151)
        assertEquals(1, calls.asked.size)
        // Typed on while the first is out: its answer is not for this text any more.
        s.changed(at("select * from or"))
        advanceTimeBy(500)
        assertEquals(1, calls.asked.size) // waits for the first
        gates[0].complete(Unit)
        runCurrent()
        assertNull(s.answer)
        assertEquals(2, calls.asked.size)
        gates[1].complete(Unit)
        runCurrent()
        assertEquals("select * from or", s.answer?.text)
        assertEquals(1, calls.most)
    }

    @Test
    fun loadingAsksAgainEvery200msAtMost25Times() = runTest {
        val calls = Calls()
        val s = Suggester(backgroundScope) { t, o ->
            calls.asked += currentTime to t
            answer(t, o, emptyList(), loading = true)
        }
        s.changed(at("select * from billing.o"))
        advanceTimeBy(10_000)
        assertEquals(1 + Suggester.RETRIES, calls.asked.size)
        assertEquals(listOf(150L, 350, 550), calls.asked.take(3).map { it.first })
        assertEquals(150L + 200 * Suggester.RETRIES, calls.asked.last().first)
    }

    @Test
    fun loadingStopsOnceTheCaretMoves() = runTest {
        var n = 0
        // Still loading for the end of the text; done for any other caret.
        val s = Suggester(backgroundScope) { t, o -> n++; answer(t, o, tables, loading = o == t.length) }
        s.changed(at("select * from o"))
        advanceTimeBy(151)
        assertEquals(1, n)
        assertEquals(tables, s.answer?.items) // what came so far shows meanwhile
        advanceTimeBy(200)
        assertEquals(2, n)
        s.changed(at("select * from o", 2))
        advanceTimeBy(151)
        advanceTimeBy(10_000)
        assertEquals(3, n) // the old caret's retries stopped; the new caret asked once
    }

    @Test
    fun anErrorShowsNoChipsAndTheNextChangeAsksAgain() = runTest {
        var fail = false
        val s = Suggester(backgroundScope) { t, o -> if (fail) throw RemoteException(ErrorCode.BadParams, "bad offset") else answer(t, o) }
        s.changed(at("select * from o"))
        advanceTimeBy(10_000)
        assertTrue(s.answer != null)
        fail = true
        s.changed(at("select * from or"))
        advanceTimeBy(10_000)
        assertNull(s.answer)
        fail = false
        s.changed(at("select * from ord"))
        advanceTimeBy(10_000)
        assertEquals("select * from ord", s.answer?.text)
    }

    @Test
    fun hidingRules() {
        val text = "select * from or"
        val a = Answer(text, 14, 16, tables)
        assertEquals((14 until 16) to tables, chips(a, at(text)))
        assertNull(chips(a.copy(items = emptyList()), at(text)))
        assertNull(chips(a, TextFieldValue(text, TextRange(9, 16)))) // inside a selection
        assertNull(chips(a, at(text, 3))) // the caret left the word
        // The word typed already is one of them, in any case.
        assertNull(chips(Answer("select * from ORDERS", 14, 20, tables), at("select * from ORDERS")))
        assertNull(chips(null, at(text)))
    }

    @Test
    fun theLastAnswerFollowsTypingUntilTheNextOne() {
        val a = Answer("select * from or where x", 14, 16, tables)
        // Typed on at the end of the word: the range grows.
        assertEquals(14 until 17, chips(a, at("select * from ord where x", 17))?.first)
        // An edit before it moves it.
        assertEquals(15 until 17, chips(a, at("select ** from or where x", 17))?.first)
        // An edit after it leaves it.
        assertEquals(14 until 16, chips(a, at("select * from or where xy", 16))?.first)
        // One across its start is not the same word any more.
        assertNull(chips(a, at("select * fr where x", 13)))
    }

    @Test
    fun insertingWithNonAsciiBeforeTheCaret() = runTest {
        val text = "select 'ň€😀' as č, x from or"
        val s = Suggester(backgroundScope) { t, o -> answer(t, o) }
        s.changed(at(text))
        advanceTimeBy(10_000)
        val a = s.answer!!
        // The desktop's bytes, back in UTF-16: the two letters typed.
        assertEquals(text.length - 2 until text.length, chips(a, at(text))?.first)
        val (range, _) = chips(a, at(text))!!
        val v = replaced(at(text), range, "orders")
        assertEquals("select 'ň€😀' as č, x from orders", v.text)
        assertEquals(TextRange(v.text.length), v.selection)
        assertNull(chips(a, v)) // the word is now an item: hidden until the next answer
    }

    @Test
    fun keysInsertAtTheCaretAndPairsPutItInside() {
        val paren = SqlKeys.first { it.label == "(" }
        val quote = SqlKeys.first { it.label == "'" }
        val v = keyed(at("select count"), paren)
        assertEquals("select count()", v.text)
        assertEquals(TextRange(13), v.selection)
        val w = keyed(at("where a = ", 10), quote)
        assertEquals("where a = ''", w.text)
        assertEquals(TextRange(11), w.selection)
        // Over a selection, like typing.
        val x = keyed(TextFieldValue("a b c", TextRange(2, 3)), SqlKeys.first { it.label == ";" })
        assertEquals("a ; c", x.text)
        assertEquals(TextRange(3), x.selection)
        assertEquals(listOf("(", ")", "'", ";", "*", "=", ".", ",", "<", ">", "_"), SqlKeys.map { it.label })
        assertEquals("    ", indentText(Indent.Four))
    }

    @Test
    fun undoKeepsTypingTogetherAndEachInsertApart() {
        val u = Undo(limit = 3)
        assertFalse(u.canUndo)
        var v = at("")
        fun type(next: TextFieldValue, step: Boolean = false) {
            u.changed(v, next, step)
            v = next
        }
        type(at("s"))
        type(at("se"))
        type(at("sel"))
        type(at("sel", 1)) // a caret move ends the run
        type(at("sxel", 2))
        type(at("SXEL"), step = true) // Format
        assertTrue(u.canUndo)
        v = u.undo(v)!!
        assertEquals("sxel", v.text)
        v = u.undo(v)!!
        assertEquals("sel", v.text)
        v = u.undo(v)!!
        assertEquals("", v.text)
        assertNull(u.undo(v))
        assertTrue(u.canRedo)
        v = u.redo(v)!!
        assertEquals("sel", v.text)
        // A new edit drops what could be redone; the stack keeps [limit] steps.
        type(at("sel1"), step = true)
        assertFalse(u.canRedo)
        type(at("sel12"), step = true)
        type(at("sel123"), step = true)
        type(at("sel1234"), step = true)
        repeat(3) { v = u.undo(v)!! }
        assertNull(u.undo(v))
        assertEquals("sel1", v.text)
    }

    @Test
    fun ddlRefreshesTheCatalog() {
        assertTrue(isDdl("create table t (id int)"))
        assertTrue(isDdl("  -- note\n/* x */ ALTER TABLE t ADD c int"))
        assertTrue(isDdl("Drop view v"))
        assertTrue(isDdl("rename table a to b"))
        assertTrue(isDdl("truncate t"))
        assertFalse(isDdl("select * from created"))
        assertFalse(isDdl("insert into t values (1)"))
        assertFalse(isDdl("createx"))
    }

    @Test
    fun useAndRedisSelectMoveTheSchema() {
        assertTrue(changesSchema("USE shop_staging", "mysql"))
        assertTrue(changesSchema("  -- go\nuse `erp`;", "mariadb"))
        assertTrue(changesSchema("select 3", "redis"))
        assertTrue(changesSchema("SELECT 12;", "redis"))
        assertFalse(changesSchema("select 3", "mysql"))
        assertFalse(changesSchema("select * from users", "mysql"))
        assertFalse(changesSchema("select 3 4", "redis"))
        assertFalse(changesSchema("user_id = 1", "mysql"))
        assertFalse(changesSchema("used", "mysql"))
    }
}
