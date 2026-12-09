//! The data editor on PostgreSQL: what a table's columns hold, which key identifies
//! its rows (primary key, unique key, else `ctid`), and submitting changes.

use tokio_postgres::Client;

use super::{col, num, texts};
use crate::driver::{DriverError, Result};
use crate::edit::{Change, ColumnInfo, TableInfo, TableRef, pick_key};

/// The edit kind of a PostgreSQL type: the [`crate::edit::parse_input`] name whose
/// checks and literals fit it, from `pg_type.typname` (arrays start with `_`) and
/// whether `numeric` has a precision.
pub(super) fn edit_kind(typname: &str, typtype: &str, precise: bool) -> String {
    if typname.starts_with('_') {
        return "array".into();
    }
    if typtype == "e" {
        return "pgenum".into();
    }
    match typname {
        "int2" => "smallint",
        "int4" => "int",
        "int8" => "bigint",
        "numeric" if precise => "decimal",
        "numeric" => "number",
        "float4" => "float",
        "float8" => "double",
        "bool" => "boolean",
        "varchar" => "varchar",
        "bpchar" => "char",
        // PostgreSQL's everyday string: edited in place, long values in the dialog.
        "text" | "citext" | "name" => "varchar",
        "bytea" => "longblob",
        "json" | "jsonb" => "json",
        "date" => "date",
        "timestamp" => "timestamp",
        "timestamptz" => "timestamp with time zone",
        "time" => "time",
        t => t,
    }
    .to_owned()
}

pub(super) async fn table_info(c: &Client, t: &TableRef) -> Result<TableInfo> {
    let kind = texts(
        c,
        "SELECT c.relkind::text, GREATEST(c.reltuples, -1)::bigint::text FROM pg_class c \
         JOIN pg_namespace n ON n.oid = c.relnamespace \
         WHERE n.nspname = $1 AND c.relname = $2 AND c.relkind IN ('r', 'p', 'f', 'v', 'm')",
        &[&t.database, &t.table],
    )
    .await?;
    let Some(kind) = kind.first() else {
        return Err(DriverError::Invalid(format!(
            "{}.{} does not exist, or you may not read it",
            t.database, t.table
        )));
    };
    let rows = texts(
        c,
        "SELECT a.attname::text, ty.typname::text, ty.typtype::text, \
           format_type(a.atttypid, a.atttypmod), NOT a.attnotnull, \
           a.attidentity::text, a.attgenerated::text, \
           pg_get_expr(d.adbin, d.adrelid) LIKE 'nextval(%', \
           format_type(a.atttypid, a.atttypmod) ~ '^numeric\\(' \
         FROM pg_attribute a \
         JOIN pg_type ty ON ty.oid = CASE WHEN (SELECT typtype FROM pg_type WHERE oid = a.atttypid) = 'd' \
           THEN (SELECT typbasetype FROM pg_type WHERE oid = a.atttypid) ELSE a.atttypid END \
         LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum \
         WHERE a.attrelid = (quote_ident($1) || '.' || quote_ident($2))::regclass \
           AND a.attnum > 0 AND NOT a.attisdropped ORDER BY a.attnum",
        &[&t.database, &t.table],
    )
    .await?;
    let keys = texts(
        c,
        "SELECT CASE WHEN ix.indisprimary THEN 'PRIMARY' ELSE i.relname::text END, \
           a.attname::text \
         FROM pg_index ix JOIN pg_class i ON i.oid = ix.indexrelid \
         CROSS JOIN LATERAL unnest(ix.indkey) WITH ORDINALITY AS k(attnum, n) \
         LEFT JOIN pg_attribute a ON a.attrelid = ix.indrelid AND a.attnum = k.attnum \
         WHERE ix.indrelid = (quote_ident($1) || '.' || quote_ident($2))::regclass \
           AND ix.indisunique AND ix.indpred IS NULL AND ix.indisvalid \
           AND k.n <= ix.indnkeyatts \
         ORDER BY 1, k.n",
        &[&t.database, &t.table],
    )
    .await?;
    let mut columns: Vec<ColumnInfo> = rows
        .iter()
        .map(|r| {
            let identity = col(r, 5);
            ColumnInfo {
                name: col(r, 0),
                data_type: edit_kind(&col(r, 1), &col(r, 2), col(r, 8) == "true"),
                column_type: col(r, 3),
                nullable: col(r, 4) == "true",
                auto_increment: !identity.is_empty() || col(r, 7) == "true",
                // GENERATED ALWAYS AS IDENTITY takes no values either.
                generated: !col(r, 6).is_empty() || identity == "a",
                pseudo: false,
            }
        })
        .collect();
    let indexes: Vec<_> = keys
        .iter()
        .map(|r| (col(r, 0), false, r.get(1).cloned().flatten()))
        .collect();
    let relkind = col(kind, 0);
    let view = matches!(relkind.as_str(), "v" | "m");
    let foreign = relkind == "f";
    let mut key = if view {
        None
    } else {
        pick_key(&columns, &indexes)
    };
    if key.is_none() && !view && !foreign {
        columns.push(ColumnInfo {
            name: "ctid".into(),
            data_type: "tid".into(),
            column_type: "tid".into(),
            pseudo: true,
            ..ColumnInfo::default()
        });
        key = Some(vec![columns.len() - 1]);
    }
    Ok(TableInfo {
        columns,
        key,
        view,
        estimated_rows: num::<i64>(kind, 1).and_then(|n| u64::try_from(n).ok()),
        backslash_escapes: false,
        postgres: true,
        read_only: foreign
            .then_some("Foreign tables open read-only here: their rows live on another server."),
        ..TableInfo::default()
    })
}

