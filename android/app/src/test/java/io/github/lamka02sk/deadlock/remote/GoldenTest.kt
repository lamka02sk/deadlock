package io.github.lamka02sk.deadlock.remote

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The desktop's own golden files, read in place: each must parse and serialize back to itself. */
class GoldenTest {
    private fun check(text: String, ser: KSerializer<*>?, field: (Line) -> JsonElement?) {
        val original = Json.parseToJsonElement(text)
        val line = RemoteJson.decodeFromJsonElement(Line.serializer(), original)
        assertEquals(original, RemoteJson.encodeToJsonElement(Line.serializer(), line))
        val body = field(line)
        if (ser == null) return assertNull("this message has no params", body)
        assertNotNull(body)
        @Suppress("UNCHECKED_CAST")
        ser as KSerializer<Any>
        val typed = RemoteJson.decodeFromJsonElement(ser, body!!)
        assertEquals(body, RemoteJson.encodeToJsonElement(ser, typed))
    }

    private fun request(ser: KSerializer<*>?): (String) -> Unit = { check(it, ser) { l -> l.params } }
    private fun result(ser: KSerializer<*>): (String) -> Unit = { check(it, ser) { l -> l.result } }

    private fun errorCode(code: ErrorCode): (String) -> Unit = { text ->
        check(text, null) { null }
        assertEquals(code, RemoteJson.decodeFromString(Line.serializer(), text).error!!.code)
    }

