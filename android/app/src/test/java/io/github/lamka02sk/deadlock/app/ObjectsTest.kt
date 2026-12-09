package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.ApplyOutcome
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.EventProps
import io.github.lamka02sk.deadlock.remote.Every
import io.github.lamka02sk.deadlock.remote.FinalState
import io.github.lamka02sk.deadlock.remote.KindsResult
import io.github.lamka02sk.deadlock.remote.MatViewProps
import io.github.lamka02sk.deadlock.remote.ObjectApplied
import io.github.lamka02sk.deadlock.remote.ObjectDefinition
import io.github.lamka02sk.deadlock.remote.ObjectError
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.remote.OrNull
import io.github.lamka02sk.deadlock.remote.Param
import io.github.lamka02sk.deadlock.remote.Properties
import io.github.lamka02sk.deadlock.remote.RemoteJson
import io.github.lamka02sk.deadlock.remote.RoutineProps
import io.github.lamka02sk.deadlock.remote.Schedule
import io.github.lamka02sk.deadlock.remote.SequenceProps
import io.github.lamka02sk.deadlock.remote.SourceProps
import io.github.lamka02sk.deadlock.remote.StructurePreview
import io.github.lamka02sk.deadlock.remote.SynonymProps
import io.github.lamka02sk.deadlock.remote.TriggerProps
import io.github.lamka02sk.deadlock.remote.Tx
import io.github.lamka02sk.deadlock.remote.ViewProps
import io.github.lamka02sk.deadlock.remote.ObjectChange
import io.github.lamka02sk.deadlock.remote.ObjectNode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ObjectsTest {
    private val view = ViewProps("undefined", "app@%", "definer", "none", false, "", "select 1")
    private val matView = MatViewProps("force", "on_demand", "SYSDATE", "SYSDATE + 1", true, false, "select 1 from dual")
    private val routine = RoutineProps(
        listOf(Param("in", "p_id", "INT", "", false), Param("out", "p_total", "DECIMAL(12,2)", "", false)),
        "", false, OrNull(null), "definer", "", "", false, false, "BEGIN\n  SELECT 1;\nEND",
    )
    private val trigger = TriggerProps("orders", "", "before", listOf("update"), emptyList(), true, "", OrNull(listOf("follows", "orders_touch_bu")), "app@%", true, "BEGIN\nEND")
    private val event = EventProps(Schedule(every = Every("1", "day", "2026-11-25 02:00:00", "")), true, "enable", "", "", "CALL rebuild()")
    private val sequence = SequenceProps("1", "1", "1", "", "20", false, false, "", "41")
    private val synonym = SynonymProps(false, "FINANCE", "INVOICES", "FIN_LINK")
    private val source = SourceProps("PACKAGE p AS\nEND;", "PACKAGE BODY p AS\nEND;")
    private val all: List<Properties> = listOf(view, matView, routine, trigger, event, sequence, synonym, source)

    private fun definition(props: Properties, kind: String = "view") = ObjectDefinition(
        ObjectRef("shop", "x", kind), "mysql", props, "CREATE …", emptyList(), OrNull(null), emptyList(), emptyList(), emptyList(),
        emptyList(), emptyList(), emptyList(), false,
    )

    @Test
    fun everyPropsKindRoundTripsTaggedByKind() {
        for (p in all) {
            val text = RemoteJson.encodeToString(Properties.serializer(), p)
            assertEquals(p, RemoteJson.decodeFromString(Properties.serializer(), text))
            assertTrue(text, text.startsWith("{\"kind\":"))
        }
        // As the desktop writes them: the schedule externally tagged, the order a tuple, data_access always there.
        assertEquals(
            """{"kind":"event","schedule":{"every":{"value":"1","unit":"day","starts":"2026-11-25 02:00:00","ends":""}},"preserve":true,"status":"enable","comment":"","definer":"","body":"CALL rebuild()"}""",
            RemoteJson.encodeToString(Properties.serializer(), event),
        )
        assertEquals(
            Schedule(at = "2026-11-25 02:00:00"),
            (RemoteJson.decodeFromString(Properties.serializer(), """{"kind":"event","schedule":{"at":"2026-11-25 02:00:00"},"preserve":false,"status":"disable","comment":"","definer":"","body":""}""") as EventProps).schedule,
        )
        val t = RemoteJson.encodeToString(Properties.serializer(), trigger)
        assertTrue(t, "\"order\":[\"follows\",\"orders_touch_bu\"]" in t)
        assertTrue(RemoteJson.encodeToString(Properties.serializer(), trigger.copy(order = OrNull(null))).contains("\"order\":null"))
        assertTrue(RemoteJson.encodeToString(Properties.serializer(), routine).contains("\"data_access\":null"))
    }

    @Test
    fun oracleStatusAndMissingStateRoundTrip() {
        val text = """{"object":{"schema":"BILLING","name":"P","kind":"package"},"flavor":"oracle","props":{"kind":"source","spec":"s","body":"b"},
            |"source":"","restore":[],"read_only":null,"status":[["PACKAGE",true],["PACKAGE BODY",false]],
            |"errors":[{"code":"PLS-00201","message":"m","line":42,"position":43,"body_line":null,"part":"PACKAGE BODY","warning":false}],
            |"grants":[{"user":"app","host":"","privileges":["EXECUTE"],"grant_option":false}],"facts":[],"siblings":[],"notices":[],"own_schema":true}""".trimMargin()
        val d = RemoteJson.decodeFromString(ObjectDefinition.serializer(), text)
        assertEquals(false, d.valid())
        assertEquals(Json.parseToJsonElement(text), RemoteJson.encodeToJsonElement(ObjectDefinition.serializer(), d))
        assertNull(definition(view).valid())
    }

    @Test
    fun draftDiffersFromLoadedForEveryPropsKind() {
        val changed: List<Properties> = listOf(
            view.copy(algorithm = "merge"), matView.copy(next = ""), routine.copy(params = routine.params.dropLast(1)),
            trigger.copy(order = OrNull(null)), event.copy(schedule = Schedule(at = "2026-12-01 00:00:00")), sequence.copy(cache = "500"),
            synonym.copy(db_link = ""), source.copy(body = ""),
        )
        for ((p, q) in all.zip(changed)) {
            val loaded = definition(p)
            assertFalse(unapplied(loaded, loaded.draft()))
            assertNull(saveChange(loaded, loaded.draft()))
            val draft = loaded.draft().copy(props = q)
            assertTrue(q.toString(), unapplied(loaded, draft))
            assertEquals(ObjectChange("save", old = loaded.`object`, draft = draft), saveChange(loaded, draft))
        }
        // A name typed is a change too; a new object has no dot but always plans a create.
        val loaded = definition(view)
        assertTrue(unapplied(loaded, loaded.draft().copy(`object` = loaded.`object`.copy(name = "y"))))
        assertFalse(unapplied(null, loaded.draft()))
        assertEquals(ObjectChange("save", draft = loaded.draft()), saveChange(null, loaded.draft()))
    }

    private fun applied(state: String, definition: ObjectDefinition?) = ObjectApplied(
        ApplyOutcome(emptyList(), FinalState(state, backup = if (state == "missing") "CREATE …" else null), emptyList(), emptyList(), emptyList()),
        definition, Tx(false, false),
    )

    @Test
    fun eachOutcomeStateDecidesTheDraftAndTheLoadedDefinition() {
        val before = definition(view)
        val draft = before.draft().copy(props = view.copy(query = "select 2"))
        val after = definition(view.copy(query = "select 2"))
        // Applied (or applied and invalid): the definition comes back and the draft follows it.
        assertEquals(after to after.draft(), afterApply(draft, applied("changed", after)))
        assertEquals(after to after.draft(), afterApply(draft, applied("invalid", after)))
        // Not applied: the definition as it is now, the edits kept.
        for (s in listOf("unchanged", "restored", "partial")) assertEquals(s, before to draft, afterApply(draft, applied(s, before)))
        // Gone: nothing loaded, so the next Apply creates it from the kept draft.
        assertEquals(null to draft, afterApply(draft, applied("missing", null)))
    }

    @Test
    fun planWaits500msAfterTheLastEdit() = runTest {
        val asked = mutableListOf<Long>()
        val p = Planner<ObjectChange>(
            backgroundScope, { it.message ?: "" },
            preview = { asked += currentTime; StructurePreview(listOf("sql"), emptyList()) },
            apply = {}, ask = { _, _ -> false }, debounce = ObjectTab.DEBOUNCE_MS,
        )
        val loaded = definition(view)
        p.changed(saveChange(loaded, loaded.draft().copy(props = view.copy(query = "select 2"))))
        advanceTimeBy(300)
        p.changed(saveChange(loaded, loaded.draft().copy(props = view.copy(query = "select 23"))))
        advanceTimeBy(499)
        runCurrent()
        assertEquals(emptyList<Long>(), asked)
        advanceTimeBy(2)
        assertEquals(listOf(800L), asked)
        // Typed back to what is loaded: nothing to plan.
        p.changed(saveChange(loaded, loaded.draft()))
        assertEquals(Plan(), p.plan)
    }

    @Test
    fun callStatements() {
        val o = ObjectRef("shop", "close_order", "procedure")
        assertEquals("call shop.close_order(? /* p_id */, ? /* p_total */)", callStatement(o, routine, oracle = false))
        assertEquals("select shop.total(? /* p_id */, ? /* p_total */)", callStatement(o.copy(name = "total", kind = "function"), routine, oracle = false))
        assertEquals("select BILLING.FEE() from dual", callStatement(ObjectRef("BILLING", "FEE", "function"), routine.copy(params = emptyList()), oracle = true))
    }

    @Test
    fun whichKindsCanRename() {
        val text = javaClass.classLoader!!.getResource("object.kinds.result.json")!!.readText()
        val kinds = RemoteJson.decodeFromJsonElement(KindsResult.serializer(), RemoteJson.parseToJsonElement(text).let { (it as kotlinx.serialization.json.JsonObject)["result"]!! }).kinds
        assertTrue(canRename(kinds, "view"))
        assertTrue(canRename(kinds, "event"))
        assertFalse(canRename(kinds, "procedure"))
        assertFalse(canRename(kinds, "trigger"))
        assertFalse(canRename(kinds, "package")) // not on this engine at all
    }

    @Test
    fun browserRowsAndSearchHitsNameTheirKind() {
        fun item(path: List<String>, kind: String) = TreeItem(path, ObjectNode(path.last(), kind), 0, false, false, null, null)
        assertEquals("view", objectKind(item(listOf("shop", "Views", "open_orders"), "view")))
        assertEquals("materialized_view", objectKind(item(listOf("BILLING", "Materialized views", "MV"), "view")))
        assertEquals("trigger", objectKind(item(listOf("shop", "Tables", "orders", "Triggers", "orders_bu"), "routine")))
        assertNull(objectKind(item(listOf("shop", "Tables", "orders"), "table")))
        assertEquals("package", hitKind("package body"))
        assertEquals("materialized_view", hitKind("materialized view"))
        assertNull(hitKind("table"))
        assertNull(hitKind("column"))
    }

    @Test
    fun codeFieldsAndErrorLines() {
        assertEquals(Code.Query, codeOn(ObjectPage.Properties, view, oracle = false))
        assertEquals(Code.Body, codeOn(ObjectPage.Properties, trigger, oracle = false))
        assertEquals(Code.Body, codeOn(ObjectPage.Source, trigger, oracle = true))
        assertNull(codeOn(ObjectPage.Properties, trigger, oracle = true))
        assertEquals(Code.Body, codeOn(ObjectPage.Source, routine, oracle = false))
        assertEquals(Code.Spec, codeOn(ObjectPage.Spec, source, oracle = true))
        assertNull(codeOn(ObjectPage.Source, sequence, oracle = false))
        assertEquals("x", source.withCode(Code.Spec, "x").code(Code.Spec))
        assertEquals(source.body, source.withCode(Code.Spec, "x").code(Code.Body))

        fun err(line: Int?, body: Int?, part: String) = ObjectError("", "", OrNull(line), OrNull(null), OrNull(body), part, false)
        assertEquals(Code.Body to 2, errorAt(err(3, 2, ""), routine))
        assertEquals(Code.Spec to 4, errorAt(err(4, null, "PACKAGE"), source))
        assertEquals(Code.Body to 42, errorAt(err(42, null, "PACKAGE BODY"), source))
        assertNull(errorAt(err(null, null, ""), routine))
        assertEquals(6, lineStart("BEGIN\n  x;\nEND", 2))
        assertEquals(14, lineStart("BEGIN\n  x;\nEND", 9))
        assertEquals(listOf(ObjectPage.Summary, ObjectPage.Spec, ObjectPage.Body, ObjectPage.Errors), pages("type", source, oracle = true))
        assertEquals(ObjectPage.Properties, firstPage(pages("view", view, oracle = false)))
    }

    @Test
    fun noChangesIsTheExactWordingElseTheMessageShows() {
        assertTrue(noChanges(RemoteException(ErrorCode.BadValue, "No changes")))
        // Reworded on the desktop, or another validation message: not swallowed, the planner shows it.
        assertFalse(noChanges(RemoteException(ErrorCode.BadValue, "Nothing changed")))
        assertFalse(noChanges(RemoteException(ErrorCode.BadValue, "Give the view a name.")))
        assertFalse(noChanges(RemoteException(ErrorCode.BadSql, "No changes")))
        assertFalse(noChanges(IllegalStateException("No changes")))
    }
}
