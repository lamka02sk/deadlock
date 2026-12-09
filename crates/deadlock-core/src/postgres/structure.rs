//! The Structure view on PostgreSQL, read from the catalog. There is no `SHOW CREATE
//! TABLE`: the definition is put together from the columns, `pg_get_constraintdef`,
//! `pg_get_indexdef` and the comments, the way `pg_dump` writes a table.

use tokio_postgres::Client;

use super::{col, ident, literal, num, qualified, texts};
use crate::driver::{DriverError, Result};
use crate::edit::TableRef;
use crate::structure::{
    Check, ForeignKey, Generated, Index, IndexPart, StructureColumn, TableFacts, TableStructure,
};

/// `(quote_ident($1) || '.' || quote_ident($2))::regclass`: the relation's oid.
const REL: &str = "(quote_ident($1) || '.' || quote_ident($2))::regclass";

/// `a` → `no action` and the other `confdeltype` letters.
fn action(letter: &str) -> String {
    match letter {
        "r" => "restrict",
        "c" => "cascade",
        "n" => "set null",
        "d" => "set default",
        _ => "no action",
    }
    .into()
}

/// The foreign keys from (`outgoing`) or to the relation.
async fn keys(c: &Client, t: &TableRef, outgoing: bool) -> Result<Vec<ForeignKey>> {
    let side = if outgoing { "conrelid" } else { "confrelid" };
    let rows = texts(
        c,
        &format!(
            "SELECT con.conname::text, fn.nspname::text, fc.relname::text, tn.nspname::text, \
               tc.relname::text, \
               (SELECT string_agg(quote_ident(a.attname), ',' ORDER BY k.i) \
                  FROM unnest(con.conkey) WITH ORDINALITY k(n, i) \
                  JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = k.n), \
               (SELECT string_agg(quote_ident(a.attname), ',' ORDER BY k.i) \
                  FROM unnest(con.confkey) WITH ORDINALITY k(n, i) \
                  JOIN pg_attribute a ON a.attrelid = con.confrelid AND a.attnum = k.n), \
               con.confdeltype::text, con.confupdtype::text \
             FROM pg_constraint con \
             JOIN pg_class fc ON fc.oid = con.conrelid JOIN pg_namespace fn ON fn.oid = fc.relnamespace \
             JOIN pg_class tc ON tc.oid = con.confrelid JOIN pg_namespace tn ON tn.oid = tc.relnamespace \
             WHERE con.contype = 'f' AND con.{side} = {REL} ORDER BY 1"
        ),
        &[&t.database, &t.table],
    )
    .await?;
    Ok(rows
        .iter()
        .map(|r| ForeignKey {
            name: col(r, 0),
            from: TableRef {
                database: col(r, 1),
                table: col(r, 2),
            },
            from_columns: names(&col(r, 5)),
            to: TableRef {
                database: col(r, 3),
                table: col(r, 4),
            },
            to_columns: names(&col(r, 6)),
            on_delete: action(&col(r, 7)),
            on_update: action(&col(r, 8)),
        })
        .collect())
}

/// `a,"B c"` (each from `quote_ident`) → `a`, `B c`.
fn names(list: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut quoted = false;
    let mut chars = list.chars().peekable();
    while let Some(ch) = chars.next() {
        match (ch, quoted) {
            ('"', true) if chars.peek() == Some(&'"') => {
                chars.next();
                cur.push('"');
            }
            ('"', _) => quoted = !quoted,
            (',', false) => out.push(std::mem::take(&mut cur)),
            (ch, _) => cur.push(ch),
        }
    }
    if !cur.is_empty() || !out.is_empty() {
        out.push(cur);
    }
    out
}

