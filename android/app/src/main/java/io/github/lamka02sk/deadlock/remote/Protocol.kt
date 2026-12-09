package io.github.lamka02sk.deadlock.remote

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Mirrors crates/deadlock-core/src/remote/protocol.rs.

const val PROTOCOL = 1

/** The longest line either side accepts, without its newline. */
const val MAX_LINE = 1 shl 20

val RemoteJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}

/** Every line in both directions; which fields are set tells what it is. */
@Serializable
data class Line(
    val id: Long? = null,
    val method: String? = null,
    val params: JsonElement? = null,
    val result: JsonElement? = null,
    val error: RemoteError? = null,
    val event: String? = null,
)

/** A line the server sends unasked. */
data class Event(val event: String, val params: JsonElement)

@Serializable
data class RemoteError(val code: ErrorCode, val message: String)

/** An unknown code from a newer desktop reads as [Unknown]. */
@Serializable(with = ErrorCodeSerializer::class)
enum class ErrorCode {
    BadRequest, Unauthorized, PairingClosed, BadCode, Protocol, UnknownMethod, BadParams,
    Internal, NotFound, PasswordRequired, SshSecretRequired, ConnectFailed, NoSession,
    TooManySessions, NoView, TooManyViews, BadSql, Cancelled, Unsupported, BadValue, ReadOnly,
    PendingChanges, NoResult, Busy, ConfirmRequired, TransactionOpen, Stale, Exists, TooLarge, Unknown;

    val wire: String get() = name.replace(Regex("(?<=.)([A-Z])"), "_$1").lowercase()
}

object ErrorCodeSerializer : KSerializer<ErrorCode> {
    override val descriptor = PrimitiveSerialDescriptor("ErrorCode", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ErrorCode) = encoder.encodeString(value.wire)
    override fun deserialize(decoder: Decoder): ErrorCode {
        val s = decoder.decodeString()
        return ErrorCode.entries.firstOrNull { it.wire == s } ?: ErrorCode.Unknown
    }
}

/** A call: the method, its params (null means no `params` key) and the answer's shape. */
class Request<R>(val method: String, val params: JsonElement?, val result: KSerializer<R>)

@Serializable
data class PairParams(val code: String, val device: String)

@Serializable
data class HelloParams(val protocol: Int, val token: String)

@Serializable
data class PairResult(val protocol: Int, val token: String, val device_id: String)

@Serializable
data class HelloResult(val protocol: Int, val server: String)

/** The `{}` result of methods with nothing to say. */
@Serializable
object Empty

@Serializable
data class Project(val path: String, val name: String, val color: String? = null)

@Serializable
data class ProjectsResult(val projects: List<Project>)

@Serializable
data class ProjectParams(val project: String)

@Serializable
data class OpenParams(
    val project: String,
    val connection: String,
    val password: String? = null,
    val ssh_secret: String? = null,
)

@Serializable
data class SessionParams(val session: Long)

// engine and environment stay strings so a new value from the desktop cannot crash the app.
@Serializable
data class Connection(
    val id: String,
    val name: String,
    val engine: String,
    val address: String,
    val environment: String,
    val color: String? = null,
    val read_only: Boolean,
    val keychain: Boolean,
    val ssh_tunnel: Boolean,
)

@Serializable
data class ConnectionsResult(val connections: List<Connection>)

// New connections. A config is what `project.toml` holds; fields the desktop leaves out when empty default here.
@Serializable
data class SshConfig(val host: String, val port: Int, val user: String, val auth: String, val key_file: String = "")

@Serializable
data class ConnectionConfig(
    val id: String,
    val name: String,
    val engine: String,
    val host: String,
    val port: Int,
    val database: String = "",
    val sid: Boolean = false,
    val thick: Boolean = false,
    val user: String = "",
    val environment: String,
    val color: String? = null,
    val encryption: String,
    val read_only: Boolean,
    val keychain: Boolean,
    val ssh_tunnel: Boolean = false,
    val ssh: SshConfig? = null,
    val hidden_schemas: List<String> = emptyList(),
    val show_empty_groups: Boolean = false,
)

@Serializable
data class DefaultsParams(val engine: String)

/** `connection.test` and `connection.create`; [ConnectionConfig.id] is assigned by the desktop. */
@Serializable
data class NewConnectionParams(val project: String, val config: ConnectionConfig, val password: String? = null, val ssh_secret: String? = null)

@Serializable
data class TestResult(val elapsed_ms: Long, val server_version: String)

/** The saved connection; [warning] when the keychain refused the password. */
@Serializable
data class Created(
    val id: String,
    val name: String,
    val engine: String,
    val address: String,
    val environment: String,
    val color: String? = null,
    val read_only: Boolean,
    val keychain: Boolean,
    val ssh_tunnel: Boolean,
    val warning: String? = null,
)

