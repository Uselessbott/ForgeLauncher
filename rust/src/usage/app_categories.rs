//! Application usage categories: Productive / Distracting / None.
//!
//! Every application starts as `none` and is *never* categorised
//! automatically — the user assigns, changes or clears the category by hand.
//! The category only decides which reminder profile applies while the
//! application is in the foreground; per-application daily timers work
//! independently of it. This is deliberately separate from
//! `app_registry.category`, which is the icon category.

use rusqlite::{params, Connection, OptionalExtension, Result};
use serde_json::{json, Value};

/// The three categories, in display order.
pub const CATEGORIES: [&str; 3] = ["productive", "distracting", "none"];
pub const NONE: &str = "none";

/// Coerces an arbitrary string to one of [`CATEGORIES`].
pub fn normalize(value: &str) -> String {
    let v = value.trim().to_ascii_lowercase();
    if CATEGORIES.contains(&v.as_str()) {
        v
    } else {
        NONE.to_string()
    }
}

#[derive(Debug, Clone)]
pub struct AppCategory {
    pub package: String,
    pub usage_category: String,
    pub remind_enabled: bool,
    pub updated_at: i64,
}

pub fn get(conn: &Connection, package: &str) -> Result<Option<AppCategory>> {
    conn.query_row(
        "SELECT package, usage_category, remind_enabled, updated_at
           FROM app_categories WHERE package = ?1",
        params![package],
        |r| {
            Ok(AppCategory {
                package: r.get(0)?,
                usage_category: r.get(1)?,
                remind_enabled: r.get::<_, i64>(2)? > 0,
                updated_at: r.get(3)?,
            })
        },
    )
    .optional()
}

/// Resolves `(category, remind_enabled)` for a package, defaulting to
/// `("none", true)` so an unmanaged application simply has no category
/// reminders.
pub fn resolve(conn: &Connection, package: &str) -> Result<(String, bool)> {
    match get(conn, package)? {
        Some(c) => Ok((normalize(&c.usage_category), c.remind_enabled)),
        None => Ok((NONE.to_string(), true)),
    }
}

/// Assigns (or clears) the category for an application.
pub fn set(conn: &Connection, package: &str, category: &str, now_ms: i64) -> Result<()> {
    let value = normalize(category);
    conn.execute(
        "INSERT INTO app_categories(package, usage_category, remind_enabled, updated_at)
         VALUES(?1, ?2, 1, ?3)
         ON CONFLICT(package) DO UPDATE SET
             usage_category = excluded.usage_category,
             updated_at = excluded.updated_at",
        params![package, value, now_ms],
    )?;
    Ok(())
}

/// Enables or disables reminders for one application without changing its
/// category.
pub fn set_remind(conn: &Connection, package: &str, enabled: bool, now_ms: i64) -> Result<()> {
    conn.execute(
        "INSERT INTO app_categories(package, usage_category, remind_enabled, updated_at)
         VALUES(?1, 'none', ?2, ?3)
         ON CONFLICT(package) DO UPDATE SET
             remind_enabled = excluded.remind_enabled,
             updated_at = excluded.updated_at",
        params![package, if enabled { 1 } else { 0 }, now_ms],
    )?;
    Ok(())
}

/// Every categorised application with its display label (settings view).
pub fn list_json(conn: &Connection) -> Result<Value> {
    let mut stmt = conn.prepare(
        "SELECT ac.package,
                COALESCE(c.label_override, r.label) AS label,
                ac.usage_category,
                ac.remind_enabled
           FROM app_categories ac
           LEFT JOIN app_registry r ON r.package = ac.package
           LEFT JOIN app_config c ON c.package = ac.package
          ORDER BY ac.usage_category ASC, label COLLATE NOCASE ASC",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(json!({
            "package": r.get::<_, String>(0)?,
            "label": r.get::<_, Option<String>>(1)?.unwrap_or_default(),
            "usage_category": r.get::<_, String>(2)?,
            "remind_enabled": r.get::<_, i64>(3)? > 0,
        }))
    })?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    #[test]
    fn defaults_to_none() {
        let db = Db::open(":memory:").unwrap();
        assert_eq!(resolve(&db.conn, "com.x").unwrap(), ("none".to_string(), true));
    }

    #[test]
    fn set_and_clear_round_trip() {
        let db = Db::open(":memory:").unwrap();
        set(&db.conn, "com.x", "productive", 1).unwrap();
        assert_eq!(resolve(&db.conn, "com.x").unwrap().0, "productive");
        set(&db.conn, "com.x", "none", 2).unwrap();
        assert_eq!(resolve(&db.conn, "com.x").unwrap().0, "none");
    }

    #[test]
    fn invalid_category_is_coerced() {
        let db = Db::open(":memory:").unwrap();
        set(&db.conn, "com.x", "banana", 1).unwrap();
        assert_eq!(resolve(&db.conn, "com.x").unwrap().0, "none");
    }

    #[test]
    fn reminders_toggle_independently() {
        let db = Db::open(":memory:").unwrap();
        set(&db.conn, "com.x", "distracting", 1).unwrap();
        set_remind(&db.conn, "com.x", false, 2).unwrap();
        let (cat, remind) = resolve(&db.conn, "com.x").unwrap();
        assert_eq!(cat, "distracting");
        assert!(!remind);
    }
}
