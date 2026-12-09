//! Explain plans on PostgreSQL: `EXPLAIN (FORMAT JSON)`, and `EXPLAIN (ANALYZE,
//! BUFFERS, FORMAT JSON)` for the measured plan, which runs the statement.

use tokio_postgres::Client;

use crate::driver::{DriverError, Result};
use crate::plan::{self, Plan};

pub(super) async fn explain(
    c: &Client,
    statement: &str,
    analyze: bool,
    auto: bool,
) -> Result<Plan> {
    let statement = statement.trim().trim_end_matches(';');
    let options = if analyze {
        "ANALYZE, BUFFERS, FORMAT JSON"
    } else {
        "FORMAT JSON"
    };
    if analyze && !auto {
        // Manual mode: the measured statement runs inside the session's block.
        let _ = c.batch_execute("BEGIN").await;
    }
    let rows = c
        .simple_query(&format!("EXPLAIN ({options}) {statement}"))
        .await?;
    let raw: String = rows
        .iter()
        .filter_map(|m| match m {
            tokio_postgres::SimpleQueryMessage::Row(r) => r.get(0).map(str::to_owned),
            _ => None,
        })
        .collect();
    if raw.is_empty() {
        return Err(DriverError::Invalid("the server sent no plan".into()));
    }
    let mut p = plan::postgres(&raw, analyze).map_err(DriverError::Invalid)?;
    p.database = c
        .query_one("SELECT current_schema()::text", &[])
        .await?
        .get::<_, Option<String>>(0);
    Ok(p)
}