/// Runs `changes` as one unit; each must touch exactly one row. Auto: in a block of
/// their own, committed at the end. Manual: inside the session's block (opened when
/// there is none), behind a savepoint, uncommitted.
pub(super) async fn apply(c: &Client, changes: &[Change], auto: bool) -> Result<()> {
    let (begin, done, undo) = if auto {
        ("BEGIN", "COMMIT", "ROLLBACK")
    } else {
        (
            "BEGIN; SAVEPOINT deadlock_submit",
            "RELEASE SAVEPOINT deadlock_submit",
            "ROLLBACK TO SAVEPOINT deadlock_submit",
        )
    };
    c.batch_execute(begin).await?;
    for (i, ch) in changes.iter().enumerate() {
        let outcome = match c.execute(ch.sql.as_str(), &[]).await {
            Ok(1) => Ok(()),
            Ok(rows) => Err(DriverError::Invalid(format!(
                "change {} of {} touched {rows} rows instead of 1: someone else may have \
                 changed or removed the row. Nothing was submitted.",
                i + 1,
                changes.len()
            ))),
            Err(e) => Err(DriverError::Invalid(format!(
                "change {} of {} failed: {}. Nothing was submitted.",
                i + 1,
                changes.len(),
                super::error_text(&e)
            ))),
        };
        if let Err(e) = outcome {
            if let Err(u) = c.batch_execute(undo).await {
                return Err(DriverError::Invalid(format!(
                    "{e} Undoing it failed too: {}",
                    super::error_text(&u)
                )));
            }
            return Err(e);
        }
    }
    if let Err(e) = c.batch_execute(done).await {
        let _ = c.batch_execute(undo).await;
        return Err(e.into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn types_edit_as_their_closest_kind() {
        assert_eq!(edit_kind("int8", "b", false), "bigint");
        assert_eq!(edit_kind("numeric", "b", true), "decimal");
        assert_eq!(edit_kind("numeric", "b", false), "number");
        assert_eq!(edit_kind("text", "b", false), "varchar");
        assert_eq!(edit_kind("bytea", "b", false), "longblob");
        assert_eq!(edit_kind("_int4", "b", false), "array");
        assert_eq!(edit_kind("mood", "e", false), "pgenum");
        assert_eq!(edit_kind("uuid", "b", false), "uuid");
    }
}
