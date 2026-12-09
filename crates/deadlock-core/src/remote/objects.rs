//! The phone's object editors: views, routines, triggers, events, sequences, synonyms,
//! packages, materialized views and types. Every plan comes from `objects.rs`, built
//! again on apply from the same change against the server's own definition, so the
//! phone never sends SQL; `Driver::apply_object` runs it as the desktop's editor does.

use std::path::PathBuf;
use std::sync::Arc;

use serde_json::Value;

use super::completion::Catalog;
use super::protocol::{
    ChangeParams, ErrorCode, KindInfo, KindsResult, ObjectApplied, ObjectChange, ObjectParams,
    Plan, RemoteError, Session, SessionParams, TemplateParams,
};
use super::queries::Running;
use super::server::{Shared, driver_error, lock, to_value};
use super::tx;
use crate::driver::{Driver, DriverError};
use crate::objects::{
    self, Backup, ChangePlan, FinalState, Flavor, ObjectDefinition, ObjectKind, ObjectRef,
    StepStatus,
};

struct Held {
    driver: Arc<dyn Driver>,
    info: Session,
    root: PathBuf,
    flavor: Flavor,
}

/// The session's driver, when it is the device's, has an object editor and is not
/// running statements. `run`: mark it running until the caller's guard drops.
fn held(shared: &Shared, session: u64, device: &str, run: bool) -> Result<Held, RemoteError> {
    let mut sessions = lock(&shared.sessions);
    let open = sessions.owned(session, device)?;
    let flavor = open.driver.object_flavor().ok_or_else(|| {
        RemoteError::new(ErrorCode::Unsupported, "no object editor on this engine")
    })?;
    open.idle()?;
    if run {
        open.run = Some(Arc::default());
    }
    Ok(Held {
        driver: open.free_driver(),
        info: open.info.clone(),
        root: open.root.clone(),
        flavor,
    })
}

fn bad_value(message: impl Into<String>) -> RemoteError {
    RemoteError::new(ErrorCode::BadValue, message)
}

async fn load(driver: &dyn Driver, object: &ObjectRef) -> Result<ObjectDefinition, RemoteError> {
    driver.object(object).await.map_err(driver_error)
}

/// `object.kinds`.
pub(super) fn kinds(
    params: &SessionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let flavor = held(shared, params.session, device, false)?.flavor;
    let kinds = ObjectKind::managed(flavor)
        .iter()
        .map(|&kind| KindInfo {
            kind,
            label: kind.label().to_owned(),
            group: kind.group().to_owned(),
            can_rename: kind.can_rename(flavor).is_ok(),
        })
        .collect();
    to_value(KindsResult { kinds })
}

/// `object.get`.
pub(super) async fn get(
    params: &ObjectParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let held = held(shared, params.session, device, false)?;
    to_value(load(&*held.driver, &params.object).await?)
}

/// `object.template`: the draft a "New …" form starts from.
pub(super) fn template(
    params: &TemplateParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let flavor = held(shared, params.session, device, false)?.flavor;
    if !ObjectKind::managed(flavor).contains(&params.kind) {
        return Err(RemoteError::new(
            ErrorCode::Unsupported,
            format!("{} has no {}s", flavor.label(), params.kind.label()),
        ));
    }
    to_value(objects::template(flavor, params.kind, &params.schema))
}

/// The change's plan, and the definition it was built against (none for a create).
async fn build(
    held: &Held,
    params: &ChangeParams,
    shared: &Shared,
    device: &str,
) -> Result<(ChangePlan, Option<ObjectDefinition>), RemoteError> {
    use ObjectChange as C;
    let (flavor, driver) = (held.flavor, &*held.driver);
    let (plan, current) = match &params.change {
        C::Save { old: None, draft } => (objects::plan(flavor, None, draft), None),
        C::Save {
            old: Some(old),
            draft,
        } => {
            let current = load(driver, old).await?;
            (objects::plan(flavor, Some(&current), draft), Some(current))
        }
        C::Drop { object } => {
            let current = load(driver, object).await?;
            (Ok(objects::drop_plan(flavor, object)), Some(current))
        }
        C::Rename { object, to } => {
            let current = load(driver, object).await?;
            (objects::rename_plan(&current, to), Some(current))
        }
        C::Recompile { object } => {
            let current = load(driver, object).await?;
            (objects::recompile_plan(flavor, object), Some(current))
        }
        C::Revert { object } => {
            let current = load(driver, object).await?;
            let previous = lock(&shared.sessions)
                .owned(params.session, device)?
                .held
                .get(object)
                .cloned()
                .ok_or_else(|| bad_value("Nothing to revert to: apply a change first."))?;
            (objects::revert_plan(&current, &previous), Some(current))
        }
    };
    let plan = plan.map_err(bad_value)?;
    if plan.is_empty() {
        // The desktop's footer.
        return Err(bad_value("No changes"));
    }
    Ok((plan, current))
}

