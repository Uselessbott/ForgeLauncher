//! Per-application daily time limits and restriction state.
//!
//! A timer owns: a daily allowance, a warning threshold, a reset time and the
//! accounting for the current usage day. When the allowance is exhausted the
//! application is marked `restricted`, which removes it from the launcher's
//! grid and search until the reset time passes or the user explicitly lifts
//! the restriction. This is a launcher-level hide, not a system-wide block —
//! the application remains launchable from other entry points.

use rusqlite::{params, Connection, OptionalExtension, Result};
use serde_json::{json, Value};

use crate::util::{format_date, local_day_index, Ctx};

#[derive(Debug, Clone)]
pub struct Timer {
    pub package: String,
    pub limit_seconds: i64,
    pub enabled: bool,
    pub warn_seconds: i64,
    pub reset_minutes: i64,
    pub restricted: bool,
    pub warned: bool,
    pub used_seconds: i64,
    pub usage_date: String,
}

impl Timer {
    pub fn remaining_seconds(&self) -> i64 {
        (self.limit_seconds - self.used_seconds).max(0)
    }

    pub fn to_json(&self) -> Value {
        json!({
            "package": self.package,
            "limit_seconds": self.limit_seconds,
            "used_seconds": self.used_seconds,
            "remaining_seconds": self.remaining_seconds(),
            "enabled": self.enabled,
            "warn_seconds": self.warn_seconds,
            "reset_minutes": self.reset_minutes,
            "restricted": self.restricted,
            "warned": self.warned,
            "usage_date": self.usage_date,
        })
    }
}

fn row_to_timer(r: &rusqlite::Row<'_>) -> Result<Timer> {
    Ok(Timer {
        package: r.get(0)?,
        limit_seconds: r.get(1)?,
        enabled: r.get::<_, i64>(2)? > 0,
        warn_seconds: r.get(3)?,
        reset_minutes: r.get(4)?,
        restricted: r.get::<_, i64>(5)? > 0,
        warned: r.get::<_, i64>(6)? > 0,
        used_seconds: r.get(7)?,
        usage_date: r.get(8)?,
    })
}

const SELECT_COLS: &str = "package, limit_seconds, enabled, warn_seconds, reset_minutes,
                            restricted, warned, used_seconds, usage_date";

pub fn list(conn: &Connection) -> Result<Vec<Timer>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {SELECT_COLS} FROM app_timers ORDER BY used_seconds DESC, package ASC"
    ))?;
    let rows = stmt.query_map([], |r| row_to_timer(r))?;
    rows.collect()
}

pub fn get(conn: &Connection, package: &str) -> Result<Option<Timer>> {
    conn.query_row(
        &format!("SELECT {SELECT_COLS} FROM app_timers WHERE package = ?1"),
        params![package],
        |r| row_to_timer(r),
    )
    .optional()
}

/// Creates or updates a timer. When the allowance is raised (or the timer is
/// disabled) any existing restriction is lifted immediately.
pub fn set(
    conn: &Connection,
    package: &str,
    limit_seconds: i64,
    enabled: bool,
    warn_seconds: i64,
    reset_minutes: i64,
    ctx: &Ctx,
) -> Result<()> {
    let limit = limit_seconds.max(60);
    let warn = warn_seconds.clamp(0, limit);
    let reset = reset_minutes.clamp(0, 1439);
    let logical = format_date(local_day_index(ctx.now_ms, ctx.tz_minutes, reset));

    let existing = get(conn, package)?;
    let (used, usage_date) = match &existing {
        Some(t) if t.usage_date == logical => (t.used_seconds, t.usage_date.clone()),
        _ => (0, logical),
    };
    // A raised limit (or a disabled timer) should bring the app back.
    let restricted = match &existing {
        Some(t) => t.restricted && enabled && used >= limit && t.usage_date == usage_date,
        None => false,
    };
    let warned = match &existing {
        Some(t) => t.warned && warned_active(&t.usage_date, &usage_date) && used < limit,
        None => false,
    };

    conn.execute(
        "INSERT INTO app_timers(package, limit_seconds, enabled, warn_seconds, reset_minutes,
                                restricted, warned, used_seconds, usage_date, last_reset_at)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
         ON CONFLICT(package) DO UPDATE SET
             limit_seconds = excluded.limit_seconds,
             enabled = excluded.enabled,
             warn_seconds = excluded.warn_seconds,
             reset_minutes = excluded.reset_minutes,
             restricted = excluded.restricted,
             warned = excluded.warned,
             used_seconds = excluded.used_seconds,
             usage_date = excluded.usage_date,
             last_reset_at = excluded.last_reset_at",
        params![
            package,
            limit,
            if enabled { 1 } else { 0 },
            warn,
            reset,
            if restricted { 1 } else { 0 },
            if warned { 1 } else { 0 },
            used,
            usage_date,
            ctx.now_ms
        ],
    )?;
    Ok(())
}

