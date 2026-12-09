//! Reading what servers report back: Oracle source headers and DDL into typed
//! properties, error texts into codes and lines, MySQL grant sets.

use std::ops::Range;

use super::{Param, ParamMode, RoutineProps, Security, ViewAlgorithm, ViewCheck, ViewProps};
use crate::connection::Engine;

/// One token of Oracle text: its text and byte range.
#[derive(Debug, Clone, Copy)]
struct Tok<'a> {
    text: &'a str,
    at: usize,
    end: usize,
    /// Parenthesis depth the token is at (a `(` is at the outer depth).
    depth: usize,
}

impl Tok<'_> {
    fn is(&self, word: &str) -> bool {
        self.text.eq_ignore_ascii_case(word)
    }
}

fn toks(text: &str) -> Vec<Tok<'_>> {
    let mut depth = 0usize;
    crate::split::tokens(text, Engine::Oracle)
        .into_iter()
        .map(|Range { start, end }| {
            let t = &text[start..end];
            if t == ")" {
                depth = depth.saturating_sub(1);
            }
            let tok = Tok {
                text: t,
                at: start,
                end,
                depth,
            };
            if t == "(" {
                depth += 1;
            }
            tok
        })
        .collect()
}

/// The index of the `)` closing the `(` at `open`.
fn closing(t: &[Tok<'_>], open: usize) -> Option<usize> {
    let d = t.get(open)?.depth;
    (open + 1..t.len()).find(|&i| t[i].text == ")" && t[i].depth == d)
}

/// An Oracle name token as the dictionary stores it: quoted exact, else upper case.
fn name_of(tok: &str) -> String {
    match tok.strip_prefix('"').and_then(|s| s.strip_suffix('"')) {
        Some(inner) => inner.replace("\"\"", "\""),
        None => tok.to_ascii_uppercase(),
    }
}

/// `at line 4` in a MySQL error message.
pub(crate) fn mysql_error_line(message: &str) -> Option<u32> {
    let rest = &message[message.rfind("at line ")? + 8..];
    let digits: String = rest.chars().take_while(char::is_ascii_digit).collect();
    digits.parse().ok()
}

/// The first `ORA-00942`, `PLS-00201`-style code in `text`.
pub(crate) fn oracle_code(text: &str) -> Option<String> {
    let b = text.as_bytes();
    (0..b.len().saturating_sub(8)).find_map(|i| {
        let w = &b[i..i + 9];
        (w[..3].iter().all(u8::is_ascii_uppercase)
            && w[3] == b'-'
            && w[4..].iter().all(u8::is_ascii_digit)
            && (i == 0 || !b[i - 1].is_ascii_alphanumeric()))
        .then(|| text[i..i + 9].to_owned())
    })
}

/// `ALGORITHM=MERGE` in a MySQL `SHOW CREATE VIEW`.
pub(crate) fn mysql_view_algorithm(create: &str) -> ViewAlgorithm {
    let upper = create.to_ascii_uppercase();
    upper
        .find("ALGORITHM=")
        .and_then(|i| {
            let rest = &upper[i + 10..];
            let word: String = rest
                .chars()
                .take_while(|c| c.is_ascii_alphabetic())
                .collect();
            ViewAlgorithm::parse(&word)
        })
        .unwrap_or_default()
}

/// A `mysql.procs_priv` privilege set (`Execute,Alter Routine,Grant`) as privileges
/// and the grant option.
pub(crate) fn proc_privs(set: &str) -> (Vec<String>, bool) {
    let mut grant = false;
    let privs = set
        .split(',')
        .map(str::trim)
        .filter(|p| !p.is_empty())
        .filter(|p| {
            let g = p.eq_ignore_ascii_case("grant");
            grant |= g;
            !g
        })
        .map(str::to_ascii_uppercase)
        .collect();
    (privs, grant)
}

/// A MySQL `user@host` definer as its parts; `@` splits at the last one.
pub(crate) fn definer_parts(definer: &str) -> (&str, &str) {
    definer.rsplit_once('@').unwrap_or((definer, "%"))
}

/// The kind word, `BODY` flag and name a source-first text creates: `PACKAGE BODY
/// "Pk"` → `("PACKAGE", true, "Pk")`. Skips `EDITIONABLE` and a schema.
pub(crate) fn source_name(text: &str) -> Option<(String, bool, String)> {
    let t = toks(text);
    let mut i = 0;
    while t
        .get(i)
        .is_some_and(|w| w.is("EDITIONABLE") || w.is("NONEDITIONABLE"))
    {
        i += 1;
    }
    let kind = t.get(i)?.text.to_ascii_uppercase();
    i += 1;
    let body = t.get(i).is_some_and(|w| w.is("BODY"));
    if body {
        i += 1;
    }
    let mut name = t.get(i)?.text;
    if t.get(i + 1).is_some_and(|w| w.text == ".") {
        name = t.get(i + 2)?.text;
    }
    Some((kind, body, name_of(name)))
}

/// An Oracle procedure's or function's source (`ALL_SOURCE`, starting at
/// `PROCEDURE`/`FUNCTION`) as properties; `None` when the header has anything the
/// form does not hold (pipelined, external, `ACCESSIBLE BY`, `RELIES_ON`…).
pub(crate) fn oracle_routine(source: &str) -> Option<RoutineProps> {
    let t = toks(source);
    let function = t.first()?.is("FUNCTION");
    if !function && !t.first()?.is("PROCEDURE") {
        return None;
    }
    let mut i = 2;
    if t.get(i).is_some_and(|w| w.text == ".") {
        i += 2;
    }
    let mut props = RoutineProps::default();
    if t.get(i).is_some_and(|w| w.text == "(") {
        let close = closing(&t, i)?;
        let mut start = i + 1;
        for j in i + 1..=close {
            if j == close || t[j].text == "," && t[j].depth == t[i].depth + 1 {
                props.params.push(oracle_param(source, &t[start..j])?);
                start = j + 1;
            }
        }
        i = close + 1;
    }
    let stop = |w: &Tok<'_>| {
        w.depth == 0
            && [
                "IS",
                "AS",
                "AUTHID",
                "DETERMINISTIC",
                "PARALLEL_ENABLE",
                "RESULT_CACHE",
                "PIPELINED",
                "AGGREGATE",
                "ACCESSIBLE",
                "SHARING",
                "DEFAULT",
                "USING",
            ]
            .iter()
            .any(|k| w.is(k))
    };
    loop {
        let w = t.get(i)?;
        if w.is("IS") || w.is("AS") {
            props.body = source[w.end..]
                .trim_start_matches([' ', '\t'])
                .trim_start_matches(['\r', '\n'])
                .trim_end()
                .to_owned();
            if props.body.is_empty() {
                return None;
            }
            return Some(props);
        } else if w.is("RETURN") && function {
            let from = i + 1;
            let mut j = from;
            while t.get(j).is_some_and(|w| !stop(w)) {
                j += 1;
            }
            let (a, b) = (t.get(from)?.at, t.get(j - 1)?.end);
            props.returns = source[a..b].to_owned();
            i = j;
        } else if w.is("AUTHID") {
            let who = t.get(i + 1)?;
            props.security = if who.is("CURRENT_USER") {
                Security::Invoker
            } else if who.is("DEFINER") {
                Security::Definer
            } else {
                return None;
            };
            i += 2;
        } else if w.is("DETERMINISTIC") {
            props.deterministic = true;
            i += 1;
        } else if w.is("PARALLEL_ENABLE") && t.get(i + 1).is_none_or(|n| n.text != "(") {
            props.parallel_enable = true;
            i += 1;
        } else if w.is("RESULT_CACHE") && t.get(i + 1).is_none_or(|n| !n.is("RELIES_ON")) {
            props.result_cache = true;
            i += 1;
        } else {
            return None;
        }
    }
}

