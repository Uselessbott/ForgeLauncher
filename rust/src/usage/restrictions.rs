//! Restriction helpers shared by the launcher grid, search and the overlay.

use std::collections::HashSet;

use rusqlite::{params, Connection, Result};

/// True when the package is hidden because its daily limit was reached.
pub fn is_restricted(conn: &Connection, package: &str) -> Result<bool> {
    conn.query_row(
        "SELECT restricted FROM app_timers WHERE package = ?1",
        params![package],
        |r| r.get::<_, i64>(0),
    )
    .map(|v| v > 0)
    .or_else(|e| match e {
        rusqlite::Error::QueryReturnedNoRows => Ok(false),
        other => Err(other),
    })
}

pub fn restricted_set(conn: &Connection) -> Result<HashSet<String>> {
    Ok(super::app_timers::restricted_packages(conn)?.into_iter().collect())
}

/// True when a launcher-visible application should be hidden from the grid.
pub fn hidden_from_launcher(hidden: bool, restricted: bool) -> bool {
    hidden || restricted
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::usage::app_timers;
    use crate::util::{days_from_civil, local_date, Ctx};

    #[test]
    fn restriction_lookup() {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = Ctx { now_ms: day + 3_600_000, tz_minutes: 0, today: local_date(day, 0) };
        app_timers::set(&db.conn, "com.pkg", 60, true, 0, 0, &c).unwrap();
        assert!(!is_restricted(&db.conn, "com.pkg").unwrap());
        app_timers::add_usage(&db.conn, "com.pkg", 120, &c).unwrap();
        assert!(is_restricted(&db.conn, "com.pkg").unwrap());
        assert!(restricted_set(&db.conn).unwrap().contains("com.pkg"));
        assert!(!is_restricted(&db.conn, "com.other").unwrap());
    }

    #[test]
    fn hidden_or_restricted_are_invisible() {
        assert!(hidden_from_launcher(true, false));
        assert!(hidden_from_launcher(false, true));
        assert!(!hidden_from_launcher(false, false));
    }
}
