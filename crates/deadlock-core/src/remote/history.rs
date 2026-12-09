//! The project's query history, Format SQL and the desktop's safety settings.

use std::sync::Arc;

use serde_json::Value;

use super::protocol::{
    Empty, ErrorCode, FormatParams, FormatResult, HistoryParams, HistoryResult, ProjectParams,
    RemoteError, SettingsResult, SettingsSetParams,
};
use super::server::{Notice, Shared, to_value};
use super::sessions::project;
use crate::history::History;
use crate::settings::{Settings, TxDefault};

/// Entries per `history.page`, as the desktop's History panel loads them.
const PAGE: usize = 200;

pub(super) fn internal(e: impl ToString) -> RemoteError {
    RemoteError::new(ErrorCode::Internal, e.to_string())
}

/// `history.page`: newest first, the desktop's filter, paged by entry id.
pub(super) async fn page(
    params: HistoryParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let (recent, file) = (shared.recent.clone(), shared.history.clone());
    let mut entries = tokio::task::spawn_blocking(move || {
        let root = project(&recent, &params.project)?.root().to_owned();
        History::open(&file)
            .and_then(|h| h.page(&root, &params.filter, params.before, PAGE + 1))
            .map_err(internal)
    })
    .await
    .map_err(internal)??;
    // One past the page tells whether another follows.
    let more = entries.len() > PAGE;
    entries.truncate(PAGE);
    to_value(HistoryResult { entries, more })
}

pub(super) async fn clear(
    params: ProjectParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let (recent, file) = (shared.recent.clone(), shared.history.clone());
    tokio::task::spawn_blocking(move || {
        let root = project(&recent, &params.project)?.root().to_owned();
        History::open(&file)
            .and_then(|mut h| h.clear(&root))
            .map_err(internal)
    })
    .await
    .map_err(internal)??;
    to_value(Empty {})
}

/// `format`: the desktop's Format SQL with its indent and keyword case.
pub(super) fn format(params: &FormatParams, shared: &Shared) -> Result<Value, RemoteError> {
    let text = crate::format::sql(&params.text, &shared.settings());
    to_value(FormatResult { text })
}

pub(super) fn settings(shared: &Shared) -> Result<Value, RemoteError> {
    safety(&shared.settings())
}

fn safety(s: &Settings) -> Result<Value, RemoteError> {
    to_value(SettingsResult {
        tx_manual: s.tx_mode == TxDefault::Manual,
        ask_dangerous: s.ask_dangerous,
        keep_history: s.keep_history,
    })
}

/// `settings.set`: changes the given keys in `settings.toml` and tells the desktop app.
/// A file that does not parse is refused rather than replaced by defaults.
pub(super) async fn set_settings(
    params: SettingsSetParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let file = shared.settings_file();
    let s = tokio::task::spawn_blocking(move || {
        let mut s = Settings::load(&file).map_err(internal)?;
        if let Some(manual) = params.tx_manual {
            s.tx_mode = if manual {
                TxDefault::Manual
            } else {
                TxDefault::Auto
            };
        }
        if let Some(ask) = params.ask_dangerous {
            s.ask_dangerous = ask;
        }
        if let Some(keep) = params.keep_history {
            s.keep_history = keep;
        }
        s.save(&file).map_err(internal)?;
        Ok::<_, RemoteError>(s)
    })
    .await
    .map_err(internal)??;
    shared.notify(Notice::SettingsChanged);
    safety(&s)
}
