//! The phone's Structure tab, its forms, New table and the table actions. Every
//! statement comes from `structure.rs`: built again on apply from the same action, so
//! the phone never sends SQL, and run in order as the desktop's `run_ddl` runs it.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Instant;

use serde_json::Value;

use super::completion::Catalog;
use super::protocol::{
    ActionParams, ErrorCode, ListsResult, RemoteError, Session, SessionParams, StructureAction,
    StructureApplied, StructureParams, StructurePreview, StructureResult,
};
use super::queries::{Running, record};
use super::server::{Shared, driver_error, lock, to_value};
use super::tx;
use crate::connection::Engine;
use crate::driver::{Driver, Value as Cell};
use crate::edit::{self, TableRef};
use crate::history::Outcome;
use crate::structure::{
    self, FK_ACTIONS, Generated, IndexKind, NewColumn, ORACLE_FK_ACTIONS, StructureColumn,
    TableStructure,
};

/// The Edit column form's warning when a type or length changes on a table that may
/// have rows, as the desktop's.
const MAY_TRUNCATE: &str = "Existing values may be truncated or rejected.";

struct Held {
    driver: Arc<dyn Driver>,
    info: Session,
    root: PathBuf,
}

/// The session's driver, when it is the device's, has a Structure view and is not
/// running statements. `run`: mark it running until the caller's guard drops.
fn held(shared: &Shared, session: u64, device: &str, run: bool) -> Result<Held, RemoteError> {
    let mut sessions = lock(&shared.sessions);
    let open = sessions.owned(session, device)?;
    if !open.info.capabilities.structure {
        return Err(RemoteError::new(
            ErrorCode::Unsupported,
            "no table structure on this engine",
        ));
    }
    open.idle()?;
    if run {
        open.run = Some(Arc::default());
    }
    Ok(Held {
        driver: open.free_driver(),
        info: open.info.clone(),
        root: open.root.clone(),
    })
}

fn bad_value(message: impl Into<String>) -> RemoteError {
    RemoteError::new(ErrorCode::BadValue, message)
}

fn not_found(message: String) -> RemoteError {
    RemoteError::new(ErrorCode::NotFound, message)
}

/// As the desktop's Structure view tells the flavors apart.
fn mariadb(info: &Session) -> bool {
    info.server_version.starts_with("MariaDB")
}

fn described(structure: TableStructure) -> StructureResult {
    let forms = structure
        .columns
        .iter()
        .map(|c| NewColumn::from_existing(c, &structure))
        .collect();
    StructureResult { structure, forms }
}

async fn load(driver: &dyn Driver, table: &TableRef) -> Result<TableStructure, RemoteError> {
    driver.structure(table).await.map_err(driver_error)
}

/// `structure.get`.
pub(super) async fn get(
    params: &StructureParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let held = held(shared, params.session, device, false)?;
    let table = TableRef {
        database: params.schema.clone(),
        table: params.table.clone(),
    };
    to_value(described(load(&*held.driver, &table).await?))
}

/// `structure.lists`.
pub(super) async fn lists(
    params: &SessionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let held = held(shared, params.session, device, false)?;
    let oracle = held.info.engine == Engine::Oracle;
    let mariadb = mariadb(&held.info);
    let owned = |list: &[&str]| list.iter().map(|&s| s.to_owned()).collect();
    let (types, engines, kinds, actions): (Vec<&str>, _, &[IndexKind], &[&str]) = if oracle {
        (
            structure::ORACLE_TYPES.to_vec(),
            Vec::new(),
            &IndexKind::ORACLE,
            &ORACLE_FK_ACTIONS,
        )
    } else if held.info.engine == Engine::Postgres {
        (
            structure::POSTGRES_TYPES.to_vec(),
            Vec::new(),
            &IndexKind::POSTGRES,
            &structure::POSTGRES_FK_ACTIONS,
        )
    } else {
        (
            structure::column_types(mariadb),
            structure::table_engines(mariadb),
            &IndexKind::ALL,
            &FK_ACTIONS,
        )
    };
    to_value(ListsResult {
        column_types: owned(&types),
        engines: owned(&engines),
        collations: held.driver.collations().await.map_err(driver_error)?,
        index_kinds: kinds.iter().map(|k| k.label().to_owned()).collect(),
        fk_actions: owned(actions),
    })
}

