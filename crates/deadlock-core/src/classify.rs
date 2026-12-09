//! What a statement does, read from its keywords: whether it reads, writes or changes
//! the schema, whether it commits an open transaction on its own, and whether it is
//! dangerous enough to confirm first.
//!
//! Works on one statement as [`crate::split::split`] returns it. Comments and the
//! contents of strings and quoted names are ignored; only clauses outside parentheses
//! count, so a `WHERE` inside a subquery or a CTE is not the statement's own. Anything
//! not recognised is a [`Kind::Write`].

use std::fmt;

use crate::connection::Engine;
use crate::split::{
    Lexing, block_comment_end, executable_opener, line_end, q_quote_end, quoted_end,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    /// Reads data or session settings: `SELECT` (also `FOR UPDATE`), `SHOW`, `SET @x`.
    Read,
    /// Changes data, or may: DML, procedure calls, PL/SQL blocks, anything unknown.
    Write,
    /// Changes the schema, users or server settings: `CREATE`, `ALTER`, `GRANT`.
    Ddl,
    /// Transaction and lock control: `COMMIT`, `ROLLBACK`, `START TRANSACTION`.
    Transaction,
}

/// Statements asked about in every environment.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Danger {
    UpdateWithoutWhere,
    DeleteWithoutWhere,
    Truncate,
    Drop,
    /// Redis: the server flags the command `admin` or `@dangerous`.
    ServerFlagged,
}

