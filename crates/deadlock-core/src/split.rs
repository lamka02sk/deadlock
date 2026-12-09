//! Splits a script into statements by the engine's own rules.
//!
//! Scanning works on bytes: every delimiter, quote and comment marker is ASCII, so a
//! match never lands inside a multi-byte character.

use std::ops::Range;

use crate::connection::Engine;

/// The statements of `text` as byte ranges, in order.
///
/// A range starts at the statement's first token and ends after its last one: leading
/// whitespace and comments and the delimiter are left out. Chunks holding only comments
/// are not statements. An unterminated string or comment runs to the end of the text.
///
/// - MySQL and MariaDB: `;` or the delimiter set by a `DELIMITER` line; `'…'` and `"…"`
///   strings with backslash escapes and doubled quotes, `` `…` `` identifiers, `-- `, `#`
///   and `/* */` comments. `/*! */` and MariaDB's `/*M! */` are code, read inside as
///   code; `/*+ */` hints are code kept whole.
/// - Oracle: `;`, except in PL/SQL blocks (`BEGIN`, `DECLARE`, `CREATE … PROCEDURE` and
///   the like), which end at a `/` on a line of its own and keep their `END;`. `q'[…]'`
///   quoting, `--` and `/* */` comments.
/// - PostgreSQL: `;`, except inside `'…'` (with `E'…'` backslash escapes), `"…"`
///   names, dollar-quoted strings (`$$…$$`, `$tag$…$tag$`), `--` and nested `/* */`
///   comments, and the `BEGIN ATOMIC … END` body of a `CREATE FUNCTION` or
///   `CREATE PROCEDURE`, as `psql` reads them.
/// - Redis: one command per non-blank line.
pub fn split(text: &str, engine: Engine) -> Vec<Range<usize>> {
    split_in_mode(text, engine, Lexing::default())
}

/// How a MySQL / MariaDB session's `sql_mode` reads quotes. Without backslash escapes
/// (`NO_BACKSLASH_ESCAPES`) `\` in a string is a plain character (`'a\'` is a whole
/// literal); with `ANSI_QUOTES` `"…"` is a name, where `\` is plain too. Oracle and
/// Redis ignore it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Lexing {
    pub backslash_escapes: bool,
    pub ansi_quotes: bool,
}

impl Default for Lexing {
    /// The server's default mode.
    fn default() -> Self {
        Self {
            backslash_escapes: true,
            ansi_quotes: false,
        }
    }
}

impl Lexing {
    /// Every mode a session can lex in.
    pub const ALL: [Self; 4] = [
        Self {
            backslash_escapes: true,
            ansi_quotes: false,
        },
        Self {
            backslash_escapes: false,
            ansi_quotes: false,
        },
        Self {
            backslash_escapes: true,
            ansi_quotes: true,
        },
        Self {
            backslash_escapes: false,
            ansi_quotes: true,
        },
    ];

    /// The lexing of a session with this `@@sql_mode`, which lists `ANSI` and `ORACLE`
    /// expanded.
    pub fn of(sql_mode: &str) -> Self {
        let mode = sql_mode.to_ascii_uppercase();
        Self {
            backslash_escapes: !mode.contains("NO_BACKSLASH_ESCAPES"),
            ansi_quotes: mode.contains("ANSI_QUOTES"),
        }
    }

    /// Whether `\` escapes inside a string opened by `quote`.
    pub(crate) fn escapes(self, quote: u8) -> bool {
        self.backslash_escapes && !(quote == b'"' && self.ansi_quotes)
    }
}

/// [`split`] for a MySQL / MariaDB session that lexes as `lexing` says.
pub fn split_in_mode(text: &str, engine: Engine, lexing: Lexing) -> Vec<Range<usize>> {
    match engine {
        Engine::Mysql | Engine::Mariadb => mysql(text, lexing, true),
        Engine::Oracle => oracle(text),
        Engine::Postgres => postgres(text),
        Engine::Redis => lines(text),
    }
}

/// A byte of a PostgreSQL identifier (after its first).
fn pg_ident(c: u8) -> bool {
    c.is_ascii_alphanumeric() || c == b'_' || c == b'$' || c >= 0x80
}

/// PostgreSQL: the end of the string, quoted name, dollar-quoted string or comment
/// opened at `i`, and whether it is a comment; `None` when nothing opens there.
/// Unterminated ones run to the end of the text.
pub(crate) fn pg_skip(text: &str, i: usize) -> Option<(usize, bool)> {
    let b = text.as_bytes();
    let before = i.checked_sub(1).map(|p| b[p]);
    match b[i] {
        b'\'' => {
            // `E'…'` reads backslash escapes; the `E` is a token of its own.
            let escapes = matches!(before, Some(b'e' | b'E')) && (i < 2 || !pg_ident(b[i - 2]));
            Some((quoted_end(b, i, escapes), false))
        }
        b'"' => Some((quoted_end(b, i, false), false)),
        b'-' if b.get(i + 1) == Some(&b'-') => Some((line_end(b, i), true)),
        b'/' if b.get(i + 1) == Some(&b'*') => Some((nested_comment_end(b, i), true)),
        b'$' if !before.is_some_and(pg_ident) => {
            let tag_len = b[i + 1..].iter().position(|&c| c == b'$')?;
            let tag = &b[i + 1..i + 1 + tag_len];
            let starts = tag.first().is_none_or(|&c| !c.is_ascii_digit());
            if !starts || !tag.iter().all(|&c| pg_ident(c) && c != b'$') {
                return None;
            }
            let delim = &b[i..i + tag_len + 2];
            let body = i + delim.len();
            let end = b[body..]
                .windows(delim.len())
                .position(|w| w == delim)
                .map_or(b.len(), |n| body + n + delim.len());
            Some((end, false))
        }
        _ => None,
    }
}

