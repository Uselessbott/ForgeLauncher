//! Continuous-usage tracking and category reminders.
//!
//! A "continuous" counter measures how long the *current* foreground session
//! has lasted, independently of the daily total. It ends when the application
//! leaves the foreground and starts again on return (a short grace window
//! absorbs a brief app switch or a missed minute tick). When the counter
//! crosses the category's first threshold — and again every repeat interval —
//! a single heads-up reminder is reported to the platform layer, which draws it
//! and dismisses it after a few seconds.
//!
//! Nothing here polls: the monitor already wakes once a minute, and this module
//! rides along with the foreground sample it hands the engine.

use rusqlite::{params, Connection, OptionalExtension, Result};
use serde_json::{json, Value};

use super::app_categories;
use super::app_timers;
use crate::storage::preferences::Settings;
use crate::util::{format_date, local_day_index, Ctx};

/// A gap longer than this ends the current session. The monitor polls once a
/// minute, so this also absorbs a missed tick or a brief app switch.
pub const GAP_MS: i64 = 150_000;

#[derive(Debug, Clone)]
struct Row {
    continuous_seconds: i64,
    next_reminder_seconds: i64,
    session_date: String,
    last_seen_at: i64,
    last_reminder_at: i64,
}

fn load(conn: &Connection, package: &str) -> Result<Option<Row>> {
    conn.query_row(
        "SELECT continuous_seconds, next_reminder_seconds, session_date, last_seen_at, last_reminder_at
           FROM app_continuous WHERE package = ?1",
        params![package],
        |r| {
            Ok(Row {
                continuous_seconds: r.get(0)?,
                next_reminder_seconds: r.get(1)?,
                session_date: r.get(2)?,
                last_seen_at: r.get(3)?,
                last_reminder_at: r.get(4)?,
            })
        },
    )
    .optional()
}

fn store(conn: &Connection, package: &str, row: &Row) -> Result<()> {
    conn.execute(
        "INSERT INTO app_continuous(package, continuous_seconds, next_reminder_seconds,
                                    session_date, last_seen_at, last_reminder_at)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6)
         ON CONFLICT(package) DO UPDATE SET
             continuous_seconds = excluded.continuous_seconds,
             next_reminder_seconds = excluded.next_reminder_seconds,
             session_date = excluded.session_date,
             last_seen_at = excluded.last_seen_at,
             last_reminder_at = excluded.last_reminder_at",
        params![
            package,
            row.continuous_seconds,
            row.next_reminder_seconds,
            row.session_date,
            row.last_seen_at,
            row.last_reminder_at
        ],
    )?;
    Ok(())
}

/// Category reminder profile: `(first_seconds, repeat_seconds, title, message)`.
fn profile(settings: &Settings, category: &str) -> Option<(i64, i64, String, String)> {
    match category {
        "productive" if settings.productive_reminders_enabled => Some((
            settings.productive_first_minutes * 60,
            settings.productive_repeat_minutes * 60,
            settings.productive_title.clone(),
            settings.productive_message.clone(),
        )),
        "distracting" if settings.distracting_reminders_enabled => Some((
            settings.distracting_first_minutes * 60,
            settings.distracting_repeat_minutes * 60,
            settings.distracting_title.clone(),
            settings.distracting_message.clone(),
        )),
        _ => None,
    }
}

fn label_for(conn: &Connection, package: &str) -> String {
    conn.query_row(
        "SELECT COALESCE(c.label_override, r.label)
           FROM app_registry r
           LEFT JOIN app_config c ON c.package = r.package
          WHERE r.package = ?1",
        params![package],
        |r| r.get::<_, String>(0),
    )
    .optional()
    .ok()
    .flatten()
    .unwrap_or_else(|| package.to_string())
}

/// Substitutes `{minutes}` and `{app}` in a reminder message.
fn fill(message: &str, minutes: i64, label: &str) -> String {
    message
        .replace("{minutes}", &minutes.to_string())
        .replace("{app}", label)
}

