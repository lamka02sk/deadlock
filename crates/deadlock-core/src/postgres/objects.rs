//! The object editor on PostgreSQL: definitions from `pg_get_viewdef`,
//! `pg_get_functiondef`, `pg_get_triggerdef` and the catalog; plans run in one
//! transaction block, so a failure leaves everything as it was.

use tokio_postgres::Client;

use super::schema::{trigger_name, trigger_parts};
use super::{col, ident, qualified, texts};
use crate::driver::{BoxFuture, DriverError, Result};
use crate::objects::{
    self, ApplyOutcome, Backup, ChangePlan, FinalState, Flavor, Grant, MatViewProps,
    ObjectDefinition, ObjectKind, ObjectRef, Properties, SequenceProps, SourceProps, StepStatus,
    Timing, TriggerEvent, TriggerProps, ViewCheck, ViewProps,
};

fn missing(o: &ObjectRef) -> DriverError {
    DriverError::NotFound(format!(
        "{} {}.{} does not exist, or this account cannot see it",
        o.kind.label(),
        o.schema,
        o.name
    ))
}

/// The oid of routine `name` (`f(integer, text)` as the tree names it, a signature
/// typed another way, or a bare name that only one routine has) in `schema`.
pub(super) async fn routine_oid(c: &Client, schema: &str, name: &str) -> Result<Option<u32>> {
    let rows = texts(
        c,
        "SELECT p.oid::int8::text FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace \
         WHERE n.nspname = $1 AND (p.proname || '(' || oidvectortypes(p.proargtypes) || ')' = $2 \
           OR p.proname = $2) \
         ORDER BY (p.proname = $2)",
        &[&schema, &name],
    )
    .await?;
    let exact = rows.first().filter(|_| name.contains('('));
    if let Some(r) = exact.or(rows.first().filter(|_| rows.len() == 1)) {
        return Ok(super::num(r, 0));
    }
    let (base, args) = crate::objects::routine_parts(name);
    let Some(args) = args else {
        return Ok(None);
    };
    let sig = format!("{}.{}({args})", ident(schema), ident(base));
    let r = texts(c, "SELECT to_regprocedure($1)::oid::int8::text", &[&sig])
        .await
        .unwrap_or_default();
    Ok(r.first().and_then(|r| super::num(r, 0)))
}

/// `(grantee, privilege, grantable)` rows of an ACL column, without the owner's own.
async fn grants(
    c: &Client,
    sql: &str,
    params: &[&(dyn tokio_postgres::types::ToSql + Sync)],
) -> Vec<Grant> {
    let Ok(rows) = texts(c, sql, params).await else {
        return Vec::new();
    };
    let mut out: Vec<Grant> = Vec::new();
    for r in &rows {
        let user = col(r, 0);
        let grantable = col(r, 2) == "true";
        match out
            .iter_mut()
            .find(|g| g.user == user && g.grant_option == grantable)
        {
            Some(g) => g.privileges.push(col(r, 1)),
            None => out.push(Grant {
                user,
                host: String::new(),
                privileges: vec![col(r, 1)],
                grant_option: grantable,
            }),
        }
    }
    out
}

/// The ACL of `object` as grants: `acl` is the column, `from` the catalog row.
fn acl_sql(acl: &str, from: &str) -> String {
    format!(
        "SELECT CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE pg_get_userbyid(a.grantee)::text END, \
           a.privilege_type, a.is_grantable \
         FROM (SELECT {acl} AS acl FROM {from}) x, aclexplode(x.acl) a \
         WHERE a.grantee <> a.grantor"
    )
}