/// A Column form as the desktop's `column_of` reads it: `on_update` only where it
/// shows (MySQL and MariaDB: `no_on_update` is Oracle or PostgreSQL), and what has no
/// field (generated or not, `stored`, invisible, srid, the column check) as the edited
/// column has it.
fn form(c: &NewColumn, before: Option<&NewColumn>, no_on_update: bool) -> NewColumn {
    let before = before.cloned().unwrap_or_default();
    NewColumn {
        on_update: c.on_update && !no_on_update && structure::is_on_update_type(&c.data_type),
        generated: before.generated.as_ref().map(|g| Generated {
            expression: c
                .generated
                .as_ref()
                .map_or_else(|| g.expression.clone(), |n| n.expression.clone()),
            stored: g.stored,
        }),
        invisible: before.invisible,
        srid: before.srid,
        check: before.check,
        ..c.clone()
    }
}

/// Whether the New table grid offers Auto increment (Identity on Oracle): integers.
fn takes_auto_increment(data_type: &str) -> bool {
    matches!(
        data_type.split_whitespace().next(),
        Some("tinyint" | "smallint" | "mediumint" | "int" | "integer" | "bigint" | "number")
    )
}

fn column_named<'a>(s: &'a TableStructure, name: &str) -> Result<&'a StructureColumn, RemoteError> {
    s.columns
        .iter()
        .find(|c| c.name == name)
        .ok_or_else(|| not_found(format!("no column {name}")))
}

/// The flags of a New table draft, as the desktop's: the flavor, and how the session's
/// `sql_mode` reads literals.
async fn draft(driver: &dyn Driver, info: &Session) -> Result<TableStructure, RemoteError> {
    let oracle = info.engine == Engine::Oracle;
    let postgres = info.engine == Engine::Postgres;
    let backslash_escapes = if oracle || postgres {
        false
    } else {
        let rows = driver
            .execute("SELECT @@SESSION.sql_mode")
            .await
            .map_err(driver_error)?
            .collect()
            .await
            .map_err(driver_error)?;
        match rows.first().and_then(|r| r.first()) {
            Some(Cell::Text(mode)) => edit::backslash_escapes(mode),
            Some(Cell::Bytes(mode)) => edit::backslash_escapes(&String::from_utf8_lossy(mode)),
            v => {
                return Err(RemoteError::new(
                    ErrorCode::Internal,
                    format!("sql_mode came back as {v:?}"),
                ));
            }
        }
    };
    Ok(TableStructure {
        oracle,
        postgres,
        mariadb: mariadb(info),
        backslash_escapes,
        ..TableStructure::default()
    })
}