/// The end of a PostgreSQL `/* */` comment opened at `i`, where comments nest.
fn nested_comment_end(b: &[u8], i: usize) -> usize {
    let (mut depth, mut j) = (0usize, i);
    while j + 1 < b.len() {
        match (b[j], b[j + 1]) {
            (b'/', b'*') => {
                depth += 1;
                j += 2;
            }
            (b'*', b'/') => {
                depth -= 1;
                j += 2;
                if depth == 0 {
                    return j;
                }
            }
            _ => j += 1,
        }
    }
    b.len()
}

/// Whether a PostgreSQL statement starting with `text` creates a function or a
/// procedure, whose SQL-standard body (`BEGIN ATOMIC … END`) holds `;`.
fn is_pg_routine(text: &str) -> bool {
    let words: Vec<String> = text
        .split(|c: char| !(c.is_ascii_alphanumeric() || c == '_'))
        .filter(|w| !w.is_empty())
        .take(4)
        .map(str::to_ascii_uppercase)
        .collect();
    let rest = match words.as_slice() {
        [c, o, r, rest @ ..] if c == "CREATE" && o == "OR" && r == "REPLACE" => rest,
        [c, rest @ ..] if c == "CREATE" => rest,
        _ => return false,
    };
    rest.first()
        .is_some_and(|w| w == "FUNCTION" || w == "PROCEDURE")
}

fn postgres(text: &str) -> Vec<Range<usize>> {
    let b = text.as_bytes();
    let mut out = Vec::new();
    let mut cur = Current::default();
    // `BEGIN` / `CASE` … `END` nesting inside a routine's atomic body.
    let (mut routine, mut depth) = (false, 0u32);
    let mut i = 0;
    while i < b.len() {
        if let Some((end, comment)) = pg_skip(text, i) {
            if !comment {
                if cur.is_empty() {
                    routine = false;
                }
                cur.mark(i..end);
            }
            i = end;
            continue;
        }
        let end = match b[i] {
            b';' if depth == 0 => {
                cur.finish(&mut out);
                i += 1;
                continue;
            }
            c if c.is_ascii_whitespace() => {
                i += 1;
                continue;
            }
            c if c.is_ascii_alphabetic() || c == b'_' || c >= 0x80 => {
                let end = b[i..]
                    .iter()
                    .position(|&c| !pg_ident(c))
                    .map_or(b.len(), |n| i + n);
                if cur.is_empty() {
                    routine = is_pg_routine(&text[i..]);
                    depth = 0;
                }
                if routine {
                    let w = &text[i..end];
                    if w.eq_ignore_ascii_case("BEGIN")
                        || (depth > 0 && w.eq_ignore_ascii_case("CASE"))
                    {
                        depth += 1;
                    } else if depth > 0 && w.eq_ignore_ascii_case("END") {
                        depth -= 1;
                    }
                }
                end
            }
            _ => i + 1,
        };
        cur.mark(i..end);
        i = end;
    }
    cur.finish(&mut out);
    out
}

/// Whether a MySQL / MariaDB server could run `text`, sent as one query, as more than
/// one statement: split at `;` in any [`Lexing`], since the session's mode may not be
/// the one assumed, and without `DELIMITER` lines, which the server does not know.
pub fn many_statements(text: &str) -> bool {
    Lexing::ALL
        .into_iter()
        .any(|lexing| mysql(text, lexing, false).len() > 1)
}

/// The length of a MySQL `/*!` or MariaDB `/*M!` opener at `i`, version digits
/// included: what follows is code.
pub(crate) fn executable_opener(b: &[u8], i: usize) -> Option<usize> {
    let mark = match b.get(i + 2..)? {
        [b'!', ..] => 3,
        [b'M', b'!', ..] => 4,
        _ => return None,
    };
    let digits = b[i + mark..]
        .iter()
        .take_while(|c| c.is_ascii_digit())
        .count();
    Some(mark + digits)
}

/// The statement to run for a caret at `offset`: the one around it, else the last one
/// that starts before it, else the first.
pub fn at(statements: &[Range<usize>], offset: usize) -> Option<usize> {
    statements
        .iter()
        .rposition(|s| s.start <= offset)
        .or((!statements.is_empty()).then_some(0))
}

/// Statement bounds while scanning: the first and one-past-last content byte.
#[derive(Default)]
struct Current(Option<(usize, usize)>);

impl Current {
    fn mark(&mut self, range: Range<usize>) {
        match &mut self.0 {
            Some((_, end)) => *end = range.end,
            None => self.0 = Some((range.start, range.end)),
        }
    }

    fn is_empty(&self) -> bool {
        self.0.is_none()
    }

    fn finish(&mut self, out: &mut Vec<Range<usize>>) {
        if let Some((start, end)) = self.0.take() {
            out.push(start..end);
        }
    }
}

/// The index of the line break ending the line at `i`, or the end of the text.
pub(crate) fn line_end(b: &[u8], i: usize) -> usize {
    b[i..]
        .iter()
        .position(|&c| c == b'\n')
        .map_or(b.len(), |n| i + n)
}

fn line_start(b: &[u8], i: usize) -> usize {
    b[..i]
        .iter()
        .rposition(|&c| c == b'\n')
        .map_or(0, |n| n + 1)
}

