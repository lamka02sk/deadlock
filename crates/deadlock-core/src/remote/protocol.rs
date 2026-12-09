//! The wire format: one JSON object per `\n`-terminated line.
//!
//! Every type goes both ways, because the tests act as the client.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::complete::Item;
use crate::confirm::Concerns;
use crate::connection::{ConnectionConfig, Engine, Environment};
use crate::driver::{Capabilities, Column as ResultColumn, ObjectNode};
use crate::edit::{Change, RowId};
use crate::history::{Entry, Filter};
use crate::objects::{
    ApplyOutcome, ChangePlan, ObjectDefinition, ObjectDraft, ObjectKind, ObjectRef,
};
use crate::search::Hit;
use crate::structure::{NewColumn, NewForeignKey, NewIndex, NewTable, TableStructure};

/// Bumped when a change would break a phone built against the old one.
pub const PROTOCOL: u32 = 1;

/// The longest line either side accepts, without its `\n`.
pub const MAX_LINE: usize = 1 << 20;

/// A request line as the client writes it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Call {
    /// Chosen by the client; the answer carries it back.
    pub id: u64,
    #[serde(flatten)]
    pub request: Request,
}

/// Every method, with its params.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "method", content = "params")]
pub enum Request {
    #[serde(rename = "pair")]
    Pair(PairParams),
    #[serde(rename = "hello")]
    Hello(HelloParams),
    #[serde(rename = "ping")]
    Ping,
    #[serde(rename = "projects.list")]
    ProjectsList,
    #[serde(rename = "projects.connections")]
    ProjectsConnections(ProjectParams),
    #[serde(rename = "session.open")]
    SessionOpen(OpenParams),
    #[serde(rename = "session.list")]
    SessionList,
    #[serde(rename = "session.close")]
    SessionClose(SessionParams),
    #[serde(rename = "tree.children")]
    TreeChildren(ChildrenParams),
    #[serde(rename = "tree.search")]
    TreeSearch(SearchParams),
    #[serde(rename = "tree.definition")]
    TreeDefinition(DefinitionParams),
    #[serde(rename = "table.open")]
    TableOpen(TableParams),
    #[serde(rename = "table.query")]
    TableQuery(QueryParams),
    #[serde(rename = "table.rows")]
    TableRows(RowsParams),
    #[serde(rename = "table.count")]
    TableCount(ViewParams),
    #[serde(rename = "table.cell")]
    TableCell(CellParams),
    #[serde(rename = "table.close")]
    TableClose(ViewParams),
    #[serde(rename = "table.set")]
    TableSet(SetParams),
    #[serde(rename = "table.add")]
    TableAdd(ViewParams),
    #[serde(rename = "table.delete")]
    TableDelete(DeleteParams),
    #[serde(rename = "table.revert")]
    TableRevert(RowParams),
    #[serde(rename = "table.undo")]
    TableUndo(ViewParams),
    #[serde(rename = "table.discard")]
    TableDiscard(ViewParams),
    #[serde(rename = "table.preview")]
    TablePreview(ViewParams),
    #[serde(rename = "table.apply")]
    TableApply(ApplyParams),
    #[serde(rename = "query.run")]
    QueryRun(RunParams),
    #[serde(rename = "query.rows")]
    QueryRows(ResultRowsParams),
    #[serde(rename = "query.cell")]
    QueryCell(ResultCellParams),
    #[serde(rename = "query.close")]
    QueryClose(ResultParams),
    #[serde(rename = "query.cancel")]
    QueryCancel(SessionParams),
    #[serde(rename = "query.split")]
    QuerySplit(SplitParams),
    #[serde(rename = "tx.mode")]
    TxMode(TxModeParams),
    #[serde(rename = "tx.commit")]
    TxCommit(SessionParams),
    #[serde(rename = "tx.rollback")]
    TxRollback(SessionParams),
    #[serde(rename = "tx.state")]
    TxState(SessionParams),
    #[serde(rename = "session.use")]
    SessionUse(UseParams),
    #[serde(rename = "files.list")]
    FilesList(ProjectParams),
    #[serde(rename = "files.read")]
    FilesRead(FileParams),
    #[serde(rename = "files.write")]
    FilesWrite(WriteParams),
    #[serde(rename = "files.create")]
    FilesCreate(CreateParams),
    #[serde(rename = "files.rename")]
    FilesRename(RenameParams),
    #[serde(rename = "files.delete")]
    FilesDelete(FileParams),
    #[serde(rename = "console.read")]
    ConsoleRead(ConsoleParams),
    #[serde(rename = "console.write")]
    ConsoleWrite(ConsoleWriteParams),
    #[serde(rename = "history.page")]
    HistoryPage(HistoryParams),
    #[serde(rename = "history.clear")]
    HistoryClear(ProjectParams),
    #[serde(rename = "format")]
    Format(FormatParams),
    #[serde(rename = "settings.get")]
    SettingsGet,
    #[serde(rename = "complete")]
    Complete(CompleteParams),
    #[serde(rename = "complete.refresh")]
    CompleteRefresh(SessionParams),
    #[serde(rename = "words")]
    Words(WordsParams),
    #[serde(rename = "structure.get")]
    StructureGet(StructureParams),
    #[serde(rename = "structure.lists")]
    StructureLists(SessionParams),
    #[serde(rename = "structure.preview")]
    StructurePreview(ActionParams),
    #[serde(rename = "structure.apply")]
    StructureApply(ActionParams),
    #[serde(rename = "object.kinds")]
    ObjectKinds(SessionParams),
    #[serde(rename = "object.get")]
    ObjectGet(ObjectParams),
    #[serde(rename = "object.template")]
    ObjectTemplate(TemplateParams),
    #[serde(rename = "object.plan")]
    ObjectPlan(ChangeParams),
    #[serde(rename = "object.apply")]
    ObjectApply(ChangeParams),
    #[serde(rename = "connection.defaults")]
    ConnectionDefaults(DefaultsParams),
    #[serde(rename = "connection.test")]
    ConnectionTest(NewConnectionParams),
    #[serde(rename = "connection.create")]
    ConnectionCreate(NewConnectionParams),
    #[serde(rename = "settings.set")]
    SettingsSet(SettingsSetParams),
}