impl fmt::Display for Danger {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::UpdateWithoutWhere => "UPDATE without WHERE changes every row of the table",
            Self::DeleteWithoutWhere => "DELETE without WHERE deletes every row of the table",
            Self::Truncate => "TRUNCATE deletes every row of the table",
            Self::Drop => "DROP deletes the object and everything in it",
            Self::ServerFlagged => {
                "The server flags this command as dangerous or administrative: it can delete \
                 data, change settings or stop the server"
            }
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Statement {
    pub kind: Kind,
    /// The statement's first keyword, upper case: `UPDATE`, `CREATE`.
    pub verb: String,
    pub danger: Option<Danger>,
    /// Commits an open transaction before it runs: MySQL's implicit-commit statements,
    /// Oracle DDL.
    pub implicit_commit: bool,
}

impl Statement {
    /// Whether it changes data or schema: refused on read-only connections, confirmed
    /// on production ones.
    pub fn changes(&self) -> bool {
        matches!(self.kind, Kind::Write | Kind::Ddl)
    }
}

/// Classifies one SQL statement for `engine` (MySQL, MariaDB or Oracle).
pub fn classify(text: &str, engine: Engine) -> Statement {
    classify_in(text, engine, Lexing::default())
}

/// [`classify`] for a MySQL / MariaDB session that lexes as `lexing` says.
pub fn classify_in(text: &str, engine: Engine, lexing: Lexing) -> Statement {
    let mysql = matches!(engine, Engine::Mysql | Engine::Mariadb);
    let pg = engine == Engine::Postgres;
    let words = words(text, mysql, pg, lexing);
    let Some((first, depth)) = words.first() else {
        return statement(Kind::Read, "", None, false);
    };
    // `(SELECT …) UNION (SELECT …)`: a query wrapped in parentheses.
    if *depth > 0 {
        let kind = if matches!(first.as_str(), "SELECT" | "WITH" | "VALUES" | "TABLE") {
            Kind::Read
        } else {
            Kind::Write
        };
        return statement(kind, first, None, false);
    }
    let top: Vec<&str> = words
        .iter()
        .filter(|(_, d)| *d == 0)
        .map(|(w, _)| w.as_str())
        .collect();
    if pg {
        // PostgreSQL's DDL is transactional: nothing commits on its own.
        let mut s = postgres(&top, &words);
        s.implicit_commit = false;
        return s;
    }
    of(&top, mysql)
}

/// PostgreSQL's own statements; the rest read as the other engines'. `all` holds the
/// words at every depth, for `EXPLAIN (ANALYZE) …`.
fn postgres(w: &[&str], all: &[(String, u32)]) -> Statement {
    use Kind::{Ddl, Read, Transaction, Write};
    let verb = w.first().copied().unwrap_or_default();
    let second = w.get(1).copied().unwrap_or_default();
    let has = |k: &str| w.contains(&k);
    let st = |kind| statement(kind, verb, None, false);
    // Settings that lift read-only mode or change how strings are read.
    let unsafe_setting = |names: &[&str]| {
        names.iter().any(|n| {
            matches!(
                *n,
                "DEFAULT_TRANSACTION_READ_ONLY"
                    | "TRANSACTION_READ_ONLY"
                    | "STANDARD_CONFORMING_STRINGS"
                    | "BACKSLASH_QUOTE"
                    | "ROLE"
                    | "AUTHORIZATION"
                    | "ALL"
            )
        })
    };
    match verb {
        "BEGIN" | "START" | "END" | "ABORT" | "COMMIT" | "ROLLBACK" | "SAVEPOINT" | "RELEASE"
        | "LOCK" => st(Transaction),
        "PREPARE" if second == "TRANSACTION" => st(Transaction),
        "SET" if second == "TRANSACTION" || second == "SESSION" && has("CHARACTERISTICS") => {
            let read_write = w.windows(2).any(|p| p == ["READ", "WRITE"]);
            st(if read_write { Write } else { Transaction })
        }
        "SET" | "RESET" if unsafe_setting(&w[1..]) => st(Write),
        "SET" | "RESET" | "SHOW" | "LISTEN" | "UNLISTEN" | "FETCH" | "MOVE" | "CLOSE"
        | "DECLARE" | "DEALLOCATE" => st(Read),
        "DISCARD" => st(Write),
        "DO" | "CALL" | "NOTIFY" | "REFRESH" => st(Write),
        "COPY" => st(if has("FROM") { Write } else { Read }),
        // `SELECT … INTO t` creates table t.
        "SELECT" if has("INTO") => st(Ddl),
        "EXPLAIN" if all.iter().any(|(x, d)| *d <= 1 && x == "ANALYZE") => {
            match w.iter().skip(1).position(|x| {
                matches!(
                    *x,
                    "SELECT"
                        | "INSERT"
                        | "UPDATE"
                        | "DELETE"
                        | "MERGE"
                        | "TABLE"
                        | "VALUES"
                        | "WITH"
                        | "CREATE"
                        | "EXECUTE"
                        | "DECLARE"
                )
            }) {
                Some(i) => postgres(&w[i + 1..], &[]),
                None => st(Read),
            }
        }
        "VACUUM" | "ANALYZE" | "CLUSTER" | "REINDEX" | "CHECKPOINT" | "SECURITY" | "REASSIGN"
        | "IMPORT" => st(Ddl),
        _ => of(w, false),
    }
}

fn statement(kind: Kind, verb: &str, danger: Option<Danger>, implicit_commit: bool) -> Statement {
    Statement {
        kind,
        verb: verb.to_owned(),
        danger,
        implicit_commit,
    }
}

/// Words at the statement's own level, starting with its verb.
fn of(w: &[&str], mysql: bool) -> Statement {
    use Kind::{Ddl, Read, Transaction, Write};
    let verb = w.first().copied().unwrap_or_default();
    let second = w.get(1).copied().unwrap_or_default();
    let has = |k: &str| w.contains(&k);
    // The statement inside `WITH …` or `EXPLAIN ANALYZE …`.
    let inner = || {
        w.iter().skip(1).position(|x| {
            matches!(
                *x,
                "SELECT"
                    | "INSERT"
                    | "UPDATE"
                    | "DELETE"
                    | "REPLACE"
                    | "MERGE"
                    | "TABLE"
                    | "VALUES"
            )
        })
    };
    let st = |kind, implicit| statement(kind, verb, None, implicit);
    match verb {
        "SELECT" | "VALUES" | "TABLE" => {
            let into_file = w
                .windows(2)
                .any(|p| p[0] == "INTO" && matches!(p[1], "OUTFILE" | "DUMPFILE"));
            st(if into_file { Write } else { Read }, false)
        }
        "WITH" => match inner() {
            Some(i) => of(&w[i + 1..], mysql),
            None => st(Write, false),
        },
        // MySQL's EXPLAIN ANALYZE runs the statement.
        "EXPLAIN" | "DESCRIBE" | "DESC" if has("ANALYZE") => match inner() {
            Some(i) => of(&w[i + 1..], mysql),
            None => st(Read, false),
        },
        "SHOW" | "EXPLAIN" | "DESCRIBE" | "DESC" | "HELP" | "USE" | "DO" | "PREPARE"
        | "DEALLOCATE" | "CHECKSUM" => st(Read, false),
        "ANALYZE" if mysql => match second {
            "TABLE" | "TABLES" | "NO_WRITE_TO_BINLOG" | "LOCAL" => st(Read, true),
            // MariaDB's ANALYZE runs the statement.
            _ => of(&w[1..], mysql),
        },
        "CHECK" if mysql => st(Read, true),
        "UPDATE" => statement(
            Write,
            verb,
            (!has("WHERE")).then_some(Danger::UpdateWithoutWhere),
            false,
        ),
        "DELETE" => statement(
            Write,
            verb,
            (!has("WHERE")).then_some(Danger::DeleteWithoutWhere),
            false,
        ),
        "TRUNCATE" => statement(Ddl, verb, Some(Danger::Truncate), true),
        "DROP" => statement(
            Ddl,
            verb,
            Some(Danger::Drop),
            !(mysql && second == "TEMPORARY"),
        ),
        "CREATE" => st(Ddl, !(mysql && second == "TEMPORARY")),
        "ALTER" if !mysql && second == "SESSION" => st(Read, false),
        "ALTER" if !mysql && second == "SYSTEM" => st(Ddl, false),
        "LOAD" if second == "DATA" || second == "XML" => st(Write, false),
        "ALTER" | "RENAME" | "GRANT" | "REVOKE" | "COMMENT" | "AUDIT" | "NOAUDIT" | "FLASHBACK"
        | "PURGE" | "ANALYZE" | "OPTIMIZE" | "REPAIR" | "FLUSH" | "RESET" | "INSTALL"
        | "UNINSTALL" | "CACHE" | "LOAD" | "CHANGE" | "STOP" | "IMPORT" => st(Ddl, true),
        "SET" if mysql => set(w),
        "SET" if second == "TRANSACTION" => {
            let read_write = w.windows(2).any(|p| p == ["READ", "WRITE"]);
            st(if read_write { Write } else { Transaction }, false)
        }
        "SET" => st(Read, false),
        // MariaDB's `BEGIN NOT ATOMIC` opens a compound statement.
        "BEGIN" if mysql && second != "NOT" => st(Transaction, true),
        "START" if mysql && second == "TRANSACTION" => st(Transaction, true),
        "START" if mysql => st(Ddl, true),
        "LOCK" | "UNLOCK" => st(Transaction, mysql),
        "COMMIT" | "ROLLBACK" | "SAVEPOINT" | "RELEASE" | "XA" => st(Transaction, false),
        // INSERT, REPLACE, MERGE, CALL, PL/SQL blocks, and anything unknown.
        _ => st(Write, false),
    }
}

/// MySQL `SET`: session settings are reads, except the ones that lift read-only mode,
/// change how the server reads quotes, end transactions or change the server. One
/// assignment of a list decides for all of it.
fn set(w: &[&str]) -> Statement {
    let names: Vec<&str> = w
        .iter()
        .map(|x| x.trim_start_matches('@').trim_matches(['`', '"']))
        .collect();
    let has = |k: &str| names.contains(&k);
    let verb = "SET";
    let commits = has("AUTOCOMMIT");
    if names.get(1) == Some(&"PASSWORD") {
        return statement(Kind::Ddl, verb, None, true);
    }
    if has("GLOBAL") || has("PERSIST") || has("PERSIST_ONLY") {
        return statement(Kind::Ddl, verb, None, commits);
    }
    // `sql_mode` and the client's character set decide where strings end: text checked
    // under the old ones would run under the new.
    if has("TRANSACTION_READ_ONLY")
        || has("TX_READ_ONLY")
        || names.windows(2).any(|p| p == ["READ", "WRITE"])
        || has("SQL_MODE")
        || unsafe_charset(&names)
    {
        return statement(Kind::Write, verb, None, commits);
    }
    // MariaDB's `SET STATEMENT var = x FOR <statement>` does what its statement does.
    if names.get(1) == Some(&"STATEMENT") {
        return match w.iter().position(|x| *x == "FOR") {
            Some(i) => of(&w[i + 1..], true),
            None => statement(Kind::Write, verb, None, false),
        };
    }
    if commits {
        return statement(Kind::Transaction, verb, None, true);
    }
    if names.get(1) == Some(&"TRANSACTION") {
        return statement(Kind::Transaction, verb, None, false);
    }
    statement(Kind::Read, verb, None, false)
}

/// A `SET NAMES`, `SET CHARACTER SET` or `character_set_client` that picks a client
/// character set other than these. In some others (GBK, SJIS, Big5) a multi-byte
/// character can end in the byte of `\`, so the server ends a string the lexer here
/// reads on; a quoted or unknown name counts as one of them.
fn unsafe_charset(names: &[&str]) -> bool {
    names.iter().enumerate().any(|(i, n)| {
        let named = matches!(*n, "NAMES" | "CHARSET" | "CHARACTER_SET_CLIENT")
            || (*n == "SET" && i > 0 && names[i - 1] == "CHARACTER");
        named
            && !matches!(
                names.get(i + 1).copied(),
                Some("UTF8MB4" | "UTF8MB3" | "UTF8" | "LATIN1" | "ASCII" | "BINARY")
            )
    })
}

/// The words outside strings and comments, upper case, each with its parenthesis
/// depth. MySQL's quoted names are words with their quotes, so they match no keyword.
/// MySQL `/*! … */` and MariaDB `/*M! … */` comments are code; `/*+ … */` hints are not.
fn words(text: &str, mysql: bool, pg: bool, lexing: Lexing) -> Vec<(String, u32)> {
    let b = text.as_bytes();
    let ident = |c: u8| {
        c.is_ascii_alphanumeric()
            || matches!(c, b'_' | b'$' | b'@')
            || c >= 0x80
            || !mysql && c == b'#'
    };
    let mut out = Vec::new();
    let mut depth = 0u32;
    let mut executable = false;
    let mut i = 0;
    while i < b.len() {
        let next = b.get(i + 1).copied();
        if pg && let Some((end, _)) = crate::split::pg_skip(text, i) {
            i = end;
            continue;
        }
        i = match b[i] {
            b'(' => {
                depth += 1;
                i + 1
            }
            b')' => {
                depth = depth.saturating_sub(1);
                i + 1
            }
            b'"' if mysql && lexing.ansi_quotes => quoted_name(text, i, depth, &mut out),
            b'`' if mysql => quoted_name(text, i, depth, &mut out),
            q @ (b'\'' | b'"') => quoted_end(b, i, mysql && lexing.escapes(q)),
            b'#' if mysql => line_end(b, i),
            b'-' if next == Some(b'-')
                && (!mysql
                    || b.get(i + 2)
                        .is_none_or(|c| c.is_ascii_whitespace() || c.is_ascii_control())) =>
            {
                line_end(b, i)
            }
            b'/' if next == Some(b'*') => match executable_opener(b, i).filter(|_| mysql) {
                Some(n) => {
                    executable = true;
                    i + n
                }
                None => block_comment_end(b, i),
            },
            b'*' if executable && next == Some(b'/') => {
                executable = false;
                i + 2
            }
            c if ident(c) => {
                let end = b[i..]
                    .iter()
                    .position(|&c| !ident(c))
                    .map_or(b.len(), |n| i + n);
                let word = text[i..end].to_ascii_uppercase();
                // Oracle `q'[…]'` and `nq'[…]'` strings.
                if !mysql
                    && !pg
                    && b.get(end) == Some(&b'\'')
                    && matches!(word.as_str(), "Q" | "NQ")
                {
                    q_quote_end(text, end - 1)
                } else {
                    out.push((word, depth));
                    end
                }
            }
            _ => i + 1,
        };
    }
    out
}

/// Pushes the quoted name at `i`, quotes kept; its end.
fn quoted_name(text: &str, i: usize, depth: u32, out: &mut Vec<(String, u32)>) -> usize {
    let end = quoted_end(text.as_bytes(), i, false);
    out.push((text[i..end].to_ascii_uppercase(), depth));
    end
}

#[cfg(test)]
mod tests {
    use super::*;