/// What the desktop shows next to the statements: the footer's changed fields and
/// restore count, the plan's notices, the drop prompt.
fn hints(change: &ObjectChange, plan: &ChangePlan) -> Vec<String> {
    let mut hints = Vec::new();
    match plan.changes.as_slice() {
        [] => {}
        [one] => hints.push(format!("1 change: {one}")),
        many => hints.push(format!("{} changes: {}", many.len(), many.join(", "))),
    }
    let restore = plan.restore_count();
    if restore > 0 {
        hints.push(format!("{restore} more only to restore"));
    }
    hints.extend(plan.notices.iter().cloned());
    if let ObjectChange::Drop { object } = change {
        hints.push(format!(
            "The {} is gone at once. Copy its CREATE statement first to run it again.",
            object.kind.label()
        ));
    }
    hints
}

/// `object.plan`.
pub(super) async fn plan(
    params: &ChangeParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let held = held(shared, params.session, device, false)?;
    let (plan, _) = build(&held, params, shared, device).await?;
    to_value(Plan {
        preview: plan.preview(),
        verb: plan.verb().to_owned(),
        statements: plan.statement_count(),
        warning: plan.non_atomic_warning(),
        hints: hints(&params.change, &plan),
        plan,
    })
}

/// `object.apply`: confirmed always, as DDL commits on its own. A failed step is not an
/// error: the outcome says which step failed and where the object ended up.
pub(super) async fn apply(
    params: &ChangeParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    if !params.confirmed {
        return Err(RemoteError::new(
            ErrorCode::ConfirmRequired,
            "Changes the object: confirm the statements first.",
        ));
    }
    // Marked running, so no commit or other call slips in between the statements.
    let held = held(shared, params.session, device, true)?;
    let _running = Running {
        shared,
        session: params.session,
    };
    if held.info.read_only {
        return Err(RemoteError::new(
            ErrorCode::ReadOnly,
            "Read-only connection: the object cannot be changed.",
        ));
    }
    let (plan, current) = build(&held, params, shared, device).await?;
    if let Some(reason) = current.as_ref().and_then(|d| d.read_only.clone()) {
        return Err(RemoteError::new(ErrorCode::ReadOnly, reason));
    }
    let driver = &*held.driver;
    // The desktop's backup: the original's statements, written when the object ends
    // up missing.
    let backup = Backup {
        root: held.root.clone(),
        connection: held.info.connection.clone(),
    };
    let mut outcome = driver
        .apply_object(&plan, Some(&backup))
        .await
        .map_err(driver_error)?;
    {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        if matches!(params.change, ObjectChange::Save { .. }) {
            // As the desktop holds it: what this save started from, none for a create.
            match current {
                Some(c) => open.held.insert(plan.object.clone(), c),
                None => open.held.remove(&plan.object),
            };
        }
        if outcome.steps.iter().any(|s| s.status != StepStatus::NotRun) {
            open.catalog = Catalog::default();
        }
    }
    let after = match (&outcome.state, &params.change) {
        (FinalState::Missing { .. }, _) | (FinalState::Changed, ObjectChange::Drop { .. }) => None,
        // Nothing changed or the original is back: it has its old name.
        (FinalState::Unchanged | FinalState::Restored, _) => {
            Some(plan.previous.as_ref().unwrap_or(&plan.object))
        }
        _ => Some(&plan.object),
    };
    let definition = match after {
        Some(object) => match driver.object(object).await {
            Ok(d) => Some(d),
            // A create that failed.
            Err(DriverError::NotFound(_)) => None,
            Err(e) => {
                outcome
                    .notices
                    .push(format!("Applied, but reloading the definition failed: {e}"));
                None
            }
        },
        None => None,
    };
    to_value(ObjectApplied {
        outcome,
        definition,
        tx: tx::now(driver, held.info.manual).await?,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_drop_plan_hints_the_desktops_prompt() {
        let view = ObjectRef::new("shop", "totals", ObjectKind::View);
        let change = ObjectChange::Drop {
            object: view.clone(),
        };
        let plan = objects::drop_plan(Flavor::Mysql, &view);
        assert_eq!(
            hints(&change, &plan),
            ["The view is gone at once. Copy its CREATE statement first to run it again."]
        );
    }

    #[test]
    fn a_save_plan_hints_the_changed_fields_and_notices() {
        let view = ObjectRef::new("shop", "totals", ObjectKind::View);
        let mut plan = objects::drop_plan(Flavor::Mysql, &view);
        plan.changes = vec!["Comment".into(), "Body".into()];
        plan.notices = vec!["Grants cannot be read.".into()];
        let change = ObjectChange::Save {
            old: Some(view.clone()),
            draft: Box::new(objects::template(Flavor::Mysql, ObjectKind::View, "shop")),
        };
        assert_eq!(
            hints(&change, &plan),
            ["2 changes: Comment, Body", "Grants cannot be read."]
        );
    }
}