@Serializable
data class Capabilities(
    val transactions: Boolean,
    val explain: Boolean,
    val structure: Boolean,
    val sessions: Boolean,
    val config: Boolean,
    val diagram: Boolean,
)

@Serializable
data class Session(
    val session: Long,
    val project: String,
    val connection: String,
    val name: String,
    val engine: String,
    val server_version: String,
    val read_only: Boolean,
    val environment: String,
    val capabilities: Capabilities,
    /** Manual transaction mode; always on the wire. */
    val manual: Boolean,
    /** The schema unqualified names resolve in; null when there is none yet. */
    val schema: String? = null,
)

@Serializable
data class UseParams(val session: Long, val schema: String)

@Serializable
data class SessionsResult(val sessions: List<Session>)

/** `state` is "up", "reconnecting" or "lost"; `message` comes only with "lost". */
@Serializable
data class LinkEvent(val session: Long, val state: String, val message: String? = null)

// Tree. `kind` and `group` stay strings like engine does.
@Serializable
data class ChildrenParams(val session: Long, val path: List<String>, val hidden: Boolean = false)

@Serializable
data class ObjectNode(
    val name: String,
    val kind: String,
    val detail: String = "",
    val system: Boolean = false,
    val primary_key: Boolean = false,
    val foreign_key: Boolean = false,
    val children: List<ObjectNode>? = null,
)

@Serializable
data class ChildrenResult(val nodes: List<ObjectNode>)

@Serializable
data class SearchParams(val session: Long, val text: String)

/** Byte range of a match in [SearchLine.text]. */
@Serializable
data class MatchRange(val start: Int, val end: Int)

@Serializable
data class SearchLine(val number: Int, val text: String, val hits: List<MatchRange>)

/** `group` is "objects", "columns" or "code"; `column` is [name, type]. */
@Serializable
data class Hit(
    val group: String,
    val schema: String,
    val name: String,
    val kind: String,
    val column: List<String>? = null,
    val line: SearchLine? = null,
)

@Serializable
data class SearchResult(val hits: List<Hit>, val capped: Boolean)

@Serializable
data class DefinitionParams(val session: Long, val schema: String, val name: String, val kind: String)

@Serializable
data class DefinitionResult(val sql: String)

// Table view.
@Serializable
data class TableParams(
    val session: Long,
    val schema: String,
    val table: String,
    val filter: String = "",
    val order: String = "",
)

@Serializable
data class QueryParams(val view: Long, val filter: String, val order: String)

@Serializable
data class RowsParams(val view: Long, val from: Int, val count: Int)

@Serializable
data class ViewParams(val view: Long)

// `offset` is always on the wire, so it has no default.
@Serializable
data class CellParams(
    val view: Long,
    val row: Int,
    val column: Int,
    val offset: Int,
    val edit: Boolean = false,
)

/** A row: exactly one field is set, `{"loaded": index}` or `{"added": id}`. */
@Serializable
data class RowId(val loaded: Int? = null, val added: Long? = null) {
    companion object {
        fun loaded(index: Int) = RowId(loaded = index)
        fun added(id: Long) = RowId(added = id)
    }
}

/** Text or NULL that is always written: with `explicitNulls = false` a plain `String?` would vanish. */
@Serializable(with = NullableTextSerializer::class)
data class NullableText(val text: String?)

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object NullableTextSerializer : KSerializer<NullableText> {
    override val descriptor = PrimitiveSerialDescriptor("NullableText", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: NullableText) =
        if (value.text == null) encoder.encodeNull() else encoder.encodeString(value.text)

    override fun deserialize(decoder: Decoder) =
        NullableText(if (decoder.decodeNotNullMark()) decoder.decodeString() else decoder.decodeNull())
}

/** `value` is NULL when [NullableText.text] is null; with `default` it is ignored. */
@Serializable
data class SetParams(
    val view: Long,
    val row: RowId,
    val column: Int,
    val value: NullableText,
    val default: Boolean = false,
)

@Serializable
data class DeleteParams(val view: Long, val rows: List<RowId>)

@Serializable
data class RowParams(val view: Long, val row: RowId)

/** `value` is NULL (or the default, see [default]) when its text is null. */
@Serializable
data class PendingCell(val column: Int, val value: NullableText, val default: Boolean)

/** `mark` is "M", "D" or "A". */
@Serializable
data class PendingRow(val row: RowId, val mark: String, val cells: List<PendingCell>)

/** A view's whole pending state after an edit. */
@Serializable
data class Pending(val count: Int, val summary: String, val rows: List<PendingRow>)

/** `kind` is "update", "delete" or "insert". */
@Serializable
data class Change(val kind: String, val sql: String)

