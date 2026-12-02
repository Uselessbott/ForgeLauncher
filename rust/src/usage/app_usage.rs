//! Foreground usage accounting.
//!
//! The Kotlin layer reconstructs foreground sessions from `UsageStatsManager`
//! events and hands Rust a list of `(package, seconds)` samples. Rust stores
//! the history, applies per-app timers and reports exactly which applications
//! crossed a warning or a limit so the UI can react once.

use rusqlite::{params, Connection, Result};
use serde_json::{json, Value};

use super::app_timers;
use super::usage_reminders;
use crate::util::{get_i64, get_str, Ctx};

/// Adds to the per-day usage log (used for statistics and rollover archives).
pub fn log_usage(conn: &Connection, package: &str, date: &str, seconds: i64) -> Result<()> {
    if seconds <= 0 {
        return Ok(());
    }
    conn.execute(
        "INSERT INTO usage_log(package, date, used_seconds) VALUES(?1, ?2, ?3)
         ON CONFLICT(package, date) DO UPDATE SET used_seconds = used_seconds + excluded.used_seconds",
        params![package, date, seconds],
    )?;
    Ok(())
}

/// Records a batch of foreground samples and returns the resulting timer state.
pub fn record_samples(conn: &Connection, payload: &Value, ctx: &Ctx) -> Result<Value> {
    // Lift any restrictions whose reset time has passed before counting.
    app_timers::apply_rollovers(conn, ctx)?;

    let mut newly_restricted: Vec<String> = Vec::new();
    let mut newly_warned: Vec<String> = Vec::new();
    let mut total_seconds = 0i64;
    let mut collected: Vec<(String, i64)> = Vec::new();

    if let Some(samples) = payload.get("samples").and_then(|v| v.as_array()) {
        for sample in samples {
            let Some(package) = get_str(sample, "package") else {
                continue;
            };
            let seconds = get_i64(sample, "seconds").unwrap_or(0).clamp(0, 6 * 3600);
            if seconds <= 0 || package.is_empty() {
                continue;
            }
            total_seconds += seconds;
            log_usage(conn, package, &ctx.today, seconds)?;
            if let Some(outcome) = app_timers::add_usage(conn, package, seconds, ctx)? {
                if outcome.newly_restricted {
                    newly_restricted.push(package.to_string());
                }
                if outcome.newly_warned {
                    newly_warned.push(package.to_string());
                }
            }
            collected.push((package.to_string(), seconds));
        }
    }

    // Continuous-usage tracking and category reminders ride along with the
    // sample batch, so the monitor still wakes only once a minute.
    let active = get_str(payload, "active").filter(|p| !p.is_empty());
    let reminders = usage_reminders::observe(conn, ctx, active, &collected)?;

    Ok(json!({
        "newly_restricted": newly_restricted,
        "newly_warned": newly_warned,
        "recorded_seconds": total_seconds,
        "reminders": reminders,
        "timers": app_timers::list_json(conn)?,
    }))
}

/// Applies day rollovers without recording usage (used by the minute tick).
pub fn tick(conn: &Connection, ctx: &Ctx) -> Result<Value> {
    let restored = app_timers::apply_rollovers(conn, ctx)?;
    Ok(json!({
        "restored": restored,
        "timers": app_timers::list_json(conn)?,
    }))
}

/// Most-used applications over the last `days` days, derived from the local
/// usage log. Used for the "most used" sort mode and the statistics section.
pub fn recent_totals(conn: &Connection, days: i64) -> Result<Value> {
    let mut stmt = conn.prepare(
        "SELECT package, SUM(used_seconds) AS total
           FROM usage_log
          GROUP BY package
          ORDER BY total DESC
          LIMIT ?1",
    )?;
    let rows = stmt.query_map(params![days.max(1)], |r| {
        Ok(json!({
            "package": r.get::<_, String>(0)?,
            "used_seconds": r.get::<_, i64>(1)?,
        }))
    })?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

/// Today's usage for a single package.
pub fn package_today(conn: &Connection, package: &str, date: &str) -> Result<i64> {
    conn.query_row(
        "SELECT COALESCE(used_seconds, 0) FROM usage_log WHERE package = ?1 AND date = ?2",
        params![package, date],
        |r| r.get(0),
    )
    .or_else(|e| match e {
        rusqlite::Error::QueryReturnedNoRows => Ok(0),
        other => Err(other),
    })
}

/// Deletes usage history older than `before_date` (YYYY-MM-DD).
pub fn prune(conn: &Connection, before_date: &str) -> Result<usize> {
    conn.execute("DELETE FROM usage_log WHERE date < ?1", params![before_date])
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::usage::app_timers;
    use crate::util::{days_from_civil, local_date};

    fn ctx_at(ms: i64) -> Ctx {
        Ctx { now_ms: ms, tz_minutes: 0, today: local_date(ms, 0) }
    }

    #[test]
    fn samples_are_logged_and_timers_enforced() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(day + 15 * 3_600_000);
        app_timers::set(&db.conn, "com.youtube", 45 * 60, true, 0, 0, &c).unwrap();

        let payload = json!({
            "samples": [
                {"package": "com.youtube", "seconds": 600},
                {"package": "com.instagram.android", "seconds": 120},
            ]
        });
        let out = record_samples(&db.conn, &payload, &c).unwrap();
        assert_eq!(out["recorded_seconds"], 720);
        assert!(out["newly_restricted"].as_array().unwrap().is_empty());
        assert_eq!(package_today(&db.conn, "com.instagram.android", &c.today).unwrap(), 120);

        let big = json!({"samples": [{"package": "com.youtube", "seconds": 3600}]});
        let out = record_samples(&db.conn, &big, &c).unwrap();
        assert_eq!(out["newly_restricted"], json!(["com.youtube"]));
    }

    #[test]
    fn negative_and_empty_samples_are_ignored() {
        let db = Db::open(":memory:").unwrap();
        let c = ctx_at(days_from_civil(2026, 11, 13) * 86_400_000);
        let payload = json!({
            "samples": [
                {"package": "", "seconds": 60},
                {"package": "com.x", "seconds": 0},
                {"package": "com.y", "seconds": -5}
            ]
        });
        let out = record_samples(&db.conn, &payload, &c).unwrap();
        assert_eq!(out["recorded_seconds"], 0);
    }

    #[test]
    fn pruning_removes_old_rows() {
        let db = Db::open(":memory:").unwrap();
        log_usage(&db.conn, "com.x", "2026-01-01", 100).unwrap();
        log_usage(&db.conn, "com.x", "2026-11-13", 200).unwrap();
        assert_eq!(prune(&db.conn, "2026-06-01").unwrap(), 1);
        assert_eq!(package_today(&db.conn, "com.x", "2026-11-13").unwrap(), 200);
    }
}