/// Observes one foreground window and returns the reminders that should fire.
///
/// `active` is the package currently in the foreground (or `None` when nothing
/// is), and `samples` are the elapsed seconds per package for this window.
pub fn observe(
    conn: &Connection,
    ctx: &Ctx,
    active: Option<&str>,
    samples: &[(String, i64)],
) -> Result<Vec<Value>> {
    let settings = Settings::load(conn);
    let logical = format_date(local_day_index(
        ctx.now_ms,
        ctx.tz_minutes,
        settings.daily_reset_minutes,
    ));

    // Roll every stale session over to the current usage day.
    let stale: Vec<(String, String)> = {
        let mut stmt = conn.prepare("SELECT package, session_date FROM app_continuous")?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
        rows.collect::<Result<Vec<_>>>()?
    };
    for (package, date) in stale {
        if date != logical {
            conn.execute(
                "UPDATE app_continuous SET continuous_seconds = 0, next_reminder_seconds = 0,
                                            session_date = ?2, last_reminder_at = 0
                  WHERE package = ?1",
                params![package, logical],
            )?;
        }
    }

    let mut reminders = Vec::new();

    match active.filter(|p| !p.is_empty()) {
        Some(package) => {
            let seconds = samples
                .iter()
                .find(|(p, _)| p == package)
                .map(|(_, s)| *s)
                .unwrap_or(0)
                .clamp(0, 6 * 3600);

            let existing = load(conn, package)?;
            let same_session = existing
                .as_ref()
                .map(|row| {
                    row.session_date == logical
                        && row.continuous_seconds > 0
                        && ctx.now_ms.saturating_sub(row.last_seen_at) <= GAP_MS
                })
                .unwrap_or(false);

            let (category, remind_enabled) = app_categories::resolve(conn, package)?;
            let profile = if settings.usage_reminders_enabled && remind_enabled {
                profile(&settings, &category)
            } else {
                None
            };

            let mut row = if same_session {
                existing.expect("same_session implies a stored row")
            } else {
                Row {
                    continuous_seconds: 0,
                    next_reminder_seconds: profile
                        .as_ref()
                        .map(|(first, _, _, _)| *first)
                        .unwrap_or(0),
                    session_date: logical.clone(),
                    last_seen_at: ctx.now_ms,
                    last_reminder_at: 0,
                }
            };

            row.continuous_seconds += seconds;
            row.session_date = logical.clone();
            row.last_seen_at = ctx.now_ms;

            match &profile {
                // Keep the schedule consistent with the current configuration.
                Some((first, _, _, _)) => {
                    if row.next_reminder_seconds <= 0 {
                        row.next_reminder_seconds = *first;
                    }
                }
                None => row.next_reminder_seconds = 0,
            }

            if let Some((_first, repeat, title, message)) = &profile {
                let cooldown_ms = settings.reminder_cooldown_minutes * 60_000;
                let due = row.next_reminder_seconds > 0
                    && row.continuous_seconds >= row.next_reminder_seconds;
                let cooled = ctx.now_ms.saturating_sub(row.last_reminder_at) >= cooldown_ms;
                if due && cooled {
                    let minutes = row.continuous_seconds / 60;
                    let label = label_for(conn, package);
                    reminders.push(json!({
                        "package": package,
                        "usage_category": category,
                        "title": title,
                        "message": fill(message, minutes, &label),
                        "continuous_seconds": row.continuous_seconds,
                        "threshold_seconds": row.next_reminder_seconds,
                    }));
                    row.last_reminder_at = ctx.now_ms;
                    row.next_reminder_seconds = row.continuous_seconds + (*repeat).max(60);
                }
            }

            store(conn, package, &row)?;

            // Every other application has left the foreground: end its session.
            conn.execute(
                "UPDATE app_continuous SET continuous_seconds = 0, next_reminder_seconds = 0
                  WHERE package <> ?1 AND continuous_seconds > 0",
                params![package],
            )?;
        }
        None => {
            // Nothing in the foreground (for example the screen is off): end
            // every session so a later return starts a fresh counter.
            conn.execute(
                "UPDATE app_continuous SET continuous_seconds = 0, next_reminder_seconds = 0
                  WHERE continuous_seconds > 0",
                [],
            )?;
        }
    }

    Ok(reminders)
}