@Serializable
data class PreviewResult(val statements: List<Change>)

@Serializable
data class Column(
    val name: String,
    val type: String,
    val nullable: Boolean,
    val auto_increment: Boolean,
    val generated: Boolean,
    val binary: Boolean,
    val locked: String? = null,
)

/** Cells are display text, null for NULL; `cut` holds [row in slice, column] of shortened cells. */
@Serializable
data class Rows(
    val from: Int,
    val rows: List<List<String?>>,
    val cut: List<List<Int>>,
    val loaded: Int,
    val end: Boolean,
    val capped: Boolean,
)

@Serializable
data class View(
    val view: Long,
    val columns: List<Column>,
    val key: List<Int>,
    val read_only: String? = null,
    val estimated_rows: Long? = null,
    val sql: String,
    val rows: Rows,
    val pending: Pending,
    /** The session's transaction; only `table.apply`'s answer has it. */
    val tx: Tx? = null,
)

/** `confirmed`: the phone showed the statements; required on a Production connection. */
@Serializable
data class ApplyParams(val view: Long, val confirmed: Boolean = false)

/** A session's transaction; [open] means it changed something and is not committed. */
@Serializable
data class Tx(val manual: Boolean, val open: Boolean)

@Serializable
data class TxModeParams(val session: Long, val manual: Boolean)

/**
 * Queries. `at` is a byte offset: run only the statement there. [binds]: values for the bind variables by the
 * names [Run.binds] gave, null binds NULL; `{}` before any are known says the phone can ask for them.
 */
@Serializable
data class RunParams(
    val session: Long,
    val text: String,
    val at: Int? = null,
    val confirmed: Boolean = false,
    val binds: Map<String, String?>? = null,
)

/** `query.split`: each statement's `[start, end]` in UTF-8 bytes, for the run buttons. */
@Serializable
data class SplitParams(val session: Long, val text: String)

@Serializable
data class SplitResult(val statements: List<List<Int>>)

/** The desktop's run prompt; the phone shows it, then runs again with `confirmed`. */
@Serializable
data class Confirm(val text: String, val statements: List<String>, val danger: Boolean)

@Serializable
data class ResultColumn(val name: String, val type: String)

/** One result set; one with rows has a [result] id to page with `query.rows`. */
@Serializable
data class ResultSet(
    val result: Long? = null,
    val columns: List<ResultColumn>,
    val affected_rows: Long? = null,
    val rows: Rows? = null,
)

@Serializable
data class Statement(
    val text: String,
    val elapsed_ms: Long,
    val error: String? = null,
    val results: List<ResultSet>,
    val messages: List<String>,
)

/** `query.run`'s answer: [confirm] or [binds] (the names that need values, asked after [confirm]) set means nothing ran yet. */
@Serializable
data class Run(
    val confirm: Confirm? = null,
    val statements: List<Statement>,
    val tx: Tx,
    val stopped: Boolean = false,
    val binds: List<String>? = null,
)

@Serializable
data class ResultParams(val result: Long)

@Serializable
data class ResultRowsParams(val result: Long, val from: Int, val count: Int)

// `offset` is always on the wire, so it has no default.
@Serializable
data class ResultCellParams(val result: Long, val row: Int, val column: Int, val offset: Int)

@Serializable
data class CountResult(val count: Long, val capped: Boolean)

@Serializable
data class CellResult(val text: String, val more: Boolean)

// Files: paths are relative to the project root, `/`-separated; times are ms since the Unix epoch.
@Serializable
data class FileParams(val project: String, val path: String)

@Serializable
data class FileEntry(val path: String, val dir: Boolean, val modified: Long)

/** Depth first, folders first; [capped] when over 5 000 entries were left out. */
@Serializable
data class FilesResult(val entries: List<FileEntry>, val capped: Boolean = false)

/** [modified] is null for a console never written. */
@Serializable
data class TextResult(val text: String, val modified: Long? = null)

/** [modified] is the time the phone read; another time on disk answers `stale`. Null overwrites. */
@Serializable
data class WriteParams(val project: String, val path: String, val text: String, val modified: Long? = null)

@Serializable
data class ModifiedResult(val modified: Long)

/** [dir]: a folder rather than an empty `.sql` file. */
@Serializable
data class CreateParams(val project: String, val path: String, val dir: Boolean = false)

@Serializable
data class RenameParams(val project: String, val from: String, val to: String)

@Serializable
data class ConsoleParams(val project: String, val connection: String)

@Serializable
data class ConsoleWriteParams(val project: String, val connection: String, val text: String, val modified: Long? = null)

// History.
@Serializable
data class HistoryFilter(val text: String = "", val connection: String? = null, val failed: Boolean = false)

