//! Rows kept on the desktop as the phone sees them: slices of display text with long
//! cells cut, and a whole cell read in pieces. Table views and query results share it.

use std::borrow::Cow;

use super::protocol::{CellResult, ErrorCode, RemoteError, Rows};
use crate::driver::{Row, Value};
use crate::edit::INLINE_LIMIT;

/// Rows a view or a result holds at most.
pub(super) const MAX_ROWS: usize = 100_000;
/// Cell data a view or a result holds at most, so wide rows stop well before
/// [`MAX_ROWS`] do.
const MAX_BYTES: usize = 64 << 20;
/// Rows the first slice of a view or a result has.
pub(super) const FIRST: usize = 100;
/// Rows one `table.rows` or `query.rows` asks for at most.
pub(super) const MAX_COUNT: usize = 500;
/// A slice ends before its rows pass this many bytes of JSON, well under the phone's
/// 1 MiB line.
const SLICE_BYTES: usize = 512 << 10;
/// The longest piece of `table.cell` and `query.cell`.
const PIECE: usize = 256 << 10;

/// Up to `count` of `rows` from `from`, cut short where the JSON would pass
/// [`SLICE_BYTES`]. One row always goes, so the phone moves on. `end`: no rows follow
/// `rows`.
pub(super) fn slice(rows: &[Row], end: bool, capped: bool, from: usize, count: usize) -> Rows {
    let mut out = Rows {
        from,
        rows: Vec::new(),
        cut: Vec::new(),
        loaded: rows.len(),
        end: false,
        capped,
    };
    let mut bytes = 0;
    for row in rows.iter().skip(from).take(count) {
        let i = out.rows.len();
        let mut cut = Vec::new();
        let cells: Vec<Option<String>> = row
            .iter()
            .enumerate()
            .map(|(c, v)| {
                let text = shown(v)?;
                Some(match text.char_indices().nth(INLINE_LIMIT) {
                    Some((at, _)) => {
                        cut.push((i, c));
                        text[..at].to_owned()
                    }
                    None => text.into_owned(),
                })
            })
            .collect();
        // `[123,45],` per cut cell, generously.
        let size = serde_json::to_vec(&cells).map_or(0, |b| b.len()) + 1 + cut.len() * 24;
        if i > 0 && bytes + size > SLICE_BYTES {
            break;
        }
        bytes += size;
        out.rows.push(cells);
        out.cut.extend(cut);
    }
    out.end = end && from.saturating_add(out.rows.len()) >= rows.len();
    out
}

/// Moves `page` onto `rows` while they hold under [`MAX_ROWS`] rows and [`MAX_BYTES`]
/// of cell data, counted in `bytes`. True when rows of `page` were left over.
pub(super) fn keep(rows: &mut Vec<Row>, bytes: &mut usize, page: Vec<Row>) -> bool {
    let mut page = page.into_iter();
    while !full(rows, *bytes) {
        let Some(row) = page.next() else {
            return false;
        };
        *bytes += row.iter().map(weight).sum::<usize>();
        rows.push(row);
    }
    page.next().is_some()
}

/// Whether `rows` may take no more.
pub(super) fn full(rows: &[Row], bytes: usize) -> bool {
    rows.len() >= MAX_ROWS || bytes >= MAX_BYTES
}

/// About the bytes a cell holds.
fn weight(v: &Value) -> usize {
    match v {
        Value::Text(s) | Value::Decimal(s) => s.len(),
        Value::Bytes(b) => b.len(),
        _ => 8,
    }
}

/// A cell's display text; `None` for NULL.
pub(super) fn text(v: &Value) -> Option<Cow<'_, str>> {
    match v {
        Value::Null => None,
        Value::Text(s) | Value::Decimal(s) => Some(Cow::Borrowed(s)),
        v => Some(Cow::Owned(v.to_string())),
    }
}

