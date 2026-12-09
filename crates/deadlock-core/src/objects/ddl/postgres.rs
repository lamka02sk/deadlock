//! PostgreSQL change plans. The driver runs a whole plan in one transaction block,
//! so a drop and create (a changed function signature, a materialized view's query)
//! is atomic: a failure rolls everything back and no restore steps are needed.

use super::super::parse::{PgDomain, pg_arg_types, pg_domain, pg_header};
use super::{
    Builder, ChangePlan, Changes, MatViewProps, ObjectDefinition, ObjectDraft, ObjectKind,
    ObjectRef, Properties, Res, SequenceProps, SourceProps, StepKind, Timing, TriggerEvent,
    TriggerProps, ViewCheck, ViewProps, body_text, fragment,
};
use crate::objects::{Flavor, Grant};

const F: Flavor = Flavor::Postgres;

/// `"name"`, quotes doubled.
pub(super) fn ident(name: &str) -> String {
    format!("\"{}\"", name.replace('"', "\"\""))
}

/// `f(integer, text)` → (`f`, `integer, text`); a name without an argument list has
/// none.
pub(crate) fn routine_parts(name: &str) -> (&str, Option<&str>) {
    match name.split_once('(') {
        Some((base, rest)) if rest.ends_with(')') => (base, Some(&rest[..rest.len() - 1])),
        _ => (name, None),
    }
}

/// `audit on orders` → (`audit`, `orders`).
pub(crate) fn trigger_parts(name: &str) -> (&str, Option<&str>) {
    match name.rsplit_once(" on ") {
        Some((t, table)) => (t, Some(table)),
        None => (name, None),
    }
}

/// The object as statements name it: `"s"."f"(integer)` for routines, `"t" ON
/// "s"."table"` for triggers, `"s"."name"` otherwise.
pub(super) fn qref(o: &ObjectRef) -> String {
    let q = |n: &str| format!("{}.{}", ident(&o.schema), ident(n));
    match o.kind {
        ObjectKind::Function | ObjectKind::Procedure => match routine_parts(&o.name) {
            (base, Some(args)) => format!("{}({args})", q(base)),
            (base, None) => q(base),
        },
        ObjectKind::Trigger => match trigger_parts(&o.name) {
            (t, Some(table)) => format!("{} ON {}", ident(t), q(table)),
            (t, None) => ident(t),
        },
        _ => q(&o.name),
    }
}

/// The name an object takes when renamed to `to` (typed): a routine keeps its
/// argument types, a trigger its table.
pub(super) fn renamed(o: &ObjectRef, to: &str) -> String {
    match o.kind {
        ObjectKind::Function | ObjectKind::Procedure => {
            let base = routine_parts(to).0;
            match routine_parts(&o.name).1 {
                Some(args) => format!("{base}({args})"),
                None => base.to_owned(),
            }
        }
        ObjectKind::Trigger => {
            let t = trigger_parts(to).0;
            match trigger_parts(&o.name).1 {
                Some(table) => format!("{t} on {table}"),
                None => t.to_owned(),
            }
        }
        _ => to.to_owned(),
    }
}

/// `ALTER … RENAME TO`: the new bare name, for every kind.
pub(super) fn rename_sql(o: &ObjectRef, to: &str) -> String {
    let bare = match o.kind {
        ObjectKind::Function | ObjectKind::Procedure => routine_parts(to).0,
        ObjectKind::Trigger => trigger_parts(to).0,
        _ => to,
    };
    format!(
        "ALTER {} {} RENAME TO {}",
        o.kind.keyword(),
        qref(o),
        ident(bare)
    )
}