/** [filter] has no default: the desktop always writes it. [before] is the previous page's last id. */
@Serializable
data class HistoryParams(val project: String, val filter: HistoryFilter, val before: Long? = null)

@Serializable
data class RowsOutcome(val count: Long, val more: Boolean)

/** [code] is the server's, such as `Error 1142`, when it has one. */
@Serializable
data class FailedOutcome(val code: String? = null, val message: String)

/** Exactly one field is set, as in [RowId]. */
@Serializable
data class Outcome(val rows: RowsOutcome? = null, val affected: Long? = null, val failed: FailedOutcome? = null)

/** [at] is Unix time in seconds. */
@Serializable
data class HistoryEntry(
    val id: Long,
    val at: Long,
    val connection_id: String,
    val connection_name: String,
    val statement: String,
    val duration_ms: Long,
    val outcome: Outcome,
)

@Serializable
data class HistoryResult(val entries: List<HistoryEntry>, val more: Boolean)

/** [engine] is the session's; the desktop formats every engine alike for now. */
@Serializable
data class FormatParams(val text: String, val engine: String)

@Serializable
data class FormatResult(val text: String)

/** The desktop's Safety settings, which the phone follows. */
@Serializable
data class SettingsResult(val tx_manual: Boolean, val ask_dangerous: Boolean, val keep_history: Boolean)

/** `settings.set`: only the fields given change; the answer is the whole set, as `settings.get`. */
@Serializable
data class SettingsSetParams(val tx_manual: Boolean? = null, val ask_dangerous: Boolean? = null, val keep_history: Boolean? = null)

// Autocomplete. `offset` and `replace` are UTF-8 byte offsets of `text`; `kind` stays a string like engine.
@Serializable
data class CompleteParams(val session: Long, val text: String, val offset: Int)

@Serializable
data class CompleteItem(val label: String, val insert: String, val detail: String, val kind: String)

/** [loading]: schemas the suggestions draw on are still loading; ask again. */
@Serializable
data class CompleteResult(val replace: List<Int>, val items: List<CompleteItem>, val loading: Boolean)

@Serializable
data class WordsParams(val engine: String)

/** The words the editor colours, upper case. */
@Serializable
data class WordsResult(val keywords: List<String>, val functions: List<String>)

/** A Rust `Option` written even when empty: `null` or the value. A plain `T?` would vanish with `explicitNulls = false`. */
@Serializable(with = OrNullSerializer::class)
data class OrNull<T>(val value: T?)

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class OrNullSerializer<T>(private val inner: KSerializer<T>) : KSerializer<OrNull<T>> {
    override val descriptor = inner.descriptor.nullable
    override fun serialize(encoder: Encoder, value: OrNull<T>) {
        val v = value.value
        if (v == null) encoder.encodeNull() else encoder.encodeSerializableValue(inner, v)
    }

    override fun deserialize(decoder: Decoder) =
        OrNull(if (decoder.decodeNotNullMark()) decoder.decodeSerializableValue(inner) else decoder.decodeNull())
}

// Structure (Phase 31a). Fields without a default are always on the wire, as the desktop writes them.
@Serializable
data class StructureParams(val session: Long, val schema: String, val table: String)

@Serializable
data class TableName(val database: String, val table: String)

@Serializable
data class Generated(val expression: String, val stored: Boolean)

@Serializable
data class StructureColumn(
    val name: String,
    val column_type: String,
    val nullable: Boolean,
    val default: OrNull<String>,
    val generated: OrNull<Generated>,
    val extra: String,
    val comment: String,
    val primary_key: Boolean,
    val foreign_key: Boolean,
    val charset: OrNull<String>,
    val collation: OrNull<String>,
    val on_update: OrNull<String>,
    val srid: OrNull<Int>,
    val check: OrNull<String>,
)

@Serializable
data class IndexPart(val column: String, val expression: Boolean, val descending: Boolean, val prefix: OrNull<Int>)

@Serializable
data class TableIndex(
    val name: String,
    val parts: List<IndexPart>,
    val kind: String,
    val unique: Boolean,
    val primary: Boolean,
    val constraint: OrNull<String>,
)

@Serializable
data class ForeignKey(
    val name: String,
    val from: TableName,
    val from_columns: List<String>,
    val to: TableName,
    val to_columns: List<String>,
    val on_delete: String,
    val on_update: String,
)

@Serializable
data class TableFacts(
    val engine: OrNull<String>,
    val collation: OrNull<String>,
    val rows: OrNull<Long>,
    val data_bytes: OrNull<Long>,
    val index_bytes: OrNull<Long>,
    val comment: String,
    val tablespace: OrNull<String>,
)

@Serializable
data class Check(val name: String, val condition: String, val enabled: Boolean)

