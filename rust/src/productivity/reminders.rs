//! Recurring reminders with arbitrary minute/hour intervals.
//!
//! Rust owns the schedule maths; the Kotlin layer only asks "when should the
//! next one fire?" and hands that single timestamp to AlarmManager. Nothing
//! polls in a loop, so a paused device costs nothing until an alarm fires.

use rusqlite::{params, Connection, Result};
use serde_json::{json, Value};

use crate::util::{get_i64, get_str, local_day_start, minutes_of_day, Ctx};

const MIN_INTERVAL_MINUTES: i64 = 1;
/// Guards against a duplicate alarm delivery producing two notifications.
const DEDUP_WINDOW_MS: i64 = 20_000;

#[derive(Debug, Clone)]
pub struct Reminder {
    pub id: i64,
    pub title: String,
    pub description: String,
    pub interval_minutes: i64,
    pub start_minutes: i64,
    pub end_minutes: i64,
    pub enabled: bool,
    pub created_at: i64,
    pub last_fired_at: i64,
    pub next_fire_at: i64,
}

impl Reminder {
    fn to_json(&self) -> Value {
        json!({
            "id": self.id,
            "title": self.title,
            "description": self.description,
            "interval_minutes": self.interval_minutes,
            "start_minutes": self.start_minutes,
            "end_minutes": self.end_minutes,
            "enabled": self.enabled,
            "next_fire_at": self.next_fire_at,
        })
    }
}

pub fn list(conn: &Connection) -> Result<Vec<Reminder>> {
    let mut stmt = conn.prepare(
        "SELECT id, title, description, interval_minutes, start_minutes, end_minutes,
                enabled, created_at, last_fired_at, next_fire_at
           FROM reminders ORDER BY id ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(Reminder {
            id: r.get(0)?,
            title: r.get(1)?,
            description: r.get(2)?,
            interval_minutes: r.get(3)?,
            start_minutes: r.get(4)?,
            end_minutes: r.get(5)?,
            enabled: r.get::<_, i64>(6)? > 0,
            created_at: r.get(7)?,
            last_fired_at: r.get(8)?,
            next_fire_at: r.get(9)?,
        })
    })?;
    rows.collect()
}

pub fn list_json(conn: &Connection) -> Result<Value> {
    Ok(json!(list(conn)?
        .iter()
        .map(Reminder::to_json)
        .collect::<Vec<_>>()))
}

fn get(conn: &Connection, id: i64) -> Result<Option<Reminder>> {
    Ok(list(conn)?.into_iter().find(|r| r.id == id))
}

// ---------------------------------------------------------------------------
// Schedule maths
// ---------------------------------------------------------------------------

fn in_window(minute: i64, start: i64, end: i64) -> bool {
    if start <= end {
        minute >= start && minute <= end
    } else {
        // Overnight window, e.g. 22:00 -> 06:00.
        minute >= start || minute <= end
    }
}

/// Returns `ts_ms` unchanged when it falls inside the active window, otherwise
/// the next moment the window opens.
pub fn next_window_time(ts_ms: i64, tz_minutes: i64, start: i64, end: i64) -> i64 {
    let minute = minutes_of_day(ts_ms, tz_minutes);
    if in_window(minute, start, end) {
        return ts_ms;
    }
    let day_start = local_day_start(ts_ms, tz_minutes);
    if start <= end {
        if minute < start {
            day_start + start * 60_000
        } else {
            day_start + 86_400_000 + start * 60_000
        }
    } else {
        // Overnight: outside means we are in the gap (end, start).
        day_start + start * 60_000
    }
}

/// Next fire time given an anchor (the last fire, or the creation time when the
/// reminder has never fired) and the interval.
///
/// If the resulting time is already in the past — the phone was off, the app
/// was closed — the reminder fires once as soon as possible instead of
/// replaying a backlog.
pub fn compute_next(
    now_ms: i64,
    tz_minutes: i64,
    anchor_ms: i64,
    interval_minutes: i64,
    start: i64,
    end: i64,
) -> i64 {
    let interval = interval_minutes.max(MIN_INTERVAL_MINUTES) * 60_000;
    let base = anchor_ms + interval;
    let base = base.max(now_ms);
    next_window_time(base, tz_minutes, start, end)
}

// ---------------------------------------------------------------------------
// Mutations
// ---------------------------------------------------------------------------

pub fn add(
    conn: &Connection,
    title: &str,
    description: &str,
    interval_minutes: i64,
    start_minutes: i64,
    end_minutes: i64,
    enabled: bool,
    now_ms: i64,
    tz_minutes: i64,
) -> Result<i64> {
    let interval = interval_minutes.max(MIN_INTERVAL_MINUTES);
    let start = start_minutes.clamp(0, 1439);
    let end = end_minutes.clamp(0, 1439);
    let next = if enabled {
        compute_next(now_ms, tz_minutes, now_ms, interval, start, end)
    } else {
        0
    };
    conn.execute(
        "INSERT INTO reminders(title, description, interval_minutes, start_minutes,
                               end_minutes, enabled, created_at, last_fired_at, next_fire_at)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, 0, ?8)",
        params![
            title.trim(),
            description.trim(),
            interval,
            start,
            end,
            if enabled { 1 } else { 0 },
            now_ms,
            next
        ],
    )?;
    Ok(conn.last_insert_rowid())
}