/// `p_as_of IN DATE DEFAULT SYSDATE`.
fn oracle_param(source: &str, t: &[Tok<'_>]) -> Option<Param> {
    let mut p = Param {
        name: name_of(t.first()?.text),
        ..Param::default()
    };
    let mut i = 1;
    if t.get(i).is_some_and(|w| w.is("IN")) {
        i += 1;
        if t.get(i).is_some_and(|w| w.is("OUT")) {
            p.mode = ParamMode::InOut;
            i += 1;
        }
    } else if t.get(i).is_some_and(|w| w.is("OUT")) {
        p.mode = ParamMode::Out;
        i += 1;
    }
    if t.get(i).is_some_and(|w| w.is("NOCOPY")) {
        p.nocopy = true;
        i += 1;
    }
    let d = t[i..]
        .iter()
        .position(|w| w.is("DEFAULT") || w.text == ":")
        .map_or(t.len(), |d| d + i);
    p.data_type = source[t.get(i)?.at..t.get(d - 1)?.end].to_owned();
    if d < t.len() {
        let from = if t[d].text == ":" { d + 2 } else { d + 1 };
        p.default = source[t.get(from)?.at..t.last()?.end].to_owned();
    }
    Some(p)
}

/// An Oracle simple DML trigger's `WHEN` condition (without parentheses) and body
/// from its source; `None` when the header has `REFERENCING`, is compound or a call.
pub(crate) fn oracle_trigger(source: &str) -> Option<(String, String)> {
    let t = toks(source);
    let mut when = String::new();
    let mut i = 0;
    while let Some(w) = t.get(i) {
        if w.depth == 0 {
            if w.is("REFERENCING") || w.is("COMPOUND") || w.is("CALL") {
                return None;
            }
            if w.is("WHEN") {
                let open = i + 1;
                let close = closing(&t, open)?;
                when = source[t[open].end..t[close].at].trim().to_owned();
                i = close + 1;
                continue;
            }
            if w.is("DECLARE") || w.is("BEGIN") {
                return Some((when, source[w.at..].trim_end().to_owned()));
            }
        }
        i += 1;
    }
    None
}

/// An Oracle view's DDL (`DBMS_METADATA`) as properties: column list, query, check
/// option and `FORCE`.
pub(crate) fn oracle_view(ddl: &str) -> Option<ViewProps> {
    let t = toks(ddl);
    let v = t.iter().position(|w| w.is("VIEW"))?;
    let force = t[..v].iter().any(|w| w.is("FORCE"));
    let mut i = v + 2;
    if t.get(i).is_some_and(|w| w.text == ".") {
        i += 2;
    }
    let mut columns = String::new();
    if t.get(i).is_some_and(|w| w.text == "(") {
        let close = closing(&t, i)?;
        columns = ddl[t[i].end..t[close].at].trim().to_owned();
        i = close + 1;
    }
    let as_ = (i..t.len()).find(|&j| t[j].depth == 0 && t[j].is("AS"))?;
    let mut end = t.len();
    while end > as_ + 1 && t[end - 1].text == ";" {
        end -= 1;
    }
    let mut check = ViewCheck::None;
    // `WITH READ ONLY` / `WITH CHECK OPTION`, maybe `CONSTRAINT name` after.
    if let Some(w) = (as_ + 1..end).rev().find(|&j| {
        t[j].depth == 0
            && t[j].is("WITH")
            && (t.get(j + 1).is_some_and(|n| n.is("READ"))
                || t.get(j + 1).is_some_and(|n| n.is("CHECK")))
    }) {
        check = if t[w + 1].is("READ") {
            ViewCheck::ReadOnly
        } else {
            ViewCheck::Cascaded
        };
        end = w;
    }
    let query = ddl[t.get(as_ + 1)?.at..t.get(end - 1)?.end]
        .trim()
        .to_owned();
    Some(ViewProps {
        force,
        columns,
        check,
        query,
        ..ViewProps::default()
    })
}

/// An Oracle materialized view's DDL: its query, `START WITH` and `NEXT`.
pub(crate) fn oracle_matview(ddl: &str) -> Option<(String, String, String)> {
    let t = toks(ddl);
    let v = t.iter().position(|w| w.is("VIEW"))?;
    let as_ = (v..t.len()).find(|&j| t[j].depth == 0 && t[j].is("AS"))?;
    let mut end = t.len();
    while end > as_ + 1 && t[end - 1].text == ";" {
        end -= 1;
    }
    let query = ddl[t.get(as_ + 1)?.at..t.get(end - 1)?.end]
        .trim()
        .to_owned();
    let clause = |from: usize| -> String {
        let stops = [
            "NEXT", "WITH", "USING", "ENABLE", "DISABLE", "AS", "FOR", "ON", "BUILD", "REFRESH",
        ];
        let mut j = from;
        while j < as_ && !(t[j].depth == 0 && stops.iter().any(|s| t[j].is(s))) {
            j += 1;
        }
        if j == from {
            return String::new();
        }
        ddl[t[from].at..t[j - 1].end].trim().to_owned()
    };
    let mut start_with = String::new();
    let mut next = String::new();
    for j in v..as_ {
        if t[j].depth != 0 {
            continue;
        }
        if t[j].is("START") && t.get(j + 1).is_some_and(|w| w.is("WITH")) {
            start_with = clause(j + 2);
        } else if t[j].is("NEXT") {
            next = clause(j + 1);
        }
    }
    Some((query, start_with, next))
}

/// What the head of a PostgreSQL source says: `FUNCTION s.f(a int) RETURNS int …`,
/// `TYPE t AS ENUM (…)`, `TRIGGER t BEFORE INSERT ON s.tbl …`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct PgHeader {
    /// Upper case: `FUNCTION`, `PROCEDURE`, `TYPE`, `DOMAIN`, `TRIGGER`.
    pub kind: String,
    pub schema: Option<String>,
    pub name: String,
    /// Routines: the text between the parentheses after the name.
    pub args: Option<String>,
    /// Functions: the `RETURNS` clause, white space collapsed; empty for none.
    pub returns: String,
    /// Triggers: the table after `ON`, and its schema when named.
    pub table: Option<(Option<String>, String)>,
}

