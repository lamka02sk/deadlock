//! The object tree of a session: its children, search and `CREATE` statements, read
//! from the server on each call.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use serde_json::Value;

use super::protocol::{
    ChildrenParams, ChildrenResult, DefinitionParams, DefinitionResult, ErrorCode, RemoteError,
    SearchParams, SearchResult,
};
use super::server::{Shared, driver_error, lock, to_value};
use crate::driver::ObjectPath;
use crate::search;

/// Hits sent at most; the rest are counted out by `capped`.
const MAX_HITS: usize = 200;

/// `tree.children`.
pub(super) async fn children(
    params: ChildrenParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let (driver, hidden) = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        (open.free_driver(), open.hidden.clone())
    };
    let path = ObjectPath(params.path);
    let mut nodes = driver.children(&path).await.map_err(driver_error)?;
    if path.0.is_empty() && !params.hidden {
        nodes.retain(|n| !hidden.contains(&n.name));
    }
    to_value(ChildrenResult { nodes })
}

/// `tree.search`: stops the session's search before, which then answers `cancelled`.
pub(super) async fn search(
    params: &SearchParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let stop = Arc::new(AtomicBool::new(false));
    let (driver, hidden) = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        std::mem::replace(&mut open.search, Arc::clone(&stop)).store(true, Ordering::Relaxed);
        (open.free_driver(), open.hidden.clone())
    };
    let text = params.text.trim();
    if text.is_empty() {
        return to_value(SearchResult {
            hits: Vec::new(),
            capped: false,
        });
    }
    let found = driver.search_everywhere(text, &hidden, &stop).await;
    if stop.load(Ordering::Relaxed) {
        return Err(RemoteError::new(
            ErrorCode::Cancelled,
            "a newer search replaced this one",
        ));
    }
    let mut hits = found.map_err(driver_error)?;
    search::retain_visible(&mut hits, &hidden);
    search::sort_by(&mut hits, text, |h| h);
    let capped = hits.len() > MAX_HITS;
    hits.truncate(MAX_HITS);
    to_value(SearchResult { hits, capped })
}

/// `tree.definition`.
pub(super) async fn definition(
    params: &DefinitionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let driver = lock(&shared.sessions)
        .owned(params.session, device)?
        .free_driver();
    let sql = driver
        .definition(&params.schema, &params.name, &params.kind)
        .await
        .map_err(driver_error)?;
    to_value(DefinitionResult { sql })
}
