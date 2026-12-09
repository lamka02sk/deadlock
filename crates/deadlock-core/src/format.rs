//! Format SQL: one formatter for the desktop's editor and the phone, so both lay a
//! statement out the same way.

use crate::settings::{Indent, KeywordCase, Settings};

/// `text` laid out by `sqlformat` with the indent and keyword case from `settings`.
pub fn sql(text: &str, settings: &Settings) -> String {
    let options = sqlformat::FormatOptions {
        indent: match settings.indent {
            Indent::Two => sqlformat::Indent::Spaces(2),
            Indent::Four => sqlformat::Indent::Spaces(4),
            Indent::Tab => sqlformat::Indent::Tabs,
        },
        uppercase: match settings.keyword_case {
            KeywordCase::Lower => Some(false),
            KeywordCase::Upper => Some(true),
            KeywordCase::Keep => None,
        },
        ..sqlformat::FormatOptions::default()
    };
    sqlformat::format(text, &sqlformat::QueryParams::None, &options)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn indent_and_keyword_case_follow_the_settings() {
        let settings = Settings {
            indent: Indent::Four,
            keyword_case: KeywordCase::Upper,
            ..Settings::default()
        };
        assert_eq!(
            sql("select a from t where b = 1", &settings),
            "SELECT\n    a\nFROM\n    t\nWHERE\n    b = 1"
        );
    }
}