/// A PostgreSQL name token as the catalog stores it: quoted exact, else lower case.
pub(crate) fn pg_name(tok: &str) -> String {
    match tok.strip_prefix('"').and_then(|s| s.strip_suffix('"')) {
        Some(inner) => inner.replace("\"\"", "\""),
        None => tok.to_lowercase(),
    }
}

/// Words that end a function's `RETURNS` clause.
const PG_ROUTINE_OPTIONS: &[&str] = &[
    "LANGUAGE",
    "AS",
    "IMMUTABLE",
    "STABLE",
    "VOLATILE",
    "STRICT",
    "CALLED",
    "RETURNS",
    "SECURITY",
    "EXTERNAL",
    "PARALLEL",
    "COST",
    "ROWS",
    "SET",
    "WINDOW",
    "LEAKPROOF",
    "NOT",
    "SUPPORT",
    "TRANSFORM",
    "BEGIN",
    "RETURN",
];

/// PostgreSQL tokens with their parenthesis depth.
fn pg_toks(text: &str) -> Vec<Tok<'_>> {
    let mut depth = 0usize;
    crate::split::tokens(text, Engine::Postgres)
        .into_iter()
        .map(|Range { start, end }| {
            let s = &text[start..end];
            if s == ")" {
                depth = depth.saturating_sub(1);
            }
            let tok = Tok {
                text: s,
                at: start,
                end,
                depth,
            };
            if s == "(" {
                depth += 1;
            }
            tok
        })
        .collect()
}

