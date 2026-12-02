//! Streak computation for daily habits.
//!
//! A streak counts consecutive completed days ending today (or yesterday when
//! today is still open). Missing a full day resets the current streak while
//! the historical completion rows stay in the database forever.

use std::collections::HashSet;

use rusqlite::{params, Connection, Result};

use crate::util::{date_add_days, parse_date};

/// Completion dates for a habit, most recent first.
pub fn completion_dates(conn: &Connection, habit_id: i64) -> Result<Vec<String>> {
    let mut stmt = conn.prepare(
        "SELECT date FROM habit_completions WHERE habit_id = ?1 ORDER BY date DESC",
    )?;
    let rows = stmt.query_map(params![habit_id], |r| r.get::<_, String>(0))?;
    rows.collect()
}

pub fn total_completions(conn: &Connection, habit_id: i64) -> Result<i64> {
    conn.query_row(
        "SELECT COUNT(1) FROM habit_completions WHERE habit_id = ?1",
        params![habit_id],
        |r| r.get(0),
    )
}

/// Current consecutive-day streak.
pub fn current_streak(conn: &Connection, habit_id: i64, today: &str) -> Result<i64> {
    let dates: HashSet<String> = completion_dates(conn, habit_id)?.into_iter().collect();
    if dates.is_empty() {
        return Ok(0);
    }
    // Walk backwards from today; if today is not done yet, start from yesterday
    // so an open day never breaks a streak.
    let mut cursor = if dates.contains(today) {
        today.to_string()
    } else {
        match date_add_days(today, -1) {
            Some(y) => y,
            None => return Ok(0),
        }
    };
    let mut streak = 0i64;
    while dates.contains(&cursor) {
        streak += 1;
        match date_add_days(&cursor, -1) {
            Some(prev) => cursor = prev,
            None => break,
        }
    }
    Ok(streak)
}

/// Longest streak ever achieved — shown in the habit editor.
pub fn best_streak(conn: &Connection, habit_id: i64) -> Result<i64> {
    let mut days: Vec<i64> = completion_dates(conn, habit_id)?
        .iter()
        .filter_map(|d| parse_date(d))
        .collect();
    if days.is_empty() {
        return Ok(0);
    }
    days.sort_unstable();
    let mut best = 1i64;
    let mut run = 1i64;
    for w in days.windows(2) {
        if w[1] == w[0] + 1 {
            run += 1;
            best = best.max(run);
        } else if w[1] != w[0] {
            run = 1;
        }
    }
    Ok(best)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    fn complete(db: &Db, id: i64, date: &str) {
        db.conn
            .execute(
                "INSERT OR IGNORE INTO habit_completions(habit_id, date, completed_at) VALUES(?1, ?2, 0)",
                params![id, date],
            )
            .unwrap();
    }

    #[test]
    fn streak_counts_backwards() {
        let db = Db::open(":memory:").unwrap();
        for d in ["2026-11-11", "2026-11-12", "2026-11-13"] {
            complete(&db, 1, d);
        }
        assert_eq!(current_streak(&db.conn, 1, "2026-11-13").unwrap(), 3);
        // Yesterday-anchored streak survives an open today.
        assert_eq!(current_streak(&db.conn, 1, "2026-11-14").unwrap(), 3);
    }

    #[test]
    fn missed_day_resets_current_but_not_best() {
        let db = Db::open(":memory:").unwrap();
        for d in ["2026-11-01", "2026-11-02", "2026-11-03", "2026-11-11", "2026-11-12"] {
            complete(&db, 1, d);
        }
        assert_eq!(current_streak(&db.conn, 1, "2026-11-13").unwrap(), 2);
        assert_eq!(best_streak(&db.conn, 1).unwrap(), 3);
    }

    #[test]
    fn empty_habit_has_no_streak() {
        let db = Db::open(":memory:").unwrap();
        assert_eq!(current_streak(&db.conn, 42, "2026-11-13").unwrap(), 0);
        assert_eq!(best_streak(&db.conn, 42).unwrap(), 0);
    }
}