/// The end of a `/* */` comment opened at `i`.
pub(crate) fn block_comment_end(b: &[u8], i: usize) -> usize {
    b[i + 2..]
        .windows(2)
        .position(|w| w == b"*/")
        .map_or(b.len(), |n| i + 2 + n + 2)
}

/// The end of a string or identifier opened by the quote at `i`. A doubled quote stays
/// inside; so does an escaped one when `backslash` is set.
pub(crate) fn quoted_end(b: &[u8], i: usize, backslash: bool) -> usize {
    let q = b[i];
    let mut j = i + 1;
    while j < b.len() {
        match b[j] {
            b'\\' if backslash => j += 2,
            c if c == q && b.get(j + 1) == Some(&q) => j += 2,
            c if c == q => return j + 1,
            _ => j += 1,
        }
    }
    b.len()
}

/// `client`: `DELIMITER` lines change the delimiter, as the `mysql` client reads them.
fn mysql(text: &str, lexing: Lexing, client: bool) -> Vec<Range<usize>> {
    let b = text.as_bytes();
    let mut out = Vec::new();
    let mut cur = Current::default();
    let mut delimiter = b";".to_vec();
    // Inside `/*! … */`, whose `*/` is the statement's.
    let mut executable = false;
    let mut i = 0;
    while i < b.len() {
        if client
            && cur.is_empty()
            && i == line_start(b, i) + leading_blanks(&b[line_start(b, i)..])
            && let Some(next) = delimiter_command(text, i)
        {
            if let Some(d) = next.1 {
                delimiter = d.as_bytes().to_vec();
            }
            i = next.0;
            continue;
        }
        if b[i..].starts_with(&delimiter) {
            cur.finish(&mut out);
            // The server reads the next statement afresh.
            executable = false;
            i += delimiter.len();
            continue;
        }
        let end = match b[i] {
            q @ (b'\'' | b'"') => quoted_end(b, i, lexing.escapes(q)),
            b'`' => quoted_end(b, i, false),
            b'#' => {
                i = line_end(b, i);
                continue;
            }
            b'-' if b.get(i + 1) == Some(&b'-')
                && b.get(i + 2)
                    .is_none_or(|c| c.is_ascii_whitespace() || c.is_ascii_control()) =>
            {
                i = line_end(b, i);
                continue;
            }
            b'/' if b.get(i + 1) == Some(&b'*') => match executable_opener(b, i) {
                Some(n) => {
                    executable = true;
                    i + n
                }
                None if b.get(i + 2) == Some(&b'+') => block_comment_end(b, i),
                None => {
                    i = block_comment_end(b, i);
                    continue;
                }
            },
            b'*' if executable && b.get(i + 1) == Some(&b'/') => {
                executable = false;
                i + 2
            }
            c if c.is_ascii_whitespace() => {
                i += 1;
                continue;
            }
            _ => i + 1,
        };
        cur.mark(i..end);
        i = end;
    }
    cur.finish(&mut out);
    out
}

fn leading_blanks(b: &[u8]) -> usize {
    b.iter().take_while(|c| matches!(c, b' ' | b'\t')).count()
}

/// A `DELIMITER x` line starting at `i`: where the line ends and the new delimiter, if
/// the line names one.
fn delimiter_command(text: &str, i: usize) -> Option<(usize, Option<&str>)> {
    const WORD: &str = "DELIMITER";
    let rest = text.get(i..)?;
    let head = rest.get(..WORD.len())?;
    if !head.eq_ignore_ascii_case(WORD) {
        return None;
    }
    let after = &rest[WORD.len()..];
    if !after.starts_with([' ', '\t']) {
        return None;
    }
    let end = line_end(text.as_bytes(), i);
    let arg = text[i + WORD.len()..end].split_whitespace().next();
    Some((end, arg))
}

fn oracle(text: &str) -> Vec<Range<usize>> {
    let b = text.as_bytes();
    let mut out = Vec::new();
    let mut cur = Current::default();
    let mut block = false;
    let mut i = 0;
    while i < b.len() {
        if i == line_start(b, i) {
            let end = line_end(b, i);
            if text[i..end].trim() == "/" {
                cur.finish(&mut out);
                block = false;
                i = end;
                continue;
            }
        }
        let end = match b[i] {
            b';' if !block => {
                cur.finish(&mut out);
                i += 1;
                continue;
            }
            b'-' if b.get(i + 1) == Some(&b'-') => {
                i = line_end(b, i);
                continue;
            }
            b'/' if b.get(i + 1) == Some(&b'*') => {
                let end = block_comment_end(b, i);
                if b.get(i + 2) != Some(&b'+') {
                    i = end;
                    continue;
                }
                end
            }
            b'\'' | b'"' => quoted_end(b, i, false),
            b'q' | b'Q' if b.get(i + 1) == Some(&b'\'') && !word_before(b, i) => {
                q_quote_end(text, i)
            }
            c if c.is_ascii_whitespace() => {
                i += 1;
                continue;
            }
            _ => i + 1,
        };
        if cur.is_empty() {
            block = is_plsql(&text[i..]);
        }
        cur.mark(i..end);
        i = end;
    }
    cur.finish(&mut out);
    out
}