/// [`text`], but only the first bytes of a long binary value, the ones a cut cell shows.
fn shown(v: &Value) -> Option<Cow<'_, str>> {
    match v {
        Value::Bytes(b) if b.len() > INLINE_LIMIT => Some(Cow::Owned(
            Value::Bytes(b[..INLINE_LIMIT].to_vec()).to_string(),
        )),
        v => text(v),
    }
}

/// The piece of `text` from byte `offset`, at most [`PIECE`] bytes.
///
/// # Errors
/// `bad_params` when `offset` is not a character boundary.
pub(super) fn piece(text: &str, offset: usize) -> Result<CellResult, RemoteError> {
    if !text.is_char_boundary(offset) {
        return Err(bad_params("offset is not a character boundary of the text"));
    }
    let end = text.floor_char_boundary(offset.saturating_add(PIECE));
    Ok(CellResult {
        text: text[offset..end].to_owned(),
        more: end < text.len(),
    })
}

pub(super) fn bad_params(message: &str) -> RemoteError {
    RemoteError::new(ErrorCode::BadParams, message)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn long_cells_are_cut_on_a_character_boundary_and_listed() {
        let long = "é".repeat(INLINE_LIMIT + 1);
        let rows = vec![
            vec![Value::Int(1), Value::Null],
            vec![Value::Text(long), Value::Bytes(vec![0xab; 300])],
        ];
        let s = slice(&rows, true, false, 0, 10);
        assert_eq!(s.rows[0], [Some("1".into()), None]);
        let cut = s.rows[1][0].as_deref().unwrap();
        assert_eq!(cut, "é".repeat(INLINE_LIMIT));
        assert!(s.rows[1][1].as_deref().unwrap().starts_with("0xABAB"));
        assert_eq!(s.rows[1][1].as_ref().unwrap().len(), INLINE_LIMIT);
        assert_eq!(s.cut, [(1, 0), (1, 1)]);
        assert!(s.end);
    }

    #[test]
    fn a_slice_ends_at_the_byte_bound_and_is_not_the_end_then() {
        let wide = vec![Value::Text("x".repeat(INLINE_LIMIT)); 20];
        // About 4 KB a row: 200 rows take two slices.
        let rows = vec![wide; 200];
        let s = slice(&rows, true, false, 0, 200);
        assert!(s.rows.len() < 200);
        assert!(serde_json::to_vec(&s).unwrap().len() <= SLICE_BYTES + 1024);
        assert!(!s.end);
        let rest = slice(&rows, true, false, s.rows.len(), 200);
        assert_eq!(s.rows.len() + rest.rows.len(), 200);
        assert!(rest.end);
    }

    #[test]
    fn a_slice_short_of_the_loaded_rows_is_not_the_end() {
        let rows = vec![vec![Value::Int(1)]; 3];
        assert!(!slice(&rows, true, false, 0, 2).end);
        assert!(slice(&rows, true, false, 1, 2).end);
        assert!(slice(&rows, true, false, 9, 2).end);
        assert!(!slice(&rows, false, false, 0, 5).end);
    }

    #[test]
    fn rows_stop_at_the_byte_bound_and_tell_of_the_rest() {
        let wide = || vec![Value::Text("x".repeat(1 << 20))];
        let (mut rows, mut bytes) = (Vec::new(), 0);
        assert!(!keep(&mut rows, &mut bytes, vec![wide(); 40]));
        assert!(keep(&mut rows, &mut bytes, vec![wide(); 40]));
        assert_eq!(rows.len(), 64);
        assert!(full(&rows, bytes));
        // Full, a page with nothing in it leaves nothing over.
        assert!(!keep(&mut rows, &mut bytes, Vec::new()));
    }

    #[test]
    fn a_piece_starts_on_a_character_boundary() {
        assert_eq!(piece("é", 1).unwrap_err().code, ErrorCode::BadParams);
        let p = piece("aé", 1).unwrap();
        assert_eq!((p.text.as_str(), p.more), ("é", false));
    }
}
