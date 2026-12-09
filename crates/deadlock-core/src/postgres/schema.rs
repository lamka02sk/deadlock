//! The sidebar tree on PostgreSQL: the database's schemas, each loaded whole from the
//! catalog in five queries.
//!
//! Names of objects PostgreSQL does not key by schema and name alone carry what tells
//! them apart: a function or procedure is `name(argument types)` (overloads), a
//! trigger `name on table` (trigger names are unique per table only).

use std::collections::{HashMap, HashSet};

use tokio_postgres::Client;

use super::{col, texts};
use crate::driver::{DriverError, NodeKind, ObjectNode, Result};

/// The groups under a schema, in order.
pub(super) const GROUPS: [&str; 8] = [
    "Tables",
    "Views",
    "Materialized views",
    "Sequences",
    "Procedures",
    "Functions",
    "Triggers",
    "Types",
];

/// Members of an extension: its own functions and types, not the user's.
const NOT_EXTENSION: &str = "NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.classid = \
     'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e')";

/// `name on table`: a trigger's name in the tree and in [`crate::objects::ObjectRef`].
pub(crate) fn trigger_name(trigger: &str, table: &str) -> String {
    format!("{trigger} on {table}")
}

/// The trigger and its table from a [`trigger_name`]; a bare name has no table.
pub(crate) fn trigger_parts(name: &str) -> (&str, Option<&str>) {
    match name.rsplit_once(" on ") {
        Some((t, table)) => (t, Some(table)),
        None => (name, None),
    }
}

pub(super) async fn children(c: &Client, path: &[String]) -> Result<Vec<ObjectNode>> {
    let Some((schema, rest)) = path.split_first() else {
        let rows = texts(
            c,
            "SELECT n.nspname::text, \
               n.nspname IN ('pg_catalog', 'information_schema') OR n.nspname LIKE 'pg\\_%', \
               CASE WHEN n.nspname = current_schema() THEN 0 \
                 WHEN n.nspname IN ('pg_catalog', 'information_schema') \
                   OR n.nspname LIKE 'pg\\_%' THEN 2 ELSE 1 END \
             FROM pg_namespace n \
             WHERE n.nspname NOT LIKE 'pg\\_temp\\_%' AND n.nspname NOT LIKE 'pg\\_toast\\_temp\\_%' \
               OR n.oid = pg_my_temp_schema() \
             ORDER BY 3, 1",
            &[],
        )
        .await?;
        return Ok(rows
            .iter()
            .map(|r| ObjectNode {
                system: col(r, 1) == "true",
                ..ObjectNode::new(col(r, 0), NodeKind::Database)
            })
            .collect());
    };
    let mut nodes = schema_nodes(c, schema).await?;
    for name in rest {
        nodes = nodes
            .into_iter()
            .find(|n| &n.name == name)
            .and_then(|n| n.children)
            .ok_or_else(|| DriverError::Invalid(format!("no object named {name}")))?;
    }
    Ok(nodes)
}

