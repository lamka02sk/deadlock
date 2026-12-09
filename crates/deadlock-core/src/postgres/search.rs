//! Search everywhere on PostgreSQL: names, columns and the source of functions,
//! procedures and views from the catalog, in the database's own schemas (system and
//! hidden ones left out). The search text is bound and matched with `ILIKE`.

use tokio_postgres::Client;

use super::{col, texts};
use crate::driver::{BoxFuture, Result};
use crate::search::{Hit, LIMIT, like_contains, like_prefix};

/// The schemas searched: not the system ones, not the hidden ones (`$2`, an array).
const SCHEMAS: &str = "n.nspname NOT IN ('pg_catalog', 'information_schema') \
     AND n.nspname NOT LIKE 'pg\\_%' AND n.nspname::text <> ALL($2::text[])";

/// The search's steps, one catalog query each; the driver checks for a newer search
/// between them.
pub(super) const STEPS: [Step; 3] = [objects, columns, code];

/// One catalog query of the search.
pub(super) type Step =
    for<'a> fn(&'a Client, &'a str, &'a [String]) -> BoxFuture<'a, Result<Vec<Hit>>>;

/// Exact (`$3`) before prefix (`$4`) matches, then shorter names.
fn ranked(name: &str) -> String {
    format!(
        "ORDER BY CASE WHEN lower({name}) = lower($3) THEN 0 \
         WHEN {name} ILIKE $4 ESCAPE '!' THEN 1 ELSE 2 END, length({name}), {name}"
    )
}

fn objects<'a>(
    c: &'a Client,
    text: &'a str,
    hidden: &'a [String],
) -> BoxFuture<'a, Result<Vec<Hit>>> {
    Box::pin(async move {
        let q = text.trim();
        let sql = format!(
            "SELECT schema, name, kind FROM ( \
               SELECT n.nspname::text AS schema, c.relname::text AS name, \
                 CASE c.relkind WHEN 'v' THEN 'view' WHEN 'm' THEN 'materialized view' \
                   WHEN 'S' THEN 'sequence' WHEN 'f' THEN 'foreign table' ELSE 'table' END AS kind \
               FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace \
               WHERE c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f') AND {SCHEMAS} \
             UNION ALL \
               SELECT n.nspname::text, p.proname || '(' || oidvectortypes(p.proargtypes) || ')', \
                 CASE p.prokind WHEN 'p' THEN 'procedure' ELSE 'function' END \
               FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace \
               WHERE p.prokind IN ('f', 'p') AND {SCHEMAS} \
             UNION ALL \
               SELECT n.nspname::text, t.tgname || ' on ' || c.relname, 'trigger' \
               FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid \
               JOIN pg_namespace n ON n.oid = c.relnamespace \
               WHERE NOT t.tgisinternal AND {SCHEMAS} \
             UNION ALL \
               SELECT n.nspname::text, t.typname::text, 'type' \
               FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace \
               WHERE (t.typtype IN ('e', 'd') OR t.typtype = 'c' \
                 AND (SELECT r.relkind FROM pg_class r WHERE r.oid = t.typrelid) = 'c') \
                 AND {SCHEMAS} \
             ) o WHERE name ILIKE $1 ESCAPE '!' {} LIMIT {LIMIT}",
            ranked("name")
        );
        let rows = texts(c, &sql, &[&like_contains(q), &hidden, &q, &like_prefix(q)]).await?;
        Ok(rows
            .iter()
            .map(|r| Hit::object(col(r, 0), col(r, 1), col(r, 2)))
            .collect())
    })
}

fn columns<'a>(
    c: &'a Client,
    text: &'a str,
    hidden: &'a [String],
) -> BoxFuture<'a, Result<Vec<Hit>>> {
    Box::pin(async move {
        let q = text.trim();
        let sql = format!(
            "SELECT n.nspname::text, c.relname::text, a.attname::text, \
               format_type(a.atttypid, a.atttypmod) \
             FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid \
             JOIN pg_namespace n ON n.oid = c.relnamespace \
             WHERE c.relkind IN ('r', 'p', 'v', 'm', 'f') AND a.attnum > 0 \
               AND NOT a.attisdropped AND a.attname ILIKE $1 ESCAPE '!' AND {SCHEMAS} \
             {}, n.nspname, c.relname LIMIT {LIMIT}",
            ranked("a.attname")
        );
        let rows = texts(c, &sql, &[&like_contains(q), &hidden, &q, &like_prefix(q)]).await?;
        Ok(rows
            .iter()
            .map(|r| Hit::column(col(r, 0), col(r, 1), col(r, 2), col(r, 3)))
            .collect())
    })
}

/// Function and procedure sources (as `pg_get_functiondef` writes them, so line
/// numbers match the definition) and view queries.
fn code<'a>(c: &'a Client, text: &'a str, hidden: &'a [String]) -> BoxFuture<'a, Result<Vec<Hit>>> {
    Box::pin(async move {
        let q = text.trim();
        let sql = format!(
            "SELECT n.nspname::text, p.proname || '(' || oidvectortypes(p.proargtypes) || ')', \
               CASE p.prokind WHEN 'p' THEN 'procedure' ELSE 'function' END, \
               pg_get_functiondef(p.oid) \
             FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace \
             JOIN pg_language l ON l.oid = p.prolang \
             WHERE p.prokind IN ('f', 'p') AND l.lanname NOT IN ('c', 'internal') \
               AND p.prosrc ILIKE $1 ESCAPE '!' AND {SCHEMAS} \
             UNION ALL \
             SELECT n.nspname::text, c.relname::text, \
               CASE c.relkind WHEN 'm' THEN 'materialized view' ELSE 'view' END, \
               CASE c.relkind WHEN 'm' THEN 'CREATE MATERIALIZED VIEW ' \
                 ELSE 'CREATE OR REPLACE VIEW ' END \
                 || quote_ident(n.nspname) || '.' || quote_ident(c.relname) || ' AS' \
                 || chr(10) || pg_get_viewdef(c.oid, true) \
             FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace \
             WHERE c.relkind IN ('v', 'm') AND pg_get_viewdef(c.oid, true) ILIKE $1 ESCAPE '!' \
               AND {SCHEMAS} \
             ORDER BY 1, 2 LIMIT {LIMIT}"
        );
        let rows = texts(c, &sql, &[&like_contains(q), &hidden]).await?;
        Ok(rows
            .iter()
            .filter_map(|r| Hit::code(col(r, 0), col(r, 1), col(r, 2), &col(r, 3), q))
            .collect())
    })
}

/// The definition text an object's search hit opens on.
pub(super) async fn definition(c: &Client, schema: &str, name: &str, kind: &str) -> Result<String> {
    super::objects::definition(c, schema, name, kind).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ranking_binds_exact_then_prefix() {
        let r = ranked("name");
        assert!(r.contains("lower($3)") && r.contains("ILIKE $4"));
        assert!(SCHEMAS.contains("$2::text[]"));
    }
}