/// Reads the head of a PostgreSQL source (without `CREATE [OR REPLACE]`).
pub(crate) fn pg_header(text: &str) -> Option<PgHeader> {
    let t = pg_toks(text);
    let mut i = 0;
    if t.first()?.is("CONSTRAINT") {
        i += 1;
    }
    let kind = t.get(i)?.text.to_ascii_uppercase();
    if !matches!(
        kind.as_str(),
        "FUNCTION" | "PROCEDURE" | "TYPE" | "DOMAIN" | "TRIGGER"
    ) {
        return None;
    }
    let name = |at: usize| -> Option<(Option<String>, String, usize)> {
        let first = t.get(at)?;
        if t.get(at + 1).is_some_and(|d| d.text == ".") {
            Some((
                Some(pg_name(first.text)),
                pg_name(t.get(at + 2)?.text),
                at + 3,
            ))
        } else {
            Some((None, pg_name(first.text), at + 1))
        }
    };
    let (schema, object, next) = name(i + 1)?;
    let mut h = PgHeader {
        kind,
        schema,
        name: object,
        args: None,
        returns: String::new(),
        table: None,
    };
    match h.kind.as_str() {
        "FUNCTION" | "PROCEDURE" => {
            let open = t.get(next).filter(|o| o.text == "(")?;
            let close = closing(&t, next)?;
            h.args = Some(text[open.end..t[close].at].trim().to_owned());
            let rest = &t[close + 1..];
            if rest.first().is_some_and(|r| r.is("RETURNS")) {
                let start = rest[0].end;
                let end = rest
                    .iter()
                    .skip(1)
                    .find(|r| {
                        r.depth == 0
                            && PG_ROUTINE_OPTIONS.iter().any(|o| r.is(o))
                            // `RETURNS SETOF x` and `TABLE (…)` keep going.
                            && !r.is("SETOF")
                    })
                    .map_or(text.len(), |r| r.at);
                h.returns = text[start..end]
                    .split_whitespace()
                    .collect::<Vec<_>>()
                    .join(" ");
            }
        }
        "TRIGGER" => {
            let on = (next..t.len()).find(|&k| t[k].depth == 0 && t[k].is("ON"))?;
            let (s, table, _) = name(on + 1)?;
            h.table = Some((s, table));
        }
        _ => {}
    }
    Some(h)
}