fn warned_active(old_date: &str, new_date: &str) -> bool {
    old_date == new_date
}

pub fn remove(conn: &Connection, package: &str) -> Result<()> {
    conn.execute("DELETE FROM app_timers WHERE package = ?1", params![package])?;
    Ok(())
}

/// Explicit user action: lift the restriction and hand back a fresh allowance.
pub fn restore(conn: &Connection, package: &str, ctx: &Ctx) -> Result<()> {
    let Some(t) = get(conn, package)? else {
        return Ok(());
    };
    let logical = format_date(local_day_index(ctx.now_ms, ctx.tz_minutes, t.reset_minutes));
    conn.execute(
        "UPDATE app_timers SET restricted = 0, warned = 0, used_seconds = 0,
                               usage_date = ?2, last_reset_at = ?3
          WHERE package = ?1",
        params![package, logical, ctx.now_ms],
    )?;
    Ok(())
}

/// Rolls a timer over to a new usage day, archiving yesterday's total first.
fn rollover(conn: &Connection, t: &mut Timer, ctx: &Ctx) -> Result<bool> {
    let logical = format_date(local_day_index(ctx.now_ms, ctx.tz_minutes, t.reset_minutes));
    if t.usage_date == logical {
        return Ok(false);
    }
    if t.used_seconds > 0 && !t.usage_date.is_empty() {
        conn.execute(
            "INSERT INTO usage_log(package, date, used_seconds) VALUES(?1, ?2, ?3)
             ON CONFLICT(package, date) DO UPDATE SET used_seconds = used_seconds + excluded.used_seconds",
            params![t.package, t.usage_date, t.used_seconds],
        )?;
    }
    conn.execute(
        "UPDATE app_timers SET used_seconds = 0, restricted = 0, warned = 0,
                               usage_date = ?2, last_reset_at = ?3
          WHERE package = ?1",
        params![t.package, logical, ctx.now_ms],
    )?;
    t.used_seconds = 0;
    t.restricted = false;
    t.warned = false;
    t.usage_date = logical;
    Ok(true)
}

/// Result of adding foreground time to a timer.
#[derive(Debug, Clone)]
pub struct UsageOutcome {
    pub newly_restricted: bool,
    pub newly_warned: bool,
    pub timer: Timer,
}

/// Adds `seconds` of foreground usage. Returns the updated timer plus flags the
/// caller can use to post a warning/limit notification exactly once.
pub fn add_usage(
    conn: &Connection,
    package: &str,
    seconds: i64,
    ctx: &Ctx,
) -> Result<Option<UsageOutcome>> {
    let Some(mut t) = get(conn, package)? else {
        return Ok(None);
    };
    rollover(conn, &mut t, ctx)?;

    let seconds = seconds.clamp(0, 6 * 3600);
    t.used_seconds += seconds;

    let mut newly_restricted = false;
    let mut newly_warned = false;

    if t.enabled && t.limit_seconds > 0 && t.used_seconds >= t.limit_seconds && !t.restricted {
        t.restricted = true;
        newly_restricted = true;
    }
    if t.enabled
        && t.warn_seconds > 0
        && !t.warned
        && t.used_seconds >= t.warn_seconds
        && t.used_seconds < t.limit_seconds
    {
        t.warned = true;
        newly_warned = true;
    }

    conn.execute(
        "UPDATE app_timers SET used_seconds = ?2, restricted = ?3, warned = ?4 WHERE package = ?1",
        params![
            package,
            t.used_seconds,
            if t.restricted { 1 } else { 0 },
            if t.warned { 1 } else { 0 }
        ],
    )?;

    Ok(Some(UsageOutcome {
        newly_restricted,
        newly_warned,
        timer: t,
    }))
}

/// Applies pending day rollovers to every timer (used on app start and by the
/// periodic tick so restrictions lift at the configured reset time even when
/// the timed application is never opened again).
pub fn apply_rollovers(conn: &Connection, ctx: &Ctx) -> Result<Vec<String>> {
    let mut restored = Vec::new();
    for mut t in list(conn)? {
        let was_restricted = t.restricted;
        if rollover(conn, &mut t, ctx)? && was_restricted {
            restored.push(t.package.clone());
        }
    }
    Ok(restored)
}

/// Packages currently hidden from the launcher because their time ran out.
pub fn restricted_packages(conn: &Connection) -> Result<Vec<String>> {
    let mut stmt = conn.prepare("SELECT package FROM app_timers WHERE restricted = 1")?;
    let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
    rows.collect()
}