/// `GRANT … ON [FUNCTION | PROCEDURE | SEQUENCE] …`; the grantee `PUBLIC` bare.
fn grants(o: &ObjectRef, list: &[Grant]) -> Vec<String> {
    let what = match o.kind {
        ObjectKind::Function => "FUNCTION ",
        ObjectKind::Procedure => "PROCEDURE ",
        ObjectKind::Sequence => "SEQUENCE ",
        ObjectKind::Type => "TYPE ",
        _ => "",
    };
    list.iter()
        .filter_map(|g| {
            let privs: Vec<&str> = g
                .privileges
                .iter()
                .map(String::as_str)
                .filter(|p| p.bytes().all(|b| b.is_ascii_alphabetic() || b == b' '))
                .collect();
            if privs.is_empty() {
                return None;
            }
            let to = if g.user == "PUBLIC" {
                "PUBLIC".to_owned()
            } else {
                ident(&g.user)
            };
            Some(format!(
                "GRANT {} ON {what}{} TO {to}{}",
                privs.join(", "),
                qref(o),
                if g.grant_option {
                    " WITH GRANT OPTION"
                } else {
                    ""
                }
            ))
        })
        .collect()
}

/// The plan that turns `old` into `new` on PostgreSQL. `target` is the draft's
/// object with its name normalized.
pub(super) fn plan(
    old: Option<&ObjectDefinition>,
    new: &ObjectDraft,
    mut target: ObjectRef,
) -> Res<ChangePlan> {
    if let Properties::Trigger(tr) = &new.props {
        // `audit on orders`, whether the name was typed with its table or not.
        let bare = trigger_parts(&target.name).0.to_owned();
        target.name = format!("{bare} on {}", tr.table.trim());
    }
    let mut p = match (&new.props, old.map(|o| &o.props)) {
        (Properties::View(n), None) => view(target, None, n),
        (Properties::View(n), Some(Properties::View(o))) => {
            view(target, Some((old.expect("old"), o)), n)
        }
        (Properties::MaterializedView(n), None) => matview(target, None, n),
        (Properties::MaterializedView(n), Some(Properties::MaterializedView(o))) => {
            matview(target, Some((old.expect("old"), o)), n)
        }
        (Properties::Trigger(n), None) => trigger(target, None, n),
        (Properties::Trigger(n), Some(Properties::Trigger(o))) => {
            trigger(target, Some((old.expect("old"), o)), n)
        }
        (Properties::Sequence(n), None) => super::sequence(F, target, None, n),
        (Properties::Sequence(n), Some(Properties::Sequence(o))) => {
            super::sequence(F, target, Some((old.expect("old"), o)), n)
        }
        (Properties::Source(n), None) => source(target, None, n),
        (Properties::Source(n), Some(Properties::Source(o))) => {
            source(target, Some((old.expect("old"), o)), n)
        }
        _ => Err(format!(
            "PostgreSQL has no {} here",
            new.object.kind.label()
        )),
    }?;
    p.atomic = true;
    if p.previous.is_none() {
        p.previous = old.map(|o| o.object.clone());
    }
    Ok(p)
}

// Views.

fn view_sql(t: &ObjectRef, v: &ViewProps, or_replace: bool) -> Res<String> {
    let check = match v.check {
        ViewCheck::None => "",
        ViewCheck::Cascaded => "\nWITH CASCADED CHECK OPTION",
        ViewCheck::Local => "\nWITH LOCAL CHECK OPTION",
        ViewCheck::ReadOnly => return Err("PostgreSQL views have no READ ONLY option".into()),
    };
    let columns = fragment(F, "Columns", &v.columns)?;
    Ok(format!(
        "CREATE {}VIEW {}{} AS\n{}{check}",
        if or_replace { "OR REPLACE " } else { "" },
        qref(t),
        if columns.is_empty() {
            String::new()
        } else {
            format!(" ({columns})")
        },
        body_text(&v.query, false)
    ))
}