/// The parts of a PostgreSQL `DOMAIN name [AS] type …` source, as written.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct PgDomain {
    pub base: String,
    pub collate: Option<String>,
    pub default: Option<String>,
    pub not_null: bool,
    /// `CHECK (…)` with its name, `None` when the source names none.
    pub checks: Vec<(Option<String>, String)>,
}

/// Reads a domain's source (without `CREATE`); `None` for anything else, or a clause
/// it does not know.
pub(crate) fn pg_domain(text: &str) -> Option<PgDomain> {
    let t: Vec<Tok<'_>> = pg_toks(text)
        .into_iter()
        .filter(|x| x.text != ";")
        .collect();
    if !t.first()?.is("DOMAIN") {
        return None;
    }
    let mut i = if t.get(2).is_some_and(|d| d.text == ".") {
        4
    } else {
        2
    };
    if t.get(i)?.is("AS") {
        i += 1;
    }
    let clause = |k: usize| {
        let x = &t[k];
        x.depth == 0
            && (["COLLATE", "DEFAULT", "CONSTRAINT", "CHECK", "NULL"]
                .iter()
                .any(|w| x.is(w))
                || (x.is("NOT") && t.get(k + 1).is_some_and(|n| n.is("NULL"))))
    };
    // The text of tokens `from..` up to the next clause, at least one token.
    let upto = |from: usize| -> Option<(String, usize)> {
        let first = t.get(from)?;
        let end = (from + 1..t.len()).find(|&k| clause(k)).unwrap_or(t.len());
        Some((text[first.at..t[end - 1].end].to_owned(), end))
    };
    if i >= t.len() || clause(i) {
        return None;
    }
    let (base, mut i) = upto(i)?;
    let mut d = PgDomain {
        base,
        ..PgDomain::default()
    };
    let mut name = None;
    while let Some(x) = t.get(i) {
        if x.is("COLLATE") {
            let (c, end) = upto(i + 1)?;
            d.collate = Some(c);
            i = end;
        } else if x.is("DEFAULT") {
            let (v, end) = upto(i + 1)?;
            d.default = Some(v);
            i = end;
        } else if x.is("NOT") {
            d.not_null = true;
            i += 2;
        } else if x.is("NULL") {
            i += 1;
        } else if x.is("CONSTRAINT") {
            name = Some(pg_name(t.get(i + 1)?.text));
            i += 2;
            continue;
        } else if x.is("CHECK") {
            if t.get(i + 1)?.text != "(" {
                return None;
            }
            let close = closing(&t, i + 1)?;
            let mut end = close;
            if t.get(close + 1).is_some_and(|n| n.is("NOT"))
                && t.get(close + 2).is_some_and(|v| v.is("VALID"))
            {
                end = close + 2;
            }
            d.checks
                .push((name.take(), text[x.at..t[end].end].to_owned()));
            i = end + 1;
            continue;
        } else {
            return None;
        }
        // A name belongs to the CHECK (or NOT NULL) right after it.
        name = None;
    }
    Some(d)
}

