//! Floating application timer: state and placement.
//!
//! The pill itself is drawn by the Kotlin overlay service (a ~64x26dp rounded
//! window), but every decision lives here: whether it should be visible, what
//! it reads, and where the user last dragged it. The service asks a few times a
//! minute, so the overlay costs no more than a few database reads per minute.
//!
//! Two modes exist:
//! * `limit` — the foreground application has a daily allowance; the pill shows
//!   the remaining time and turns red once it runs out.
//! * `usage` — every other application; the pill shows how long it has been used
//!   today, so the floating timer is present on every app, not only limited ones.

use rusqlite::{Connection, Result};
use serde_json::{json, Value};

use crate::storage::database as db;
use crate::storage::preferences::Settings;
use crate::ui::themes;
use crate::usage::{app_timers, app_usage};
use crate::util::Ctx;

pub const KEY_OVERLAY_X: &str = "overlay_x";
pub const KEY_OVERLAY_Y: &str = "overlay_y";
/// Sentinel meaning "not positioned yet" — the service picks a sensible corner.
pub const UNSET: i64 = -1;

/// Compact remaining-time label: `50m`, `1h 30m`, `2h`, `<1m`, `0m`.
pub fn format_remaining(seconds: i64) -> String {
    if seconds <= 0 {
        return "0m".to_string();
    }
    if seconds < 60 {
        return "<1m".to_string();
    }
    let total_minutes = seconds / 60;
    let hours = total_minutes / 60;
    let minutes = total_minutes % 60;
    if hours == 0 {
        format!("{minutes}m")
    } else if minutes == 0 {
        format!("{hours}h")
    } else {
        format!("{hours}h {minutes}m")
    }
}

pub fn position(conn: &Connection) -> (i64, i64) {
    (
        db::get_int(conn, KEY_OVERLAY_X, UNSET),
        db::get_int(conn, KEY_OVERLAY_Y, UNSET),
    )
}

pub fn set_position(conn: &Connection, x: i64, y: i64) -> Result<()> {
    db::set_setting(conn, KEY_OVERLAY_X, &x.to_string())?;
    db::set_setting(conn, KEY_OVERLAY_Y, &y.to_string())?;
    Ok(())
}

/// Everything the overlay service needs for one draw.
///
/// `pending_seconds` is the time the service has observed since the last usage
/// recording, so the displayed counter advances smoothly instead of jumping once
/// a minute.
pub fn state_json(
    conn: &Connection,
    active_package: &str,
    pending_seconds: i64,
    ctx: &Ctx,
) -> Result<Value> {
    let settings = Settings::load(conn);
    let theme = themes::resolve(conn);
    let (x, y) = position(conn);
    let pending = pending_seconds.clamp(0, 6 * 3600);

    let mut visible = false;
    let mut mode = "none";
    let mut text = String::new();
    let mut remaining = 0i64;
    let mut restricted = false;
    let mut used = 0i64;
    let mut limit = 0i64;

    if settings.overlay_enabled && !active_package.is_empty() {
        match app_timers::get(conn, active_package)? {
            Some(mut t) if t.enabled && t.limit_seconds > 0 => {
                // Reflect the current usage day before reading the counter.
                let logical = crate::util::format_date(crate::util::local_day_index(
                    ctx.now_ms,
                    ctx.tz_minutes,
                    t.reset_minutes,
                ));
                if t.usage_date != logical {
                    t.used_seconds = 0;
                    t.restricted = false;
                }
                used = t.used_seconds + pending;
                limit = t.limit_seconds;
                remaining = (t.limit_seconds - used).max(0);
                restricted = t.restricted || remaining == 0;
                text = format_remaining(remaining);
                mode = "limit";
                visible = true;
            }
            _ => {
                // No allowance for this application: show how long it has been
                // used today, so every app gets the floating timer.
                let today = app_usage::package_today(conn, active_package, &ctx.today)?;
                used = today + pending;
                if used > 0 {
                    text = format_remaining(used);
                    mode = "usage";
                    visible = true;
                }
            }
        }
    }

    Ok(json!({
        "visible": visible,
        "mode": mode,
        "text": text,
        "remaining_seconds": remaining,
        "used_seconds": used,
        "limit_seconds": limit,
        "restricted": restricted,
        "x": x,
        "y": y,
        "enabled": settings.overlay_enabled,
        "alpha": 0.78,
        "colors": {
            "bg": crate::util::hex(theme.surface),
            "text": crate::util::hex(theme.text),
            "accent": crate::util::hex(theme.accent),
            "border": crate::util::hex(theme.border),
            "danger": crate::util::hex(theme.danger),
        }
    }))
}