/// The action's statements, and the structure they were built from (the draft's flags
/// for `create_table`).
async fn build(
    driver: &dyn Driver,
    info: &Session,
    params: &ActionParams,
) -> Result<(Vec<String>, TableStructure), RemoteError> {
    use StructureAction as A;
    let t = TableRef {
        database: params.schema.clone(),
        table: params.table.clone(),
    };
    if let A::CreateTable { table } = &params.action {
        let flags = draft(driver, info).await?;
        let mut table = table.clone();
        for c in &mut table.columns {
            *c = form(c, None, flags.oracle || flags.postgres);
            // The checkbox shows on integer rows only.
            c.auto_increment &= takes_auto_increment(&c.data_type);
        }
        let sql = structure::create_table_sql(&params.schema, &table, &flags).map_err(bad_value)?;
        return Ok((sql, flags));
    }
    let s = load(driver, &t).await?;
    if s.view {
        return Err(RemoteError::new(
            ErrorCode::Unsupported,
            "a view's structure is changed through its definition",
        ));
    }
    let one = |sql: Result<String, String>| sql.map(|x| vec![x]).map_err(bad_value);
    let sql = match &params.action {
        A::AddColumn { column } => {
            structure::add_column_sql(&t, &form(column, None, s.oracle || s.postgres), &s)
                .map_err(bad_value)?
        }
        A::ModifyColumn { name, column } => {
            let old = column_named(&s, name)?;
            let before = NewColumn::from_existing(old, &s);
            let new = form(column, Some(&before), s.oracle || s.postgres);
            if new == before {
                return Err(bad_value("change something first"));
            }
            structure::modify_column_sql(&t, old, &new, &s).map_err(bad_value)?
        }
        A::DropColumn { name } => vec![structure::drop_column_sql(&t, name, &s)],
        A::AddIndex { index } => one(structure::add_index_sql(&t, index, &s))?,
        A::DropIndex { name } => {
            let index = s
                .indexes
                .iter()
                .find(|i| &i.name == name)
                .ok_or_else(|| not_found(format!("no index {name}")))?;
            vec![structure::drop_index_sql(&t, index, &s)]
        }
        A::AddForeignKey { key } => one(structure::add_foreign_key_sql(&t, key, &s))?,
        A::DropForeignKey { name } => vec![structure::drop_foreign_key_sql(&t, name, &s)],
        A::AddCheck { name, condition } => one(structure::add_check_sql(&t, name, condition, &s))?,
        A::DropCheck { name } => vec![s.drop_constraint_sql(&t, name)],
        A::RenameTable { to } => one(structure::rename_table_sql(&t, to, &s))?,
        A::TruncateTable => vec![structure::truncate_table_sql(&t, &s)],
        A::DropTable { cascade } => vec![structure::drop_table_sql(&t, *cascade, &s)],
        A::CreateTable { .. } => unreachable!("built above"),
    };
    Ok((sql, s))
}

/// What the desktop shows next to the action's SQL: the Edit column and Add foreign
/// key forms' hints, the drop prompts, and the table actions' dialogs.
async fn hints(
    driver: &dyn Driver,
    params: &ActionParams,
    s: &TableStructure,
    open_tx: bool,
) -> Vec<String> {
    use StructureAction as A;
    let t = TableRef {
        database: params.schema.clone(),
        table: params.table.clone(),
    };
    let name = &t.table;
    let engine = match (s.oracle, s.mariadb, s.postgres) {
        (true, ..) => "Oracle",
        (_, true, _) => "MariaDB",
        (.., true) => "PostgreSQL",
        _ => "MySQL",
    };
    let mut hints = Vec::new();
    match &params.action {
        A::ModifyColumn { name, column } => {
            if let Ok(old) = column_named(s, name) {
                let before = NewColumn::from_existing(old, s);
                let new = form(column, Some(&before), s.oracle || s.postgres);
                let retyped = (new.data_type.trim(), new.length.trim())
                    != (before.data_type.trim(), before.length.trim());
                if retyped && s.facts.rows != Some(0) {
                    hints.push(MAY_TRUNCATE.to_owned());
                }
                hints.extend(structure::modify_column_hints(old, &new, s));
            }
        }
        A::AddForeignKey { key } => {
            let to = if key.ref_table == t {
                Some(s.clone())
            } else {
                // Without the referenced table there is nothing to compare: no hints.
                driver.structure(&key.ref_table).await.ok()
            };
            if let Some(to) = to {
                hints.extend(structure::foreign_key_hints(key, s, &to));
            }
            hints.extend(structure::foreign_key_index_note(key, s));
        }
        A::DropColumn { name } => {
            hints.push(format!("Drops column {name} and every value in it."));
        }
        A::DropIndex { name } => hints.push(format!("Drops index {name}.")),
        A::DropForeignKey { name } => hints.push(format!("Drops foreign key {name}.")),
        A::DropCheck { name } => hints.push(format!("Drops check constraint {name}.")),
        A::RenameTable { .. } => {
            let server = if s.oracle {
                format!(
                    "Oracle marks views, packages and triggers that use {name} invalid: \
                     recompile them after."
                )
            } else {
                format!(
                    "Views and routines that name {name} stop working: {engine} does not \
                     rewrite them."
                )
            };
            hints.push(format!("{server} Open editors still use the old name."));
        }
        A::TruncateTable => {
            // "about 2, and resets": the count is its own clause before "and".
            let comma = if s.oracle { "" } else { "," };
            let rows = s
                .facts
                .rows
                .map_or(String::new(), |r| format!(", about {r}{comma}"));
            let reset = if s.oracle || s.postgres {
                ""
            } else {
                " and resets auto_increment"
            };
            hints.push(if s.postgres {
                format!("Deletes all rows{rows}. Identity and serial counters stay where they are.")
            } else {
                format!(
                    "Deletes all rows{rows}{reset}. It commits at once and cannot be rolled back."
                )
            });
            let refuses = if s.oracle {
                "Oracle refuses it until they are disabled.".to_owned()
            } else {
                format!("{engine} refuses it while they exist.")
            };
            hints.extend(pointing(s, &t, Some(refuses)));
        }
        A::DropTable { .. } => {
            hints.push(match (s.oracle, s.facts.rows) {
                _ if s.postgres => "Deletes the table, its indexes and every row. With cascade, \
                    the views on it and the other tables' keys that point here go too."
                    .into(),
                (true, _) => format!(
                    "It goes to the recycle bin: flashback table {}.{name} to before drop \
                     brings it back.",
                    t.database
                ),
                (false, Some(r)) => {
                    format!(
                        "Deletes the table, its indexes and about {r} rows. It cannot be undone."
                    )
                }
                (false, None) => {
                    "Deletes the table, its indexes and every row. It cannot be undone.".into()
                }
            });
            let refuses = (!s.oracle).then(|| {
                if s.postgres {
                    "PostgreSQL refuses the drop while they exist, unless cascade.".to_owned()
                } else {
                    format!("{engine} refuses the drop while they exist.")
                }
            });
            hints.extend(pointing(s, &t, refuses));
        }
        A::AddColumn { .. } | A::AddIndex { .. } | A::AddCheck { .. } | A::CreateTable { .. } => {}
    }
    // PostgreSQL's DDL runs inside the open transaction.
    if open_tx && !s.postgres {
        hints.push(
            "It commits the open transaction first: its changes become permanent and can no \
             longer be rolled back."
                .into(),
        );
    }
    hints
}

