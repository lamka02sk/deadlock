//! Server configuration on PostgreSQL: `pg_settings`, with values that count bytes or
//! seconds converted from the setting's own unit (`8kB`, `min`); changes with `ALTER
//! SYSTEM SET` / `RESET`, then `pg_reload_conf()`. Settings whose context is
//! `postmaster` apply at the next restart.

use std::collections::{HashMap, HashSet};

use tokio_postgres::Client;

use super::{col, texts};
use crate::config::{
    Applied, Applies, ConfigChange, ConfigParam, Scope, ServerConfig, Source, Unit, ValueType,
    postgres_category,
};
use crate::driver::Result;

/// `8kB` → bytes × 8192; `min` → seconds × 60; `ms` and the rest stay as they are.
fn unit(text: &str) -> Option<(Unit, i128)> {
    let digits: String = text.chars().take_while(char::is_ascii_digit).collect();
    let n: i128 = if digits.is_empty() {
        1
    } else {
        digits.parse().ok()?
    };
    let base = match &text[digits.len()..] {
        "B" => (Unit::Bytes, 1),
        "kB" => (Unit::Bytes, 1 << 10),
        "MB" => (Unit::Bytes, 1 << 20),
        "GB" => (Unit::Bytes, 1 << 30),
        "s" => (Unit::Seconds, 1),
        "min" => (Unit::Seconds, 60),
        "h" => (Unit::Seconds, 3600),
        "d" => (Unit::Seconds, 86_400),
        _ => return None,
    };
    Some((base.0, base.1 * n))
}

/// `value` × `factor` when both are whole numbers, else `value`.
fn scaled(value: Option<String>, factor: i128) -> Option<String> {
    let v = value?;
    Some(match v.parse::<i128>() {
        Ok(n) if factor != 1 => n.saturating_mul(factor).to_string(),
        _ => v,
    })
}

pub(super) async fn read(c: &Client) -> Result<ServerConfig> {
    let rows = texts(
        c,
        "SELECT name::text, setting, unit, category, short_desc, extra_desc, context, vartype, \
           source, min_val, max_val, array_to_string(enumvals, chr(1)), boot_val, sourcefile, \
           pending_restart \
         FROM pg_settings ORDER BY name",
        &[],
    )
    .await?;
    // The file values waiting for a restart: readable by superusers only.
    let file: HashMap<String, String> = texts(
        c,
        "SELECT name::text, setting FROM pg_file_settings WHERE NOT applied AND error IS NULL",
        &[],
    )
    .await
    .map(|rows| rows.iter().map(|r| (col(r, 0), col(r, 1))).collect())
    .unwrap_or_default();
    let who = texts(
        c,
        "SELECT rolsuper::text, CASE WHEN rolsuper \
           OR pg_has_role(current_user, 'pg_read_all_settings', 'MEMBER') \
           THEN current_setting('config_file') END FROM pg_roles WHERE rolname = current_user",
        &[],
    )
    .await?;
    let who = who.first().cloned().unwrap_or_default();
    let superuser = col(&who, 0) == "true";
    // PostgreSQL 15 and later: ALTER SYSTEM can be granted setting by setting.
    let settable: Option<HashSet<String>> = if superuser {
        None
    } else {
        texts(
            c,
            "SELECT name::text FROM pg_settings \
             WHERE has_parameter_privilege(name, 'ALTER SYSTEM')",
            &[],
        )
        .await
        .ok()
        .map(|rows| rows.iter().map(|r| col(r, 0)).collect::<HashSet<_>>())
        .filter(|s| !s.is_empty())
    };
    let params = rows.iter().map(|r| param(r, &file)).collect();
    Ok(ServerConfig {
        params,
        config_file: who.get(1).cloned().flatten().filter(|f| !f.is_empty()),
        persist: true,
        read_only: (!superuser && settable.is_none()).then(|| {
            "Changing server settings needs a superuser (or, on PostgreSQL 15 and later, \
             ALTER SYSTEM granted on each setting): the values are shown only."
                .to_owned()
        }),
        restart_read_only: None,
        backslash_escapes: false,
        oracle: false,
        redis: false,
        postgres: true,
        container: None,
        settable,
    })
}

/// One `pg_settings` row as a [`ConfigParam`].
fn param(r: &[Option<String>], file: &HashMap<String, String>) -> ConfigParam {
    let name = col(r, 0);
    let vartype = col(r, 7);
    let (unit, factor) = match unit(&col(r, 2)) {
        Some((u, f)) if vartype == "integer" => (Some(u), f),
        _ => (None, 1),
    };
    let mut p = ConfigParam::new(&name, scaled(r.get(1).cloned().flatten(), factor));
    p.category = postgres_category(&col(r, 3));
    p.description = match (r.get(4).cloned().flatten(), r.get(5).cloned().flatten()) {
        (Some(a), Some(b)) => Some(format!("{a} {b}")),
        (a, b) => a.or(b),
    };
    let raw_unit = col(r, 2);
    if unit.is_none() && !raw_unit.is_empty() {
        // `ms` and other units the editor does not scale: say which.
        p.description = Some(format!(
            "{} (in {raw_unit})",
            p.description.unwrap_or_default()
        ));
    }
    p.value_type = match vartype.as_str() {
        "bool" => ValueType::Boolean,
        "integer" => ValueType::Integer,
        "real" => ValueType::Float,
        "enum" => ValueType::Enum(
            col(r, 11)
                .split('\u{1}')
                .filter(|v| !v.is_empty())
                .map(str::to_owned)
                .collect(),
        ),
        _ => ValueType::Text,
    };
    if p.value_type == ValueType::Boolean {
        p.value = p.value.map(|v| v.to_ascii_uppercase());
    }
    p.unit = unit;
    p.block = (unit == Some(Unit::Bytes) && factor > 1).then(|| u64::try_from(factor).unwrap_or(1));
    p.min = scaled(r.get(9).cloned().flatten(), factor);
    p.max = scaled(r.get(10).cloned().flatten(), factor);
    p.default = scaled(r.get(12).cloned().flatten(), factor);
    if p.value_type == ValueType::Boolean {
        p.default = p.default.map(|v| v.to_ascii_uppercase());
    }
    p.source = match col(r, 8).as_str() {
        "default" => Source::Default,
        "configuration file" => Source::ConfigFile(r.get(13).cloned().flatten()),
        "command line" | "environment variable" => Source::CommandLine,
        "override" => Source::Auto,
        other => Source::Other(other.to_owned()),
    };
    let context = col(r, 6);
    p.applies = match context.as_str() {
        "internal" => Applies::Fixed,
        "postmaster" => Applies::Restart,
        _ => Applies::Now,
    };
    // `backend`: sessions that start after the change.
    p.deferred = matches!(context.as_str(), "backend" | "superuser-backend");
    p.scope = Some(match context.as_str() {
        "user" | "superuser" => Scope::GlobalAndSession,
        _ => Scope::GlobalOnly,
    });
    if col(r, 14) == "true" {
        p.persisted = Some(
            file.get(&name)
                .map(|v| scaled(Some(v.clone()), factor).unwrap_or_default())
                .unwrap_or_else(|| "a new value (see the config file)".into()),
        );
    }
    p
}