/// Per-application state for the settings screen: category, reminder toggle,
/// the current continuous session and the daily timer, if any.
pub fn preview(conn: &Connection, package: &str, ctx: &Ctx) -> Result<Value> {
    let settings = Settings::load(conn);
    let (category, remind_enabled) = app_categories::resolve(conn, package)?;
    let row = load(conn, package)?;
    let logical = format_date(local_day_index(
        ctx.now_ms,
        ctx.tz_minutes,
        settings.daily_reset_minutes,
    ));
    let same_day = row.as_ref().map(|r| r.session_date == logical).unwrap_or(false);

    let timer = app_timers::get(conn, package)?;
    let timer_day = timer.as_ref().map(|t| {
        format_date(local_day_index(ctx.now_ms, ctx.tz_minutes, t.reset_minutes)) == t.usage_date
    }).unwrap_or(false);

    Ok(json!({
        "package": package,
        "usage_category": category,
        "remind_enabled": remind_enabled,
        "continuous_seconds": if same_day { row.as_ref().map(|r| r.continuous_seconds).unwrap_or(0) } else { 0 },
        "next_reminder_seconds": if same_day { row.as_ref().map(|r| r.next_reminder_seconds).unwrap_or(0) } else { 0 },
        "daily_used_seconds": if timer_day { timer.as_ref().map(|t| t.used_seconds).unwrap_or(0) } else { 0 },
        "limit_seconds": timer.as_ref().map(|t| t.limit_seconds).unwrap_or(0),
        "restricted": timer.as_ref().map(|t| t.restricted).unwrap_or(false),
        "has_timer": timer.is_some(),
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::usage::app_categories;
    use crate::util::{days_from_civil, local_date};

    fn ctx_at(ms: i64) -> Ctx {
        Ctx { now_ms: ms, tz_minutes: 0, today: local_date(ms, 0) }
    }

    fn day0() -> i64 {
        days_from_civil(2026, 11, 13) * 86_400_000
    }

    #[test]
    fn continuous_grows_and_resets_on_leave() {
        let db = Db::open(":memory:").unwrap();
        let c = ctx_at(day0() + 10 * 3_600_000);
        app_categories::set(&db.conn, "com.x", "distracting", 1).unwrap();

        observe(&db.conn, &c, Some("com.x"), &[("com.x".into(), 60)]).unwrap();
        let row = load(&db.conn, "com.x").unwrap().unwrap();
        assert_eq!(row.continuous_seconds, 60);

        let c2 = ctx_at(c.now_ms + 60_000);
        observe(&db.conn, &c2, Some("com.x"), &[("com.x".into(), 60)]).unwrap();
        let row = load(&db.conn, "com.x").unwrap().unwrap();
        assert_eq!(row.continuous_seconds, 120);

        // Switching to another app ends the first session.
        let c3 = ctx_at(c2.now_ms + 60_000);
        observe(&db.conn, &c3, Some("com.y"), &[("com.y".into(), 60)]).unwrap();
        let row = load(&db.conn, "com.x").unwrap().unwrap();
        assert_eq!(row.continuous_seconds, 0);
    }

    #[test]
    fn productive_reminder_fires_at_threshold_then_repeats() {
        let db = Db::open(":memory:").unwrap();
        // First reminder at 5 minutes, then every 5.
        crate::storage::database::set_setting(&db.conn, "productive_first_minutes", "5").unwrap();
        crate::storage::database::set_setting(&db.conn, "productive_repeat_minutes", "5").unwrap();
        app_categories::set(&db.conn, "com.reader", "productive", 1).unwrap();

        let base = day0() + 10 * 3_600_000;
        let mut now = base;
        let mut fired = Vec::new();
        for _ in 0..12 {
            let c = ctx_at(now);
            let out = observe(&db.conn, &c, Some("com.reader"), &[("com.reader".into(), 60)]).unwrap();
            if !out.is_empty() {
                fired.push(now - base);
            }
            now += 60_000;
        }
        // The first sample already counts a minute, so the 5-minute threshold
        // is crossed after four more ticks, and the 5-minute repeat after five.
        assert_eq!(fired, vec![4 * 60_000, 9 * 60_000]);
    }

    #[test]
    fn none_category_never_fires() {
        let db = Db::open(":memory:").unwrap();
        let mut now = day0() + 10 * 3_600_000;
        for _ in 0..30 {
            let c = ctx_at(now);
            let out = observe(&db.conn, &c, Some("com.x"), &[("com.x".into(), 60)]).unwrap();
            assert!(out.is_empty());
            now += 60_000;
        }
    }

    #[test]
    fn per_app_reminders_can_be_disabled() {
        let db = Db::open(":memory:").unwrap();
        app_categories::set(&db.conn, "com.x", "distracting", 1).unwrap();
        app_categories::set_remind(&db.conn, "com.x", false, 2).unwrap();
        let mut now = day0() + 10 * 3_600_000;
        for _ in 0..30 {
            let c = ctx_at(now);
            let out = observe(&db.conn, &c, Some("com.x"), &[("com.x".into(), 60)]).unwrap();
            assert!(out.is_empty());
            now += 60_000;
        }
    }

    #[test]
    fn gap_starts_a_new_session() {
        let db = Db::open(":memory:").unwrap();
        app_categories::set(&db.conn, "com.x", "distracting", 1).unwrap();
        let c = ctx_at(day0() + 10 * 3_600_000);
        observe(&db.conn, &c, Some("com.x"), &[("com.x".into(), 60)]).unwrap();
        // Ten minutes later the counter restarts rather than continuing.
        let c2 = ctx_at(c.now_ms + 10 * 60_000);
        observe(&db.conn, &c2, Some("com.x"), &[("com.x".into(), 60)]).unwrap();
        let row = load(&db.conn, "com.x").unwrap().unwrap();
        assert_eq!(row.continuous_seconds, 60);
    }

    #[test]
    fn preview_reports_category_and_session() {
        let db = Db::open(":memory:").unwrap();
        app_categories::set(&db.conn, "com.x", "productive", 1).unwrap();
        let c = ctx_at(day0() + 10 * 3_600_000);
        observe(&db.conn, &c, Some("com.x"), &[("com.x".into(), 300)]).unwrap();
        let p = preview(&db.conn, "com.x", &c).unwrap();
        assert_eq!(p["usage_category"], "productive");
        assert_eq!(p["continuous_seconds"], 300);
    }
}