    fn my(text: &str) -> Statement {
        classify(text, Engine::Mysql)
    }

    fn ora(text: &str) -> Statement {
        classify(text, Engine::Oracle)
    }

    fn kind(text: &str) -> Kind {
        my(text).kind
    }

    #[test]
    fn reads() {
        for sql in [
            "SELECT * FROM t",
            "select 1",
            "SELECT * FROM t WHERE id = 1 FOR UPDATE",
            "SELECT * FROM t LOCK IN SHARE MODE",
            "SELECT a INTO @x FROM t",
            "SHOW TABLES",
            "DESCRIBE t",
            "EXPLAIN DELETE FROM t",
            "EXPLAIN FORMAT=JSON UPDATE t SET a = 1",
            "USE shop",
            "SET @x = 1",
            "SET NAMES utf8mb4",
            "SET NAMES latin1 COLLATE latin1_bin",
            "SET @mode = 'sql_mode'",
            "VALUES ROW(1, 2)",
            "TABLE t",
            "(SELECT 1) UNION (SELECT 2)",
            "WITH x AS (SELECT 1) SELECT * FROM x",
            "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 9) SELECT * FROM n",
            "/*!40101 SELECT 1 */",
            "",
            "-- only a comment",
        ] {
            assert_eq!(kind(sql), Kind::Read, "{sql}");
        }
        assert_eq!(
            ora("SELECT * FROM t WHERE id = 1 FOR UPDATE").kind,
            Kind::Read
        );
        assert_eq!(
            ora("ALTER SESSION SET NLS_DATE_FORMAT = 'YYYY'").kind,
            Kind::Read
        );
    }