/// Runs each change's statement in order and stops at the first error; then reloads
/// the configuration so what can apply now does.
pub(super) async fn apply(
    c: &Client,
    cfg: &ServerConfig,
    changes: &[ConfigChange],
) -> Result<Applied> {
    let mut applied = Applied {
        done: changes.len(),
        error: None,
    };
    for (i, ch) in changes.iter().enumerate() {
        let outcome = match cfg.statements(ch) {
            Ok(sql) => {
                let mut r = Ok(());
                for s in sql {
                    if let Err(e) = c.batch_execute(&s).await {
                        r = Err(super::error_text(&e));
                        break;
                    }
                }
                r
            }
            Err(e) => Err(e),
        };
        if let Err(e) = outcome {
            applied = Applied {
                done: i,
                error: Some(format!("{}: {e}", ch.name)),
            };
            break;
        }
    }
    if applied.done > 0
        && let Some(t) = cfg.trailer(changes)
    {
        match c.batch_execute(t).await {
            // The server signals every session to reload; give this one a moment, so
            // the screen reads the new values back.
            Ok(()) => tokio::time::sleep(std::time::Duration::from_millis(200)).await,
            Err(e) if applied.error.is_none() => {
                applied.error = Some(format!(
                    "reloading the configuration: {}",
                    super::error_text(&e)
                ));
            }
            Err(_) => {}
        }
    }
    Ok(applied)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{ConfigChange, Mode, NewValue};

    fn row(v: &[&str]) -> Vec<Option<String>> {
        v.iter()
            .map(|s| (!s.is_empty()).then(|| (*s).to_owned()))
            .collect()
    }

    #[test]
    fn settings_scale_to_bytes_and_back() {
        let shared = row(&[
            "shared_buffers",
            "16384",
            "8kB",
            "Resource Usage / Memory",
            "Sets the number of shared memory buffers.",
            "",
            "postmaster",
            "integer",
            "configuration file",
            "16",
            "1073741823",
            "",
            "1024",
            "/etc/postgresql.conf",
            "false",
        ]);
        let p = param(&shared, &HashMap::new());
        assert_eq!(p.value.as_deref(), Some("134217728"));
        assert_eq!(p.default.as_deref(), Some("8388608"));
        assert_eq!(p.unit, Some(Unit::Bytes));
        assert_eq!(p.block, Some(8192));
        assert_eq!(p.applies, Applies::Restart);
        assert_eq!(p.display(p.value.as_deref()), "128MB");
        let cfg = ServerConfig {
            params: vec![p],
            postgres: true,
            persist: true,
            ..ServerConfig::default()
        };
        let set = |v: &str| ConfigChange {
            name: "shared_buffers".into(),
            value: NewValue::Set(v.into()),
            mode: Mode::Persist,
        };
        assert_eq!(
            cfg.statements(&set("268435456")).unwrap(),
            ["ALTER SYSTEM SET shared_buffers = '256MB'"]
        );
        assert!(cfg.statements(&set("1000")).is_err());
        assert_eq!(
            cfg.statements(&ConfigChange {
                value: NewValue::Default,
                ..set("")
            })
            .unwrap(),
            ["ALTER SYSTEM RESET shared_buffers"]
        );
        assert_eq!(cfg.trailer(&[set("8192")]), Some("SELECT pg_reload_conf()"));
        let naptime = row(&[
            "autovacuum_naptime",
            "1",
            "min",
            "Autovacuum",
            "",
            "",
            "sighup",
            "integer",
            "default",
            "1",
            "2147483",
            "",
            "60",
            "",
            "false",
        ]);
        let p = param(&naptime, &HashMap::new());
        assert_eq!(p.value.as_deref(), Some("60"));
        assert_eq!(p.unit, Some(Unit::Seconds));
        let on = row(&[
            "jit",
            "on",
            "",
            "Query Tuning",
            "",
            "",
            "user",
            "bool",
            "default",
            "",
            "",
            "",
            "on",
            "",
            "false",
        ]);
        let p = param(&on, &HashMap::new());
        assert_eq!(p.value.as_deref(), Some("ON"));
        assert!(!p.is_modified());
        assert_eq!(p.category, crate::config::Category::Optimizer);
    }
}
