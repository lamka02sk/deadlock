//! Autocomplete for the phone's editor: [`complete::complete`] over a catalog each
//! session loads as the desktop's sidebar does, and the words the phone colours.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

use serde_json::Value;
use tokio::task::AbortHandle;

use super::protocol::{
    CompleteParams, CompleteResult, Empty, RemoteError, SessionParams, WordsParams, WordsResult,
};
use super::rows::bad_params;
use super::server::{Shared, lock, to_value};
use super::sessions::Open;
use crate::complete::{self, Catalog as Schemas};
use crate::connection::Engine;
use crate::driver::{ObjectNode, ObjectPath};

/// Tells a load from a later one of the same schema, so a stale answer is dropped.
static LOADS: AtomicU64 = AtomicU64::new(0);

/// The connection's schemas as the desktop's sidebar holds them: the list, and in each
/// schema what [`crate::driver::Driver::children`] gave for it (on MySQL its tables
/// with their columns). Dropping it stops its loads.
#[derive(Default)]
pub(super) struct Catalog {
    /// `None` until listed. A `complete` reads it outside the lock, so it is shared.
    schemas: Option<Arc<Vec<ObjectNode>>>,
    /// One task per schema loading now; the list is `None`.
    loading: HashMap<Option<String>, (u64, AbortHandle)>,
    /// Not tried again on every keystroke, as on the desktop; `complete.refresh` does.
    failed: HashSet<Option<String>>,
}

impl Drop for Catalog {
    fn drop(&mut self) {
        for (_, task) in self.loading.values() {
            task.abort();
        }
    }
}

/// `complete`: answers with what is loaded at once, and loads what it lacks.
pub(super) fn complete(
    params: CompleteParams,
    shared: &Arc<Shared>,
    device: &str,
) -> Result<Value, RemoteError> {
    let CompleteParams {
        session,
        text,
        offset,
    } = params;
    // Also false past the end.
    if !text.is_char_boundary(offset) {
        return Err(bad_params(
            "the offset is past the text or inside a character",
        ));
    }
    let case = shared.settings().keyword_case;
    let (engine, current, hidden, schemas) = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(session, device)?;
        // As on the desktop: Redis has no completion.
        if open.info.engine == Engine::Redis {
            return answer(offset..offset, Vec::new(), false);
        }
        if open.catalog.schemas.is_none() {
            load(open, None, shared, session, device);
        }
        (
            open.info.engine,
            open.info.schema.clone(),
            open.hidden.clone(),
            open.catalog.schemas.clone(),
        )
    };
    let catalog = Schemas {
        schemas: schemas.as_deref().map_or(&[], Vec::as_slice),
        hidden: &hidden,
        current: current.as_deref(),
    };
    let found = complete::complete(&text, offset, engine, &catalog, case);
    let mut sessions = lock(&shared.sessions);
    let open = sessions.owned(session, device)?;
    for schema in found.iter().flat_map(|f| &f.missing) {
        load(open, Some(schema.clone()), shared, session, device);
    }
    let loading = !open.catalog.loading.is_empty();
    drop(sessions);
    match found {
        Some(f) => answer(f.replace, f.items, loading),
        None => answer(offset..offset, Vec::new(), loading),
    }
}

fn answer(
    replace: std::ops::Range<usize>,
    items: Vec<complete::Item>,
    loading: bool,
) -> Result<Value, RemoteError> {
    to_value(CompleteResult {
        replace: [replace.start, replace.end],
        items,
        loading,
    })
}

/// Starts loading `schema` (`None`: the list) unless it is loaded, loading, failed or
/// not in the list, as the desktop's editor does.
fn load(open: &mut Open, schema: Option<String>, shared: &Arc<Shared>, session: u64, device: &str) {
    let catalog = &open.catalog;
    if catalog.loading.contains_key(&schema) || catalog.failed.contains(&schema) {
        return;
    }
    if let Some(name) = &schema {
        let listed = catalog.schemas.iter().flat_map(|l| l.iter());
        if !listed
            .filter(|s| &s.name == name)
            .any(|s| s.children.is_none())
        {
            return;
        }
    }
    let id = LOADS.fetch_add(1, Ordering::Relaxed);
    let driver = open.free_driver();
    let (shared, device, key) = (Arc::clone(shared), device.to_owned(), schema.clone());
    // Aborted when the catalog drops, which drops the driver it holds.
    let task = tokio::spawn(async move {
        let path = ObjectPath(key.iter().cloned().collect());
        let nodes = driver.children(&path).await;
        drop(driver);
        let mut sessions = lock(&shared.sessions);
        let Ok(open) = sessions.owned(session, &device) else {
            return;
        };
        let catalog = &mut open.catalog;
        if catalog.loading.get(&key).map(|l| l.0) != Some(id) {
            return;
        }
        catalog.loading.remove(&key);
        match (nodes, &key) {
            (Ok(nodes), None) => catalog.schemas = Some(Arc::new(nodes)),
            (Ok(nodes), Some(name)) => {
                let list = catalog.schemas.as_mut().map(Arc::make_mut);
                if let Some(s) = list.into_iter().flatten().find(|s| &s.name == name) {
                    s.children = Some(nodes);
                }
            }
            (Err(_), _) => {
                catalog.failed.insert(key);
            }
        }
    })
    .abort_handle();
    open.catalog.loading.insert(schema, (id, task));
}

/// `complete.refresh`: forgets the session's catalog, after DDL say.
pub(super) fn refresh(
    params: &SessionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    lock(&shared.sessions)
        .owned(params.session, device)?
        .catalog = Catalog::default();
    to_value(Empty {})
}

/// `words`.
pub(super) fn words(params: WordsParams) -> Result<Value, RemoteError> {
    let owned = |list: &[&str]| list.iter().map(|&w| w.to_owned()).collect();
    to_value(WordsResult {
        keywords: owned(complete::keywords(params.engine)),
        functions: owned(complete::functions(params.engine)),
    })
}