pub(super) async fn structure(c: &Client, t: &TableRef) -> Result<TableStructure> {
    let head = texts(
        c,
        &format!(
            "SELECT c.relkind::text, GREATEST(c.reltuples, -1)::bigint::text, \
               pg_table_size(c.oid)::text, pg_indexes_size(c.oid)::text, \
               obj_description(c.oid, 'pg_class'), \
               COALESCE(ts.spcname::text, ''), pg_get_partkeydef(c.oid), \
               CASE WHEN c.relkind IN ('v', 'm') THEN pg_get_viewdef(c.oid, true) END \
             FROM pg_class c LEFT JOIN pg_tablespace ts ON ts.oid = c.reltablespace \
             WHERE c.oid = {REL}"
        ),
        &[&t.database, &t.table],
    )
    .await
    .map_err(|e| match super::sqlstate(&e) {
        Some("42P01" | "3F000") => DriverError::NotFound(format!(
            "{}.{} does not exist, or you may not read it",
            t.database, t.table
        )),
        _ => e,
    })?;
    let Some(head) = head.first() else {
        return Err(DriverError::NotFound(format!(
            "{}.{} does not exist",
            t.database, t.table
        )));
    };
    let relkind = col(head, 0);
    let view = matches!(relkind.as_str(), "v" | "m");
    let cols = texts(
        c,
        &format!(
            "SELECT a.attname::text, format_type(a.atttypid, a.atttypmod), NOT a.attnotnull, \
               pg_get_expr(d.adbin, d.adrelid), a.attgenerated::text, a.attidentity::text, \
               col_description(a.attrelid, a.attnum), \
               CASE WHEN a.attcollation <> ty.typcollation AND a.attcollation <> 0 \
                 THEN (SELECT collname::text FROM pg_collation WHERE oid = a.attcollation) END \
             FROM pg_attribute a JOIN pg_type ty ON ty.oid = a.atttypid \
             LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum \
             WHERE a.attrelid = {REL} AND a.attnum > 0 AND NOT a.attisdropped \
             ORDER BY a.attnum"
        ),
        &[&t.database, &t.table],
    )
    .await?;
    let mut columns: Vec<StructureColumn> = cols
        .iter()
        .map(|r| {
            let expr = r.get(3).cloned().flatten();
            let generated = col(r, 4) == "s";
            StructureColumn {
                name: col(r, 0),
                column_type: col(r, 1),
                nullable: col(r, 2) == "true",
                default: if generated { None } else { expr.clone() },
                generated: generated.then(|| Generated {
                    expression: format!("({})", expr.clone().unwrap_or_default()),
                    stored: true,
                }),
                extra: match col(r, 5).as_str() {
                    "a" => "generated always as identity".into(),
                    "d" => "generated by default as identity".into(),
                    _ => String::new(),
                },
                comment: col(r, 6),
                collation: r.get(7).cloned().flatten(),
                ..StructureColumn::default()
            }
        })
        .collect();
    let facts = TableFacts {
        rows: num::<i64>(head, 1).and_then(|n| u64::try_from(n).ok()),
        data_bytes: (!view).then(|| num(head, 2)).flatten(),
        index_bytes: (!view).then(|| num(head, 3)).flatten(),
        comment: col(head, 4),
        tablespace: Some(col(head, 5)).filter(|s| !s.is_empty()),
        ..TableFacts::default()
    };
    let mut s = TableStructure {
        view,
        facts,
        postgres: true,
        ..TableStructure::default()
    };
    if view {
        let kind = if relkind == "m" {
            "MATERIALIZED VIEW"
        } else {
            "VIEW"
        };
        s.ddl = format!(
            "CREATE {kind} {} AS\n{}",
            qualified(&t.database, &t.table),
            col(head, 7).trim_end()
        );
        s.columns = columns;
        return Ok(s);
    }
    let indexes = texts(
        c,
        &format!(
            "SELECT i.relname::text, am.amname::text, ix.indisunique, ix.indisprimary, \
               con.conname::text, ix.indnkeyatts::text, pg_get_indexdef(ix.indexrelid), \
               (SELECT string_agg(pg_get_indexdef(ix.indexrelid, k, true) \
                  || CASE WHEN ix.indoption[k - 1] & 1 = 1 THEN ' desc' ELSE '' END, \
                  chr(1) ORDER BY k) FROM generate_series(1, ix.indnkeyatts) k), \
               (SELECT string_agg(CASE WHEN ix.indkey[k - 1] = 0 THEN 'e' ELSE 'c' END, '' \
                  ORDER BY k) FROM generate_series(1, ix.indnkeyatts) k) \
             FROM pg_index ix JOIN pg_class i ON i.oid = ix.indexrelid \
             JOIN pg_am am ON am.oid = i.relam \
             LEFT JOIN pg_constraint con ON con.conindid = ix.indexrelid \
               AND con.conrelid = ix.indrelid AND con.contype IN ('p', 'u', 'x') \
             WHERE ix.indrelid = {REL} ORDER BY NOT ix.indisprimary, 1"
        ),
        &[&t.database, &t.table],
    )
    .await?;
    let constraints = texts(
        c,
        &format!(
            "SELECT conname::text, contype::text, pg_get_constraintdef(oid, true) \
             FROM pg_constraint WHERE conrelid = {REL} \
             ORDER BY CASE contype WHEN 'p' THEN 0 WHEN 'u' THEN 1 WHEN 'f' THEN 2 ELSE 3 END, 1"
        ),
        &[&t.database, &t.table],
    )
    .await?;
    for r in &indexes {
        let defs = col(r, 7);
        let kinds = col(r, 8);
        let parts = defs
            .split('\u{1}')
            .zip(kinds.chars())
            .map(|(d, k)| {
                let (column, descending) = match d.strip_suffix(" desc") {
                    Some(c) => (c, true),
                    None => (d, false),
                };
                let expression = k == 'e';
                IndexPart {
                    column: if expression {
                        column
                            .trim_start_matches('(')
                            .trim_end_matches(')')
                            .to_owned()
                    } else {
                        unquote(column)
                    },
                    expression,
                    descending,
                    prefix: None,
                }
            })
            .collect();
        s.indexes.push(Index {
            name: col(r, 0),
            parts,
            kind: col(r, 1),
            unique: col(r, 2) == "true",
            primary: col(r, 3) == "true",
            constraint: r.get(4).cloned().flatten(),
        });
    }
    let primary: Vec<&str> = s
        .indexes
        .iter()
        .filter(|i| i.primary)
        .flat_map(|i| i.parts.iter().map(|p| p.column.as_str()))
        .collect();
    s.foreign_keys = keys(c, t, true).await?;
    s.referenced_by = keys(c, t, false).await?;
    for col in &mut columns {
        col.primary_key = primary.contains(&col.name.as_str());
        col.foreign_key = s
            .foreign_keys
            .iter()
            .any(|k| k.from_columns.contains(&col.name));
    }
    s.checks = constraints
        .iter()
        .filter(|r| col(r, 1) == "c")
        .map(|r| Check {
            name: col(r, 0),
            condition: check_condition(&col(r, 2)),
            enabled: true,
        })
        .collect();
    s.columns = columns;
    s.ddl = table_ddl(t, &s, &constraints, &indexes, &col(head, 6));
    Ok(s)
}