fn view(
    t: ObjectRef,
    old: Option<(&ObjectDefinition, &ViewProps)>,
    n: &ViewProps,
) -> Res<ChangePlan> {
    let mut b = Builder::new(F, t.clone(), None);
    b.plan.body = n.query.clone();
    let Some((def, o)) = old else {
        b.step(StepKind::Create, "", vec![view_sql(&t, n, false)?]);
        return Ok(b.done(Changes::default()));
    };
    let mut ch = Changes::default();
    ch.cmp("Name", &def.object.name, &t.name);
    ch.cmp("Check option", &o.check, &n.check);
    ch.cmp("Columns", &o.columns, &n.columns);
    ch.cmp("Query", &o.query, &n.query);
    if ch.has("Name") {
        b.step(
            StepKind::Rename,
            format!("Rename {} to {}", def.object.name, t.name),
            vec![rename_sql(&def.object, &t.name)],
        );
    }
    if ch.without(&["Name"]) {
        b.step(
            StepKind::Replace,
            format!(
                "Replace {} in one statement: grants are kept (columns can only be added at \
                 the end)",
                t.name
            ),
            vec![view_sql(&t, n, true)?],
        );
    }
    Ok(b.done(ch))
}

// Materialized views.

fn matview_sql(t: &ObjectRef, v: &MatViewProps) -> String {
    format!(
        "CREATE MATERIALIZED VIEW {} AS\n{}{}",
        qref(t),
        body_text(&v.query, false),
        if v.build_deferred {
            "\nWITH NO DATA"
        } else {
            ""
        }
    )
}

fn matview(
    t: ObjectRef,
    old: Option<(&ObjectDefinition, &MatViewProps)>,
    n: &MatViewProps,
) -> Res<ChangePlan> {
    let mut b = Builder::new(F, t.clone(), None);
    b.plan.body = n.query.clone();
    let Some((def, o)) = old else {
        b.step(StepKind::Create, "", vec![matview_sql(&t, n)]);
        return Ok(b.done(Changes::default()));
    };
    let mut ch = Changes::default();
    ch.cmp("Name", &def.object.name, &t.name);
    ch.cmp("Query", &o.query, &n.query);
    if ch.has("Query") {
        b.step(
            StepKind::Swap,
            format!(
                "Drop {} and create it again in one transaction (rebuilds its data)",
                def.object.name
            ),
            vec![
                format!("DROP MATERIALIZED VIEW {}", qref(&def.object)),
                matview_sql(&t, n),
            ],
        );
        b.step(
            StepKind::Grants,
            format!("Grant again what {} had", def.object.name),
            grants(&t, &def.grants),
        );
    } else if ch.has("Name") {
        b.step(
            StepKind::Rename,
            format!("Rename {} to {}", def.object.name, t.name),
            vec![rename_sql(&def.object, &t.name)],
        );
    }
    Ok(b.done(ch))
}

// Triggers.

fn trigger_sql(t: &ObjectRef, schema: &str, tr: &TriggerProps) -> Res<Vec<String>> {
    if tr.order.as_ref().is_some_and(|(_, o)| !o.trim().is_empty()) {
        return Err("PostgreSQL fires triggers of the same event in name order".into());
    }
    let name = trigger_parts(&t.name).0;
    let table = format!("{}.{}", ident(schema), ident(tr.table.trim()));
    let mut events = Vec::new();
    for e in &tr.events {
        if *e == TriggerEvent::Update && !tr.update_columns.is_empty() {
            let cols: Vec<String> = tr.update_columns.iter().map(|c| ident(c)).collect();
            events.push(format!("UPDATE OF {}", cols.join(", ")));
        } else {
            events.push(e.sql().to_owned());
        }
    }
    let row = tr.for_each_row || tr.timing == Timing::InsteadOf;
    let mut s = format!(
        "CREATE TRIGGER {}\n{} {} ON {table}\nFOR EACH {}\n",
        ident(name),
        tr.timing.sql(),
        events.join(" OR "),
        if row { "ROW" } else { "STATEMENT" }
    );
    let when = fragment(F, "When", &tr.when)?;
    if !when.is_empty() {
        s.push_str(&format!("WHEN ({when})\n"));
    }
    let call = fragment(F, "Executes", &body_text(&tr.body, false))?.to_owned();
    let call = if call.ends_with(')') {
        call
    } else {
        format!("{call}()")
    };
    s.push_str(&format!("EXECUTE FUNCTION {call}"));
    let mut out = vec![s];
    if !tr.enabled {
        out.push(format!(
            "ALTER TABLE {table} DISABLE TRIGGER {}",
            ident(name)
        ));
    }
    Ok(out)
}