/** `position` is "last", "first" or `{"after": column}`; kept as sent. */
@Serializable
data class NewColumn(
    val name: String,
    val data_type: String,
    val length: String,
    val nullable: Boolean,
    val default: String,
    val auto_increment: Boolean,
    val comment: String,
    val position: JsonElement,
    val on_update: Boolean,
    val collation: OrNull<String>,
    val generated: OrNull<Generated>,
    val invisible: Boolean,
    val srid: OrNull<Int>,
    val check: OrNull<String>,
)

/** A table's structure (`TableStructure`, flattened) and each column as the Edit column form starts from it. */
@Serializable
data class StructureResult(
    val view: Boolean,
    val columns: List<StructureColumn>,
    val indexes: List<TableIndex>,
    val foreign_keys: List<ForeignKey>,
    val referenced_by: List<ForeignKey>,
    val facts: TableFacts,
    val checks: List<Check>,
    val checks_unsupported: Boolean,
    val ddl: String,
    val backslash_escapes: Boolean,
    val oracle: Boolean,
    val mariadb: Boolean,
    val forms: List<NewColumn>,
    /** Sent only when true. */
    val postgres: Boolean = false,
)

/** `collations` are [name, charset]. */
@Serializable
data class ListsResult(
    val column_types: List<String>,
    val engines: List<String>,
    val collations: List<List<String>>,
    val index_kinds: List<String>,
    val fk_actions: List<String>,
)

/** `kind` is one of [ListsResult.index_kinds]. */
@Serializable
data class NewIndex(val name: String, val kind: String, val parts: List<IndexPart>)

@Serializable
data class NewForeignKey(
    val name: String,
    val columns: List<String>,
    val ref_table: TableName,
    val ref_columns: List<String>,
    val on_delete: String,
    val on_update: String,
)

@Serializable
data class NewTable(
    val name: String,
    val columns: List<NewColumn>,
    val primary_key: List<String>,
    val engine: OrNull<String>,
    val collation: OrNull<String>,
    val comment: String,
)

/** One change of a table: [kind] names it (`add_column`, `drop_table`, …) and only its own fields are set. */
@Serializable
data class StructureAction(
    val kind: String,
    val column: NewColumn? = null,
    val name: String? = null,
    val index: NewIndex? = null,
    val key: NewForeignKey? = null,
    val condition: String? = null,
    val to: String? = null,
    val cascade: Boolean? = null,
    val table: NewTable? = null,
)

/** [table] is ignored by `create_table`; [confirmed] only on `structure.apply`. */
@Serializable
data class ActionParams(
    val session: Long,
    val schema: String,
    val table: String = "",
    val action: StructureAction,
    val confirmed: Boolean = false,
)

/** [hints] are the desktop's warnings next to the SQL, never blocking. */
@Serializable
data class StructurePreview(val statements: List<String>, val hints: List<String>)

/** [structure] is absent after a drop. */
@Serializable
data class StructureApplied(val structure: StructureResult? = null, val tx: Tx)

// Objects (Phase 32a). `kind`, `flavor` and every keyword (algorithm, timing, status…) stay strings like engine.
@Serializable
data class ObjectRef(val schema: String, val name: String, val kind: String)

@Serializable
data class KindInfo(val kind: String, val label: String, val group: String, val can_rename: Boolean)

@Serializable
data class KindsResult(val kinds: List<KindInfo>)

@Serializable
data class ObjectParams(val session: Long, val `object`: ObjectRef)

@Serializable
data class TemplateParams(val session: Long, val schema: String, val kind: String)

/** What the Properties form edits, tagged by `kind`; each part is always on the wire. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("kind")
sealed interface Properties

@Serializable
@SerialName("view")
data class ViewProps(
    val algorithm: String,
    val definer: String,
    val security: String,
    val check: String,
    val force: Boolean,
    val columns: String,
    val query: String,
) : Properties

@Serializable
@SerialName("materialized_view")
data class MatViewProps(
    val method: String,
    val mode: String,
    val start_with: String,
    val next: String,
    val query_rewrite: Boolean,
    val build_deferred: Boolean,
    val query: String,
) : Properties

@Serializable
data class Param(val mode: String, val name: String, val data_type: String, val default: String, val nocopy: Boolean)

@Serializable
@SerialName("routine")
data class RoutineProps(
    val params: List<Param>,
    val returns: String,
    val deterministic: Boolean,
    val data_access: OrNull<String>,
    val security: String,
    val comment: String,
    val definer: String,
    val result_cache: Boolean,
    val parallel_enable: Boolean,
    val body: String,
) : Properties

/** [order] is `[follows|precedes, other trigger]` or null. */
@Serializable
@SerialName("trigger")
data class TriggerProps(
    val table: String,
    val table_schema: String,
    val timing: String,
    val events: List<String>,
    val update_columns: List<String>,
    val for_each_row: Boolean,
    val `when`: String,
    val order: OrNull<List<String>>,
    val definer: String,
    val enabled: Boolean,
    val body: String,
) : Properties