impl Request {
    /// The method names, so an unknown method can be told from bad params.
    pub const METHODS: [&str; 64] = [
        "pair",
        "hello",
        "ping",
        "projects.list",
        "projects.connections",
        "session.open",
        "session.list",
        "session.close",
        "tree.children",
        "tree.search",
        "tree.definition",
        "table.open",
        "table.query",
        "table.rows",
        "table.count",
        "table.cell",
        "table.close",
        "table.set",
        "table.add",
        "table.delete",
        "table.revert",
        "table.undo",
        "table.discard",
        "table.preview",
        "table.apply",
        "query.run",
        "query.rows",
        "query.cell",
        "query.close",
        "query.cancel",
        "query.split",
        "tx.mode",
        "tx.commit",
        "tx.rollback",
        "tx.state",
        "session.use",
        "files.list",
        "files.read",
        "files.write",
        "files.create",
        "files.rename",
        "files.delete",
        "console.read",
        "console.write",
        "history.page",
        "history.clear",
        "format",
        "settings.get",
        "complete",
        "complete.refresh",
        "words",
        "structure.get",
        "structure.lists",
        "structure.preview",
        "structure.apply",
        "object.kinds",
        "object.get",
        "object.template",
        "object.plan",
        "object.apply",
        "connection.defaults",
        "connection.test",
        "connection.create",
        "settings.set",
    ];
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PairParams {
    /// The six digits the desktop shows.
    pub code: String,
    /// The phone's name, shown in Settings.
    pub device: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HelloParams {
    pub protocol: u32,
    pub token: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PairResult {
    pub protocol: u32,
    /// The phone's secret for every later `hello`; the desktop keeps only its hash.
    pub token: String,
    pub device_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HelloResult {
    pub protocol: u32,
    /// `Deadlock <version>`.
    pub server: String,
}

/// The `{}` result of methods with nothing to say.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Empty {}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectsResult {
    pub projects: Vec<Project>,
}

/// A recent project.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Project {
    pub path: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub color: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ProjectParams {
    /// A [`Project::path`] from `projects.list`.
    pub project: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct OpenParams {
    pub project: String,
    /// A [`Connection::id`].
    pub connection: String,
    /// Used for this one connect and never stored. Without it, the keychain's.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub password: Option<String>,
    /// The SSH password or key passphrase, kept for this run of the app like one the
    /// desktop was given.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ssh_secret: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SessionParams {
    pub session: u64,
}

/// `query.split`: where the statements of `text` are, for the phone's run buttons.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SplitParams {
    pub session: u64,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SplitResult {
    /// `[start, end]` byte offsets, in order, as the session's engine splits the text.
    pub statements: Vec<[usize; 2]>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ConnectionsResult {
    pub connections: Vec<Connection>,
}

/// A saved connection as the phone sees it: SSH settings and hidden schemas stay on
/// the desktop.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Connection {
    pub id: String,
    pub name: String,
    pub engine: Engine,
    /// [`crate::connection::ConnectionConfig::address`].
    pub address: String,
    pub environment: Environment,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub color: Option<String>,
    pub read_only: bool,
    /// The desktop has the password, so `session.open` needs none.
    pub keychain: bool,
    pub ssh_tunnel: bool,
}

/// An open database session, owned by the device that opened it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Session {
    pub session: u64,
    pub project: String,
    pub connection: String,
    pub name: String,
    pub engine: Engine,
    pub server_version: String,
    pub read_only: bool,
    pub environment: Environment,
    pub capabilities: Capabilities,
    /// Manual transaction mode: the session holds a transaction until `tx.commit`.
    /// Always false on engines without transactions.
    pub manual: bool,
    /// The schema unqualified names resolve in; `None` when there is none yet.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub schema: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct UseParams {
    pub session: u64,
    pub schema: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SessionsResult {
    pub sessions: Vec<Session>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ChildrenParams {
    pub session: u64,
    /// From the connection down; empty for the root.
    pub path: Vec<String>,
    /// At the root, list the schemas the connection hides too.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub hidden: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChildrenResult {
    pub nodes: Vec<ObjectNode>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SearchParams {
    pub session: u64,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SearchResult {
    pub hits: Vec<Hit>,
    /// More matched than were sent.
    pub capped: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DefinitionParams {
    pub session: u64,
    pub schema: String,
    pub name: String,
    /// As [`Hit::kind`] names it.
    pub kind: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DefinitionResult {
    /// The `CREATE` statement.
    pub sql: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TableParams {
    pub session: u64,
    pub schema: String,
    pub table: String,
    /// The user's `where` text.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub filter: String,
    /// The user's `order by` text.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub order: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct QueryParams {
    pub view: u64,
    pub filter: String,
    pub order: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RowsParams {
    pub view: u64,
    pub from: usize,
    /// At most 500.
    pub count: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ViewParams {
    pub view: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CellParams {
    pub view: u64,
    /// Of the view, not of a slice.
    pub row: usize,
    pub column: usize,
    /// Bytes of the text already received.
    #[serde(default)]
    pub offset: usize,
    /// The text a cell editor starts with (hex for binary) in place of display text.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub edit: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SetParams {
    pub view: u64,
    pub row: RowId,
    pub column: usize,
    /// Typed text as the desktop's cell editor takes it; `null` for NULL.
    pub value: Option<String>,
    /// The column's default; `value` is ignored then.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub default: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DeleteParams {
    pub view: u64,
    pub rows: Vec<RowId>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RowParams {
    pub view: u64,
    pub row: RowId,
}

/// A view's whole pending state after an edit; the phone lays it over its rows.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Pending {
    /// Statements an apply would run.
    pub count: usize,
    /// `Two updates and one insert.`; empty with nothing pending.
    pub summary: String,
    /// Loaded rows by index, then added rows in the order they were added.
    pub rows: Vec<PendingRow>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingRow {
    pub row: RowId,
    /// `M`, `D` or `A`.
    pub mark: char,
    /// The edited cells; every cell of an added row.
    pub cells: Vec<PendingCell>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingCell {
    pub column: usize,
    /// The editable text, `null` for NULL or the default.
    pub value: Option<String>,
    pub default: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ApplyParams {
    pub view: u64,
    /// The phone showed the statements; required on a Production connection.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub confirmed: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PreviewResult {
    /// Updates, then deletes, then inserts, as an apply runs them.
    pub statements: Vec<Change>,
}

/// A table open on the desktop: its rows stay there, the phone asks for slices.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct View {
    pub view: u64,
    pub columns: Vec<Column>,
    /// The columns that identify a row; empty when none do.
    pub key: Vec<usize>,
    /// Why rows cannot be edited, if they cannot.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub read_only: Option<String>,
    /// The server's statistics, for InnoDB an estimate.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub estimated_rows: Option<u64>,
    /// The select that produced the rows.
    pub sql: String,
    /// The first rows.
    pub rows: Rows,
    pub pending: Pending,
    /// The session's transaction after `table.apply`; only its answer has it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tx: Option<Tx>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Column {
    pub name: String,
    /// `COLUMN_TYPE`: `varchar(20)`, `int unsigned`.
    #[serde(rename = "type")]
    pub column_type: String,
    pub nullable: bool,
    pub auto_increment: bool,
    pub generated: bool,
    /// Edited as hex.
    pub binary: bool,
    /// Why the column cannot be edited, if it cannot.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub locked: Option<String>,
}

/// A slice of a view's rows.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Rows {
    pub from: usize,
    /// Display text, `null` for NULL.
    pub rows: Vec<Vec<Option<String>>>,
    /// `[row in this slice, column]` of the cells cut short; `table.cell` has the rest.
    pub cut: Vec<(usize, usize)>,
    /// Rows the desktop holds for the view.
    pub loaded: usize,
    /// No rows follow this slice.
    pub end: bool,
    /// The desktop stopped reading with more to come: at 100 000 rows, or, for a query
    /// result, when another call needed the session first.
    pub capped: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CountResult {
    pub count: u64,
    /// The table has more than `count` rows: counting stopped there.
    pub capped: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CellResult {
    pub text: String,
    /// More text follows: ask again with `offset` past this piece.
    pub more: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RunParams {
    pub session: u64,
    /// The console's or file's whole text.
    pub text: String,
    /// A byte offset: run only the statement there, as the desktop's caret does.
    /// Without it every statement runs in order.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub at: Option<usize>,
    /// The phone showed [`Run::confirm`] and the user agreed.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub confirmed: bool,
    /// Values for the run's bind variables, by the names [`Run::binds`] gave; `null`
    /// binds NULL. Sent (`{}` before any are known) by a phone that can ask for them:
    /// a run with bind variables missing from it answers [`Run::binds`]. Without it the
    /// statements run as plain text, and the database refuses their bind variables.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub binds: Option<BTreeMap<String, Option<String>>>,
}

/// What the desktop's run prompt asks; the phone shows it before sending the run again
/// with `confirmed`.
pub type Confirm = Concerns;

/// The answer to `query.run`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Run {
    /// Nothing ran: the run needs confirming first.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub confirm: Option<Confirm>,
    /// Nothing ran: the run's bind variables (Oracle `NAME`, upper-cased; PostgreSQL
    /// `$1`), in order of first use, need values. Asked after [`Run::confirm`]; the phone
    /// sends the run again with [`RunParams::binds`] (and `confirmed`, when it was asked).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub binds: Option<Vec<String>>,
    /// The statements that ran, up to and including the first that failed.
    pub statements: Vec<Statement>,
    pub tx: Tx,
    /// `query.cancel` stopped the run: the statements after the one it stopped did not
    /// run.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub stopped: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Statement {
    /// The statement as the desktop's prompt shows it: up to 400 characters.
    pub text: String,
    pub elapsed_ms: u64,
    /// The database's error text.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    pub results: Vec<ResultSet>,
    /// What the statement printed: Oracle's `DBMS_OUTPUT` lines.
    pub messages: Vec<String>,
}

/// One result set. A set of rows has a `result` the phone pages with `query.rows`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResultSet {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub result: Option<u64>,
    pub columns: Vec<ResultColumn>,
    /// Rows changed, for a statement that returns no rows.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub affected_rows: Option<u64>,
    /// The first rows.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rows: Option<Rows>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ResultParams {
    pub result: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ResultRowsParams {
    pub result: u64,
    pub from: usize,
    /// At most 500.
    pub count: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ResultCellParams {
    pub result: u64,
    /// Of the result, not of a slice.
    pub row: usize,
    pub column: usize,
    /// Bytes of the text already received.
    #[serde(default)]
    pub offset: usize,
}

/// A session's transaction.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Tx {
    pub manual: bool,
    /// The server reports an open transaction that changed something.
    pub open: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TxModeParams {
    pub session: u64,
    pub manual: bool,
}

/// A path in a project: relative to its root, `/`-separated.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct FileParams {
    pub project: String,
    pub path: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FilesResult {
    /// Depth first, each folder's entries folders first, then by name, as the
    /// desktop's Files panel lists them.
    pub entries: Vec<FileEntry>,
    /// More than 5 000 entries: the rest were left out.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub capped: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FileEntry {
    pub path: String,
    pub dir: bool,
    /// Milliseconds since the Unix epoch.
    pub modified: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TextResult {
    pub text: String,
    /// Milliseconds since the Unix epoch; `None` for a console never written.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub modified: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct WriteParams {
    pub project: String,
    pub path: String,
    pub text: String,
    /// The time the phone read; another time on disk is `stale`. Without it the file
    /// is overwritten.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub modified: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ModifiedResult {
    pub modified: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CreateParams {
    pub project: String,
    pub path: String,
    /// A folder rather than an empty `.sql` file.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub dir: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RenameParams {
    pub project: String,
    pub from: String,
    pub to: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ConsoleParams {
    pub project: String,
    /// A [`Connection::id`].
    pub connection: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ConsoleWriteParams {
    pub project: String,
    pub connection: String,
    pub text: String,
    /// As [`WriteParams::modified`].
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub modified: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HistoryParams {
    pub project: String,
    #[serde(default)]
    pub filter: Filter,
    /// The last [`Entry::id`] of the previous page; without it the newest page.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub before: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryResult {
    /// Newest first, at most 200.
    pub entries: Vec<Entry>,
    /// Older entries follow: ask again with `before` the last one's id.
    pub more: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct FormatParams {
    pub text: String,
    /// The session's engine. The desktop formats every engine alike, so it is not used
    /// yet.
    pub engine: Engine,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FormatResult {
    pub text: String,
}

/// The desktop's safety settings, which the phone follows.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct SettingsResult {
    /// Sessions of non-Production connections start in Manual transaction mode.
    pub tx_manual: bool,
    /// Ask before dangerous statements on non-Production connections.
    pub ask_dangerous: bool,
    pub keep_history: bool,
}

/// The [`SettingsResult`] keys to change; absent ones stay.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SettingsSetParams {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tx_manual: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ask_dangerous: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub keep_history: Option<bool>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DefaultsParams {
    pub engine: Engine,
}

/// `connection.test` and `connection.create`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NewConnectionParams {
    pub project: String,
    /// As `project.toml` holds it, starting from `connection.defaults`; `id` is
    /// assigned by the desktop.
    pub config: ConnectionConfig,
    /// `connection.create` keeps it in the desktop's keychain when `config.keychain`
    /// is on; it is never written to `project.toml` nor sent back.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub password: Option<String>,
    /// The SSH password or key passphrase, kept for this run of the app as with
    /// `session.open`, and in the keychain like `password`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ssh_secret: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TestResult {
    pub elapsed_ms: u64,
    pub server_version: String,
}

/// The saved connection, as `projects.connections` lists it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Created {
    #[serde(flatten)]
    pub connection: Connection,
    /// Saved, but the keychain refused the password: `session.open` will need it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub warning: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CompleteParams {
    pub session: u64,
    pub text: String,
    /// The caret, in UTF-8 bytes of `text`.
    pub offset: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CompleteResult {
    /// The UTF-8 byte range of `text` a chosen item's `insert` replaces.
    pub replace: [usize; 2],
    /// Best first, at most 50.
    pub items: Vec<Item>,
    /// Schemas these suggestions would draw on are still loading: ask again.
    pub loading: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct WordsParams {
    pub engine: Engine,
}

/// The words the editor colours, upper-case.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WordsResult {
    pub keywords: Vec<String>,
    pub functions: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StructureParams {
    pub session: u64,
    pub schema: String,
    pub table: String,
}

/// A table's structure, and each column as the Edit column form starts from it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StructureResult {
    #[serde(flatten)]
    pub structure: TableStructure,
    /// [`NewColumn::from_existing`] of each column, in column order: the phone edits
    /// these and sends them back in `modify_column`, so it never splits a type itself.
    pub forms: Vec<NewColumn>,
}

/// What the Structure forms offer, for the session's engine and flavor.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ListsResult {
    pub column_types: Vec<String>,
    /// Empty on Oracle and PostgreSQL.
    pub engines: Vec<String>,
    /// `[name, charset]`, sorted by name; empty on Oracle and PostgreSQL.
    pub collations: Vec<(String, String)>,
    /// What [`NewIndex::kind`] takes.
    pub index_kinds: Vec<String>,
    /// What [`NewForeignKey::on_delete`] and `on_update` take.
    pub fk_actions: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ActionParams {
    pub session: u64,
    pub schema: String,
    /// Ignored by `create_table`, which names its table itself.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub table: String,
    pub action: StructureAction,
    /// `structure.apply` only: the phone showed the preview and the user agreed.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub confirmed: bool,
}

/// One change of a table, each built by its `structure.rs` builder.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum StructureAction {
    AddColumn {
        column: NewColumn,
    },
    /// `name` is the column's current name; `column` starts from its
    /// [`StructureResult::forms`] entry.
    ModifyColumn {
        name: String,
        column: NewColumn,
    },
    DropColumn {
        name: String,
    },
    AddIndex {
        index: NewIndex,
    },
    DropIndex {
        name: String,
    },
    AddForeignKey {
        key: NewForeignKey,
    },
    DropForeignKey {
        name: String,
    },
    AddCheck {
        /// Empty: the server names it.
        #[serde(default)]
        name: String,
        condition: String,
    },
    DropCheck {
        name: String,
    },
    RenameTable {
        to: String,
    },
    TruncateTable,
    DropTable {
        /// Oracle: also drop the other tables' keys that point here; PostgreSQL: those
        /// keys and the views on the table.
        #[serde(default, skip_serializing_if = "std::ops::Not::not")]
        cascade: bool,
    },
    CreateTable {
        table: NewTable,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StructurePreview {
    /// In the order `structure.apply` runs them.
    pub statements: Vec<String>,
    /// What the desktop says next to the SQL: warnings, never blocking.
    pub hints: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StructureApplied {
    /// The table as it is now, under its new name after a rename; absent after a drop.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub structure: Option<StructureResult>,
    pub tx: Tx,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct KindsResult {
    /// [`ObjectKind::managed`] for the session's flavor, in the tree's order.
    pub kinds: Vec<KindInfo>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct KindInfo {
    pub kind: ObjectKind,
    /// [`ObjectKind::label`]: `materialized view`.
    pub label: String,
    /// [`ObjectKind::group`]: the tree group, `Materialized views`.
    pub group: String,
    /// The context menu's Rename works ([`ObjectKind::can_rename`]); a name changed in
    /// the form works everywhere.
    pub can_rename: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ObjectParams {
    pub session: u64,
    pub object: ObjectRef,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TemplateParams {
    pub session: u64,
    pub schema: String,
    pub kind: ObjectKind,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ChangeParams {
    pub session: u64,
    pub change: ObjectChange,
    /// `object.apply` only: the phone showed the plan and the user agreed.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub confirmed: bool,
}

/// What the object editor does. The server loads every existing object itself, so a
/// plan is always built against the server's definition, never the phone's.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum ObjectChange {
    /// Apply (Create without `old`): `draft` starts from `object.get`'s definition or
    /// from `object.template`.
    Save {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        old: Option<ObjectRef>,
        draft: Box<ObjectDraft>,
    },
    Drop {
        object: ObjectRef,
    },
    /// The context menu's Rename.
    Rename {
        object: ObjectRef,
        to: String,
    },
    /// Oracle `ALTER … COMPILE`.
    Recompile {
        object: ObjectRef,
    },
    /// Revert to last valid: the definition from before this session's last `save` of
    /// the object goes back.
    Revert {
        object: ObjectRef,
    },
}

/// What a change runs, as the desktop's footer and confirmation show it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Plan {
    pub plan: ChangePlan,
    /// [`ChangePlan::preview`]: every statement in order, restore steps commented out.
    pub preview: String,
    /// [`ChangePlan::verb`]: `ALTER`, `CREATE OR REPLACE`, `DROP + CREATE`…
    pub verb: String,
    /// [`ChangePlan::statement_count`]: what runs when nothing fails.
    pub statements: usize,
    /// [`ChangePlan::non_atomic_warning`].
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub warning: Option<String>,
    /// What else the desktop says before applying: the changed fields, the plan's
    /// notices, the drop prompt.
    pub hints: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ObjectApplied {
    /// Each step's status and the final state; a failed step is reported here.
    pub outcome: ApplyOutcome,
    /// The object as it is now; absent when it is gone (dropped, missing, or a create
    /// that failed).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub definition: Option<ObjectDefinition>,
    pub tx: Tx,
}

/// The `params` of a `link` event: a session lost its server connection or got it back.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinkEvent {
    pub session: u64,
    pub state: LinkState,
    /// Why reconnecting failed; only with [`LinkState::Lost`].
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub message: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LinkState {
    Up,
    Reconnecting,
    Lost,
}

/// An answer line. `id` is absent only for a line too broken to have one.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Response {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<u64>,
    #[serde(flatten)]
    pub outcome: Outcome,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Outcome {
    Result(Value),
    Error(RemoteError),
}

/// A line the server sends unasked.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Event {
    pub event: String,
    pub params: Value,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RemoteError {
    pub code: ErrorCode,
    pub message: String,
}

impl RemoteError {
    pub fn new(code: ErrorCode, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ErrorCode {
    /// The line is not a request; the socket closes.
    BadRequest,
    /// Not authenticated, or an unknown token; the socket closes.
    Unauthorized,
    /// No pairing is open, or its code expired or was used.
    PairingClosed,
    /// A wrong pairing code; the phone may try again.
    BadCode,
    /// The phone speaks another protocol version; the socket closes.
    Protocol,
    UnknownMethod,
    BadParams,
    Internal,
    /// No such project in the recent list, no such connection in it, or no such file
    /// or parent folder.
    NotFound,
    /// The desktop has no password for the connection: send `password`.
    PasswordRequired,
    /// The SSH tunnel needs a password or key passphrase: send `ssh_secret`.
    SshSecretRequired,
    /// The driver's error text.
    ConnectFailed,
    /// No such session, or another device's.
    NoSession,
    TooManySessions,
    /// No such view, or another device's.
    NoView,
    TooManyViews,
    /// The filter or order was refused, or the database's error text.
    BadSql,
    /// A newer call of the same kind replaced this one.
    Cancelled,
    /// The engine has no such feature (the table editor on Redis).
    Unsupported,
    /// Text the column cannot hold, a locked column, or edits that make no statement.
    BadValue,
    /// The connection or the table cannot be changed; the message says why.
    ReadOnly,
    /// `table.query` would drop pending edits: `table.discard` or `table.apply` first.
    PendingChanges,
    /// No such query result, or another device's; closed results and the oldest past
    /// 32 per session are gone.
    NoResult,
    /// The session is running statements: wait, or `query.cancel`.
    Busy,
    /// `table.apply` on a Production connection, or any `structure.apply` or
    /// `object.apply`: send it again with `confirmed`.
    ConfirmRequired,
    /// `tx.mode` to Auto with an open transaction: `tx.commit` or `tx.rollback` first.
    TransactionOpen,
    /// The file changed on disk since the phone read it: reload, or write again
    /// without `modified` to overwrite.
    Stale,
    /// A file or folder with that path is already there.
    Exists,
    /// The file is over 4 MiB.
    TooLarge,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn file() -> FileParams {
        FileParams {
            project: String::new(),
            path: String::new(),
        }
    }

    fn action() -> ActionParams {
        ActionParams {
            session: 0,
            schema: String::new(),
            table: String::new(),
            action: StructureAction::TruncateTable,
            confirmed: false,
        }
    }

    fn object() -> ObjectRef {
        ObjectRef::new("", "", ObjectKind::View)
    }

    fn change() -> ChangeParams {
        ChangeParams {
            session: 0,
            change: ObjectChange::Drop { object: object() },
            confirmed: false,
        }
    }

    fn new_connection() -> NewConnectionParams {
        NewConnectionParams {
            project: String::new(),
            config: ConnectionConfig::new(Engine::Mysql),
            password: None,
            ssh_secret: None,
        }
    }

    #[test]
    fn methods_list_every_request() {
        let requests = [
            Request::Pair(PairParams {
                code: String::new(),
                device: String::new(),
            }),
            Request::Hello(HelloParams {
                protocol: PROTOCOL,
                token: String::new(),
            }),
            Request::Ping,
            Request::ProjectsList,
            Request::ProjectsConnections(ProjectParams {
                project: String::new(),
            }),
            Request::SessionOpen(OpenParams {
                project: String::new(),
                connection: String::new(),
                password: None,
                ssh_secret: None,
            }),
            Request::SessionList,
            Request::SessionClose(SessionParams { session: 0 }),
            Request::TreeChildren(ChildrenParams {
                session: 0,
                path: Vec::new(),
                hidden: false,
            }),
            Request::TreeSearch(SearchParams {
                session: 0,
                text: String::new(),
            }),
            Request::TreeDefinition(DefinitionParams {
                session: 0,
                schema: String::new(),
                name: String::new(),
                kind: String::new(),
            }),
            Request::TableOpen(TableParams {
                session: 0,
                schema: String::new(),
                table: String::new(),
                filter: String::new(),
                order: String::new(),
            }),
            Request::TableQuery(QueryParams {
                view: 0,
                filter: String::new(),
                order: String::new(),
            }),
            Request::TableRows(RowsParams {
                view: 0,
                from: 0,
                count: 0,
            }),
            Request::TableCount(ViewParams { view: 0 }),
            Request::TableCell(CellParams {
                view: 0,
                row: 0,
                column: 0,
                offset: 0,
                edit: false,
            }),
            Request::TableClose(ViewParams { view: 0 }),
            Request::TableSet(SetParams {
                view: 0,
                row: RowId::Loaded(0),
                column: 0,
                value: None,
                default: false,
            }),
            Request::TableAdd(ViewParams { view: 0 }),
            Request::TableDelete(DeleteParams {
                view: 0,
                rows: Vec::new(),
            }),
            Request::TableRevert(RowParams {
                view: 0,
                row: RowId::Added(0),
            }),
            Request::TableUndo(ViewParams { view: 0 }),
            Request::TableDiscard(ViewParams { view: 0 }),
            Request::TablePreview(ViewParams { view: 0 }),
            Request::TableApply(ApplyParams {
                view: 0,
                confirmed: false,
            }),
            Request::QueryRun(RunParams {
                session: 0,
                text: String::new(),
                at: None,
                confirmed: false,
                binds: None,
            }),
            Request::QueryRows(ResultRowsParams {
                result: 0,
                from: 0,
                count: 0,
            }),
            Request::QueryCell(ResultCellParams {
                result: 0,
                row: 0,
                column: 0,
                offset: 0,
            }),
            Request::QueryClose(ResultParams { result: 0 }),
            Request::QueryCancel(SessionParams { session: 0 }),
            Request::QuerySplit(SplitParams {
                session: 0,
                text: String::new(),
            }),
            Request::TxMode(TxModeParams {
                session: 0,
                manual: false,
            }),
            Request::TxCommit(SessionParams { session: 0 }),
            Request::TxRollback(SessionParams { session: 0 }),
            Request::TxState(SessionParams { session: 0 }),
            Request::SessionUse(UseParams {
                session: 0,
                schema: String::new(),
            }),
            Request::FilesList(ProjectParams {
                project: String::new(),
            }),
            Request::FilesRead(file()),
            Request::FilesWrite(WriteParams {
                project: String::new(),
                path: String::new(),
                text: String::new(),
                modified: None,
            }),
            Request::FilesCreate(CreateParams {
                project: String::new(),
                path: String::new(),
                dir: false,
            }),
            Request::FilesRename(RenameParams {
                project: String::new(),
                from: String::new(),
                to: String::new(),
            }),
            Request::FilesDelete(file()),
            Request::ConsoleRead(ConsoleParams {
                project: String::new(),
                connection: String::new(),
            }),
            Request::ConsoleWrite(ConsoleWriteParams {
                project: String::new(),
                connection: String::new(),
                text: String::new(),
                modified: None,
            }),
            Request::HistoryPage(HistoryParams {
                project: String::new(),
                filter: Filter::default(),
                before: None,
            }),
            Request::HistoryClear(ProjectParams {
                project: String::new(),
            }),
            Request::Format(FormatParams {
                text: String::new(),
                engine: Engine::Mysql,
            }),
            Request::SettingsGet,
            Request::Complete(CompleteParams {
                session: 0,
                text: String::new(),
                offset: 0,
            }),
            Request::CompleteRefresh(SessionParams { session: 0 }),
            Request::Words(WordsParams {
                engine: Engine::Mysql,
            }),
            Request::StructureGet(StructureParams {
                session: 0,
                schema: String::new(),
                table: String::new(),
            }),
            Request::StructureLists(SessionParams { session: 0 }),
            Request::StructurePreview(action()),
            Request::StructureApply(action()),
            Request::ObjectKinds(SessionParams { session: 0 }),
            Request::ObjectGet(ObjectParams {
                session: 0,
                object: object(),
            }),
            Request::ObjectTemplate(TemplateParams {
                session: 0,
                schema: String::new(),
                kind: ObjectKind::View,
            }),
            Request::ObjectPlan(change()),
            Request::ObjectApply(change()),
            Request::ConnectionDefaults(DefaultsParams {
                engine: Engine::Mysql,
            }),
            Request::ConnectionTest(new_connection()),
            Request::ConnectionCreate(new_connection()),
            Request::SettingsSet(SettingsSetParams {
                tx_manual: None,
                ask_dangerous: None,
                keep_history: None,
            }),
        ];
        // A new variant fails to compile here until it is listed above.
        for r in &requests {
            match r {
                Request::Pair(_)
                | Request::Hello(_)
                | Request::Ping
                | Request::ProjectsList
                | Request::ProjectsConnections(_)
                | Request::SessionOpen(_)
                | Request::SessionList
                | Request::SessionClose(_)
                | Request::TreeChildren(_)
                | Request::TreeSearch(_)
                | Request::TreeDefinition(_)
                | Request::TableOpen(_)
                | Request::TableQuery(_)
                | Request::TableRows(_)
                | Request::TableCount(_)
                | Request::TableCell(_)
                | Request::TableClose(_)
                | Request::TableSet(_)
                | Request::TableAdd(_)
                | Request::TableDelete(_)
                | Request::TableRevert(_)
                | Request::TableUndo(_)
                | Request::TableDiscard(_)
                | Request::TablePreview(_)
                | Request::TableApply(_)
                | Request::QueryRun(_)
                | Request::QueryRows(_)
                | Request::QueryCell(_)
                | Request::QueryClose(_)
                | Request::QueryCancel(_)
                | Request::QuerySplit(_)
                | Request::TxMode(_)
                | Request::TxCommit(_)
                | Request::TxRollback(_)
                | Request::TxState(_)
                | Request::SessionUse(_)
                | Request::FilesList(_)
                | Request::FilesRead(_)
                | Request::FilesWrite(_)
                | Request::FilesCreate(_)
                | Request::FilesRename(_)
                | Request::FilesDelete(_)
                | Request::ConsoleRead(_)
                | Request::ConsoleWrite(_)
                | Request::HistoryPage(_)
                | Request::HistoryClear(_)
                | Request::Format(_)
                | Request::SettingsGet
                | Request::Complete(_)
                | Request::CompleteRefresh(_)
                | Request::Words(_)
                | Request::StructureGet(_)
                | Request::StructureLists(_)
                | Request::StructurePreview(_)
                | Request::StructureApply(_)
                | Request::ObjectKinds(_)
                | Request::ObjectGet(_)
                | Request::ObjectTemplate(_)
                | Request::ObjectPlan(_)
                | Request::ObjectApply(_)
                | Request::ConnectionDefaults(_)
                | Request::ConnectionTest(_)
                | Request::ConnectionCreate(_)
                | Request::SettingsSet(_) => {}
            }
        }
        let names: Vec<_> = requests
            .iter()
            .map(|r| serde_json::to_value(r).unwrap()["method"].clone())
            .collect();
        assert_eq!(names, Request::METHODS);
    }
}