/// First words of PostgreSQL types written as several words.
const PG_MULTIWORD: &[&str] = &[
    "double",
    "character",
    "char",
    "bit",
    "timestamp",
    "time",
    "interval",
    "national",
    "varchar",
];

/// `a "My Type"[]` → `a`, `"My Type"[]`: words split at white space outside quotes.
fn quoted_words(text: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let (mut start, mut quoted) = (None::<usize>, false);
    for (i, c) in text.char_indices() {
        match c {
            '"' => {
                quoted = !quoted;
                start.get_or_insert(i);
            }
            c if c.is_whitespace() && !quoted => {
                if let Some(s) = start.take() {
                    out.push(&text[s..i]);
                }
            }
            _ => {
                start.get_or_insert(i);
            }
        }
    }
    if let Some(s) = start {
        out.push(&text[s..]);
    }
    out
}

/// Second words of the types in [`PG_MULTIWORD`].
const PG_TYPE_CONTINUES: &[&str] = &[
    "precision",
    "varying",
    "with",
    "without",
    "year",
    "month",
    "day",
    "hour",
    "minute",
    "second",
    "character",
];

/// The argument types of a routine's argument list, as its signature names it:
/// modes, names and defaults left out (`OUT` arguments of functions too), types
/// lower case unless quoted: `a integer, OUT b text, c int = 0` → `integer, int`.
pub(crate) fn pg_arg_types(args: &str, procedure: bool) -> String {
    let mut parts: Vec<String> = Vec::new();
    let (mut depth, mut start, mut quote) = (0i32, 0usize, None::<char>);
    let mut pieces = Vec::new();
    for (i, c) in args.char_indices() {
        match (quote, c) {
            (Some(q), c) if c == q => quote = None,
            (Some(_), _) => {}
            (None, '\'' | '"') => quote = Some(c),
            (None, '(') => depth += 1,
            (None, ')') => depth -= 1,
            (None, ',') if depth == 0 => {
                pieces.push(&args[start..i]);
                start = i + 1;
            }
            _ => {}
        }
    }
    pieces.push(&args[start..]);
    for piece in pieces {
        let lower = piece.to_ascii_lowercase();
        let cut = [" default ", "="]
            .iter()
            .filter_map(|m| lower.find(m))
            .min()
            .unwrap_or(piece.len());
        let mut words = quoted_words(&piece[..cut]);
        if words.is_empty() {
            continue;
        }
        let mode = words[0].to_ascii_uppercase();
        match mode.as_str() {
            "OUT" if !procedure => continue,
            "IN" | "OUT" | "INOUT" | "VARIADIC" => {
                words.remove(0);
            }
            _ => {}
        }
        if words.len() >= 2 {
            // `double precision`, `timestamp(3) with time zone`: no name in front.
            let first = words[0].to_ascii_lowercase();
            let base = first.split('(').next().unwrap_or_default();
            let next = words[1].to_ascii_lowercase();
            let continues = PG_TYPE_CONTINUES.iter().any(|c| next.starts_with(c));
            if !(PG_MULTIWORD.contains(&base) && continues) {
                words.remove(0);
            }
        }
        let ty = words.join(" ");
        parts.push(if ty.contains('"') {
            ty
        } else {
            ty.to_lowercase()
        });
    }
    parts.join(", ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn error_texts_give_codes_and_lines() {
        assert_eq!(
            mysql_error_line("You have an error … near 'THN' at line 4"),
            Some(4)
        );
        assert_eq!(mysql_error_line("Lock wait timeout exceeded"), None);
        assert_eq!(
            oracle_code("PLS-00201: identifier 'X' must be declared").as_deref(),
            Some("PLS-00201")
        );
        assert_eq!(
            oracle_code("error: ORA-00942: table or view does not exist").as_deref(),
            Some("ORA-00942")
        );
        assert_eq!(oracle_code("nothing here"), None);
    }

    #[test]
    fn grant_sets_split_off_the_grant_option() {
        assert_eq!(
            proc_privs("Execute,Alter Routine,Grant"),
            (vec!["EXECUTE".into(), "ALTER ROUTINE".into()], true)
        );
        assert_eq!(proc_privs("Execute"), (vec!["EXECUTE".into()], false));
        assert_eq!(definer_parts("shop@admin@%"), ("shop@admin", "%"));
    }

    #[test]
    fn oracle_routine_headers_become_properties() {
        let src = "FUNCTION calc_late_fee(\n  p_invoice_id IN NUMBER,\n  p_as_of IN DATE DEFAULT SYSDATE,\n  p_days OUT NOCOPY PLS_INTEGER,\n  p_x IN OUT VARCHAR2 := 'a,b'\n) RETURN NUMBER AUTHID CURRENT_USER DETERMINISTIC RESULT_CACHE\nIS\n  v NUMBER;\nBEGIN\n  RETURN 1;\nEND;";
        let p = oracle_routine(src).unwrap();
        assert_eq!(p.params.len(), 4);
        assert_eq!(p.params[0].name, "P_INVOICE_ID");
        assert_eq!(p.params[0].data_type, "NUMBER");
        assert_eq!(p.params[1].default, "SYSDATE");
        assert_eq!(p.params[2].mode, ParamMode::Out);
        assert!(p.params[2].nocopy);
        assert_eq!(p.params[2].data_type, "PLS_INTEGER");
        assert_eq!(p.params[3].mode, ParamMode::InOut);
        assert_eq!(p.params[3].default, "'a,b'");
        assert_eq!(p.returns, "NUMBER");
        assert_eq!(p.security, Security::Invoker);
        assert!(p.deterministic && p.result_cache && !p.parallel_enable);
        assert!(p.body.starts_with("  v NUMBER;") && p.body.ends_with("END;"));
        let proc = oracle_routine("PROCEDURE p AS BEGIN NULL; END;").unwrap();
        assert!(proc.params.is_empty() && proc.body == "BEGIN NULL; END;");
        assert!(oracle_routine("FUNCTION f RETURN t PIPELINED IS BEGIN NULL; END;").is_none());
    }

    #[test]
    fn oracle_triggers_split_when_and_body() {
        let src = "TRIGGER t BEFORE UPDATE OF a ON x FOR EACH ROW\nWHEN (new.a > (old.a + 1))\nDECLARE v NUMBER; BEGIN NULL; END;";
        let (when, body) = oracle_trigger(src).unwrap();
        assert_eq!(when, "new.a > (old.a + 1)");
        assert_eq!(body, "DECLARE v NUMBER; BEGIN NULL; END;");
        assert!(oracle_trigger("TRIGGER t FOR INSERT ON x COMPOUND TRIGGER END;").is_none());
    }

    #[test]
    fn oracle_view_ddl_becomes_properties() {
        let ddl = "CREATE OR REPLACE FORCE EDITIONABLE VIEW \"S\".\"V\" (\"A\", \"B\") DEFAULT COLLATION \"USING_NLS_COMP\" AS \n  select a, b as x from t\n  WITH READ ONLY;";
        let v = oracle_view(ddl).unwrap();
        assert!(v.force);
        assert_eq!(v.columns, "\"A\", \"B\"");
        assert_eq!(v.query, "select a, b as x from t");
        assert_eq!(v.check, ViewCheck::ReadOnly);
        let mv = "CREATE MATERIALIZED VIEW \"S\".\"M\" (\"N\") BUILD IMMEDIATE REFRESH FORCE ON DEMAND START WITH sysdate+0 NEXT trunc(sysdate) + 1 USING DEFAULT LOCAL ROLLBACK SEGMENT DISABLE QUERY REWRITE AS select count(*) n from t;";
        let (q, start, next) = oracle_matview(mv).unwrap();
        assert_eq!(q, "select count(*) n from t");
        assert_eq!(start, "sysdate+0");
        assert_eq!(next, "trunc(sysdate) + 1");
    }

    #[test]
    fn source_names_are_read_like_the_dictionary() {
        assert_eq!(
            source_name("PACKAGE BODY \"Pk\" AS END;"),
            Some(("PACKAGE".into(), true, "Pk".into()))
        );
        assert_eq!(
            source_name("editionable type app.addr_t as object (x number);"),
            Some(("TYPE".into(), false, "ADDR_T".into()))
        );
        assert_eq!(
            mysql_view_algorithm("CREATE ALGORITHM=MERGE DEFINER=`a`@`%` VIEW"),
            ViewAlgorithm::Merge
        );
    }

    #[test]
    fn postgres_headers_name_the_object() {
        let h = pg_header(
            "FUNCTION public.\"Add\"(a integer, b integer DEFAULT 0)\n RETURNS SETOF integer\n \
             LANGUAGE sql\nAS $$ select a + b $$",
        )
        .unwrap();
        assert_eq!(h.kind, "FUNCTION");
        assert_eq!(h.schema.as_deref(), Some("public"));
        assert_eq!(h.name, "Add");
        assert_eq!(h.args.as_deref(), Some("a integer, b integer DEFAULT 0"));
        assert_eq!(h.returns, "SETOF integer");
        let t = pg_header(
            "TRIGGER Audit BEFORE INSERT OR UPDATE ON app.orders FOR EACH ROW \
                           EXECUTE FUNCTION audit()",
        )
        .unwrap();
        assert_eq!(t.name, "audit");
        assert_eq!(t.table, Some((Some("app".into()), "orders".into())));
        assert_eq!(pg_header("TYPE mood AS ENUM ('a')").unwrap().name, "mood");
        assert_eq!(pg_header("VIEW v AS SELECT 1"), None);
        let r =
            pg_header("FUNCTION f() RETURNS TABLE (a int, b text) LANGUAGE sql AS $$x$$").unwrap();
        assert_eq!(r.returns, "TABLE (a int, b text)");
    }

    #[test]
    fn postgres_signatures_keep_only_types() {
        assert_eq!(
            pg_arg_types("a integer, OUT b text, c int = 0", false),
            "integer, int"
        );
        assert_eq!(pg_arg_types("INOUT x numeric(10,2)", true), "numeric(10,2)");
        assert_eq!(
            pg_arg_types("double precision, ts timestamp with time zone", false),
            "double precision, timestamp with time zone"
        );
        assert_eq!(pg_arg_types("VARIADIC vals text[]", false), "text[]");
        assert_eq!(pg_arg_types("", false), "");
        assert_eq!(pg_arg_types("\"My Type\"", false), "\"My Type\"");
    }
}
