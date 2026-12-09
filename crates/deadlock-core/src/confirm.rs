//! When a run must be confirmed first: dangerous statements everywhere, changes on
//! production, implicit commits of an open transaction. The desktop's query tabs and
//! the phone server ask by the same rule.

use serde::{Deserialize, Serialize};

use crate::classify::{Kind, Statement};

/// What a run asks about: the concerns, the statements they are about, and whether
/// one of them is dangerous (the dialog's action turns red and Enter does not run it).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Concerns {
    pub text: String,
    pub statements: Vec<String>,
    pub danger: bool,
}

/// Why a run needs confirming, as the prompt's detail; `None` when it runs straight
/// away. Writes on a read-only connection are left out: the driver refuses them.
pub fn concerns(
    texts: &[String],
    statements: &[Statement],
    production: bool,
    read_only: bool,
    tx_open: bool,
    manual: bool,
    ask_danger: bool,
) -> Option<Concerns> {
    let mut found = Concerns::default();
    let add = |found: &mut Concerns, line: String, shown: &String| {
        if !found.text.split("\n\n").any(|l| l == line) {
            if !found.text.is_empty() {
                found.text.push_str("\n\n");
            }
            found.text.push_str(&line);
        }
        if !found.statements.contains(shown) {
            found.statements.push(shown.clone());
        }
    };
    // In Manual mode a write earlier in the run opens a transaction too.
    let mut open = tx_open;
    for (text, s) in texts.iter().zip(statements) {
        if read_only && s.changes() {
            continue;
        }
        let shown = excerpt(text);
        if let Some(d) = s.danger.filter(|_| ask_danger) {
            found.danger = true;
            add(&mut found, format!("{d}."), &shown);
        } else if production && s.changes() {
            let what = if s.kind == Kind::Ddl {
                "the schema"
            } else {
                "data"
            };
            add(
                &mut found,
                format!("Changes {what} on a production connection."),
                &shown,
            );
        }
        if open && s.implicit_commit {
            add(
                &mut found,
                format!(
                    "{} commits the open transaction first: its changes become permanent and \
                     can no longer be rolled back.",
                    s.verb
                ),
                &shown,
            );
            open = false;
        }
        open |= manual && s.kind == Kind::Write;
    }
    (!found.text.is_empty()).then_some(found)
}

/// A statement as a prompt shows it: up to 400 characters.
pub fn excerpt(text: &str) -> String {
    match text.char_indices().nth(400) {
        Some((i, _)) => format!("{}…", &text[..i]),
        None => text.to_owned(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::classify::classify;
    use crate::connection::Engine;

    fn ask(
        texts: &[&str],
        production: bool,
        read_only: bool,
        tx_open: bool,
        manual: bool,
    ) -> Option<String> {
        let texts: Vec<String> = texts.iter().map(|t| (*t).to_owned()).collect();
        let statements: Vec<_> = texts.iter().map(|t| classify(t, Engine::Mysql)).collect();
        concerns(
            &texts,
            &statements,
            production,
            read_only,
            tx_open,
            manual,
            true,
        )
        .map(|c| {
            format!(
                "{}\n--\n{}\n--\n{}",
                c.text,
                c.statements.join("\n"),
                c.danger
            )
        })
    }

    #[test]
    fn runs_ask_only_when_they_must() {
        // Reads and safe writes outside production run straight away.
        assert_eq!(
            ask(
                &["SELECT 1", "UPDATE t SET a = 1 WHERE id = 2"],
                false,
                false,
                false,
                false
            ),
            None
        );
        // Dangerous statements ask in every environment, showing the statement.
        let d = ask(&["DELETE FROM orders"], false, false, false, false).unwrap();
        assert!(
            d.contains("without WHERE") && d.ends_with("DELETE FROM orders\n--\ntrue"),
            "{d}"
        );
        assert!(ask(&["TRUNCATE t"], false, false, false, false).is_some());
        assert!(ask(&["DROP TABLE t"], false, false, false, false).is_some());
        // With the setting off they run; the caller keeps it on for Production.
        let texts = vec!["DELETE FROM orders".to_owned()];
        let st = vec![classify(&texts[0], Engine::Mysql)];
        assert!(concerns(&texts, &st, false, false, false, false, false).is_none());
        // Production asks before any change, not before reads.
        let d = ask(&["INSERT INTO t VALUES (1)"], true, false, false, false).unwrap();
        assert!(d.contains("production") && d.ends_with("false"), "{d}");
        // The same concern twice is said once; each statement is shown once.
        let d = ask(
            &["DELETE FROM a", "DELETE FROM b"],
            false,
            false,
            false,
            false,
        )
        .unwrap();
        assert_eq!(d.matches("without WHERE").count(), 1, "{d}");
        assert!(d.contains("DELETE FROM a\nDELETE FROM b"), "{d}");
        assert_eq!(
            ask(&["SELECT 1", "SHOW TABLES"], true, false, false, false),
            None
        );
        // Read-only connections refuse writes in the driver instead of asking.
        assert_eq!(ask(&["DELETE FROM t"], true, true, false, false), None);
    }

    #[test]
    fn implicit_commits_warn_inside_manual_transactions() {
        let warn = |texts: &[&str], open: bool, manual: bool| {
            ask(texts, false, false, open, manual)
                .is_some_and(|d| d.contains("commits the open transaction"))
        };
        assert!(warn(&["CREATE TABLE t2 (a INT)"], true, true));
        assert!(warn(&["LOCK TABLES t WRITE"], true, true));
        // A write earlier in the same run opens the transaction.
        assert!(warn(
            &["INSERT INTO t VALUES (1)", "ALTER TABLE t ADD b INT"],
            false,
            true
        ));
        assert!(!warn(&["CREATE TABLE t2 (a INT)"], false, true));
        assert!(!warn(
            &["INSERT INTO t VALUES (1)", "CREATE TABLE t2 (a INT)"],
            false,
            false
        ));
        assert!(!warn(&["CREATE TEMPORARY TABLE t2 (a INT)"], true, true));
    }

    #[test]
    fn an_excerpt_stops_at_400_characters() {
        assert_eq!(excerpt("SELECT 1"), "SELECT 1");
        let long = "é".repeat(450);
        assert_eq!(excerpt(&long), format!("{}…", "é".repeat(400)));
    }
}