/// Applies a partial update. Missing keys keep their current value.
pub fn update(conn: &Connection, payload: &Value, ctx: &Ctx) -> Result<bool> {
    let Some(id) = get_i64(payload, "id") else {
        return Ok(false);
    };
    let Some(current) = get(conn, id)? else {
        return Ok(false);
    };
    let title = get_str(payload, "title")
        .map(|s| s.trim().to_string())
        .unwrap_or(current.title);
    let description = get_str(payload, "description")
        .map(|s| s.trim().to_string())
        .unwrap_or(current.description);
    let interval = get_i64(payload, "interval_minutes")
        .unwrap_or(current.interval_minutes)
        .max(MIN_INTERVAL_MINUTES);
    let start = get_i64(payload, "start_minutes")
        .unwrap_or(current.start_minutes)
        .clamp(0, 1439);
    let end = get_i64(payload, "end_minutes")
        .unwrap_or(current.end_minutes)
        .clamp(0, 1439);
    let enabled = crate::util::get_bool(payload, "enabled").unwrap_or(current.enabled);

    // Editing a reminder restarts its cadence from now, which is what users
    // expect after changing the interval.
    let (last_fired, next) = if enabled {
        let next = compute_next(ctx.now_ms, ctx.tz_minutes, ctx.now_ms, interval, start, end);
        (0i64, next)
    } else {
        (current.last_fired_at, 0i64)
    };

    conn.execute(
        "UPDATE reminders
            SET title = ?2, description = ?3, interval_minutes = ?4, start_minutes = ?5,
                end_minutes = ?6, enabled = ?7, last_fired_at = ?8, next_fire_at = ?9
          WHERE id = ?1",
        params![
            id,
            title,
            description,
            interval,
            start,
            end,
            if enabled { 1 } else { 0 },
            last_fired,
            next
        ],
    )?;
    Ok(true)
}

pub fn set_enabled(conn: &Connection, id: i64, enabled: bool, ctx: &Ctx) -> Result<bool> {
    let Some(current) = get(conn, id)? else {
        return Ok(false);
    };
    let next = if enabled {
        compute_next(
            ctx.now_ms,
            ctx.tz_minutes,
            ctx.now_ms,
            current.interval_minutes,
            current.start_minutes,
            current.end_minutes,
        )
    } else {
        0
    };
    conn.execute(
        "UPDATE reminders SET enabled = ?2, last_fired_at = 0, next_fire_at = ?3 WHERE id = ?1",
        params![id, if enabled { 1 } else { 0 }, next],
    )?;
    Ok(true)
}

pub fn remove(conn: &Connection, id: i64) -> Result<()> {
    conn.execute("DELETE FROM reminders WHERE id = ?1", params![id])?;
    Ok(())
}

/// Recomputes and persists the next fire time for every reminder.
///
/// Returns the ids the caller must cancel (all of them, so deleted or disabled
/// alarms are cleared) plus the alarms that should now be registered.
pub fn schedule(conn: &Connection, ctx: &Ctx) -> Result<Value> {
    let all = list(conn)?;
    let cancel: Vec<i64> = all.iter().map(|r| r.id).collect();
    let mut fires = Vec::new();
    for r in &all {
        if !r.enabled {
            conn.execute(
                "UPDATE reminders SET next_fire_at = 0 WHERE id = ?1",
                params![r.id],
            )?;
            continue;
        }
        let anchor = if r.last_fired_at > 0 { r.last_fired_at } else { r.created_at };
        let next = compute_next(
            ctx.now_ms,
            ctx.tz_minutes,
            anchor,
            r.interval_minutes,
            r.start_minutes,
            r.end_minutes,
        );
        conn.execute(
            "UPDATE reminders SET next_fire_at = ?2 WHERE id = ?1",
            params![r.id, next],
        )?;
        fires.push(json!({
            "id": r.id,
            "title": r.title,
            "description": r.description,
            "interval_minutes": r.interval_minutes,
            "fire_at": next,
        }));
    }
    Ok(json!({ "cancel": cancel, "fires": fires }))
}