fn trigger(
    t: ObjectRef,
    old: Option<(&ObjectDefinition, &TriggerProps)>,
    n: &TriggerProps,
) -> Res<ChangePlan> {
    if !n.table_schema.is_empty() && n.table_schema != t.schema {
        return Err("a PostgreSQL trigger lives in its table's schema".into());
    }
    let mut b = Builder::new(F, t.clone(), None);
    b.plan.body = n.body.clone();
    let schema = t.schema.clone();
    let Some((def, o)) = old else {
        b.step(StepKind::Create, "", trigger_sql(&t, &schema, n)?);
        return Ok(b.done(Changes::default()));
    };
    let mut ch = Changes::default();
    ch.cmp("Name", &def.object.name, &t.name);
    ch.cmp(
        "Table",
        &(&o.table, &o.table_schema),
        &(&n.table, &n.table_schema),
    );
    ch.cmp("Timing", &o.timing, &n.timing);
    ch.cmp("Event", &o.events, &n.events);
    ch.cmp("Update of", &o.update_columns, &n.update_columns);
    ch.cmp("For each row", &o.for_each_row, &n.for_each_row);
    ch.cmp("When", &o.when, &n.when);
    ch.cmp("Order", &o.order, &n.order);
    ch.cmp("Enabled", &o.enabled, &n.enabled);
    ch.cmp("Executes", &o.body, &n.body);
    if ch.0.is_empty() {
        return Ok(b.done(ch));
    }
    if ch.without(&["Name", "Enabled"]) {
        let mut statements = vec![format!("DROP TRIGGER {}", qref(&def.object))];
        statements.extend(trigger_sql(&t, &schema, n)?);
        b.step(
            StepKind::Swap,
            format!(
                "Drop {} and create it again in one transaction",
                trigger_parts(&def.object.name).0
            ),
            statements,
        );
        return Ok(b.done(ch));
    }
    if ch.has("Name") {
        b.step(
            StepKind::Rename,
            format!(
                "Rename {} to {}",
                trigger_parts(&def.object.name).0,
                trigger_parts(&t.name).0
            ),
            vec![rename_sql(&def.object, &t.name)],
        );
    }
    if ch.has("Enabled") {
        b.step(
            StepKind::Alter,
            "",
            vec![format!(
                "ALTER TABLE {}.{} {} TRIGGER {}",
                ident(&schema),
                ident(n.table.trim()),
                if n.enabled { "ENABLE" } else { "DISABLE" },
                ident(trigger_parts(&t.name).0)
            )],
        );
    }
    Ok(b.done(ch))
}

// Functions, procedures, types and the triggers the form cannot hold.

/// The kind word a source must start with.
fn source_kind(kind: ObjectKind) -> Option<&'static str> {
    match kind {
        ObjectKind::Function => Some("FUNCTION"),
        ObjectKind::Procedure => Some("PROCEDURE"),
        ObjectKind::Type => Some("TYPE"),
        ObjectKind::Trigger => Some("TRIGGER"),
        _ => None,
    }
}

/// `'a', 'b'` of `TYPE t AS ENUM ('a', 'b')`; `None` for other types.
fn enum_labels(spec: &str) -> Option<Vec<String>> {
    let upper = spec.to_ascii_uppercase();
    let at = upper.find("AS ENUM")?;
    let rest = &spec[at + 7..];
    let inner = &rest[rest.find('(')? + 1..rest.rfind(')')?];
    let mut out = Vec::new();
    let mut chars = inner.chars().peekable();
    while let Some(c) = chars.next() {
        if c != '\'' {
            continue;
        }
        let mut label = String::new();
        loop {
            match chars.next()? {
                '\'' if chars.peek() == Some(&'\'') => {
                    chars.next();
                    label.push('\'');
                }
                '\'' => break,
                c => label.push(c),
            }
        }
        out.push(label);
    }
    Some(out)
}