@Serializable
data class Every(val value: String, val unit: String, val starts: String, val ends: String)

/** Externally tagged: exactly one of `{"at": …}` and `{"every": …}`, as in [RowId]. */
@Serializable
data class Schedule(val at: String? = null, val every: Every? = null)

@Serializable
@SerialName("event")
data class EventProps(
    val schedule: Schedule,
    val preserve: Boolean,
    val status: String,
    val comment: String,
    val definer: String,
    val body: String,
) : Properties

@Serializable
@SerialName("sequence")
data class SequenceProps(
    val start: String,
    val increment: String,
    val min: String,
    val max: String,
    val cache: String,
    val cycle: Boolean,
    val order: Boolean,
    val restart_with: String,
    val current: String,
) : Properties

@Serializable
@SerialName("synonym")
data class SynonymProps(val public: Boolean, val target_schema: String, val target: String, val db_link: String) : Properties

/** Oracle packages, types and some triggers: the editable full source. */
@Serializable
@SerialName("source")
data class SourceProps(val spec: String, val body: String) : Properties

@Serializable
data class Grant(val user: String, val host: String, val privileges: List<String>, val grant_option: Boolean)

/** [body_line] is the line in the editor's body (1-based) when the error falls inside it. */
@Serializable
data class ObjectError(
    val code: String,
    val message: String,
    val line: OrNull<Int>,
    val position: OrNull<Int>,
    val body_line: OrNull<Int>,
    val part: String,
    val warning: Boolean,
)

/** Oracle: one part's validity, `["PACKAGE BODY", false]` on the wire. */
@Serializable(with = PartStatusSerializer::class)
data class PartStatus(val part: String, val valid: Boolean)

object PartStatusSerializer : KSerializer<PartStatus> {
    override val descriptor = JsonArray.serializer().descriptor
    override fun serialize(encoder: Encoder, value: PartStatus) =
        (encoder as JsonEncoder).encodeJsonElement(JsonArray(listOf(JsonPrimitive(value.part), JsonPrimitive(value.valid))))

    override fun deserialize(decoder: Decoder): PartStatus {
        val a = (decoder as JsonDecoder).decodeJsonElement().jsonArray
        return PartStatus(a[0].jsonPrimitive.content, a[1].jsonPrimitive.boolean)
    }
}

/** `facts` are [label, value]. */
@Serializable
data class ObjectDefinition(
    val `object`: ObjectRef,
    val flavor: String,
    val props: Properties,
    val source: String,
    val restore: List<String>,
    val read_only: OrNull<String>,
    val status: List<PartStatus>,
    val errors: List<ObjectError>,
    val grants: List<Grant>,
    val facts: List<List<String>>,
    val siblings: List<String>,
    val notices: List<String>,
    val own_schema: Boolean,
) {
    /** The editable copy the form starts from. */
    fun draft() = ObjectDraft(`object`, props)
}

/** An object as an editor changes it: `object.template`'s answer, and `save`'s draft. */
@Serializable
data class ObjectDraft(val `object`: ObjectRef, val props: Properties)

/** One change of an object: [kind] (`save`, `drop`, `rename`, `recompile`, `revert`) names it and only its fields are set. */
@Serializable
data class ObjectChange(
    val kind: String,
    val old: ObjectRef? = null,
    val draft: ObjectDraft? = null,
    val `object`: ObjectRef? = null,
    val to: String? = null,
)

/** [confirmed] only on `object.apply`. */
@Serializable
data class ChangeParams(val session: Long, val change: ObjectChange, val confirmed: Boolean = false)

@Serializable
data class Step(val kind: String, val description: String, val statements: List<String>, val cleanup: List<String>, val skippable: Boolean)

@Serializable
data class ChangePlan(
    val flavor: String,
    val `object`: ObjectRef,
    val previous: OrNull<ObjectRef>,
    val steps: List<Step>,
    val atomic: Boolean,
    val changes: List<String>,
    val notices: List<String>,
    val body: String,
    val source_lines: Boolean,
)

@Serializable
data class ObjectPlan(
    val plan: ChangePlan,
    val preview: String,
    val verb: String,
    val statements: Int,
    val warning: String? = null,
    val hints: List<String>,
)

@Serializable
data class Elapsed(val secs: Long, val nanos: Int)

/** [status] is `done`, `failed`, `skipped` or `not_run`. */
@Serializable
data class StepResult(val kind: String, val description: String, val status: String, val elapsed: Elapsed, val error: OrNull<ObjectError>)