    // A new fixture needs a line here, or the test fails.
    private val mapped: Map<String, (String) -> Unit> = mapOf(
        "pair.request.json" to request(PairParams.serializer()),
        "pair.result.json" to result(PairResult.serializer()),
        "hello.request.json" to request(HelloParams.serializer()),
        "hello.result.json" to result(HelloResult.serializer()),
        "ping.request.json" to request(null),
        "projects.list.request.json" to request(null),
        "projects.list.result.json" to result(ProjectsResult.serializer()),
        "projects.connections.request.json" to request(ProjectParams.serializer()),
        "projects.connections.result.json" to result(ConnectionsResult.serializer()),
        "session.open.request.json" to request(OpenParams.serializer()),
        "session.open.result.json" to result(Session.serializer()),
        "session.list.request.json" to request(null),
        "session.list.result.json" to result(SessionsResult.serializer()),
        "session.close.request.json" to request(SessionParams.serializer()),
        "session.close.result.json" to result(Empty.serializer()),
        "tree.children.request.json" to request(ChildrenParams.serializer()),
        "tree.children.result.json" to result(ChildrenResult.serializer()),
        "tree.search.request.json" to request(SearchParams.serializer()),
        "tree.search.result.json" to result(SearchResult.serializer()),
        "tree.definition.request.json" to request(DefinitionParams.serializer()),
        "tree.definition.result.json" to result(DefinitionResult.serializer()),
        "table.open.request.json" to request(TableParams.serializer()),
        "table.open.result.json" to result(View.serializer()),
        "table.query.request.json" to request(QueryParams.serializer()),
        "table.query.result.json" to result(View.serializer()),
        "table.rows.request.json" to request(RowsParams.serializer()),
        "table.rows.result.json" to result(Rows.serializer()),
        "table.count.request.json" to request(ViewParams.serializer()),
        "table.count.result.json" to result(CountResult.serializer()),
        "table.cell.request.json" to request(CellParams.serializer()),
        "table.cell.edit.request.json" to request(CellParams.serializer()),
        "table.cell.result.json" to result(CellResult.serializer()),
        "table.close.request.json" to request(ViewParams.serializer()),
        "table.close.result.json" to result(Empty.serializer()),
        "table.set.request.json" to request(SetParams.serializer()),
        "table.set.default.request.json" to request(SetParams.serializer()),
        "table.set.result.json" to result(Pending.serializer()),
        "table.add.request.json" to request(ViewParams.serializer()),
        "table.add.result.json" to result(Pending.serializer()),
        "table.delete.request.json" to request(DeleteParams.serializer()),
        "table.delete.result.json" to result(Pending.serializer()),
        "table.revert.request.json" to request(RowParams.serializer()),
        "table.revert.result.json" to result(Pending.serializer()),
        "table.undo.request.json" to request(ViewParams.serializer()),
        "table.undo.result.json" to result(Pending.serializer()),
        "table.discard.request.json" to request(ViewParams.serializer()),
        "table.discard.result.json" to result(Pending.serializer()),
        "table.preview.request.json" to request(ViewParams.serializer()),
        "table.preview.result.json" to result(PreviewResult.serializer()),
        "table.apply.request.json" to request(ApplyParams.serializer()),
        "table.apply.confirmed.request.json" to request(ApplyParams.serializer()),
        "table.apply.result.json" to result(View.serializer()),
        "session.use.request.json" to request(UseParams.serializer()),
        "session.use.result.json" to result(Session.serializer()),
        "query.run.request.json" to request(RunParams.serializer()),
        "query.run.confirmed.request.json" to request(RunParams.serializer()),
        "query.run.result.json" to result(Run.serializer()),
        "query.run.confirm.result.json" to result(Run.serializer()),
        "query.run.binds.request.json" to request(RunParams.serializer()),
        "query.run.binds.result.json" to result(Run.serializer()),
        "query.rows.request.json" to request(ResultRowsParams.serializer()),
        "query.rows.result.json" to result(Rows.serializer()),
        "query.cell.request.json" to request(ResultCellParams.serializer()),
        "query.cell.result.json" to result(CellResult.serializer()),
        "query.close.request.json" to request(ResultParams.serializer()),
        "query.close.result.json" to result(Empty.serializer()),
        "query.split.request.json" to request(SplitParams.serializer()),
        "query.split.result.json" to result(SplitResult.serializer()),
        "query.cancel.request.json" to request(SessionParams.serializer()),
        "query.cancel.result.json" to result(Empty.serializer()),
        "tx.mode.request.json" to request(TxModeParams.serializer()),
        "tx.mode.result.json" to result(Tx.serializer()),
        "tx.commit.request.json" to request(SessionParams.serializer()),
        "tx.commit.result.json" to result(Tx.serializer()),
        "tx.rollback.request.json" to request(SessionParams.serializer()),
        "tx.rollback.result.json" to result(Tx.serializer()),
        "tx.state.request.json" to request(SessionParams.serializer()),
        "tx.state.result.json" to result(Tx.serializer()),
        "files.list.request.json" to request(ProjectParams.serializer()),
        "files.list.result.json" to result(FilesResult.serializer()),
        "files.read.request.json" to request(FileParams.serializer()),
        "files.read.result.json" to result(TextResult.serializer()),
        "files.write.request.json" to request(WriteParams.serializer()),
        "files.write.result.json" to result(ModifiedResult.serializer()),
        "files.create.request.json" to request(CreateParams.serializer()),
        "files.create.dir.request.json" to request(CreateParams.serializer()),
        "files.create.result.json" to result(ModifiedResult.serializer()),
        "files.rename.request.json" to request(RenameParams.serializer()),
        "files.rename.result.json" to result(Empty.serializer()),
        "files.delete.request.json" to request(FileParams.serializer()),
        "files.delete.result.json" to result(Empty.serializer()),
        "console.read.request.json" to request(ConsoleParams.serializer()),
        "console.read.result.json" to result(TextResult.serializer()),
        "console.write.request.json" to request(ConsoleWriteParams.serializer()),
        "console.write.result.json" to result(ModifiedResult.serializer()),
        "history.page.request.json" to request(HistoryParams.serializer()),
        "history.page.result.json" to result(HistoryResult.serializer()),
        "history.clear.request.json" to request(ProjectParams.serializer()),
        "history.clear.result.json" to result(Empty.serializer()),
        "format.request.json" to request(FormatParams.serializer()),
        "format.result.json" to result(FormatResult.serializer()),
        "settings.get.request.json" to request(null),
        "settings.get.result.json" to result(SettingsResult.serializer()),
        "settings.set.request.json" to request(SettingsSetParams.serializer()),
        "settings.set.result.json" to result(SettingsResult.serializer()),
        "connection.defaults.request.json" to request(DefaultsParams.serializer()),
        "connection.defaults.result.json" to result(ConnectionConfig.serializer()),
        "connection.test.request.json" to request(NewConnectionParams.serializer()),
        "connection.test.result.json" to result(TestResult.serializer()),
        "connection.create.request.json" to request(NewConnectionParams.serializer()),
        "connection.create.result.json" to result(Created.serializer()),
        "connection.create.warning.result.json" to result(Created.serializer()),
        "complete.request.json" to request(CompleteParams.serializer()),
        "complete.result.json" to result(CompleteResult.serializer()),
        "complete.refresh.request.json" to request(SessionParams.serializer()),
        "complete.refresh.result.json" to result(Empty.serializer()),
        "words.request.json" to request(WordsParams.serializer()),
        "words.result.json" to result(WordsResult.serializer()),
        "structure.get.request.json" to request(StructureParams.serializer()),
        "structure.get.result.json" to result(StructureResult.serializer()),
        "structure.lists.request.json" to request(SessionParams.serializer()),
        "structure.lists.result.json" to result(ListsResult.serializer()),
        "structure.preview.add_column.request.json" to request(ActionParams.serializer()),
        "structure.preview.modify_column.request.json" to request(ActionParams.serializer()),
        "structure.preview.drop_column.request.json" to request(ActionParams.serializer()),
        "structure.preview.add_index.request.json" to request(ActionParams.serializer()),
        "structure.preview.drop_index.request.json" to request(ActionParams.serializer()),
        "structure.preview.add_foreign_key.request.json" to request(ActionParams.serializer()),
        "structure.preview.drop_foreign_key.request.json" to request(ActionParams.serializer()),
        "structure.preview.add_check.request.json" to request(ActionParams.serializer()),
        "structure.preview.drop_check.request.json" to request(ActionParams.serializer()),
        "structure.preview.rename_table.request.json" to request(ActionParams.serializer()),
        "structure.preview.truncate_table.request.json" to request(ActionParams.serializer()),
        "structure.preview.drop_table.request.json" to request(ActionParams.serializer()),
        "structure.preview.create_table.request.json" to request(ActionParams.serializer()),
        "structure.preview.result.json" to result(StructurePreview.serializer()),
        "structure.apply.request.json" to request(ActionParams.serializer()),
        "structure.apply.result.json" to result(StructureApplied.serializer()),
        "structure.apply.dropped.result.json" to result(StructureApplied.serializer()),
        "object.kinds.request.json" to request(SessionParams.serializer()),
        "object.kinds.result.json" to result(KindsResult.serializer()),
        "object.get.request.json" to request(ObjectParams.serializer()),
        "object.get.result.json" to result(ObjectDefinition.serializer()),
        "object.template.request.json" to request(TemplateParams.serializer()),
        "object.template.result.json" to result(ObjectDraft.serializer()),
        "object.plan.save.request.json" to request(ChangeParams.serializer()),
        "object.plan.create.request.json" to request(ChangeParams.serializer()),
        "object.plan.drop.request.json" to request(ChangeParams.serializer()),
        "object.plan.rename.request.json" to request(ChangeParams.serializer()),
        "object.plan.recompile.request.json" to request(ChangeParams.serializer()),
        "object.plan.revert.request.json" to request(ChangeParams.serializer()),
        "object.plan.result.json" to result(ObjectPlan.serializer()),
        "object.apply.request.json" to request(ChangeParams.serializer()),
        "object.apply.result.json" to result(ObjectApplied.serializer()),
        "object.apply.missing.result.json" to result(ObjectApplied.serializer()),
        "stale.json" to errorCode(ErrorCode.Stale),
        "exists.json" to errorCode(ErrorCode.Exists),
        "too_large.json" to errorCode(ErrorCode.TooLarge),
        "no_result.json" to errorCode(ErrorCode.NoResult),
        "busy.json" to errorCode(ErrorCode.Busy),
        "confirm_required.json" to errorCode(ErrorCode.ConfirmRequired),
        "transaction_open.json" to errorCode(ErrorCode.TransactionOpen),
        "cancelled.json" to { text ->
            check(text, null) { null }
            assertEquals(ErrorCode.Cancelled, RemoteJson.decodeFromString(Line.serializer(), text).error!!.code)
        },
        "error.json" to { text ->
            check(text, null) { null }
            val e = RemoteJson.decodeFromString(Line.serializer(), text).error!!
            assertEquals(ErrorCode.UnknownMethod, e.code)
        },
        "link.event.json" to { text ->
            check(text, LinkEvent.serializer()) { l -> l.params }
            assertEquals("link", RemoteJson.decodeFromString(Line.serializer(), text).event)
        },
    )

    private fun fixtures(): File {
        val url = javaClass.classLoader!!.getResource("hello.request.json")
        assertNotNull("fixture directory is not on the test classpath", url)
        return File(url!!.toURI()).parentFile
    }

    @Test
    fun everyFixtureIsMappedAndRoundTrips() {
        val files = fixtures().listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val run = mapped[f.name] ?: error("no Kotlin mapping for golden file ${f.name}")
            run(f.readText())
        }
    }

    @Test
    fun everyMappingHasAFixture() {
        val names = fixtures().list()!!.toSet()
        assertTrue(mapped.keys.all { it in names })
    }
}