/// The other tables' keys that point at `t`, as the truncate and drop dialogs list
/// them: `2 foreign keys point here. MySQL refuses …`, then `orders.customer_id: on
/// delete cascade` each.
fn pointing(s: &TableStructure, t: &TableRef, refuses: Option<String>) -> Vec<String> {
    // A key of the table itself does not stop a truncate or a drop.
    let keys: Vec<String> = s
        .referenced_by
        .iter()
        .filter(|k| k.from != *t)
        .map(|k| {
            let from = match k.from_columns.as_slice() {
                [one] => format!("{}.{one}", k.from.table),
                many => format!("{} ({})", k.from.table, many.join(", ")),
            };
            let action = match k.on_delete.as_str() {
                "no action" => "no action".to_owned(),
                d => format!("on delete {d}"),
            };
            format!("{from}: {action}")
        })
        .collect();
    let point = match keys.len() {
        0 => return keys,
        1 => "1 foreign key points here.".to_owned(),
        n => format!("{n} foreign keys point here."),
    };
    let head = refuses.map_or_else(|| point.clone(), |r| format!("{point} {r}"));
    std::iter::once(head).chain(keys).collect()
}

/// `structure.preview`.
pub(super) async fn preview(
    params: &ActionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let held = held(shared, params.session, device, false)?;
    let driver = &*held.driver;
    let (statements, s) = build(driver, &held.info, params).await?;
    let open_tx = held.info.manual && driver.transaction_open().await.unwrap_or(false);
    let hints = hints(driver, params, &s, open_tx).await;
    to_value(StructurePreview { statements, hints })
}