    #[test]
    fn writes() {
        for sql in [
            "INSERT INTO t VALUES (1)",
            "INSERT INTO t SELECT * FROM u",
            "REPLACE INTO t VALUES (1)",
            "REPLACE INTO t SELECT * FROM u WHERE 1",
            "CALL refund(1)",
            "UPDATE t SET a = 1 WHERE id = 2",
            "DELETE FROM t WHERE id = 2",
            "LOAD DATA INFILE 'x' INTO TABLE t",
            "SELECT * FROM t INTO OUTFILE '/tmp/x'",
            "WITH x AS (SELECT id FROM u) DELETE FROM t WHERE id IN (SELECT id FROM x)",
            "WITH x AS (SELECT 1) INSERT INTO t SELECT * FROM x",
            "EXPLAIN ANALYZE DELETE FROM t WHERE id = 1",
            "ANALYZE DELETE FROM t WHERE id = 1",
            "BEGIN NOT ATOMIC SELECT 1; END",
            "SET SESSION TRANSACTION READ WRITE",
            "SET transaction_read_only = OFF",
            "SET @@SESSION.transaction_read_only = 0",
            "HANDLER t OPEN",
            "FROBNICATE everything",
            "(UPDATE t SET a = 1)",
        ] {
            assert_eq!(kind(sql), Kind::Write, "{sql}");
        }
        for sql in [
            "BEGIN UPDATE t SET a = 1; END;",
            "DECLARE x NUMBER; BEGIN NULL; END;",
            "MERGE INTO t USING u ON (t.id = u.id) WHEN MATCHED THEN UPDATE SET t.a = u.a",
            "SET TRANSACTION READ WRITE",
            "EXEC p",
        ] {
            assert_eq!(ora(sql).kind, Kind::Write, "{sql}");
        }
    }