/// The bind variables of one statement, as the server names them. Oracle: `:name`,
/// `:1`, upper-cased, in order of first use. PostgreSQL: `$1`, `$2`…, in number order.
/// Strings, comments, quoted names and DDL (where Oracle's `:NEW` in a trigger and
/// PostgreSQL's `$1` in a function body are not binds) hold none. Other engines have
/// no binds.
pub fn bind_names(text: &str, engine: Engine) -> Vec<String> {
    if engine == Engine::Postgres {
        return pg_bind_names(text);
    }
    if engine != Engine::Oracle
        || crate::classify::classify(text, engine).kind == crate::classify::Kind::Ddl
    {
        return Vec::new();
    }
    let b = text.as_bytes();
    let ident = |c: u8| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'$' | b'#') || c >= 0x80;
    let mut out: Vec<String> = Vec::new();
    let mut i = 0;
    while i < b.len() {
        i = match b[i] {
            b'-' if b.get(i + 1) == Some(&b'-') => line_end(b, i),
            b'/' if b.get(i + 1) == Some(&b'*') => block_comment_end(b, i),
            b'\'' | b'"' => quoted_end(b, i, false),
            b'q' | b'Q' if b.get(i + 1) == Some(&b'\'') && !word_before(b, i) => {
                q_quote_end(text, i)
            }
            b':' if !word_before(b, i)
                && b.get(i + 1)
                    .is_some_and(|&c| c.is_ascii_alphanumeric() || c >= 0x80) =>
            {
                let start = i + 1;
                let digits = b[start].is_ascii_digit();
                let end = b[start..]
                    .iter()
                    .position(|&c| {
                        if digits {
                            !c.is_ascii_digit()
                        } else {
                            !ident(c)
                        }
                    })
                    .map_or(b.len(), |n| start + n);
                let name = text[start..end].to_uppercase();
                if !out.contains(&name) {
                    out.push(name);
                }
                end
            }
            _ => i + 1,
        };
    }
    out
}

/// Where PostgreSQL's `$n` parameters are and their numbers: outside strings,
/// dollar-quoted bodies, comments and quoted names. Statements whose `$n` mean
/// something else hold none: DDL (a function's arguments in its body, `BEGIN ATOMIC`
/// and `RETURN` ones included), `DO` and `PREPARE` (the prepared statement's own
/// parameters).
fn pg_binds(text: &str) -> Vec<(std::ops::Range<usize>, u32)> {
    let first = tokens(text, Engine::Postgres)
        .first()
        .map(|r| text[r.clone()].to_ascii_uppercase());
    if matches!(first.as_deref(), Some("DO" | "PREPARE"))
        || crate::classify::classify(text, Engine::Postgres).kind == crate::classify::Kind::Ddl
    {
        return Vec::new();
    }
    let b = text.as_bytes();
    let mut found = Vec::new();
    let mut i = 0;
    while i < b.len() {
        if let Some((end, _)) = pg_skip(text, i) {
            i = end;
            continue;
        }
        let param = b[i] == b'$'
            && !i.checked_sub(1).is_some_and(|p| pg_ident(b[p]))
            && b.get(i + 1).is_some_and(u8::is_ascii_digit);
        if !param {
            i += 1;
            continue;
        }
        let end = b[i + 1..]
            .iter()
            .position(|c| !c.is_ascii_digit())
            .map_or(b.len(), |n| i + 1 + n);
        if let Ok(n) = text[i + 1..end].parse::<u32>()
            && n > 0
        {
            found.push((i..end, n));
        }
        i = end;
    }
    found
}

/// The numbers in `found`, each once, lowest first.
fn pg_numbers(found: &[(std::ops::Range<usize>, u32)]) -> Vec<u32> {
    let mut numbers: Vec<u32> = found.iter().map(|(_, n)| *n).collect();
    numbers.sort_unstable();
    numbers.dedup();
    numbers
}

fn pg_bind_names(text: &str) -> Vec<String> {
    pg_numbers(&pg_binds(text))
        .into_iter()
        .map(|n| format!("${n}"))
        .collect()
}

/// `text` with its parameters numbered from 1 without gaps, and the names they had,
/// in that order. PostgreSQL cannot prepare `$2` without a `$1`: it has no type for
/// the parameter nobody uses.
pub(crate) fn pg_dense(text: &str) -> (String, Vec<String>) {
    let found = pg_binds(text);
    let numbers = pg_numbers(&found);
    let mut out = String::with_capacity(text.len());
    let mut at = 0;
    for (range, n) in &found {
        // `numbers` holds every number in `found`.
        let rank = numbers
            .iter()
            .position(|m| m == n)
            .map_or(*n as usize, |i| i + 1);
        out.push_str(&text[at..range.start]);
        out.push_str(&format!("${rank}"));
        at = range.end;
    }
    out.push_str(&text[at..]);
    (out, numbers.into_iter().map(|n| format!("${n}")).collect())
}

/// Whether the byte before `i` continues an identifier (so `q'` there is not a q-quote,
/// except after `N` for national strings).
pub(crate) fn word_before(b: &[u8], i: usize) -> bool {
    let Some(&c) = i.checked_sub(1).and_then(|p| b.get(p)) else {
        return false;
    };
    let ident = |c: u8| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'$' | b'#');
    if matches!(c, b'n' | b'N') {
        return i >= 2 && ident(b[i - 2]);
    }
    ident(c)
}

/// The end of `q'X…X'` opened at `i`, where brackets close with their partner.
pub(crate) fn q_quote_end(text: &str, i: usize) -> usize {
    let Some(open) = text[i + 2..].chars().next() else {
        return text.len();
    };
    let close = match open {
        '[' => ']',
        '{' => '}',
        '(' => ')',
        '<' => '>',
        c => c,
    };
    let body = i + 2 + open.len_utf8();
    let mut pat = String::with_capacity(close.len_utf8() + 1);
    pat.push(close);
    pat.push('\'');
    text[body..]
        .find(&pat)
        .map_or(text.len(), |n| body + n + pat.len())
}