/// `structure.apply`: confirmed always, as DDL commits on its own. Stops at the first
/// error; what ran before it stays.
pub(super) async fn apply(
    params: &ActionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    if !params.confirmed {
        return Err(RemoteError::new(
            ErrorCode::ConfirmRequired,
            "Changes the table's structure: confirm the statements first.",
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
            "Read-only connection: the structure cannot be changed.",
        ));
    }
    let driver = &*held.driver;
    let (statements, _) = build(driver, &held.info, params).await?;
    let keep_history = shared.settings().keep_history;
    let mut ran = 0;
    let mut failed = None;
    for sql in &statements {
        let started = Instant::now();
        let outcome = match driver.execute(sql).await {
            Ok(stream) => {
                let n = stream.affected_rows.unwrap_or(0);
                stream.collect().await.map(|_| Outcome::Affected(n))
            }
            Err(e) => Err(e),
        }
        .map_err(|e| e.to_string());
        let error = outcome.as_ref().err().cloned();
        if keep_history {
            record(
                shared,
                &held.root,
                &held.info,
                sql,
                started.elapsed(),
                outcome,
            )
            .await;
        }
        if let Some(e) = error {
            failed = Some(e);
            break;
        }
        ran += 1;
    }
    if ran > 0 {
        lock(&shared.sessions)
            .owned(params.session, device)?
            .catalog = Catalog::default();
    }
    if let Some(e) = failed {
        return Err(RemoteError::new(
            ErrorCode::BadSql,
            partial_failure(&statements, ran, &e),
        ));
    }
    let after = match &params.action {
        StructureAction::DropTable { .. } => None,
        StructureAction::RenameTable { to } => Some(to.trim()),
        StructureAction::CreateTable { table } => Some(table.name.trim()),
        _ => Some(params.table.as_str()),
    };
    let structure = match after {
        Some(name) => {
            let table = TableRef {
                database: params.schema.clone(),
                table: name.to_owned(),
            };
            let s = load(driver, &table).await.map_err(|e| {
                RemoteError::new(
                    e.code,
                    format!("applied, but reloading failed: {}", e.message),
                )
            })?;
            Some(described(s))
        }
        None => None,
    };
    to_value(StructureApplied {
        structure,
        tx: tx::now(driver, held.info.manual).await?,
    })
}

/// The error alone when nothing ran, else as the desktop says it: "Ran 1 of 3 (rename
/// column). Statement 2 (modify) failed: …".
fn partial_failure(statements: &[String], ran: usize, e: &str) -> String {
    if ran == 0 {
        return e.to_owned();
    }
    let labels: Vec<String> = statements
        .iter()
        .map(|s| structure::statement_label(s))
        .collect();
    format!(
        "Ran {ran} of {} ({}). Statement {} ({}) failed: {e}",
        labels.len(),
        labels[..ran].join(", "),
        ran + 1,
        labels[ran]
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_failure_after_some_statements_says_how_many_ran() {
        let sql = [
            "alter table \"S\".\"T\" rename column \"A\" to \"B\"".to_owned(),
            "alter table \"S\".\"T\" modify (\"B\" number)".to_owned(),
        ];
        assert_eq!(partial_failure(&sql, 0, "ORA-1"), "ORA-1");
        assert_eq!(
            partial_failure(&sql, 1, "ORA-1"),
            "Ran 1 of 2 (rename column). Statement 2 (modify) failed: ORA-1"
        );
    }

    #[test]
    fn an_edit_keeps_what_the_form_has_no_field_for() {
        let before = NewColumn {
            name: "total".into(),
            generated: Some(Generated {
                expression: "(a + b)".into(),
                stored: true,
            }),
            invisible: true,
            srid: Some(4326),
            ..NewColumn::default()
        };
        let sent = NewColumn {
            name: "sum".into(),
            data_type: "int".into(),
            on_update: true,
            generated: Some(Generated {
                expression: "(a * b)".into(),
                stored: false,
            }),
            ..NewColumn::default()
        };
        let got = form(&sent, Some(&before), false);
        assert_eq!(got.name, "sum");
        assert_eq!(
            got.generated,
            Some(Generated {
                expression: "(a * b)".into(),
                stored: true
            })
        );
        assert!(got.invisible && !got.on_update);
        assert_eq!(got.srid, Some(4326));
        assert_eq!(form(&sent, None, false).generated, None);
    }
}