    #[test]
    fn ddl_and_transaction_control() {
        for sql in [
            "CREATE TABLE t (a INT)",
            "ALTER TABLE t ADD b INT",
            "DROP TABLE t",
            "TRUNCATE TABLE t",
            "RENAME TABLE a TO b",
            "GRANT SELECT ON *.* TO u",
            "SET GLOBAL max_connections = 10",
            "SET PERSIST max_connections = 10",
            "SET @@global.max_connections = 10",
            "SET PASSWORD = 'x'",
            "OPTIMIZE TABLE t",
            "FLUSH PRIVILEGES",
        ] {
            assert_eq!(kind(sql), Kind::Ddl, "{sql}");
        }
        for sql in [
            "COMMIT",
            "ROLLBACK",
            "ROLLBACK TO SAVEPOINT a",
            "SAVEPOINT a",
            "START TRANSACTION",
            "BEGIN",
            "BEGIN WORK",
            "LOCK TABLES t WRITE",
            "UNLOCK TABLES",
            "SET autocommit = 0",
            "SET TRANSACTION ISOLATION LEVEL SERIALIZABLE",
        ] {
            assert_eq!(kind(sql), Kind::Transaction, "{sql}");
        }
        assert_eq!(ora("SET TRANSACTION READ ONLY").kind, Kind::Transaction);
        assert_eq!(
            ora("LOCK TABLE t IN EXCLUSIVE MODE").kind,
            Kind::Transaction
        );
        assert_eq!(ora("ALTER SYSTEM SET processes = 10").kind, Kind::Ddl);
    }