fn source(
    t: ObjectRef,
    old: Option<(&ObjectDefinition, &SourceProps)>,
    n: &SourceProps,
) -> Res<ChangePlan> {
    let want = source_kind(t.kind)
        .ok_or_else(|| format!("a {} is not edited as source", t.kind.label()))?;
    let spec = body_text(&n.spec, false);
    // A domain is listed and edited with the types.
    let h = pg_header(&spec)
        .filter(|h| h.kind == want || (want == "TYPE" && h.kind == "DOMAIN"))
        .ok_or_else(|| match want {
            "TYPE" => "the source must start with TYPE or DOMAIN and a name".to_owned(),
            _ => format!("the source must start with {want} and a name"),
        })?;
    if h.schema.as_ref().is_some_and(|s| *s != t.schema) {
        return Err(format!(
            "the source names schema {}: create it from that schema",
            h.schema.as_deref().unwrap_or_default()
        ));
    }
    let name = match (&h.args, &h.table) {
        (Some(args), _) => format!(
            "{}({})",
            h.name,
            pg_arg_types(args, t.kind == ObjectKind::Procedure)
        ),
        (None, Some((_, table))) => format!("{} on {table}", h.name),
        (None, None) => h.name.clone(),
    };
    let target = ObjectRef { name, ..t };
    let mut b = Builder::new(F, target.clone(), None);
    b.plan.source_lines = true;
    b.plan.body = spec.clone();
    let Some((def, o)) = old else {
        b.step(StepKind::Create, "", vec![format!("CREATE {spec}")]);
        return Ok(b.done(Changes::default()));
    };
    let mut ch = Changes::default();
    ch.cmp("Source", &body_text(&o.spec, false), &spec);
    if ch.0.is_empty() {
        return Ok(b.done(ch));
    }
    let before = pg_header(&body_text(&o.spec, false));
    let same = |f: &dyn Fn(&super::super::parse::PgHeader) -> String| {
        before.as_ref().is_some_and(|x| f(x) == f(&h))
    };
    let collapse = |s: &str| {
        s.split_whitespace()
            .collect::<Vec<_>>()
            .join(" ")
            .to_lowercase()
    };
    let routine = matches!(target.kind, ObjectKind::Function | ObjectKind::Procedure);
    let identity = same(&|x| x.name.clone())
        && same(&|x| collapse(x.args.as_deref().unwrap_or_default()))
        && same(&|x| collapse(&x.returns));
    if routine && identity {
        b.step(
            StepKind::Replace,
            format!(
                "Replace the {} in one statement: grants are kept",
                target.kind.label()
            ),
            vec![format!("CREATE OR REPLACE {spec}")],
        );
        return Ok(b.done(ch));
    }
    if target.kind == ObjectKind::Type
        && same(&|x| x.name.clone())
        && let (Some(was), Some(now)) = (enum_labels(&o.spec), enum_labels(&spec))
        && now.len() > was.len()
        && now.starts_with(&was)
    {
        let q = qref(&target);
        let adds = now[was.len()..]
            .iter()
            .map(|l| format!("ALTER TYPE {q} ADD VALUE {}", super::lit(F, l)))
            .collect();
        b.step(StepKind::Alter, "Add the new values at the end", adds);
        return Ok(b.done(ch));
    }
    if let (Some(was), Some(now)) = (pg_domain(&o.spec), pg_domain(&spec))
        && let Some(alters) = domain_alters(&qref(&target), &was, &now)
    {
        if !same(&|x| x.name.clone()) {
            b.step(
                StepKind::Rename,
                format!("Rename {} to {}", def.object.name, target.name),
                vec![rename_sql(&def.object, &target.name)],
            );
        }
        b.step(
            StepKind::Alter,
            "Change the domain in place: the columns using it keep it",
            alters,
        );
        return Ok(b.done(ch));
    }
    let what = if routine {
        "The signature or the return type changed, so"
    } else {
        "PostgreSQL cannot change it in place, so"
    };
    b.step(
        StepKind::Swap,
        format!(
            "{what} drop it and create it again in one transaction (fails while other \
             objects depend on it)"
        ),
        vec![
            format!("DROP {} {}", def.object.kind.keyword(), qref(&def.object)),
            format!("CREATE {spec}"),
        ],
    );
    b.step(
        StepKind::Grants,
        format!("Grant again what {} had", def.object.name),
        grants(&target, &def.grants),
    );
    Ok(b.done(ch))
}