/// Called by the alarm receiver. Returns whether a notification should be
/// posted, and the freshly computed next fire time.
pub fn fired(conn: &Connection, id: i64, ctx: &Ctx) -> Result<Value> {
    let Some(r) = get(conn, id)? else {
        return Ok(json!({ "notify": false, "reason": "missing" }));
    };
    if !r.enabled {
        return Ok(json!({ "notify": false, "reason": "disabled" }));
    }
    let duplicate = ctx.now_ms - r.last_fired_at < DEDUP_WINDOW_MS;
    let next = compute_next(
        ctx.now_ms,
        ctx.tz_minutes,
        ctx.now_ms,
        r.interval_minutes,
        r.start_minutes,
        r.end_minutes,
    );
    conn.execute(
        "UPDATE reminders SET last_fired_at = ?2, next_fire_at = ?3 WHERE id = ?1",
        params![id, ctx.now_ms, next],
    )?;
    Ok(json!({
        "notify": !duplicate,
        "id": r.id,
        "title": r.title,
        "description": r.description,
        "interval_minutes": r.interval_minutes,
        "next_fire_at": next,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::util::{days_from_civil, format_date, local_date};

    fn ctx_at(ms: i64) -> Ctx {
        Ctx {
            now_ms: ms,
            tz_minutes: 0,
            today: local_date(ms, 0),
        }
    }

    #[test]
    fn arbitrary_intervals_are_accepted() {
        let db = Db::open(":memory:").unwrap();
        let t = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = ctx_at(t + 9 * 3_600_000);
        for minutes in [15, 30, 45, 60, 120, 360, 720, 7, 50] {
            let id = add(&db.conn, "R", "", minutes, 0, 1439, true, c.now_ms, 0).unwrap();
            let r = get(&db.conn, id).unwrap().unwrap();
            assert_eq!(r.interval_minutes, minutes);
            assert_eq!(r.next_fire_at, c.now_ms + minutes * 60_000);
        }
    }

    #[test]
    fn window_defers_outside_hours() {
        let db = Db::open(":memory:").unwrap();
        // 22:00 local, window 08:00-20:00 -> next fire lands at 08:00 tomorrow.
        let t = days_from_civil(2026, 11, 13) * 86_400_000 + 22 * 3_600_000;
        let id = add(&db.conn, "R", "", 60, 8 * 60, 20 * 60, true, t, 0).unwrap();
        let r = get(&db.conn, id).unwrap().unwrap();
        let expected = days_from_civil(2026, 11, 14) * 86_400_000 + 8 * 3_600_000;
        assert_eq!(r.next_fire_at, expected);
        assert_eq!(format_date(crate::util::div_floor(r.next_fire_at, 86_400_000)), "2026-11-14");
    }

    #[test]
    fn overnight_window_is_supported() {
        let t = days_from_civil(2026, 11, 13) * 86_400_000 + 12 * 3_600_000;
        // 22:00 -> 06:00 window, at noon -> next open is 22:00 today.
        let next = next_window_time(t, 0, 22 * 60, 6 * 60);
        assert_eq!(next, days_from_civil(2026, 11, 13) * 86_400_000 + 22 * 3_600_000);
        // 23:00 is inside the window.
        let inside = t + 11 * 3_600_000;
        assert_eq!(next_window_time(inside, 0, 22 * 60, 6 * 60), inside);
    }

    #[test]
    fn fired_deduplicates_and_reschedules() {
        let db = Db::open(":memory:").unwrap();
        let t = days_from_civil(2026, 11, 13) * 86_400_000;
        let id = add(&db.conn, "Water", "", 45, 0, 1439, true, t, 0).unwrap();
        let c = ctx_at(t + 45 * 60_000);
        let first = fired(&db.conn, id, &c).unwrap();
        assert_eq!(first["notify"], true);
        let second = fired(&db.conn, id, &c).unwrap();
        assert_eq!(second["notify"], false);
        assert_eq!(first["next_fire_at"], t + 90 * 60_000);
    }

    #[test]
    fn schedule_cancels_everything_and_returns_enabled_fires() {
        let db = Db::open(":memory:").unwrap();
        let t = days_from_civil(2026, 11, 13) * 86_400_000;
        let a = add(&db.conn, "A", "", 15, 0, 1439, true, t, 0).unwrap();
        let b = add(&db.conn, "B", "", 60, 0, 1439, false, t, 0).unwrap();
        let s = schedule(&db.conn, &ctx_at(t)).unwrap();
        assert_eq!(s["cancel"].as_array().unwrap().len(), 2);
        let fires = s["fires"].as_array().unwrap();
        assert_eq!(fires.len(), 1);
        assert_eq!(fires[0]["id"], a);
        assert_ne!(fires[0]["id"], b);
    }

    #[test]
    fn missed_fires_do_not_replay_a_backlog() {
        let db = Db::open(":memory:").unwrap();
        let t = days_from_civil(2026, 11, 13) * 86_400_000;
        let id = add(&db.conn, "R", "", 30, 0, 1439, true, t, 0).unwrap();
        // App was closed for 8 hours.
        let later = t + 8 * 3_600_000;
        let s = schedule(&db.conn, &ctx_at(later)).unwrap();
        assert_eq!(s["fires"][0]["fire_at"], later); // fire once, immediately
        let _ = id;
    }

    #[test]
    fn disabling_stops_fires() {
        let db = Db::open(":memory:").unwrap();
        let t = days_from_civil(2026, 11, 13) * 86_400_000;
        let id = add(&db.conn, "R", "", 30, 0, 1439, true, t, 0).unwrap();
        assert!(set_enabled(&db.conn, id, false, &ctx_at(t)).unwrap());
        let s = schedule(&db.conn, &ctx_at(t)).unwrap();
        assert_eq!(s["fires"].as_array().unwrap().len(), 0);
        assert_eq!(fired(&db.conn, id, &ctx_at(t + 3_600_000)).unwrap()["notify"], false);
    }
}