/// The rows the tree of one schema is built from.
pub(super) async fn schema_nodes(c: &Client, schema: &str) -> Result<Vec<ObjectNode>> {
    let relations = texts(
        c,
        "SELECT c.relname::text, c.relkind::text, \
           CASE WHEN c.relispartition THEN 'partition of ' || (SELECT p.relname::text \
               FROM pg_inherits i JOIN pg_class p ON p.oid = i.inhparent \
               WHERE i.inhrelid = c.oid LIMIT 1) \
             WHEN c.relkind = 'p' THEN 'partitioned' END \
         FROM pg_class c \
         JOIN pg_namespace n ON n.oid = c.relnamespace \
         WHERE n.nspname = $1 AND c.relkind IN ('r', 'p', 'f', 'v', 'm', 'S') \
           AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.classid = 'pg_class'::regclass \
             AND d.objid = c.oid AND d.deptype = 'i' AND d.refobjid <> c.oid) \
         ORDER BY 1",
        &[&schema],
    )
    .await?;
    let columns = texts(
        c,
        "SELECT c.relname::text, a.attname::text, format_type(a.atttypid, a.atttypmod) \
         FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid \
         JOIN pg_namespace n ON n.oid = c.relnamespace \
         WHERE n.nspname = $1 AND c.relkind IN ('r', 'p', 'f', 'v', 'm') AND a.attnum > 0 \
           AND NOT a.attisdropped \
         ORDER BY c.relname, a.attnum",
        &[&schema],
    )
    .await?;
    let keys = texts(
        c,
        "SELECT c.relname::text, a.attname::text, con.contype::text FROM pg_constraint con \
         JOIN pg_class c ON c.oid = con.conrelid JOIN pg_namespace n ON n.oid = c.relnamespace \
         CROSS JOIN LATERAL unnest(con.conkey) k(attnum) \
         JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = k.attnum \
         WHERE n.nspname = $1 AND con.contype IN ('p', 'f')",
        &[&schema],
    )
    .await?;
    let routines = texts(
        c,
        &format!(
            "SELECT p.proname || '(' || oidvectortypes(p.proargtypes) || ')', p.prokind::text \
             FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace \
             WHERE n.nspname = $1 AND p.prokind IN ('f', 'p') AND {NOT_EXTENSION} \
             ORDER BY 1"
        ),
        &[&schema],
    )
    .await?;
    let triggers = texts(
        c,
        "SELECT t.tgname::text, c.relname::text, t.tgenabled::text FROM pg_trigger t \
         JOIN pg_class c ON c.oid = t.tgrelid JOIN pg_namespace n ON n.oid = c.relnamespace \
         WHERE n.nspname = $1 AND NOT t.tgisinternal ORDER BY 1, 2",
        &[&schema],
    )
    .await?;
    let types = texts(
        c,
        "SELECT t.typname::text, \
           CASE t.typtype WHEN 'e' THEN 'enum' WHEN 'd' THEN 'domain' ELSE 'composite' END \
         FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace \
         WHERE n.nspname = $1 AND (t.typtype IN ('e', 'd') OR t.typtype = 'c' \
           AND (SELECT r.relkind FROM pg_class r WHERE r.oid = t.typrelid) = 'c') \
           AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.classid = 'pg_type'::regclass \
             AND d.objid = t.oid AND d.deptype = 'e') \
         ORDER BY 1",
        &[&schema],
    )
    .await?;
    Ok(schema_children(&Rows {
        relations: &relations,
        columns: &columns,
        keys: &keys,
        routines: &routines,
        triggers: &triggers,
        types: &types,
    }))
}

type Table = [Vec<Option<String>>];

/// Catalog rows of one schema: `(relation, relkind, partitioned | partition of …)`,
/// `(relation, column, type)`, `(table, column, p|f)`, `(name(args), f|p)`,
/// `(trigger, table, tgenabled)` and `(type, enum|composite|domain)`.
pub(super) struct Rows<'a> {
    pub relations: &'a Table,
    pub columns: &'a Table,
    pub keys: &'a Table,
    pub routines: &'a Table,
    pub triggers: &'a Table,
    pub types: &'a Table,
}

/// The groups of one schema with every column inside, empty ones included. A table
/// with triggers lists them in a Triggers group after its columns; a disabled
/// trigger says so.
pub(super) fn schema_children(rows: &Rows<'_>) -> Vec<ObjectNode> {
    let key: HashSet<(String, String, String)> = rows
        .keys
        .iter()
        .map(|r| (col(r, 0), col(r, 1), col(r, 2)))
        .collect();
    let mut by_table: HashMap<String, Vec<ObjectNode>> = HashMap::new();
    for r in rows.columns {
        let (table, name) = (col(r, 0), col(r, 1));
        let has = |t: &str| key.contains(&(table.clone(), name.clone(), t.to_owned()));
        let node = ObjectNode {
            detail: col(r, 2),
            primary_key: has("p"),
            foreign_key: has("f"),
            ..ObjectNode::new(name.clone(), NodeKind::Column)
        };
        by_table.entry(table).or_default().push(node);
    }
    let mut groups: Vec<Vec<ObjectNode>> = vec![Vec::new(); GROUPS.len()];
    let mut on_table: HashMap<String, Vec<ObjectNode>> = HashMap::new();
    for r in rows.triggers {
        let (name, table) = (col(r, 0), col(r, 1));
        let node = ObjectNode {
            detail: if col(r, 2) == "D" {
                "disabled".into()
            } else {
                String::new()
            },
            ..ObjectNode::new(trigger_name(&name, &table), NodeKind::Routine)
        };
        on_table.entry(table).or_default().push(node.clone());
        groups[6].push(node);
    }
    for r in rows.relations {
        let (name, kind) = (col(r, 0), col(r, 1));
        let columns = by_table.remove(&name).unwrap_or_default();
        let (g, node) = match kind.as_str() {
            "v" | "m" => (
                if kind == "v" { 1 } else { 2 },
                ObjectNode {
                    children: Some(columns),
                    ..ObjectNode::new(name, NodeKind::View)
                },
            ),
            "S" => (3, ObjectNode::new(name, NodeKind::Routine)),
            _ => {
                let mut children = columns;
                if let Some(t) = on_table.remove(&name) {
                    children.push(ObjectNode {
                        children: Some(t),
                        ..ObjectNode::new("Triggers", NodeKind::Group)
                    });
                }
                (
                    0,
                    ObjectNode {
                        children: Some(children),
                        // `partitioned`, `partition of orders`.
                        detail: col(r, 2),
                        ..ObjectNode::new(name, NodeKind::Table)
                    },
                )
            }
        };
        groups[g].push(node);
    }
    for r in rows.routines {
        let g = if col(r, 1) == "p" { 4 } else { 5 };
        groups[g].push(ObjectNode::new(col(r, 0), NodeKind::Routine));
    }
    for r in rows.types {
        groups[7].push(ObjectNode {
            detail: col(r, 1),
            ..ObjectNode::new(col(r, 0), NodeKind::Routine)
        });
    }
    GROUPS
        .iter()
        .zip(groups)
        .map(|(name, children)| ObjectNode {
            children: Some(children),
            ..ObjectNode::new(*name, NodeKind::Group)
        })
        .collect()
}