pub(super) async fn load(c: &Client, read_only: bool, o: &ObjectRef) -> Result<ObjectDefinition> {
    let mut def = ObjectDefinition {
        object: o.clone(),
        flavor: Flavor::Postgres,
        props: Properties::Source(SourceProps::default()),
        source: String::new(),
        restore: Vec::new(),
        read_only: read_only.then(|| "The connection is read-only.".to_owned()),
        status: Vec::new(),
        errors: Vec::new(),
        grants: Vec::new(),
        facts: Vec::new(),
        siblings: Vec::new(),
        notices: Vec::new(),
        own_schema: true,
    };
    match o.kind {
        ObjectKind::View | ObjectKind::MaterializedView => view(c, o, &mut def).await?,
        ObjectKind::Function | ObjectKind::Procedure => routine(c, o, &mut def).await?,
        ObjectKind::Trigger => trigger(c, o, &mut def).await?,
        ObjectKind::Sequence => sequence(c, o, &mut def).await?,
        ObjectKind::Type => user_type(c, o, &mut def).await?,
        _ => {
            return Err(DriverError::Unsupported(
                "PostgreSQL has no such kind of object",
            ));
        }
    }
    if def.restore.is_empty() && !def.source.is_empty() {
        def.restore = vec![def.source.trim_end().trim_end_matches(';').to_owned()];
    }
    Ok(def)
}

async fn view(c: &Client, o: &ObjectRef, def: &mut ObjectDefinition) -> Result<()> {
    let matview = o.kind == ObjectKind::MaterializedView;
    let rows = texts(
        c,
        "SELECT pg_get_viewdef(c.oid, true), c.relkind::text, \
           array_to_string(c.reloptions, ','), c.relispopulated, \
           pg_get_userbyid(c.relowner)::text, obj_description(c.oid, 'pg_class') \
         FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace \
         WHERE n.nspname = $1 AND c.relname = $2 AND c.relkind::text = $3",
        &[&o.schema, &o.name, &if matview { "m" } else { "v" }],
    )
    .await?;
    let r = rows.first().ok_or_else(|| missing(o))?;
    let query = col(r, 0).trim().trim_end_matches(';').to_owned();
    let options = col(r, 2);
    let q = qualified(&o.schema, &o.name);
    if matview {
        def.props = Properties::MaterializedView(MatViewProps {
            build_deferred: col(r, 3) != "true",
            query: query.clone(),
            ..MatViewProps::default()
        });
        def.source = format!(
            "CREATE MATERIALIZED VIEW {q} AS\n{query}{};",
            if col(r, 3) == "true" {
                ""
            } else {
                "\nWITH NO DATA"
            }
        );
        def.grants = grants(
            c,
            &acl_sql(
                "c.relacl",
                "pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace \
                 WHERE n.nspname = $1 AND c.relname = $2 AND c.relacl IS NOT NULL",
            ),
            &[&o.schema, &o.name],
        )
        .await;
    } else {
        let check = if options.contains("check_option=local") {
            ViewCheck::Local
        } else if options.contains("check_option=cascaded") {
            ViewCheck::Cascaded
        } else {
            ViewCheck::None
        };
        let clause = match check {
            ViewCheck::Local => "\nWITH LOCAL CHECK OPTION",
            ViewCheck::Cascaded => "\nWITH CASCADED CHECK OPTION",
            _ => "",
        };
        def.source = format!("CREATE OR REPLACE VIEW {q} AS\n{query}{clause};");
        def.props = Properties::View(ViewProps {
            check,
            query,
            ..ViewProps::default()
        });
    }
    def.facts.push(("Owner".into(), col(r, 4)));
    if let Some(comment) = r.get(5).cloned().flatten() {
        def.facts.push(("Comment".into(), comment));
    }
    Ok(())
}