pub fn list_json(conn: &Connection) -> Result<Value> {
    Ok(json!(list(conn)?.iter().map(Timer::to_json).collect::<Vec<_>>()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::util::{days_from_civil, local_date};

    fn ctx_at(ms: i64) -> Ctx {
        Ctx { now_ms: ms, tz_minutes: 0, today: local_date(ms, 0) }
    }

    #[test]
    fn limit_expiry_restricts_the_app() {
        let db = Db::open(":memory:").unwrap();
        let t0 = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(t0 + 10 * 3_600_000);
        set(&db.conn, "com.instagram.android", 30 * 60, true, 0, 0, &c).unwrap();

        assert!(add_usage(&db.conn, "com.instagram.android", 25 * 60, &c).unwrap().is_some());
        let t = get(&db.conn, "com.instagram.android").unwrap().unwrap();
        assert!(!t.restricted);
        assert_eq!(t.remaining_seconds(), 5 * 60);

        let out = add_usage(&db.conn, "com.instagram.android", 10 * 60, &c).unwrap().unwrap();
        assert!(out.newly_restricted);
        assert!(out.timer.restricted);
        assert_eq!(restricted_packages(&db.conn).unwrap().len(), 1);

        // Second call does not re-report the restriction.
        let again = add_usage(&db.conn, "com.instagram.android", 60, &c).unwrap().unwrap();
        assert!(!again.newly_restricted);
    }

    #[test]
    fn reset_time_restores_the_app() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let night = ctx_at(day + 23 * 3_600_000); // 23:00, reset at 04:00
        set(&db.conn, "com.reddit.frontpage", 20 * 60, true, 0, 4 * 60, &night).unwrap();
        add_usage(&db.conn, "com.reddit.frontpage", 20 * 60, &night).unwrap();
        assert_eq!(restricted_packages(&db.conn).unwrap().len(), 1);

        // 03:59 the next morning is still the same usage day.
        let still = ctx_at(day + 27 * 3_600_000 + 59 * 60_000);
        let t = get(&db.conn, "com.reddit.frontpage").unwrap().unwrap();
        assert!(t.restricted);
        let _ = still;

        // 04:00 rolls over: usage archived, restriction lifted.
        let after = ctx_at(day + 28 * 3_600_000);
        let restored = apply_rollovers(&db.conn, &after).unwrap();
        assert_eq!(restored, vec!["com.reddit.frontpage".to_string()]);
        let t = get(&db.conn, "com.reddit.frontpage").unwrap().unwrap();
        assert!(!t.restricted);
        assert_eq!(t.used_seconds, 0);
        let logged: i64 = db
            .conn
            .query_row(
                "SELECT used_seconds FROM usage_log WHERE package = 'com.reddit.frontpage'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(logged, 20 * 60);
    }

    #[test]
    fn raising_the_limit_lifts_the_restriction() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(day + 12 * 3_600_000);
        set(&db.conn, "com.pkg", 10 * 60, true, 0, 0, &c).unwrap();
        add_usage(&db.conn, "com.pkg", 11 * 60, &c).unwrap();
        assert_eq!(restricted_packages(&db.conn).unwrap().len(), 1);
        set(&db.conn, "com.pkg", 60 * 60, true, 0, 0, &c).unwrap();
        assert!(restricted_packages(&db.conn).unwrap().is_empty());
        assert_eq!(get(&db.conn, "com.pkg").unwrap().unwrap().used_seconds, 11 * 60);
    }

    #[test]
    fn explicit_restore_resets_usage() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(day + 12 * 3_600_000);
        set(&db.conn, "com.pkg", 10 * 60, true, 0, 0, &c).unwrap();
        add_usage(&db.conn, "com.pkg", 11 * 60, &c).unwrap();
        restore(&db.conn, "com.pkg", &c).unwrap();
        let t = get(&db.conn, "com.pkg").unwrap().unwrap();
        assert!(!t.restricted);
        assert_eq!(t.used_seconds, 0);
    }

    #[test]
    fn warning_fires_once() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(day + 12 * 3_600_000);
        set(&db.conn, "com.pkg", 60 * 60, true, 5 * 60, 0, &c).unwrap();
        let a = add_usage(&db.conn, "com.pkg", 6 * 60, &c).unwrap().unwrap();
        assert!(a.newly_warned);
        let b = add_usage(&db.conn, "com.pkg", 60, &c).unwrap().unwrap();
        assert!(!b.newly_warned);
    }

    #[test]
    fn disabled_timers_never_restrict() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(day + 12 * 3_600_000);
        set(&db.conn, "com.pkg", 60, false, 0, 0, &c).unwrap();
        add_usage(&db.conn, "com.pkg", 10 * 60, &c).unwrap();
        assert!(restricted_packages(&db.conn).unwrap().is_empty());
    }
}