/** Where the object ended up, tagged by [kind]: changed, invalid, unchanged, partial, restored, or missing with its [backup]. */
@Serializable
data class FinalState(val kind: String, val backup: String? = null, val path: OrNull<String>? = null)

@Serializable
data class ApplyOutcome(
    val steps: List<StepResult>,
    val state: FinalState,
    val notices: List<String>,
    val errors: List<ObjectError>,
    val refresh: List<List<String>>,
)

/** [definition] is absent when the object is gone. */
@Serializable
data class ObjectApplied(val outcome: ApplyOutcome, val definition: ObjectDefinition? = null, val tx: Tx)

private inline fun <reified P> params(p: P): JsonElement = RemoteJson.encodeToJsonElement(p)

object Requests {
    fun pair(code: String, device: String) =
        Request("pair", params(PairParams(code, device)), PairResult.serializer())

    fun hello(token: String) =
        Request("hello", params(HelloParams(PROTOCOL, token)), HelloResult.serializer())

    fun ping() = Request("ping", null, Empty.serializer())
    fun projectsList() = Request("projects.list", null, ProjectsResult.serializer())

    fun projectsConnections(project: String) =
        Request("projects.connections", params(ProjectParams(project)), ConnectionsResult.serializer())

    fun sessionOpen(project: String, connection: String, password: String? = null, sshSecret: String? = null) =
        Request("session.open", params(OpenParams(project, connection, password, sshSecret)), Session.serializer())

    fun sessionList() = Request("session.list", null, SessionsResult.serializer())

    fun sessionClose(session: Long) =
        Request("session.close", params(SessionParams(session)), Empty.serializer())

    fun treeChildren(session: Long, path: List<String>, hidden: Boolean = false) =
        Request("tree.children", params(ChildrenParams(session, path, hidden)), ChildrenResult.serializer())

    fun treeSearch(session: Long, text: String) =
        Request("tree.search", params(SearchParams(session, text)), SearchResult.serializer())

    fun treeDefinition(session: Long, schema: String, name: String, kind: String) =
        Request("tree.definition", params(DefinitionParams(session, schema, name, kind)), DefinitionResult.serializer())

    fun tableOpen(session: Long, schema: String, table: String, filter: String = "", order: String = "") =
        Request("table.open", params(TableParams(session, schema, table, filter, order)), View.serializer())

    fun tableQuery(view: Long, filter: String, order: String) =
        Request("table.query", params(QueryParams(view, filter, order)), View.serializer())

    fun tableRows(view: Long, from: Int, count: Int) =
        Request("table.rows", params(RowsParams(view, from, count)), Rows.serializer())

    fun tableCount(view: Long) = Request("table.count", params(ViewParams(view)), CountResult.serializer())

    fun tableCell(view: Long, row: Int, column: Int, offset: Int = 0, edit: Boolean = false) =
        Request("table.cell", params(CellParams(view, row, column, offset, edit)), CellResult.serializer())

    fun tableClose(view: Long) = Request("table.close", params(ViewParams(view)), Empty.serializer())

    fun tableSet(view: Long, row: RowId, column: Int, value: String?, default: Boolean = false) =
        Request("table.set", params(SetParams(view, row, column, NullableText(value), default)), Pending.serializer())

    fun tableAdd(view: Long) = Request("table.add", params(ViewParams(view)), Pending.serializer())

    fun tableDelete(view: Long, rows: List<RowId>) =
        Request("table.delete", params(DeleteParams(view, rows)), Pending.serializer())

    fun tableRevert(view: Long, row: RowId) =
        Request("table.revert", params(RowParams(view, row)), Pending.serializer())

    fun tableUndo(view: Long) = Request("table.undo", params(ViewParams(view)), Pending.serializer())
    fun tableDiscard(view: Long) = Request("table.discard", params(ViewParams(view)), Pending.serializer())
    fun tablePreview(view: Long) = Request("table.preview", params(ViewParams(view)), PreviewResult.serializer())

    /** Answers with the reloaded view. */
    fun tableApply(view: Long, confirmed: Boolean = false) =
        Request("table.apply", params(ApplyParams(view, confirmed)), View.serializer())

    fun sessionUse(session: Long, schema: String) =
        Request("session.use", params(UseParams(session, schema)), Session.serializer())

    fun queryRun(session: Long, text: String, at: Int? = null, confirmed: Boolean = false, binds: Map<String, String?>? = null) =
        Request("query.run", params(RunParams(session, text, at, confirmed, binds)), Run.serializer())

    fun queryRows(result: Long, from: Int, count: Int) =
        Request("query.rows", params(ResultRowsParams(result, from, count)), Rows.serializer())

    fun queryCell(result: Long, row: Int, column: Int, offset: Int = 0) =
        Request("query.cell", params(ResultCellParams(result, row, column, offset)), CellResult.serializer())