/// Whether a statement starting with `text` is a PL/SQL block, which only `/` ends.
fn is_plsql(text: &str) -> bool {
    let words: Vec<String> = text
        .split(|c: char| !(c.is_ascii_alphanumeric() || matches!(c, '_' | '$' | '#')))
        .filter(|w| !w.is_empty())
        .take(5)
        .map(str::to_ascii_uppercase)
        .collect();
    let mut rest: &[String] = &words;
    match rest.first().map(String::as_str) {
        Some("BEGIN" | "DECLARE") => return true,
        Some("CREATE") => rest = &rest[1..],
        _ => return false,
    }
    if rest.len() >= 2 && rest[0] == "OR" && rest[1] == "REPLACE" {
        rest = &rest[2..];
    }
    if rest
        .first()
        .is_some_and(|w| w == "EDITIONABLE" || w == "NONEDITIONABLE")
    {
        rest = &rest[1..];
    }
    rest.first().is_some_and(|w| {
        matches!(
            w.as_str(),
            "FUNCTION" | "PROCEDURE" | "PACKAGE" | "TRIGGER" | "TYPE" | "LIBRARY"
        )
    })
}

fn lines(text: &str) -> Vec<Range<usize>> {
    let mut out = Vec::new();
    let mut start = 0;
    for line in text.split_inclusive('\n') {
        let trimmed = line.trim();
        if !trimmed.is_empty() {
            let lead = line.len() - line.trim_start().len();
            out.push(start + lead..start + lead + trimmed.len());
        }
        start += line.len();
    }
    out
}