async fn routine(c: &Client, o: &ObjectRef, def: &mut ObjectDefinition) -> Result<()> {
    let oid = routine_oid(c, &o.schema, &o.name)
        .await?
        .ok_or_else(|| missing(o))?;
    let oid = i64::from(oid);
    let rows = texts(
        c,
        "SELECT pg_get_functiondef(p.oid), l.lanname::text, \
           p.proname || '(' || oidvectortypes(p.proargtypes) || ')', \
           pg_get_userbyid(p.proowner)::text, \
           CASE p.provolatile WHEN 'i' THEN 'immutable' WHEN 's' THEN 'stable' ELSE 'volatile' END, \
           p.prosecdef, pg_get_function_result(p.oid), obj_description(p.oid, 'pg_proc') \
         FROM pg_proc p JOIN pg_language l ON l.oid = p.prolang WHERE p.oid = $1::int8::oid",
        &[&oid],
    )
    .await?;
    let r = rows.first().ok_or_else(|| missing(o))?;
    let full = col(r, 0).trim_end().to_owned();
    def.object.name = col(r, 2);
    let spec = full
        .strip_prefix("CREATE OR REPLACE ")
        .unwrap_or(&full)
        .to_owned();
    def.props = Properties::Source(SourceProps {
        spec,
        body: String::new(),
    });
    def.source = format!("{full};");
    let language = col(r, 1);
    if matches!(language.as_str(), "c" | "internal") {
        def.read_only
            .get_or_insert_with(|| format!("{language} functions are compiled code: shown only."));
    }
    def.facts.push(("Language".into(), language));
    def.facts.push(("Owner".into(), col(r, 3)));
    if o.kind == ObjectKind::Function {
        def.facts.push(("Returns".into(), col(r, 6)));
        def.facts.push(("Volatility".into(), col(r, 4)));
    }
    if col(r, 5) == "true" {
        def.facts.push(("Security".into(), "definer".into()));
    }
    if let Some(comment) = r.get(7).cloned().flatten() {
        def.facts.push(("Comment".into(), comment));
    }
    def.grants = grants(
        c,
        &acl_sql(
            "p.proacl",
            "pg_proc p WHERE p.oid = $1::int8::oid AND p.proacl IS NOT NULL",
        ),
        &[&oid],
    )
    .await;
    Ok(())
}

/// `tgtype` bits.
const ROW: i64 = 1;
const BEFORE: i64 = 2;
const INSERT: i64 = 4;
const DELETE: i64 = 8;
const UPDATE: i64 = 16;
const TRUNCATE: i64 = 32;
const INSTEAD: i64 = 64;

async fn trigger(c: &Client, o: &ObjectRef, def: &mut ObjectDefinition) -> Result<()> {
    let (name, table) = trigger_parts(&o.name);
    let rows = texts(
        c,
        "SELECT t.tgname::text, c.relname::text, pg_get_triggerdef(t.oid, true), \
           t.tgtype::int8::text, t.tgenabled::text, \
           (SELECT string_agg(a.attname::text, chr(1) ORDER BY k.i) \
              FROM unnest(t.tgattr::int2[]) WITH ORDINALITY k(n, i) \
              JOIN pg_attribute a ON a.attrelid = t.tgrelid AND a.attnum = k.n), \
           t.tgconstraint <> 0 OR t.tgoldtable IS NOT NULL OR t.tgnewtable IS NOT NULL \
         FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid \
         JOIN pg_namespace n ON n.oid = c.relnamespace \
         WHERE n.nspname = $1 AND t.tgname = $2 AND NOT t.tgisinternal \
           AND ($3::text IS NULL OR c.relname = $3) ORDER BY c.relname",
        &[&o.schema, &name, &table],
    )
    .await?;
    let r = rows.first().ok_or_else(|| missing(o))?;
    if rows.len() > 1 {
        def.notices.push(format!(
            "{} tables have a trigger named {name}: this is the one on {}.",
            rows.len(),
            col(r, 1)
        ));
    }
    let table = col(r, 1);
    def.object.name = trigger_name(&col(r, 0), &table);
    let ddl = col(r, 2);
    def.source = format!("{ddl};");
    let ty: i64 = super::num(r, 3).unwrap_or(0);
    let enabled = col(r, 4) != "D";
    let after_execute = |marker: &str| ddl.find(marker).map(|i| ddl[i + marker.len()..].to_owned());
    let call = after_execute(" EXECUTE FUNCTION ").or_else(|| after_execute(" EXECUTE PROCEDURE "));
    if col(r, 6) == "true" || ty & TRUNCATE != 0 || call.is_none() {
        // Constraint triggers, transition tables, TRUNCATE: as source.
        def.props = Properties::Source(SourceProps {
            spec: ddl.strip_prefix("CREATE ").unwrap_or(&ddl).to_owned(),
            body: String::new(),
        });
        return Ok(());
    }
    let mut events = Vec::new();
    for (bit, e) in [
        (INSERT, TriggerEvent::Insert),
        (UPDATE, TriggerEvent::Update),
        (DELETE, TriggerEvent::Delete),
    ] {
        if ty & bit != 0 {
            events.push(e);
        }
    }
    let when = ddl
        .find(" WHEN (")
        .and_then(|i| {
            let rest = &ddl[i + 6..];
            let end = rest.rfind(") EXECUTE ")?;
            Some(rest[1..end].to_owned())
        })
        .unwrap_or_default();
    def.props = Properties::Trigger(TriggerProps {
        table,
        table_schema: String::new(),
        timing: if ty & INSTEAD != 0 {
            Timing::InsteadOf
        } else if ty & BEFORE != 0 {
            Timing::Before
        } else {
            Timing::After
        },
        events,
        update_columns: col(r, 5)
            .split('\u{1}')
            .filter(|c| !c.is_empty())
            .map(str::to_owned)
            .collect(),
        for_each_row: ty & ROW != 0,
        when,
        order: None,
        definer: String::new(),
        enabled,
        body: call.unwrap_or_default(),
    });
    if !enabled {
        def.restore = vec![
            ddl.clone(),
            format!(
                "ALTER TABLE {} DISABLE TRIGGER {}",
                qualified(&o.schema, &col(r, 1)),
                ident(&col(r, 0))
            ),
        ];
    }
    Ok(())
}

