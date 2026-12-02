//! Application registry: discovery sync, per-app configuration, ordering and
//! search.
//!
//! Kotlin enumerates launchable activities through `LauncherApps` (the only way
//! to do so efficiently) and pushes `(package, label, category-hint)` rows
//! here. Rust owns everything else: hidden state, custom labels, icon category
//! overrides, manual ordering, launch counters and the visible/hidden decision
//! that makes expired applications vanish from the grid and search.

use rusqlite::{params, Connection, Result};
use serde_json::{json, Value};

use crate::storage::preferences::Settings;
use crate::util::get_str;

pub fn sync(conn: &Connection, apps: &[Value], now_ms: i64) -> Result<usize> {
    let tx = conn.unchecked_transaction()?;
    // Anything not reported in this pass is no longer installed.
    tx.execute("UPDATE app_registry SET installed = 0", [])?;

    let mut next_order: i64 = tx
        .query_row(
            "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM app_config",
            [],
            |r| r.get(0),
        )
        .unwrap_or(0);

    for app in apps {
        let Some(package) = get_str(app, "package") else {
            continue;
        };
        if package.is_empty() {
            continue;
        }
        let label = get_str(app, "label").unwrap_or(package);
        let category = get_str(app, "category").unwrap_or("app");

        tx.execute(
            "INSERT INTO app_registry(package, label, category, installed, updated_at)
             VALUES(?1, ?2, ?3, 1, ?4)
             ON CONFLICT(package) DO UPDATE SET
                 label = excluded.label,
                 category = excluded.category,
                 installed = 1,
                 updated_at = excluded.updated_at",
            params![package, label, category, now_ms],
        )?;

        let exists: i64 = tx.query_row(
            "SELECT COUNT(1) FROM app_config WHERE package = ?1",
            params![package],
            |r| r.get(0),
        )?;
        if exists == 0 {
            tx.execute(
                "INSERT INTO app_config(package, hidden, category, category_locked, sort_order)
                 VALUES(?1, 0, ?2, 0, ?3)",
                params![package, category, next_order],
            )?;
            next_order += 1;
        } else {
            // Only refresh the auto-detected category when the user has not
            // pinned one manually.
            tx.execute(
                "UPDATE app_config SET category = ?2
                  WHERE package = ?1 AND category_locked = 0",
                params![package, category],
            )?;
        }
    }
    // Applications that disappeared take their launcher artefacts with them:
    // shortcuts, dock slots and icon customisations are cleaned up here so no
    // stale entry survives an uninstall.
    tx.execute(
        "DELETE FROM home_items WHERE kind = 'shortcut' AND package IS NOT NULL
           AND package NOT IN (SELECT package FROM app_registry WHERE installed = 1)",
        [],
    )?;
    tx.execute(
        "DELETE FROM dock_items WHERE package NOT IN
           (SELECT package FROM app_registry WHERE installed = 1)",
        [],
    )?;
    tx.execute(
        "DELETE FROM app_icons WHERE package NOT IN
           (SELECT package FROM app_registry WHERE installed = 1)",
        [],
    )?;
    tx.commit()?;
    Ok(apps.len())
}

fn order_clause(sort_mode: &str) -> &'static str {
    match sort_mode {
        "alphabetical" => "COALESCE(c.label_override, r.label) COLLATE NOCASE ASC",
        "recent" => "COALESCE(c.last_opened, 0) DESC, COALESCE(c.label_override, r.label) COLLATE NOCASE ASC",
        "used" => "COALESCE(c.launch_count, 0) DESC, COALESCE(c.label_override, r.label) COLLATE NOCASE ASC",
        _ => "COALESCE(c.sort_order, 999999) ASC, COALESCE(c.label_override, r.label) COLLATE NOCASE ASC",
    }
}

const BASE_SELECT: &str = "SELECT r.package,
        COALESCE(c.label_override, r.label) AS label,
        COALESCE(c.category, r.category) AS category,
        COALESCE(c.hidden, 0) AS hidden,
        COALESCE(t.restricted, 0) AS restricted,
        COALESCE(c.sort_order, 999999) AS sort_order,
        COALESCE(c.last_opened, 0) AS last_opened,
        COALESCE(c.launch_count, 0) AS launch_count,
        COALESCE(t.limit_seconds, 0) AS limit_seconds,
        COALESCE(ac.usage_category, 'none') AS usage_category,
        COALESCE(ac.remind_enabled, 1) AS remind_enabled
   FROM app_registry r
   LEFT JOIN app_config c ON c.package = r.package
   LEFT JOIN app_timers t ON t.package = r.package
   LEFT JOIN app_categories ac ON ac.package = r.package
  WHERE r.installed = 1";

