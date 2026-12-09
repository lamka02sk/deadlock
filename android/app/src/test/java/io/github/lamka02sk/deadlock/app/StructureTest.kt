package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.IndexPart
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.RemoteJson
import io.github.lamka02sk.deadlock.remote.StructureAction
import io.github.lamka02sk.deadlock.remote.StructurePreview
import io.github.lamka02sk.deadlock.remote.TableName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StructureTest {
    private fun keys(a: StructureAction) = (RemoteJson.encodeToJsonElement(a) as JsonObject).keys

    private val part = IndexPart("status", false, true, OrNull(4))

    @Test
    fun formsBuildTheirActions() {
        val col = blankColumn("varchar").copy(name = "note", length = "40")
        assertEquals(StructureAction("add_column", column = col), StructureForm.Column(col).action())
        assertEquals(setOf("kind", "column"), keys(StructureForm.Column(col).action()!!))

        val m = StructureForm.Column(col.copy(name = "memo"), edit = "note", base = col).action()!!
        assertEquals("modify_column", m.kind)
        assertEquals("note", m.name)
        assertEquals("memo", m.column?.name)
        assertEquals(setOf("kind", "name", "column"), keys(m))

        val i = StructureForm.Index(" ix ", "unique", listOf(part)).action()!!
        assertEquals("ix", i.index?.name)
        assertEquals(setOf("kind", "index"), keys(i))

        val fk = StructureForm.ForeignKey("", TableName("shop", "customers"), listOf("customer_id" to "id"), "cascade", "restrict").action()!!
        assertEquals(listOf("customer_id"), fk.key?.columns)
        assertEquals(listOf("id"), fk.key?.ref_columns)
        assertEquals(setOf("kind", "key"), keys(fk))
        // No referenced table yet: nothing to preview.
        assertNull(StructureForm.ForeignKey().action())

        // An empty check name is left out: the server names it.
        assertEquals(setOf("kind", "condition"), keys(StructureForm.Check("  ", "total >= 0").action()!!))
        assertEquals("c", StructureForm.Check("c", "x").action()!!.name)

        assertEquals(setOf("kind", "name"), keys(dropAction("drop_index", "ix")))
        assertEquals(setOf("kind", "to"), keys(renameAction(" purchases ")))
        assertEquals("purchases", renameAction(" purchases ").to)
        assertEquals(setOf("kind"), keys(TruncateAction))
        assertEquals(setOf("kind"), keys(DropTableAction))

        val t = NewTableDraft("c", "shop", name = " lines ", columns = listOf(col), primaryKey = listOf("note"), engine = "InnoDB")
        val create = createAction(t)
        assertEquals(setOf("kind", "table"), keys(create))
        assertEquals("lines", create.table?.name)
        // engine and collation are always written, null meaning the default.
        assertEquals("""{"name":"lines","columns":[${RemoteJson.encodeToString(io.github.lamka02sk.deadlock.remote.NewColumn.serializer(), col)}],"primary_key":["note"],"engine":"InnoDB","collation":null,"comment":""}""",
            RemoteJson.encodeToString(io.github.lamka02sk.deadlock.remote.NewTable.serializer(), create.table!!))
    }

    @Test
    fun confirmRule() {
        assertFalse(mustConfirm(false, "add_column", emptyList()))
        assertTrue(mustConfirm(true, "add_column", emptyList()))
        assertTrue(mustConfirm(false, "drop_column", emptyList()))
        assertTrue(mustConfirm(false, "drop_table", emptyList()))
        assertTrue(mustConfirm(false, "truncate_table", emptyList()))
        assertTrue(mustConfirm(false, "modify_column", listOf("Existing values may be truncated or rejected.")))
        assertFalse(destructive("rename_table"))
    }

    @Test
    fun indexPartsMove() {
        val list = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), moved(list, 0, 1))
        assertEquals(listOf("a", "c", "b"), moved(list, 2, -1))
        assertEquals(list, moved(list, 0, -1))
        assertEquals(list, moved(list, 2, 1))
        assertEquals("status(4) desc, id", indexParts(listOf(part, IndexPart("id", false, false, OrNull(null)))))
    }

    @Test
    fun columnMovesByPosition() {
        val names = listOf("id", "status", "total")
        assertEquals(FIRST, movedPosition(names, "status", -1))
        assertEquals(after("id"), movedPosition(names, "total", -1))
        assertEquals(after("total"), movedPosition(names, "status", 1))
        assertNull(movedPosition(names, "id", -1))
        assertNull(movedPosition(names, "total", 1))
    }

    @Test
    fun newTableKeyKeepsItsOrder() {
        assertEquals(listOf("b", "a"), togglePk(togglePk(emptyList(), "b"), "a"))
        assertEquals(listOf("a"), togglePk(listOf("b", "a"), "b"))
        val id = blankColumn("int").copy(name = "id")
        val t = NewTableDraft("c", "s", columns = listOf(id, blankColumn("int").copy(name = "n")), primaryKey = listOf("n", "id"))
        // A renamed column stays in the key, at its place; a removed one leaves it.
        val renamed = t.saveColumn(1, t.columns[1].copy(name = "line", position = after("id")))
        assertEquals(listOf("line", "id"), renamed.primaryKey)
        assertEquals(LAST, renamed.columns[1].position)
        assertEquals(listOf("line"), renamed.removeColumn(0).primaryKey)
        assertEquals(3, t.saveColumn(-1, blankColumn("int").copy(name = "x")).columns.size)
    }

    @Test
    fun enumMembers() {
        assertEquals(4, members("enum('pending','paid','shipped','cancelled')"))
        assertEquals(2, members("set('a,b','it''s')"))
        assertNull(members("varchar(10)"))
        assertNull(members("enum"))
    }

    @Test
    fun whatReloads() {
        assertEquals(Reload(), reloadAfter(StructureForm.Column(blankColumn("int")).action()!!))
        assertEquals(Reload(), reloadAfter(dropAction("drop_check", "c")))
        assertEquals(Reload(), reloadAfter(TruncateAction))
        assertEquals(Reload(structure = false, data = false, tree = true, close = true), reloadAfter(DropTableAction))
        assertEquals(Reload(data = false, tree = true, renamed = "p"), reloadAfter(renameAction("p")))
        assertEquals("lines", reloadAfter(createAction(NewTableDraft("c", "s", name = "lines "))).open)
    }

    private fun preview(sql: String) = StructurePreview(listOf(sql), emptyList())

    @Test
    fun previewWaits300msAndDropsStaleAnswers() = runTest {
        val asked = mutableListOf<Pair<Long, String>>()
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val p = Planner<String>(
            backgroundScope, { it.message ?: "" },
            preview = { a ->
                asked += currentTime to a
                gates[a]?.await()
                if (a == "bad") throw RemoteException(ErrorCode.BadValue, "change something first")
                preview("sql $a")
            },
            apply = {}, ask = { _, _ -> false },
        )
        p.changed("a")
        advanceTimeBy(200)
        p.changed("ab")
        advanceTimeBy(299)
        runCurrent()
        assertEquals(emptyList<Pair<Long, String>>(), asked)
        advanceTimeBy(2)
        assertEquals(listOf(500L to "ab"), asked)
        assertEquals(listOf("sql ab"), p.plan.statements)

        // An answer that comes after a newer change is dropped.
        gates["slow"] = CompletableDeferred()
        p.changed("slow", now = true)
        runCurrent()
        p.changed("fast", now = true)
        runCurrent()
        gates.getValue("slow").complete(Unit)
        runCurrent()
        assertEquals(listOf("sql fast"), p.plan.statements)

        // bad_value stands in place of the SQL and the action is off.
        p.changed("bad", now = true)
        runCurrent()
        assertEquals("change something first", p.plan.invalid)
        assertFalse(p.plan.ready)

        p.changed(null)
        assertEquals(Plan(), p.plan)
    }

    @Test
    fun submitAsksOrApplies() = runTest {
        val applied = mutableListOf<String>()
        var fail: Exception? = null
        val p = Planner<String>(
            backgroundScope, { it.message ?: "" },
            preview = { preview(it) },
            apply = { a -> fail?.let { throw it }; applied += a },
            ask = { a, _ -> a.startsWith("drop") },
        )
        p.changed("add", now = true)
        runCurrent()
        p.submit()
        runCurrent()
        assertEquals(listOf("add"), applied)

        p.review("drop x")
        assertTrue(p.plan.confirming)
        runCurrent()
        assertTrue(p.plan.confirming) // the answer keeps the dialog open
        p.dismiss()
        p.submit()
        assertTrue(p.plan.confirming)
        fail = RemoteException(ErrorCode.BadSql, "Cannot drop index: needed in a foreign key constraint")
        p.confirm()
        runCurrent()
        assertEquals("Cannot drop index: needed in a foreign key constraint", p.plan.failed)
        assertFalse(p.plan.applying)
        assertFalse(p.plan.confirming)
        assertEquals(listOf("add"), applied)
    }

    @Test
    fun statementsShownWithOneSemicolon() {
        assertEquals("alter table t drop column c;", terminated("alter table t drop column c"))
        assertEquals("drop view v;", terminated("drop view v;"))
        // An object's preview: Recompile on Oracle, and a PL/SQL block that ends with its slash.
        assertEquals("ALTER TRIGGER S.T COMPILE;", terminated("ALTER TRIGGER S.T COMPILE;\n"))
        assertEquals("BEGIN null; END;\n/", terminated("BEGIN null; END;\n/\n"))
    }
}