    fun queryClose(result: Long) = Request("query.close", params(ResultParams(result)), Empty.serializer())
    fun querySplit(session: Long, text: String) = Request("query.split", params(SplitParams(session, text)), SplitResult.serializer())

    fun queryCancel(session: Long) = Request("query.cancel", params(SessionParams(session)), Empty.serializer())

    fun txMode(session: Long, manual: Boolean) = Request("tx.mode", params(TxModeParams(session, manual)), Tx.serializer())
    fun txCommit(session: Long) = Request("tx.commit", params(SessionParams(session)), Tx.serializer())
    fun txRollback(session: Long) = Request("tx.rollback", params(SessionParams(session)), Tx.serializer())
    fun txState(session: Long) = Request("tx.state", params(SessionParams(session)), Tx.serializer())

    fun filesList(project: String) = Request("files.list", params(ProjectParams(project)), FilesResult.serializer())
    fun filesRead(project: String, path: String) = Request("files.read", params(FileParams(project, path)), TextResult.serializer())

    fun filesWrite(project: String, path: String, text: String, modified: Long? = null) =
        Request("files.write", params(WriteParams(project, path, text, modified)), ModifiedResult.serializer())

    fun filesCreate(project: String, path: String, dir: Boolean = false) =
        Request("files.create", params(CreateParams(project, path, dir)), ModifiedResult.serializer())

    fun filesRename(project: String, from: String, to: String) =
        Request("files.rename", params(RenameParams(project, from, to)), Empty.serializer())

    fun filesDelete(project: String, path: String) = Request("files.delete", params(FileParams(project, path)), Empty.serializer())

    fun consoleRead(project: String, connection: String) =
        Request("console.read", params(ConsoleParams(project, connection)), TextResult.serializer())

    fun consoleWrite(project: String, connection: String, text: String, modified: Long? = null) =
        Request("console.write", params(ConsoleWriteParams(project, connection, text, modified)), ModifiedResult.serializer())

    fun historyPage(project: String, filter: HistoryFilter = HistoryFilter(), before: Long? = null) =
        Request("history.page", params(HistoryParams(project, filter, before)), HistoryResult.serializer())

    fun historyClear(project: String) = Request("history.clear", params(ProjectParams(project)), Empty.serializer())
    fun format(text: String, engine: String) = Request("format", params(FormatParams(text, engine)), FormatResult.serializer())
    fun settingsGet() = Request("settings.get", null, SettingsResult.serializer())
    fun connectionDefaults(engine: String) = Request("connection.defaults", params(DefaultsParams(engine)), ConnectionConfig.serializer())
    fun connectionTest(p: NewConnectionParams) = Request("connection.test", params(p), TestResult.serializer())
    fun connectionCreate(p: NewConnectionParams) = Request("connection.create", params(p), Created.serializer())
    fun settingsSet(p: SettingsSetParams) = Request("settings.set", params(p), SettingsResult.serializer())

    fun complete(session: Long, text: String, offset: Int) =
        Request("complete", params(CompleteParams(session, text, offset)), CompleteResult.serializer())

    fun completeRefresh(session: Long) = Request("complete.refresh", params(SessionParams(session)), Empty.serializer())
    fun words(engine: String) = Request("words", params(WordsParams(engine)), WordsResult.serializer())

    fun structureGet(session: Long, schema: String, table: String) =
        Request("structure.get", params(StructureParams(session, schema, table)), StructureResult.serializer())

    fun structureLists(session: Long) = Request("structure.lists", params(SessionParams(session)), ListsResult.serializer())

    fun structurePreview(session: Long, schema: String, table: String, action: StructureAction) =
        Request("structure.preview", params(ActionParams(session, schema, table, action)), StructurePreview.serializer())

    fun structureApply(session: Long, schema: String, table: String, action: StructureAction, confirmed: Boolean = false) =
        Request("structure.apply", params(ActionParams(session, schema, table, action, confirmed)), StructureApplied.serializer())

    fun objectKinds(session: Long) = Request("object.kinds", params(SessionParams(session)), KindsResult.serializer())
    fun objectGet(session: Long, o: ObjectRef) = Request("object.get", params(ObjectParams(session, o)), ObjectDefinition.serializer())

    fun objectTemplate(session: Long, schema: String, kind: String) =
        Request("object.template", params(TemplateParams(session, schema, kind)), ObjectDraft.serializer())

    fun objectPlan(session: Long, change: ObjectChange) = Request("object.plan", params(ChangeParams(session, change)), ObjectPlan.serializer())

    fun objectApply(session: Long, change: ObjectChange, confirmed: Boolean = false) =
        Request("object.apply", params(ChangeParams(session, change, confirmed)), ObjectApplied.serializer())
}