/// The tokens of one statement as byte ranges, by the rules [`split`] scans with.
///
/// SQL: words (letters, digits, `_`, `$`, `#`, `@`), quoted strings and identifiers
/// (with their quotes; Oracle's `q'[…]'` too) and single other characters; whitespace
/// and comments are skipped. Redis: the command's arguments, split at whitespace,
/// `"…"` and `'…'` kept whole.
pub fn tokens(text: &str, engine: Engine) -> Vec<Range<usize>> {
    let b = text.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    if engine == Engine::Redis {
        while i < b.len() {
            if b[i].is_ascii_whitespace() {
                i += 1;
                continue;
            }
            let start = i;
            while i < b.len() && !b[i].is_ascii_whitespace() {
                i = if matches!(b[i], b'"' | b'\'') {
                    quoted_end(b, i, true)
                } else {
                    i + 1
                };
            }
            out.push(start..i);
        }
        return out;
    }
    let mysql = matches!(engine, Engine::Mysql | Engine::Mariadb);
    let pg = engine == Engine::Postgres;
    let word =
        |c: u8| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'$' | b'#' | b'@') || c >= 0x80;
    while i < b.len() {
        let c = b[i];
        let start = i;
        if pg && let Some((end, comment)) = pg_skip(text, i) {
            if !comment {
                out.push(start..end);
            }
            i = end;
            continue;
        }
        i = match c {
            c if c.is_ascii_whitespace() => {
                i += 1;
                continue;
            }
            b'-' if b.get(i + 1) == Some(&b'-') => {
                i = line_end(b, i);
                continue;
            }
            b'#' if mysql => {
                i = line_end(b, i);
                continue;
            }
            b'/' if b.get(i + 1) == Some(&b'*') => {
                i = block_comment_end(b, i);
                continue;
            }
            b'q' | b'Q'
                if engine == Engine::Oracle
                    && b.get(i + 1) == Some(&b'\'')
                    && !word_before(b, i) =>
            {
                q_quote_end(text, i)
            }
            b'\'' | b'"' | b'`' => quoted_end(b, i, mysql && c != b'`'),
            c if word(c) => {
                while i < b.len() && word(b[i]) {
                    i += 1;
                }
                i
            }
            // One character; a multi-byte one is a word above.
            _ => i + 1,
        };
        out.push(start..i);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tokens_skip_comments_and_keep_quotes_whole() {
        let t = |text: &str, e| -> Vec<String> {
            tokens(text, e)
                .into_iter()
                .map(|r| text[r].to_owned())
                .collect()
        };
        assert_eq!(
            t(
                "CREATE USER 'a'@'%' -- c\n IDENTIFIED BY 'p;w''d' /* x */;",
                Engine::Mysql
            ),
            [
                "CREATE",
                "USER",
                "'a'",
                "@",
                "'%'",
                "IDENTIFIED",
                "BY",
                "'p;w''d'",
                ";"
            ]
        );
        assert_eq!(
            t(
                "alter user x identified by q'[s e]' replace \"o\"",
                Engine::Oracle
            ),
            [
                "alter",
                "user",
                "x",
                "identified",
                "by",
                "q'[s e]'",
                "replace",
                "\"o\""
            ]
        );
        assert_eq!(
            t("AUTH  bob \"p w\"", Engine::Redis),
            ["AUTH", "bob", "\"p w\""]
        );
    }

    fn parts(text: &str, engine: Engine) -> Vec<&str> {
        split(text, engine).into_iter().map(|r| &text[r]).collect()
    }

    fn my(text: &str) -> Vec<&str> {
        parts(text, Engine::Mysql)
    }

    fn ora(text: &str) -> Vec<&str> {
        parts(text, Engine::Oracle)
    }

    #[test]
    fn mysql_splits_on_semicolons_and_trims() {
        assert_eq!(
            my("  SELECT 1;\nSELECT 2 ;\n\n  UPDATE t SET a = 1"),
            ["SELECT 1", "SELECT 2", "UPDATE t SET a = 1"]
        );
        assert!(my("").is_empty());
        assert!(my(" ;; \n ; ").is_empty());
    }

    #[test]
    fn mysql_strings_keep_their_semicolons() {
        assert_eq!(
            my(r#"SELECT 'a;b', "c;d", 'it''s;', 'x\';y';SELECT 2"#),
            [r#"SELECT 'a;b', "c;d", 'it''s;', 'x\';y'"#, "SELECT 2"]
        );
        assert_eq!(
            my("SELECT `we;ird``name` FROM t; SELECT 3"),
            ["SELECT `we;ird``name` FROM t", "SELECT 3"]
        );
    }

    #[test]
    fn mysql_comments_are_skipped() {
        let text = "-- first; still a comment\n# hash; comment\n/* block; */ SELECT 1; -- after\nSELECT /* in; */ 2;";
        assert_eq!(my(text), ["SELECT 1", "SELECT /* in; */ 2"]);
        // `--` needs a space after it, else it is two minus signs.
        assert_eq!(my("SELECT 5--1;"), ["SELECT 5--1"]);
        assert_eq!(
            my("-- only a comment\n/* and another */"),
            Vec::<&str>::new()
        );
    }

    #[test]
    fn mysql_executable_comments_are_code() {
        assert_eq!(
            my("/*!40101 SET NAMES utf8 */;\nSELECT /*+ NO_ICP(t) */ 1;"),
            ["/*!40101 SET NAMES utf8 */", "SELECT /*+ NO_ICP(t) */ 1"]
        );
    }

    #[test]
    fn mysql_delimiter_changes_the_terminator() {
        let text = "DELIMITER $$\nCREATE PROCEDURE p()\nBEGIN\n  SELECT 1;\n  SELECT 2;\nEND$$\ndelimiter ;\nCALL p();\n";
        assert_eq!(
            my(text),
            [
                "CREATE PROCEDURE p()\nBEGIN\n  SELECT 1;\n  SELECT 2;\nEND",
                "CALL p()"
            ]
        );
        // Not at a statement start: part of the statement.
        assert_eq!(my("SELECT 1 DELIMITER x;"), ["SELECT 1 DELIMITER x"]);
        // A column named delimiter is not the command.
        assert_eq!(my("delimiter_x = 1;"), ["delimiter_x = 1"]);
    }

    #[test]
    fn mysql_unterminated_strings_and_comments_run_to_the_end() {
        assert_eq!(
            my("SELECT 1; SELECT 'open; SELECT 3"),
            ["SELECT 1", "SELECT 'open; SELECT 3"]
        );
        assert_eq!(my("SELECT 1; /* open; SELECT 3"), ["SELECT 1"]);
        assert_eq!(my("SELECT `open; x"), ["SELECT `open; x"]);
        assert_eq!(
            my("SELECT 'ends with backslash\\"),
            ["SELECT 'ends with backslash\\"]
        );
    }

    #[test]
    fn no_backslash_escapes_ends_a_string_at_its_quote() {
        // `'a\'` is a whole literal without escapes, so `';'` is the second value.
        let text = "SELECT 'a\\', ';'";
        let plain = Lexing {
            backslash_escapes: false,
            ansi_quotes: false,
        };
        assert_eq!(
            split_in_mode(text, Engine::Mysql, Lexing::default()).len(),
            2
        );
        assert_eq!(split_in_mode(text, Engine::Mariadb, plain).len(), 1);
    }

    #[test]
    fn sql_mode_payloads_split_as_their_session_reads_them() {
        let no_escapes = Lexing::of("STRICT_TRANS_TABLES,NO_BACKSLASH_ESCAPES");
        let ansi = Lexing::of("REAL_AS_FLOAT,PIPES_AS_CONCAT,ANSI_QUOTES,IGNORE_SPACE,ANSI");
        let single = "SELECT 'a\\'; COMMIT; SET SESSION TRANSACTION READ WRITE; DROP TABLE t; -- '";
        let double = single.replace('\'', "\"");
        assert_eq!(split(single, Engine::Mysql).len(), 1);
        assert_eq!(split_in_mode(single, Engine::Mysql, no_escapes).len(), 4);
        assert_eq!(split(&double, Engine::Mysql).len(), 1);
        assert_eq!(split_in_mode(&double, Engine::Mysql, ansi).len(), 4);
        assert!(many_statements(single) && many_statements(&double));
        assert!(!many_statements("SELECT 'a;b', \"c;d\", `e;f` -- ;"));
    }

    #[test]
    fn executable_comments_are_read_as_code() {
        for text in [
            "SELECT 1 /*! ; DROP TABLE t */",
            "SELECT 1 /*!50000 ; DROP TABLE t */",
            "SELECT 1 /*M! ; DROP TABLE t */",
            "SELECT 1 /*M!100100 ; DROP TABLE t */",
        ] {
            assert_eq!(my(text).len(), 2, "{text}");
            assert!(many_statements(text), "{text}");
        }
        assert_eq!(my("SELECT 1 /* ; DROP TABLE t */"), ["SELECT 1"]);
        assert_eq!(my("SELECT /*+ BKA(t) ; */ 1"), ["SELECT /*+ BKA(t) ; */ 1"]);
    }

    #[test]
    fn the_server_knows_no_delimiter_lines() {
        let text = "DELIMITER $$\nSELECT 1; DROP TABLE t$$";
        assert_eq!(my(text), ["SELECT 1; DROP TABLE t"]);
        assert!(many_statements(&text[13..]));
    }

    #[test]
    fn ranges_are_byte_offsets_on_char_boundaries() {
        let text = "SELECT 'žluťoučký;kůň';\nSELECT '€'";
        let r = split(text, Engine::Mariadb);
        assert_eq!(r.len(), 2);
        assert_eq!(&text[r[0].clone()], "SELECT 'žluťoučký;kůň'");
        assert_eq!(&text[r[1].clone()], "SELECT '€'");
    }

    #[test]
    fn oracle_sql_ends_at_semicolon_without_it() {
        assert_eq!(
            ora("SELECT 'a;''b' FROM dual;\nselect 2 from dual"),
            ["SELECT 'a;''b' FROM dual", "select 2 from dual"]
        );
    }

    #[test]
    fn oracle_plsql_blocks_end_at_slash_lines() {
        let text = "BEGIN\n  NULL;\n  dbms_output.put_line('x');\nEND;\n/\nSELECT 1 FROM dual;\nCREATE OR REPLACE PROCEDURE p AS\nBEGIN\n  NULL;\nEND p;\n  /  \nDECLARE x NUMBER; BEGIN x := 1; END;\n/\n";
        assert_eq!(
            ora(text),
            [
                "BEGIN\n  NULL;\n  dbms_output.put_line('x');\nEND;",
                "SELECT 1 FROM dual",
                "CREATE OR REPLACE PROCEDURE p AS\nBEGIN\n  NULL;\nEND p;",
                "DECLARE x NUMBER; BEGIN x := 1; END;"
            ]
        );
        // A slash on its own line also ends plain SQL; a slash inside a line is division.
        assert_eq!(
            ora("SELECT 4 / 2 FROM dual\n/\n/\n"),
            ["SELECT 4 / 2 FROM dual"]
        );
        // A block without its slash runs to the end.
        assert_eq!(ora("BEGIN NULL; END;"), ["BEGIN NULL; END;"]);
        assert!(is_plsql("create editionable trigger t"));
        assert!(is_plsql("CREATE TYPE t AS OBJECT (a NUMBER)"));
        assert!(!is_plsql("CREATE TABLE t (a NUMBER)"));
        assert!(!is_plsql("BEGIN_DATE"));
    }

    #[test]
    fn oracle_q_quotes_and_comments() {
        assert_eq!(
            ora("SELECT q'[it's; ]' FROM dual; SELECT Q'!a;b!', nq'{;}' FROM dual"),
            [
                "SELECT q'[it's; ]' FROM dual",
                "SELECT Q'!a;b!', nq'{;}' FROM dual"
            ]
        );
        // `q` ending an identifier is not a q-quote: the `'` opens a plain string.
        assert_eq!(
            ora("SELECT seq'[;' FROM dual"),
            ["SELECT seq'[;' FROM dual"]
        );
        assert_eq!(
            ora("SELECT seq'x' q'[;]' FROM dual"),
            ["SELECT seq'x' q'[;]' FROM dual"]
        );
        assert_eq!(
            ora("-- c; c\nSELECT /* ; */ 1 FROM dual; --x\n"),
            ["SELECT /* ; */ 1 FROM dual"]
        );
        assert_eq!(
            ora("SELECT /*+ FULL(t) */ 1 FROM t"),
            ["SELECT /*+ FULL(t) */ 1 FROM t"]
        );
    }

    #[test]
    fn oracle_unterminated_quotes_run_to_the_end() {
        assert_eq!(
            ora("SELECT 1 FROM dual; SELECT q'[open; x"),
            ["SELECT 1 FROM dual", "SELECT q'[open; x"]
        );
        assert_eq!(ora("SELECT 'open; x"), ["SELECT 'open; x"]);
        assert_eq!(ora("SELECT 1 /* open; x"), ["SELECT 1"]);
        assert_eq!(ora("SELECT q'"), ["SELECT q'"]);
    }

    fn pg(text: &str) -> Vec<&str> {
        parts(text, Engine::Postgres)
    }

    #[test]
    fn postgres_dollar_quotes_hold_semicolons() {
        let text = "CREATE FUNCTION f() RETURNS int LANGUAGE plpgsql AS $$\nBEGIN\n  \
                    RAISE NOTICE 'a;b';\n  RETURN 1;\nEND;\n$$;\nDO $body$ BEGIN \
                    PERFORM 1; END $body$;\nSELECT $1, a$$b FROM t";
        let p = pg(text);
        assert_eq!(p.len(), 3, "{p:?}");
        assert!(p[0].ends_with("$$"));
        assert_eq!(p[1], "DO $body$ BEGIN PERFORM 1; END $body$");
        assert_eq!(p[2], "SELECT $1, a$$b FROM t");
        // A different tag inside does not close it.
        assert_eq!(pg("SELECT $a$ x $$ ; $a$; SELECT 2").len(), 2);
    }

    #[test]
    fn postgres_strings_and_comments() {
        assert_eq!(
            pg("SELECT E'it\\'s;'; SELECT 'a\\'; SELECT 3"),
            ["SELECT E'it\\'s;'", "SELECT 'a\\'", "SELECT 3"]
        );
        assert_eq!(
            pg("/* a /* nested; */ still; */ SELECT 1; -- x;\nSELECT \"a;b\""),
            ["SELECT 1", "SELECT \"a;b\""]
        );
        // `e'` after a word is no escape string.
        assert_eq!(pg("SELECT name'x\\'; SELECT 2").len(), 2);
        assert_eq!(pg("SELECT 'open; SELECT 2"), ["SELECT 'open; SELECT 2"]);
    }

    #[test]
    fn postgres_atomic_bodies_keep_their_semicolons() {
        let text = "CREATE OR REPLACE FUNCTION f(a int) RETURNS int LANGUAGE sql\n\
                    BEGIN ATOMIC\n  SELECT CASE WHEN a > 0 THEN 1 ELSE 0 END;\n  \
                    SELECT a;\nEND;\nBEGIN; SELECT 1; END;";
        let p = pg(text);
        assert_eq!(p.len(), 4, "{p:?}");
        assert!(p[0].ends_with("SELECT a;\nEND"));
        assert_eq!(&p[1..], ["BEGIN", "SELECT 1", "END"]);
    }

    #[test]
    fn postgres_tokens_keep_dollar_strings_whole() {
        let t: Vec<&str> = {
            let text = "select $$a b$$, E'x', $1 -- c\n/* d */ from \"T\"";
            tokens(text, Engine::Postgres)
                .into_iter()
                .map(|r| &text[r])
                .collect()
        };
        assert_eq!(
            t,
            [
                "select", "$$a b$$", ",", "E", "'x'", ",", "$1", "from", "\"T\""
            ]
        );
    }

    #[test]
    fn redis_is_one_command_per_line() {
        let text = "SET a 1\r\n\n   GET a  \nHSET h f \"x;y\"";
        assert_eq!(
            parts(text, Engine::Redis),
            ["SET a 1", "GET a", "HSET h f \"x;y\""]
        );
    }

    #[test]
    fn caret_picks_the_statement_around_or_before_it() {
        let text = "SELECT 1;\n\nSELECT 2;\nSELECT 3";
        let s = split(text, Engine::Mysql);
        assert_eq!(at(&s, 0), Some(0));
        assert_eq!(at(&s, 9), Some(0)); // just after the `;`
        assert_eq!(at(&s, 10), Some(0)); // blank line below
        assert_eq!(at(&s, 11), Some(1));
        assert_eq!(at(&s, text.len()), Some(2));
        let lead = split("\n\nSELECT 1", Engine::Mysql);
        assert_eq!(at(&lead, 0), Some(0));
        assert_eq!(at(&[], 0), None);
    }

    #[test]
    fn oracle_binds_skip_strings_comments_and_ddl() {
        let b = |t: &str| bind_names(t, Engine::Oracle);
        assert_eq!(
            b(
                "select :a, :B1, ':x', \"q:y\", q'[:z]' -- :c\n/* :d */ from t where n = :a and m = :2"
            ),
            ["A", "B1", "2"]
        );
        assert_eq!(b("begin :out := 1; x := 2; end;"), ["OUT"]);
        assert!(
            b("create trigger t before insert on x for each row begin :new.a := 1; end;")
                .is_empty()
        );
        assert!(b("select to_char(sysdate, 'HH24:MI') from dual").is_empty());
        assert!(bind_names("select :a", Engine::Mysql).is_empty());
    }

    #[test]
    fn postgres_binds_are_dollar_numbers_outside_bodies() {
        let b = |t: &str| bind_names(t, Engine::Postgres);
        assert_eq!(
            b("SELECT $2, $1::int, $10 FROM t WHERE a = $1 AND b$1 = 3"),
            ["$1", "$2", "$10"]
        );
        // Strings, escape strings, dollar-quoted strings, quoted names, comments.
        assert!(
            b("SELECT '$1', E'\\'$2', $$ $3 $$, $tag$ $4 $tag$, \"$5\" -- $6\n/* /* $7 */ $8 */")
                .is_empty()
        );
        assert_eq!(b("SELECT $tag$x$tag$ || $1"), ["$1"]);
        // Routine bodies: quoted, SQL-standard, and `RETURN`.
        assert!(b("CREATE FUNCTION f(int) RETURNS int LANGUAGE sql AS 'SELECT $1 + 1'").is_empty());
        assert!(b("create or replace function f(a int) returns int return $1 + 1").is_empty());
        assert!(
            b("CREATE PROCEDURE p(a int) BEGIN ATOMIC INSERT INTO t VALUES ($1); END").is_empty()
        );
        assert!(b("CREATE FUNCTION f(int) RETURNS int AS $$ SELECT $1 $$ LANGUAGE sql").is_empty());
        assert!(b("DO $$ BEGIN PERFORM $1; END $$").is_empty());
        assert!(b("do language plpgsql 'begin perform $1; end'").is_empty());
        assert!(b("PREPARE q(int) AS SELECT $1").is_empty());
        assert!(b("/* lead */ prepare q AS SELECT $1").is_empty());
        // EXECUTE of a prepared statement and DML take binds.
        assert_eq!(b("EXECUTE q($1)"), ["$1"]);
        assert_eq!(b("UPDATE t SET a = $2 WHERE id = $1"), ["$1", "$2"]);
        // Gaps are closed for the server; the names stay as typed.
        assert_eq!(
            pg_dense("SELECT $2::int, '$1', $7 FROM t WHERE a = $2"),
            (
                "SELECT $1::int, '$1', $2 FROM t WHERE a = $1".to_owned(),
                vec!["$2".to_owned(), "$7".to_owned()]
            )
        );
        assert_eq!(pg_dense("SELECT $1, $2").0, "SELECT $1, $2");
        let body = "CREATE FUNCTION f(int) RETURNS int RETURN $1 + 1";
        assert_eq!(pg_dense(body), (body.to_owned(), vec![]));
        assert!(b("SELECT $0, $").is_empty());
        assert!(bind_names("SELECT $1", Engine::Mysql).is_empty());
    }
}