/// `"Mixed"` → `Mixed`; a bare name stays.
fn unquote(name: &str) -> String {
    match name.strip_prefix('"').and_then(|n| n.strip_suffix('"')) {
        Some(inner) => inner.replace("\"\"", "\""),
        None => name.to_owned(),
    }
}

/// `CHECK ((total >= 0)) NOT VALID` → `total >= 0`.
fn check_condition(def: &str) -> String {
    let inner = def.strip_prefix("CHECK ").unwrap_or(def);
    let mut inner = inner.strip_suffix(" NOT VALID").unwrap_or(inner).trim();
    for _ in 0..2 {
        if wrapped(inner) {
            inner = &inner[1..inner.len() - 1];
        }
    }
    inner.to_owned()
}

/// Whether the `(` that starts `text` closes at its end: `(a) and (b)` is not.
fn wrapped(text: &str) -> bool {
    if !text.starts_with('(') {
        return false;
    }
    let (mut depth, mut quoted) = (0usize, false);
    for (i, ch) in text.char_indices() {
        match ch {
            '\'' => quoted = !quoted,
            '(' if !quoted => depth += 1,
            ')' if !quoted => {
                depth -= 1;
                if depth == 0 {
                    return i + 1 == text.len();
                }
            }
            _ => {}
        }
    }
    false
}

/// The table's definition as `pg_dump` writes it: `CREATE TABLE` with the columns and
/// constraints, then the other indexes and the comments.
fn table_ddl(
    t: &TableRef,
    s: &TableStructure,
    constraints: &[Vec<Option<String>>],
    indexes: &[Vec<Option<String>>],
    partition: &str,
) -> String {
    let mut lines: Vec<String> = s
        .columns
        .iter()
        .map(|c| {
            let mut l = format!("    {} {}", ident(&c.name), c.column_type);
            if let Some(x) = &c.collation {
                l.push_str(&format!(" COLLATE {}", ident(x)));
            }
            if let Some(g) = &c.generated {
                l.push_str(&format!(" GENERATED ALWAYS AS {} STORED", g.expression));
            } else if !c.extra.is_empty() {
                l.push(' ');
                l.push_str(&c.extra.to_ascii_uppercase());
            } else if let Some(d) = &c.default {
                l.push_str(&format!(" DEFAULT {d}"));
            }
            if !c.nullable {
                l.push_str(" NOT NULL");
            }
            l
        })
        .collect();
    for r in constraints {
        if col(r, 1) == "n" {
            continue;
        }
        lines.push(format!(
            "    CONSTRAINT {} {}",
            ident(&col(r, 0)),
            col(r, 2)
        ));
    }
    let q = qualified(&t.database, &t.table);
    let mut out = format!("CREATE TABLE {q} (\n{}\n)", lines.join(",\n"));
    if !partition.is_empty() {
        out.push_str(&format!(" PARTITION BY {partition}"));
    }
    out.push_str(";\n");
    for r in indexes {
        // Primary, unique and exclusion constraints made theirs.
        if r.get(4).is_some_and(Option::is_some) {
            continue;
        }
        out.push_str(&format!("\n{};", col(r, 6)));
    }
    if !s.facts.comment.is_empty() {
        out.push_str(&format!(
            "\n\nCOMMENT ON TABLE {q} IS {};",
            literal(&s.facts.comment)
        ));
    }
    for c in s.columns.iter().filter(|c| !c.comment.is_empty()) {
        out.push_str(&format!(
            "\nCOMMENT ON COLUMN {q}.{} IS {};",
            ident(&c.name),
            literal(&c.comment)
        ));
    }
    out.trim_end().to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn catalog_text_reads_back() {
        assert_eq!(names("a,\"B c\",\"x\"\"y\""), ["a", "B c", "x\"y"]);
        assert!(names("").is_empty());
        assert_eq!(check_condition("CHECK ((total >= 0))"), "total >= 0");
        assert_eq!(
            check_condition("CHECK ((a > 0) AND (b > 0)) NOT VALID"),
            "(a > 0) AND (b > 0)"
        );
        assert_eq!(unquote("\"Mixed\"\"q\""), "Mixed\"q");
        assert_eq!(action("c"), "cascade");
        assert_eq!(action("a"), "no action");
    }
}