fn row_to_app(r: &rusqlite::Row<'_>) -> Result<Value> {
    let hidden = r.get::<_, i64>(3)? > 0;
    let restricted = r.get::<_, i64>(4)? > 0;
    Ok(json!({
        "package": r.get::<_, String>(0)?,
        "label": r.get::<_, String>(1)?,
        "category": r.get::<_, String>(2)?,
        "hidden": hidden,
        "restricted": restricted,
        "visible": !hidden && !restricted,
        "sort_order": r.get::<_, i64>(5)?,
        "last_opened": r.get::<_, i64>(6)?,
        "launch_count": r.get::<_, i64>(7)?,
        "has_timer": r.get::<_, i64>(8)? > 0,
        "usage_category": r.get::<_, String>(9)?,
        "remind_enabled": r.get::<_, i64>(10)? > 0,
    }))
}

/// Every installed application, ordered for display. Hidden/restricted apps
/// are included with flags so the settings screens can manage them.
pub fn list_json(conn: &Connection) -> Result<Value> {
    let settings = Settings::load(conn);
    let sql = format!("{BASE_SELECT} ORDER BY {}", order_clause(&settings.sort_mode));
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], row_to_app)?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

/// Launcher-visible applications only, in display order.
pub fn visible_json(conn: &Connection) -> Result<Value> {
    let settings = Settings::load(conn);
    let sql = format!(
        "{BASE_SELECT} AND COALESCE(c.hidden, 0) = 0 AND COALESCE(t.restricted, 0) = 0
         ORDER BY {}",
        order_clause(&settings.sort_mode)
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map([], row_to_app)?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

fn like_escape(input: &str) -> String {
    input
        .replace('\\', "\\\\")
        .replace('%', "\\%")
        .replace('_', "\\_")
}

/// Fast, index-free but tiny search across visible applications.
///
/// Prefix matches rank first, then substring matches, both case-insensitive.
pub fn search_json(conn: &Connection, query: &str, limit: i64) -> Result<Value> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(json!([]));
    }
    let escaped = like_escape(q);
    let contains = format!("%{escaped}%");
    let prefix = format!("{escaped}%");
    let sql = format!(
        "{BASE_SELECT} AND COALESCE(c.hidden, 0) = 0 AND COALESCE(t.restricted, 0) = 0
           AND COALESCE(c.label_override, r.label) LIKE ?1 ESCAPE '\\'
         ORDER BY
           CASE WHEN COALESCE(c.label_override, r.label) LIKE ?2 ESCAPE '\\' THEN 0 ELSE 1 END,
           COALESCE(c.label_override, r.label) COLLATE NOCASE ASC
         LIMIT ?3"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map(params![contains, prefix, limit.clamp(1, 200)], row_to_app)?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

/// Recently launched, launcher-visible applications (most recent first).
pub fn recent_json(conn: &Connection, limit: i64) -> Result<Value> {
    let sql = format!(
        "{BASE_SELECT} AND COALESCE(c.hidden, 0) = 0 AND COALESCE(t.restricted, 0) = 0
           AND COALESCE(c.last_opened, 0) > 0
         ORDER BY c.last_opened DESC
         LIMIT ?1"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map(params![limit.clamp(1, 50)], row_to_app)?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

pub fn set_hidden(conn: &Connection, package: &str, hidden: bool) -> Result<()> {
    ensure_config(conn, package)?;
    conn.execute(
        "UPDATE app_config SET hidden = ?2 WHERE package = ?1",
        params![package, if hidden { 1 } else { 0 }],
    )?;
    Ok(())
}

pub fn set_category(conn: &Connection, package: &str, category: &str) -> Result<()> {
    ensure_config(conn, package)?;
    conn.execute(
        "UPDATE app_config SET category = ?2, category_locked = 1 WHERE package = ?1",
        params![package, category.trim()],
    )?;
    Ok(())
}

/// Sets or clears a custom label (`""` clears the override).
pub fn set_label(conn: &Connection, package: &str, label: &str) -> Result<()> {
    ensure_config(conn, package)?;
    let trimmed = label.trim();
    if trimmed.is_empty() {
        conn.execute(
            "UPDATE app_config SET label_override = NULL WHERE package = ?1",
            params![package],
        )?;
    } else {
        conn.execute(
            "UPDATE app_config SET label_override = ?2 WHERE package = ?1",
            params![package, trimmed],
        )?;
    }
    Ok(())
}

pub fn record_launch(conn: &Connection, package: &str, now_ms: i64) -> Result<()> {
    ensure_config(conn, package)?;
    conn.execute(
        "UPDATE app_config SET launch_count = launch_count + 1, last_opened = ?2 WHERE package = ?1",
        params![package, now_ms],
    )?;
    Ok(())
}

/// Applies a manual order (front to back) and switches to manual sorting.
pub fn reorder(conn: &Connection, packages: &[String]) -> Result<()> {
    let tx = conn.unchecked_transaction()?;
    for (i, p) in packages.iter().enumerate() {
        tx.execute(
            "INSERT INTO app_config(package, sort_order) VALUES(?1, ?2)
             ON CONFLICT(package) DO UPDATE SET sort_order = excluded.sort_order",
            params![p, i as i64],
        )?;
    }
    tx.execute(
        "INSERT INTO settings(key, value) VALUES('sort_mode', 'manual')
         ON CONFLICT(key) DO UPDATE SET value = 'manual'",
        [],
    )?;
    tx.commit()?;
    Ok(())
}

fn ensure_config(conn: &Connection, package: &str) -> Result<()> {
    conn.execute(
        "INSERT INTO app_config(package) VALUES(?1) ON CONFLICT(package) DO NOTHING",
        params![package],
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::usage::app_timers;
    use crate::util::{days_from_civil, local_date, Ctx};

    fn seed(db: &Db) {
        let apps = json!([
            {"package": "com.android.chrome", "label": "Chrome", "category": "browser"},
            {"package": "com.instagram.android", "label": "Instagram", "category": "social"},
            {"package": "com.google.android.apps.photos", "label": "Photos", "category": "gallery"},
        ]);
        sync(&db.conn, apps.as_array().unwrap(), 1000).unwrap();
    }

    #[test]
    fn sync_populates_and_preserves_config() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        assert_eq!(list_json(&db.conn).unwrap().as_array().unwrap().len(), 3);
        set_hidden(&db.conn, "com.instagram.android", true).unwrap();
        // Re-sync must not clobber the hidden flag.
        seed(&db);
        let list = list_json(&db.conn).unwrap();
        let ig = list.as_array().unwrap().iter()
            .find(|a| a["package"] == "com.instagram.android").unwrap();
        assert_eq!(ig["hidden"], true);
        assert_eq!(ig["visible"], false);
        assert_eq!(visible_json(&db.conn).unwrap().as_array().unwrap().len(), 2);
    }

    #[test]
    fn uninstalled_apps_drop_out() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        let apps = json!([{"package": "com.android.chrome", "label": "Chrome", "category": "browser"}]);
        sync(&db.conn, apps.as_array().unwrap(), 2000).unwrap();
        assert_eq!(list_json(&db.conn).unwrap().as_array().unwrap().len(), 1);
    }

    #[test]
    fn search_ranks_prefix_first_and_respects_hidden() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        let hits = search_json(&db.conn, "ph", 20).unwrap();
        assert_eq!(hits.as_array().unwrap()[0]["label"], "Photos");

        set_hidden(&db.conn, "com.google.android.apps.photos", true).unwrap();
        assert!(search_json(&db.conn, "photos", 20).unwrap().as_array().unwrap().is_empty());
    }

    #[test]
    fn restricted_apps_vanish_from_search_and_grid() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        let day = days_from_civil(2026, 11, 13) * 86_400_000;
        let c = Ctx { now_ms: day + 3_600_000, tz_minutes: 0, today: local_date(day, 0) };
        app_timers::set(&db.conn, "com.instagram.android", 60, true, 0, 0, &c).unwrap();
        app_timers::add_usage(&db.conn, "com.instagram.android", 120, &c).unwrap();

        assert_eq!(visible_json(&db.conn).unwrap().as_array().unwrap().len(), 2);
        assert!(search_json(&db.conn, "instagram", 20).unwrap().as_array().unwrap().is_empty());
    }

    #[test]
    fn custom_label_and_category_override() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        set_label(&db.conn, "com.android.chrome", "Web").unwrap();
        set_category(&db.conn, "com.android.chrome", "globe").unwrap();
        // Sync again: pinned category must survive, label override must win.
        seed(&db);
        let list = list_json(&db.conn).unwrap();
        let chrome = list.as_array().unwrap().iter()
            .find(|a| a["package"] == "com.android.chrome").unwrap();
        assert_eq!(chrome["label"], "Web");
        assert_eq!(chrome["category"], "globe");

        set_label(&db.conn, "com.android.chrome", "").unwrap();
        let list = list_json(&db.conn).unwrap();
        let chrome = list.as_array().unwrap().iter()
            .find(|a| a["package"] == "com.android.chrome").unwrap();
        assert_eq!(chrome["label"], "Chrome");
    }

    #[test]
    fn sort_modes_change_order() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        crate::storage::database::set_setting(&db.conn, "sort_mode", "alphabetical").unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list[0]["label"], "Chrome");
        assert_eq!(list[2]["label"], "Photos");

        record_launch(&db.conn, "com.google.android.apps.photos", 5).unwrap();
        crate::storage::database::set_setting(&db.conn, "sort_mode", "recent").unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list[0]["label"], "Photos");
    }

    #[test]
    fn reorder_sets_manual_order() {
        let db = Db::open(":memory:").unwrap();
        seed(&db);
        reorder(
            &db.conn,
            &[
                "com.google.android.apps.photos".into(),
                "com.instagram.android".into(),
                "com.android.chrome".into(),
            ],
        )
        .unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list[0]["label"], "Photos");
        assert_eq!(list[1]["label"], "Instagram");
    }
}