/// Resets the saved position (used by "reset overlay position" in settings).
pub fn reset_position(conn: &Connection) -> Result<()> {
    set_position(conn, UNSET, UNSET)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::usage::{app_timers, app_usage};
    use crate::util::{days_from_civil, local_date};

    #[test]
    fn labels_are_compact() {
        assert_eq!(format_remaining(0), "0m");
        assert_eq!(format_remaining(30), "<1m");
        assert_eq!(format_remaining(50 * 60), "50m");
        assert_eq!(format_remaining(60 * 60), "1h");
        assert_eq!(format_remaining(90 * 60), "1h 30m");
        assert_eq!(format_remaining(120 * 60), "2h");
    }

    #[test]
    fn state_follows_the_active_app() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = Ctx { now_ms: day + 12 * 3_600_000, tz_minutes: 0, today: local_date(day, 0) };
        app_timers::set(&db.conn, "com.instagram.android", 30 * 60, true, 0, 0, &c).unwrap();
        app_timers::add_usage(&db.conn, "com.instagram.android", 10 * 60, &c).unwrap();

        let s = state_json(&db.conn, "com.instagram.android", 0, &c).unwrap();
        assert_eq!(s["visible"], true);
        assert_eq!(s["mode"], "limit");
        assert_eq!(s["text"], "20m");

        let none = state_json(&db.conn, "com.other", 0, &c).unwrap();
        assert_eq!(none["visible"], false);
        assert_eq!(none["text"], "");
    }

    #[test]
    fn every_app_shows_its_today_usage() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = Ctx { now_ms: day + 12 * 3_600_000, tz_minutes: 0, today: local_date(day, 0) };
        app_usage::log_usage(&db.conn, "com.x", &c.today, 15 * 60).unwrap();

        let s = state_json(&db.conn, "com.x", 0, &c).unwrap();
        assert_eq!(s["visible"], true);
        assert_eq!(s["mode"], "usage");
        assert_eq!(s["text"], "15m");
        assert_eq!(s["restricted"], false);
    }

    #[test]
    fn pending_seconds_advance_the_counter() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = Ctx { now_ms: day + 12 * 3_600_000, tz_minutes: 0, today: local_date(day, 0) };
        app_timers::set(&db.conn, "com.pkg", 10 * 60, true, 0, 0, &c).unwrap();
        app_timers::add_usage(&db.conn, "com.pkg", 4 * 60, &c).unwrap();

        let s = state_json(&db.conn, "com.pkg", 60, &c).unwrap();
        assert_eq!(s["text"], "5m");
        assert_eq!(s["used_seconds"], 5 * 60);

        // The pending time can exhaust the allowance before the next recording.
        assert_eq!(s["restricted"], false);
        let out = state_json(&db.conn, "com.pkg", 6 * 60, &c).unwrap();
        assert_eq!(out["text"], "0m");
        assert_eq!(out["restricted"], true);
    }

    #[test]
    fn disabled_overlay_reports_hidden() {
        let db = Db::open(":memory:").unwrap();
        let c = Ctx { now_ms: 1, tz_minutes: 0, today: "2026-11-13".into() };
        app_timers::set(&db.conn, "com.pkg", 600, true, 0, 0, &c).unwrap();
        db::set_setting(&db.conn, crate::storage::preferences::KEY_OVERLAY_ENABLED, "0").unwrap();
        let s = state_json(&db.conn, "com.pkg", 0, &c).unwrap();
        assert_eq!(s["visible"], false);
    }

    #[test]
    fn position_round_trips() {
        let db = Db::open(":memory:").unwrap();
        assert_eq!(position(&db.conn), (UNSET, UNSET));
        set_position(&db.conn, 120, 400).unwrap();
        assert_eq!(position(&db.conn), (120, 400));
        reset_position(&db.conn).unwrap();
        assert_eq!(position(&db.conn), (UNSET, UNSET));
    }

    #[test]
    fn restricted_app_shows_zero() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = Ctx { now_ms: day + 12 * 3_600_000, tz_minutes: 0, today: local_date(day, 0) };
        app_timers::set(&db.conn, "com.pkg", 10 * 60, true, 0, 0, &c).unwrap();
        app_timers::add_usage(&db.conn, "com.pkg", 11 * 60, &c).unwrap();
        let s = state_json(&db.conn, "com.pkg", 0, &c).unwrap();
        assert_eq!(s["text"], "0m");
        assert_eq!(s["restricted"], true);
    }
}