async fn sequence(c: &Client, o: &ObjectRef, def: &mut ObjectDefinition) -> Result<()> {
    let rows = texts(
        c,
        "SELECT s.start_value::text, s.increment_by::text, s.min_value::text, \
           s.max_value::text, s.cache_size::text, s.cycle, s.last_value::text, \
           s.data_type::text, s.sequenceowner::text \
         FROM pg_sequences s WHERE s.schemaname = $1 AND s.sequencename = $2",
        &[&o.schema, &o.name],
    )
    .await?;
    let r = rows.first().ok_or_else(|| missing(o))?;
    let p = SequenceProps {
        start: col(r, 0),
        increment: col(r, 1),
        min: col(r, 2),
        max: col(r, 3),
        cache: col(r, 4),
        cycle: col(r, 5) == "true",
        order: false,
        restart_with: String::new(),
        current: col(r, 6),
    };
    def.source = format!(
        "CREATE SEQUENCE {} AS {} START WITH {} INCREMENT BY {} MINVALUE {} MAXVALUE {} \
         CACHE {}{};",
        qualified(&o.schema, &o.name),
        col(r, 7),
        p.start,
        p.increment,
        p.min,
        p.max,
        p.cache,
        if p.cycle { " CYCLE" } else { "" }
    );
    def.facts.push(("Type".into(), col(r, 7)));
    def.facts.push(("Owner".into(), col(r, 8)));
    def.props = Properties::Sequence(p);
    def.grants = grants(
        c,
        &acl_sql(
            "c.relacl",
            "pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace \
             WHERE n.nspname = $1 AND c.relname = $2 AND c.relacl IS NOT NULL",
        ),
        &[&o.schema, &o.name],
    )
    .await;
    Ok(())
}