/// White space collapsed, for comparing what was written.
fn squeeze(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// `ALTER DOMAIN` statements turning `was` into `now`: default, `NOT NULL` and checks
/// change in place (a changed check is dropped and added again). `None` when the base
/// type or the collation changed, or a check without a name went, which only a drop
/// and create can do.
fn domain_alters(q: &str, was: &PgDomain, now: &PgDomain) -> Option<Vec<String>> {
    let collation = |d: &PgDomain| d.collate.as_deref().map(squeeze);
    if squeeze(&was.base).to_lowercase() != squeeze(&now.base).to_lowercase()
        || collation(was) != collation(now)
    {
        return None;
    }
    let same = |a: &(Option<String>, String), b: &(Option<String>, String)| {
        a.0 == b.0 && squeeze(&a.1) == squeeze(&b.1)
    };
    let mut out = Vec::new();
    for old in &was.checks {
        if now.checks.iter().any(|n| same(old, n)) {
            continue;
        }
        out.push(format!(
            "ALTER DOMAIN {q} DROP CONSTRAINT {}",
            ident(old.0.as_deref()?)
        ));
    }
    if was.default.as_deref().map(squeeze) != now.default.as_deref().map(squeeze) {
        out.push(match &now.default {
            Some(d) => format!("ALTER DOMAIN {q} SET DEFAULT {}", d.trim()),
            None => format!("ALTER DOMAIN {q} DROP DEFAULT"),
        });
    }
    if was.not_null != now.not_null {
        let verb = if now.not_null { "SET" } else { "DROP" };
        out.push(format!("ALTER DOMAIN {q} {verb} NOT NULL"));
    }
    for new in &now.checks {
        if was.checks.iter().any(|o| same(o, new)) {
            continue;
        }
        let name = new
            .0
            .as_deref()
            .map(|n| format!("CONSTRAINT {} ", ident(n)))
            .unwrap_or_default();
        out.push(format!("ALTER DOMAIN {q} ADD {name}{}", new.1.trim()));
    }
    Some(out)
}

/// A new object's starting draft: the source-first kinds start from a skeleton.
pub(super) fn template(kind: ObjectKind) -> Option<Properties> {
    Some(match kind {
        ObjectKind::View => Properties::View(ViewProps {
            query: "SELECT 1 AS one".into(),
            ..ViewProps::default()
        }),
        ObjectKind::MaterializedView => Properties::MaterializedView(MatViewProps {
            query: "SELECT 1 AS one".into(),
            ..MatViewProps::default()
        }),
        ObjectKind::Function => Properties::Source(SourceProps {
            spec: "FUNCTION new_function()\nRETURNS integer\nLANGUAGE plpgsql\nAS $$\nBEGIN\n  \
                   RETURN 0;\nEND;\n$$"
                .into(),
            body: String::new(),
        }),
        ObjectKind::Procedure => Properties::Source(SourceProps {
            spec: "PROCEDURE new_procedure()\nLANGUAGE plpgsql\nAS $$\nBEGIN\n  NULL;\nEND;\n$$"
                .into(),
            body: String::new(),
        }),
        ObjectKind::Type => Properties::Source(SourceProps {
            spec: "TYPE new_type AS ENUM ('one', 'two')".into(),
            body: String::new(),
        }),
        ObjectKind::Trigger => Properties::Trigger(TriggerProps {
            events: vec![TriggerEvent::Insert],
            for_each_row: true,
            enabled: true,
            ..TriggerProps::default()
        }),
        ObjectKind::Sequence => Properties::Sequence(SequenceProps {
            start: "1".into(),
            increment: "1".into(),
            ..SequenceProps::default()
        }),
        _ => return None,
    })
}
