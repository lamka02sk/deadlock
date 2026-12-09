//! The server the Deadlock phone app talks to over the user's VPN: newline-delimited
//! JSON over TCP, authenticated by a token the phone gets from a pairing code.

mod completion;
mod connections;
mod edits;
mod files;
mod history;
mod objects;
mod pairing;
mod protocol;
mod queries;
mod rows;
mod server;
mod sessions;
mod structure;
mod tree;
mod tx;
mod views;

pub use pairing::{Device, Devices, Pairing, clean_name};
pub use protocol::{
    ActionParams, ApplyParams, Call, CellParams, CellResult, ChildrenParams, ChildrenResult,
    Column, CompleteParams, CompleteResult, Confirm, Connection, ConnectionsResult, ConsoleParams,
    ConsoleWriteParams, CountResult, CreateParams, DefinitionParams, DefinitionResult,
    DeleteParams, Empty, ErrorCode, Event, FileEntry, FileParams, FilesResult, FormatParams,
    FormatResult, HelloParams, HelloResult, HistoryParams, HistoryResult, LinkEvent, LinkState,
    ListsResult, MAX_LINE, ModifiedResult, OpenParams, Outcome, PROTOCOL, PairParams, PairResult,
    Pending, PendingCell, PendingRow, PreviewResult, Project, ProjectParams, ProjectsResult,
    QueryParams, RemoteError, RenameParams, Request, Response, ResultCellParams, ResultParams,
    ResultRowsParams, ResultSet, RowParams, Rows, RowsParams, Run, RunParams, SearchParams,
    SearchResult, Session, SessionParams, SessionsResult, SetParams, SettingsResult, SplitParams,
    SplitResult, Statement, StructureAction, StructureApplied, StructureParams, StructurePreview,
    StructureResult, TableParams, TextResult, Tx, TxModeParams, UseParams, View, ViewParams,
    WordsParams, WordsResult, WriteParams,
};
pub use protocol::{
    ChangeParams, KindInfo, KindsResult, ObjectApplied, ObjectChange, ObjectParams, Plan,
    TemplateParams,
};
pub use protocol::{Created, DefaultsParams, NewConnectionParams, SettingsSetParams, TestResult};
pub use server::{Config, Notice, Server};