/// The schema's tables as the tree loads them, plus its foreign keys within the
/// schema, column pairs by position.
pub(super) async fn diagram(c: &Client, schema: &str) -> Result<crate::diagram::Diagram> {
    let groups = schema_nodes(c, schema).await?;
    let keys = texts(
        c,
        "SELECT con.conname::text, c.relname::text, a.attname::text, rc.relname::text, \
           ra.attname::text \
         FROM pg_constraint con \
         JOIN pg_class c ON c.oid = con.conrelid JOIN pg_namespace n ON n.oid = c.relnamespace \
         JOIN pg_class rc ON rc.oid = con.confrelid \
         CROSS JOIN LATERAL unnest(con.conkey, con.confkey) WITH ORDINALITY AS k(a, r, i) \
         JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = k.a \
         JOIN pg_attribute ra ON ra.attrelid = con.confrelid AND ra.attnum = k.r \
         WHERE con.contype = 'f' AND n.nspname = $1 AND rc.relnamespace = n.oid \
         ORDER BY c.relname, con.conname, k.i",
        &[&schema],
    )
    .await?;
    let keys = keys
        .iter()
        .map(|r| (col(r, 0), col(r, 1), col(r, 2), col(r, 3), col(r, 4)))
        .collect();
    Ok(crate::diagram::Diagram::from_tree(groups, keys))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn r(v: &[&str]) -> Vec<Option<String>> {
        v.iter()
            .map(|s| (!s.is_empty()).then(|| (*s).to_owned()))
            .collect()
    }

    #[test]
    fn catalog_rows_become_groups_with_columns() {
        let groups = schema_children(&Rows {
            relations: &[
                r(&["orders", "p", "partitioned"]),
                r(&["orders_2026", "r", "partition of orders"]),
                r(&["v_orders", "v"]),
                r(&["mv_totals", "m"]),
                r(&["orders_id_seq", "S"]),
            ],
            columns: &[
                r(&["orders", "id", "integer"]),
                r(&["orders", "customer_id", "bigint"]),
                r(&["v_orders", "id", "integer"]),
            ],
            keys: &[
                r(&["orders", "id", "p"]),
                r(&["orders", "customer_id", "f"]),
            ],
            routines: &[r(&["add(integer, integer)", "f"]), r(&["tidy()", "p"])],
            triggers: &[r(&["audit", "orders", "O"]), r(&["off", "orders", "D"])],
            types: &[r(&["mood", "enum"])],
        });
        let names: Vec<_> = groups.iter().map(|g| g.name.as_str()).collect();
        assert_eq!(names, GROUPS);
        let count = |i: usize| groups[i].children.as_ref().map_or(0, Vec::len);
        assert_eq!(
            (0..8).map(count).collect::<Vec<_>>(),
            [2, 1, 1, 1, 1, 1, 2, 1]
        );
        let tables = groups[0].children.as_ref().unwrap();
        assert_eq!(
            (tables[0].detail.as_str(), tables[1].detail.as_str()),
            ("partitioned", "partition of orders")
        );
        let orders = &tables[0];
        let cols = orders.children.as_ref().unwrap();
        assert!(cols[0].primary_key && cols[1].foreign_key);
        assert_eq!(cols[0].detail, "integer");
        let trig = cols.last().unwrap();
        assert_eq!(
            (trig.name.as_str(), trig.children.as_ref().unwrap().len()),
            ("Triggers", 2)
        );
        let t = &groups[6].children.as_ref().unwrap()[1];
        assert_eq!(
            (t.name.as_str(), t.detail.as_str()),
            ("off on orders", "disabled")
        );
        assert_eq!(
            groups[5].children.as_ref().unwrap()[0].name,
            "add(integer, integer)"
        );
        assert_eq!(groups[7].children.as_ref().unwrap()[0].detail, "enum");
        assert_eq!(trigger_parts("a on b on c"), ("a on b", Some("c")));
        assert_eq!(trigger_parts("plain"), ("plain", None));
    }
}