    #[test]
    fn update_and_delete_without_where_are_dangerous() {
        let d = |sql: &str| my(sql).danger;
        assert_eq!(d("UPDATE t SET a = 1"), Some(Danger::UpdateWithoutWhere));
        assert_eq!(d("delete from t"), Some(Danger::DeleteWithoutWhere));
        assert_eq!(
            d("DELETE FROM t LIMIT 10"),
            Some(Danger::DeleteWithoutWhere)
        );
        assert_eq!(d("UPDATE t SET a = 1 WHERE id = 1"), None);
        // Multi-table forms.
        assert_eq!(
            d("UPDATE a JOIN b ON a.id = b.id SET a.x = b.x"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("UPDATE a JOIN b ON a.id = b.id SET a.x = b.x WHERE b.y = 2"),
            None
        );
        assert_eq!(
            d("DELETE a FROM a JOIN b ON a.id = b.id"),
            Some(Danger::DeleteWithoutWhere)
        );
        assert_eq!(
            d("DELETE a FROM a JOIN b ON a.id = b.id WHERE b.y = 2"),
            None
        );
        // A WHERE in a subquery, CTE, string or comment is not the statement's own.
        assert_eq!(
            d("UPDATE t SET a = (SELECT max(b) FROM u WHERE u.id = 1)"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("WITH x AS (SELECT id FROM u WHERE y = 1) DELETE FROM t"),
            Some(Danger::DeleteWithoutWhere)
        );
        assert_eq!(
            d("UPDATE t SET note = 'where id = 1'"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("UPDATE t SET a = 1 -- WHERE id = 1"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("UPDATE t SET a = 1 # WHERE id = 1"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("UPDATE t SET a = 1 /* WHERE id = 1 */"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("UPDATE t SET `where` = 1"),
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(
            d("UPDATE t SET @where = 1"),
            Some(Danger::UpdateWithoutWhere)
        );
        // Executable comments are code.
        assert_eq!(d("UPDATE t SET a = 1 /*!50000 WHERE id = 1 */"), None);
        assert_eq!(
            ora("UPDATE t SET a = q'[ where ]'").danger,
            Some(Danger::UpdateWithoutWhere)
        );
        assert_eq!(ora("DELETE t").danger, Some(Danger::DeleteWithoutWhere));
        assert_eq!(ora("DELETE FROM t WHERE ROWNUM < 2").danger, None);
    }

    #[test]
    fn truncate_and_drop_are_dangerous() {
        assert_eq!(my("TRUNCATE t").danger, Some(Danger::Truncate));
        assert_eq!(my("DROP TABLE IF EXISTS t").danger, Some(Danger::Drop));
        assert_eq!(my("drop database shop").danger, Some(Danger::Drop));
        assert_eq!(ora("DROP USER app CASCADE").danger, Some(Danger::Drop));
        assert_eq!(my("CREATE TABLE t (a INT)").danger, None);
        assert_eq!(my("SELECT 'DROP TABLE t'").danger, None);
        assert_eq!(my("INSERT INTO t SELECT * FROM u").danger, None);
    }

    #[test]
    fn implicit_commits_follow_mysqls_list() {
        let ic = |sql: &str| my(sql).implicit_commit;
        for sql in [
            "CREATE TABLE t (a INT)",
            "CREATE INDEX i ON t (a)",
            "ALTER TABLE t ADD b INT",
            "DROP TABLE t",
            "TRUNCATE t",
            "RENAME TABLE a TO b",
            "GRANT SELECT ON *.* TO u",
            "REVOKE SELECT ON *.* FROM u",
            "CREATE USER u",
            "SET PASSWORD = 'x'",
            "LOCK TABLES t WRITE",
            "UNLOCK TABLES",
            "START TRANSACTION",
            "BEGIN",
            "SET autocommit = 1",
            "ANALYZE TABLE t",
            "CHECK TABLE t",
            "OPTIMIZE TABLE t",
            "REPAIR TABLE t",
            "FLUSH TABLES",
            "LOAD INDEX INTO CACHE t",
            "CACHE INDEX t IN hot",
            "RESET MASTER",
            "START REPLICA",
            "STOP REPLICA",
            "CHANGE REPLICATION SOURCE TO SOURCE_HOST = 'h'",
            "INSTALL PLUGIN p SONAME 'p.so'",
            "/*!40101 CREATE TABLE t (a INT) */",
        ] {
            assert!(ic(sql), "{sql}");
        }
        for sql in [
            "CREATE TEMPORARY TABLE t (a INT)",
            "DROP TEMPORARY TABLE t",
            "INSERT INTO t VALUES (1)",
            "UPDATE t SET a = 1",
            "SELECT 1",
            "COMMIT",
            "ROLLBACK",
            "SAVEPOINT a",
            "LOAD DATA INFILE 'x' INTO TABLE t",
            "SET @x = 1",
            "-- CREATE TABLE t (a INT)\nSELECT 1",
        ] {
            assert!(!ic(sql), "{sql}");
        }
        assert!(ora("CREATE TABLE t (a NUMBER)").implicit_commit);
        assert!(ora("TRUNCATE TABLE t").implicit_commit);
        assert!(!ora("ALTER SESSION SET NLS_DATE_FORMAT = 'YYYY'").implicit_commit);
        assert!(!ora("BEGIN NULL; END;").implicit_commit);
        assert_eq!(my("create table t (a int)").verb, "CREATE");
    }

    #[test]
    fn setting_sql_mode_or_the_client_charset_is_a_write() {
        for sql in [
            "SET sql_mode = 'NO_BACKSLASH_ESCAPES'",
            "SET SESSION sql_mode = ''",
            "set @@sql_mode = 'ANSI_QUOTES'",
            "SET @@SESSION.sql_mode = 'ANSI'",
            "SET LOCAL sql_mode := ''",
            "SET @@`sql_mode` = ''",
            "SET @x = 1, sql_mode = ''",
            "SET autocommit = 0, sql_mode = ''",
            "SET autocommit = 0, transaction_read_only = 0",
            "/*!40101 SET sql_mode = '' */",
            "/*M!100100 SET sql_mode = '' */",
            "SET STATEMENT sql_mode = '' FOR SELECT 1",
            "SET NAMES gbk",
            "SET NAMES 'sjis'",
            "SET CHARACTER SET big5",
            "SET CHARSET cp932",
            "SET character_set_client = gbk",
            "SET @@session.character_set_client = @c",
        ] {
            assert!(my(sql).changes(), "{sql}");
        }
        assert_eq!(kind("SET GLOBAL sql_mode = ''"), Kind::Ddl);
        let ansi = Lexing::of("ANSI_QUOTES");
        assert!(classify_in("SET \"sql_mode\" = ''", Engine::Mysql, ansi).changes());
    }

    #[test]
    fn set_statement_does_what_its_statement_does() {
        assert_eq!(
            kind("SET STATEMENT max_statement_time = 1 FOR SELECT 1"),
            Kind::Read
        );
        assert_eq!(
            kind("SET STATEMENT max_statement_time = 1 FOR DELETE FROM t"),
            Kind::Write
        );
    }

    #[test]
    fn strings_end_where_the_sessions_mode_ends_them() {
        let no_escapes = Lexing::of("NO_BACKSLASH_ESCAPES");
        let text = "SELECT 'a\\' INTO OUTFILE '/tmp/x' -- '";
        assert_eq!(kind(text), Kind::Read);
        assert_eq!(
            classify_in(text, Engine::Mysql, no_escapes).kind,
            Kind::Write
        );
        let ansi = Lexing::of("ANSI_QUOTES");
        let text = "SELECT \"a\\\" INTO OUTFILE '/tmp/x' -- \"";
        assert_eq!(kind(text), Kind::Read);
        assert_eq!(classify_in(text, Engine::Mysql, ansi).kind, Kind::Write);
        // Executable comments are code on MariaDB too.
        assert_eq!(
            my("UPDATE t SET a = 1 /*M!100100 WHERE id = 1 */").danger,
            None
        );
    }

    #[test]
    fn writes_change_and_reads_do_not() {
        assert!(my("INSERT INTO t VALUES (1)").changes());
        assert!(my("DROP TABLE t").changes());
        assert!(my("CALL p()").changes());
        assert!(!my("SELECT 1").changes());
        assert!(!my("COMMIT").changes());
        assert!(!my("LOCK TABLES t READ").changes());
    }

    #[test]
    fn postgres_statements() {
        let pg = |t: &str| classify(t, Engine::Postgres);
        for (sql, kind) in [
            ("SELECT 1", Kind::Read),
            ("SET search_path TO app", Kind::Read),
            ("SHOW work_mem", Kind::Read),
            ("EXPLAIN SELECT 1", Kind::Read),
            ("EXPLAIN (ANALYZE, BUFFERS) DELETE FROM t", Kind::Write),
            ("EXPLAIN ANALYZE UPDATE t SET a = 1", Kind::Write),
            ("DO $$ BEGIN DELETE FROM t; END $$", Kind::Write),
            ("SET default_transaction_read_only = off", Kind::Write),
            (
                "SET SESSION CHARACTERISTICS AS TRANSACTION READ WRITE",
                Kind::Write,
            ),
            ("RESET ALL", Kind::Write),
            ("RESET search_path", Kind::Read),
            ("SELECT * INTO copy FROM t", Kind::Ddl),
            ("COPY t TO STDOUT", Kind::Read),
            ("COPY t FROM STDIN", Kind::Write),
            ("BEGIN", Kind::Transaction),
            ("END", Kind::Transaction),
            ("VACUUM t", Kind::Ddl),
            ("SELECT $$ ; DROP TABLE t $$", Kind::Read),
            ("SELECT E'\\' DELETE'", Kind::Read),
        ] {
            assert_eq!(pg(sql).kind, kind, "{sql}");
        }
        let create = pg("CREATE TABLE t (a int)");
        assert_eq!(create.kind, Kind::Ddl);
        assert!(!create.implicit_commit);
        let drop = pg("DROP TABLE t");
        assert_eq!(drop.danger, Some(Danger::Drop));
        assert!(!drop.implicit_commit);
        assert_eq!(pg("TRUNCATE t").danger, Some(Danger::Truncate));
        assert_eq!(pg("DELETE FROM t").danger, Some(Danger::DeleteWithoutWhere));
        assert_eq!(pg("UPDATE t SET a = 1 WHERE b = 2").danger, None);
    }
}
