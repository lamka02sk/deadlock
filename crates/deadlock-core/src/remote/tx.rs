//! A session's transaction: Auto or Manual mode, commit and roll back, as the
//! desktop's toolbar switches them.

use std::sync::Arc;

use serde_json::Value;

use super::protocol::{ErrorCode, RemoteError, SessionParams, Tx, TxModeParams};
use super::server::{Shared, driver_error, lock, to_value};
use crate::driver::Driver;

/// The session's driver and mode, for a session that has transactions and is not
/// running statements: a commit must not slip in between a run's statements.
fn held(
    shared: &Shared,
    session: u64,
    device: &str,
) -> Result<(Arc<dyn Driver>, bool), RemoteError> {
    let mut sessions = lock(&shared.sessions);
    let open = sessions.owned(session, device)?;
    if !open.info.capabilities.transactions {
        return Err(RemoteError::new(
            ErrorCode::Unsupported,
            "no transactions on this engine",
        ));
    }
    open.idle()?;
    Ok((open.free_driver(), open.info.manual))
}

pub(super) async fn now(driver: &dyn Driver, manual: bool) -> Result<Tx, RemoteError> {
    let open = driver.transaction_open().await.map_err(driver_error)?;
    Ok(Tx { manual, open })
}

/// `tx.mode`. Going to Auto would commit an open transaction on MySQL, so it is refused
/// until the phone commits or rolls back, as the desktop asks first.
pub(super) async fn mode(
    params: &TxModeParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let (driver, manual) = held(shared, params.session, device)?;
    if manual && !params.manual && driver.transaction_open().await.map_err(driver_error)? {
        return Err(RemoteError::new(
            ErrorCode::TransactionOpen,
            "Commit or roll back before switching to Auto: the session has uncommitted changes.",
        ));
    }
    driver
        .set_auto_commit(!params.manual)
        .await
        .map_err(driver_error)?;
    lock(&shared.sessions)
        .owned(params.session, device)?
        .info
        .manual = params.manual;
    to_value(now(&*driver, params.manual).await?)
}

/// `tx.commit` (`commit`) and `tx.rollback`.
pub(super) async fn end(
    params: &SessionParams,
    commit: bool,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let (driver, manual) = held(shared, params.session, device)?;
    driver.end_transaction(commit).await.map_err(driver_error)?;
    to_value(now(&*driver, manual).await?)
}

/// `tx.state`.
pub(super) async fn state(
    params: &SessionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let (driver, manual) = held(shared, params.session, device)?;
    to_value(now(&*driver, manual).await?)
}