async fn user_type(c: &Client, o: &ObjectRef, def: &mut ObjectDefinition) -> Result<()> {
    let rows = texts(
        c,
        "SELECT t.typtype::text, \
           (SELECT string_agg(quote_literal(e.enumlabel), ', ' ORDER BY e.enumsortorder) \
              FROM pg_enum e WHERE e.enumtypid = t.oid), \
           (SELECT string_agg('  ' || quote_ident(a.attname) || ' ' \
                || format_type(a.atttypid, a.atttypmod), E',\\n' ORDER BY a.attnum) \
              FROM pg_attribute a WHERE a.attrelid = t.typrelid AND a.attnum > 0 \
                AND NOT a.attisdropped), \
           pg_get_userbyid(t.typowner)::text, obj_description(t.oid, 'pg_type'), \
           format_type(t.typbasetype, t.typtypmod), \
           (SELECT quote_ident(cn.nspname) || '.' || quote_ident(co.collname) \
              FROM pg_collation co JOIN pg_namespace cn ON cn.oid = co.collnamespace \
              WHERE co.oid = t.typcollation AND t.typcollation <> \
                (SELECT b.typcollation FROM pg_type b WHERE b.oid = t.typbasetype)), \
           t.typdefault, t.typnotnull, \
           (SELECT string_agg('  CONSTRAINT ' || quote_ident(k.conname) || ' ' \
                || pg_get_constraintdef(k.oid), E'\\n' ORDER BY k.conname) \
              FROM pg_constraint k WHERE k.contypid = t.oid AND k.contype = 'c') \
         FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace \
         WHERE n.nspname = $1 AND t.typname = $2 AND t.typtype IN ('e', 'c', 'd')",
        &[&o.schema, &o.name],
    )
    .await?;
    let r = rows.first().ok_or_else(|| missing(o))?;
    let q = qualified(&o.schema, &o.name);
    let spec = match col(r, 0).as_str() {
        "e" => format!("TYPE {q} AS ENUM ({})", col(r, 1)),
        "d" => {
            let mut s = format!("DOMAIN {q} AS {}", col(r, 5));
            if let Some(collation) = r.get(6).cloned().flatten() {
                s.push_str(&format!("\n  COLLATE {collation}"));
            }
            if let Some(default) = r.get(7).cloned().flatten() {
                s.push_str(&format!("\n  DEFAULT {default}"));
            }
            if col(r, 8) == "true" {
                s.push_str("\n  NOT NULL");
            }
            if let Some(checks) = r.get(9).cloned().flatten() {
                s.push('\n');
                s.push_str(&checks);
            }
            s
        }
        _ => format!("TYPE {q} AS (\n{}\n)", col(r, 2)),
    };
    def.source = format!("CREATE {spec};");
    def.facts.push(("Owner".into(), col(r, 3)));
    if let Some(comment) = r.get(4).cloned().flatten() {
        def.facts.push(("Comment".into(), comment));
    }
    def.props = Properties::Source(SourceProps {
        spec,
        body: String::new(),
    });
    Ok(())
}

/// Runs a plan's statements on the session.
struct Runner<'a>(&'a Client);

impl objects::Runner for Runner<'_> {
    fn run<'a>(&'a mut self, sql: &'a str) -> BoxFuture<'a, Result<(), DriverError>> {
        Box::pin(async move { Ok(self.0.batch_execute(sql).await?) })
    }

    fn denied(&self, e: &DriverError) -> bool {
        super::sqlstate(e) == Some("42501")
    }
}

/// Runs `plan` in one transaction block: committed when every step worked, rolled
/// back otherwise, so a failed plan changed nothing.
pub(super) async fn apply(
    c: &Client,
    plan: &ChangePlan,
    backup: Option<&Backup>,
) -> Result<ApplyOutcome> {
    c.batch_execute("BEGIN").await?;
    let mut out = objects::execute(plan, &mut Runner(c), backup).await;
    let failed = out.steps.iter().any(|s| s.status == StepStatus::Failed)
        && !matches!(out.state, FinalState::Changed);
    if failed {
        c.batch_execute("ROLLBACK").await?;
        for s in &mut out.steps {
            if s.status == StepStatus::Done {
                s.status = StepStatus::NotRun;
            }
        }
        out.state = FinalState::Unchanged;
        out.notices
            .push("Nothing was changed: PostgreSQL rolled the whole change back.".into());
        return Ok(out);
    }
    if let Err(e) = c.batch_execute("COMMIT").await {
        let _ = c.batch_execute("ROLLBACK").await;
        out.state = FinalState::Unchanged;
        out.errors
            .push(objects::ObjectError::from_driver(&e.into(), "COMMIT", ""));
    }
    Ok(out)
}

/// The definition text of `kind` `name` in `schema`, as [`load`] reads it; tables
/// get the Structure view's DDL.
pub(super) async fn definition(c: &Client, schema: &str, name: &str, kind: &str) -> Result<String> {
    let k = match kind {
        "table" | "foreign table" => {
            let t = crate::edit::TableRef {
                database: schema.to_owned(),
                table: name.to_owned(),
            };
            return Ok(super::structure::structure(c, &t).await?.ddl);
        }
        k => ObjectKind::from_label(k)
            .ok_or_else(|| DriverError::Invalid(format!("no definition of a {k}")))?,
    };
    let o = ObjectRef::new(schema, name, k);
    Ok(load(c, false, &o).await?.source)
}
