//! Configuration surface: preferences, theme selection and local backup.

use rusqlite::types::ValueRef;
use rusqlite::{Connection, Result};
use serde_json::{json, Map, Value};

use crate::core::{applications, app_icons, workspace};
use crate::productivity::{checklist, habits, reminders};
use crate::storage::preferences::{self, Settings};
use crate::ui::themes;
use crate::usage::app_timers;
use crate::util::{get_str, Ctx};

pub const ENGINE_VERSION: &str = env!("CARGO_PKG_VERSION");
pub const BACKUP_TAG: &str = "forge-launcher";

/// Applies one preference change and returns the refreshed settings + theme.
pub fn update_setting(conn: &Connection, payload: &Value) -> Result<Value> {
    let Some(key) = get_str(payload, "key") else {
        return Ok(json!({ "ok": false, "error": "missing key" }));
    };
    let applied = preferences::apply(conn, key, payload)?;
    Ok(json!({
        "ok": applied,
        "settings": Settings::load(conn).to_json(),
        "theme": themes::to_json(&themes::resolve(conn)),
    }))
}

pub fn select_theme(conn: &Connection, id: &str) -> Result<Value> {
    if !themes::exists(id) {
        return Ok(json!({ "ok": false, "error": "unknown theme" }));
    }
    crate::storage::database::set_setting(conn, preferences::KEY_THEME, id)?;
    Ok(json!({
        "ok": true,
        "settings": Settings::load(conn).to_json(),
        "theme": themes::to_json(&themes::resolve(conn)),
    }))
}

/// Applies a custom colour and returns the resolved palette.
pub fn set_custom_color(conn: &Connection, key: &str, value: &str) -> Result<Value> {
    let payload = json!({ "key": key, "value": value });
    let applied = preferences::apply(conn, key, &payload)?;
    Ok(json!({
        "ok": applied,
        "settings": Settings::load(conn).to_json(),
        "theme": themes::to_json(&themes::resolve(conn)),
    }))
}

pub fn reset_theme(conn: &Connection) -> Result<Value> {
    themes::reset_overrides(conn)?;
    Ok(json!({
        "ok": true,
        "settings": Settings::load(conn).to_json(),
        "theme": themes::to_json(&themes::resolve(conn)),
    }))
}

// ---------------------------------------------------------------------------
// Backup / restore
// ---------------------------------------------------------------------------

const EXPORT_TABLES: [(&str, &str); 17] = [
    ("settings", "SELECT * FROM settings"),
    ("app_config", "SELECT * FROM app_config"),
    ("app_timers", "SELECT * FROM app_timers"),
    ("app_categories", "SELECT * FROM app_categories"),
    ("app_continuous", "SELECT * FROM app_continuous"),
    ("usage_log", "SELECT * FROM usage_log"),
    ("checklist_items", "SELECT * FROM checklist_items"),
    ("checklist_completions", "SELECT * FROM checklist_completions"),
    ("habits", "SELECT * FROM habits"),
    ("habit_completions", "SELECT * FROM habit_completions"),
    ("reminders", "SELECT * FROM reminders"),
    ("app_registry", "SELECT * FROM app_registry"),
    ("home_pages", "SELECT * FROM home_pages"),
    ("home_items", "SELECT * FROM home_items"),
    ("dock_items", "SELECT * FROM dock_items"),
    ("app_icons", "SELECT * FROM app_icons"),
    ("recent_searches", "SELECT * FROM recent_searches"),
];

fn dump_table(conn: &Connection, sql: &str) -> Result<Value> {
    let mut stmt = conn.prepare(sql)?;
    let names: Vec<String> = stmt.column_names().iter().map(|s| s.to_string()).collect();
    let rows = stmt.query_map([], |r| {
        let mut map = Map::new();
        for (i, name) in names.iter().enumerate() {
            let value = match r.get_ref(i)? {
                ValueRef::Null => Value::Null,
                ValueRef::Integer(n) => json!(n),
                ValueRef::Real(f) => json!(f),
                ValueRef::Text(t) => json!(String::from_utf8_lossy(t).to_string()),
                ValueRef::Blob(_) => Value::Null,
            };
            map.insert(name.clone(), value);
        }
        Ok(Value::Object(map))
    })?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

/// Serialises every user-owned table into a single JSON document.
pub fn export_json(conn: &Connection, now_ms: i64) -> Result<String> {
    let mut root = Map::new();
    root.insert("app".into(), json!(BACKUP_TAG));
    root.insert("version".into(), json!(1));
    root.insert("engine".into(), json!(ENGINE_VERSION));
    root.insert("exported_at".into(), json!(now_ms));
    for (name, sql) in EXPORT_TABLES {
        root.insert(name.to_string(), dump_table(conn, sql)?);
    }
    Ok(Value::Object(root).to_string())
}

fn insert_rows(conn: &Connection, table: &str, columns: &[&str], rows: &[Value]) -> Result<usize> {
    let placeholders: Vec<String> = (1..=columns.len()).map(|i| format!("?{i}")).collect();
    let sql = format!(
        "INSERT OR REPLACE INTO {table}({}) VALUES({})",
        columns.join(", "),
        placeholders.join(", ")
    );
    let tx = conn.unchecked_transaction()?;
    let mut count = 0usize;
    for row in rows {
        let values: Vec<Box<dyn rusqlite::ToSql>> = columns
            .iter()
            .map(|c| -> Box<dyn rusqlite::ToSql> {
                match row.get(*c) {
                    Some(Value::Null) | None => Box::new(Option::<String>::None),
                    Some(Value::Bool(b)) => Box::new(*b),
                    Some(Value::Number(n)) => match n.as_i64() {
                        Some(i) => Box::new(i),
                        None => Box::new(n.as_f64().unwrap_or(0.0)),
                    },
                    Some(Value::String(s)) => Box::new(s.clone()),
                    Some(other) => Box::new(other.to_string()),
                }
            })
            .collect();
        let params: Vec<&dyn rusqlite::ToSql> = values.iter().map(|b| b.as_ref()).collect();
        tx.execute(&sql, params.as_slice())?;
        count += 1;
    }
    tx.commit()?;
    Ok(count)
}

fn rows_of<'a>(doc: &'a Value, key: &str) -> &'a [Value] {
    doc.get(key)
        .and_then(|v| v.as_array())
        .map(|v| v.as_slice())
        .unwrap_or(&[])
}

/// Replaces all user data with the contents of a backup document.
pub fn import_json(conn: &Connection, data: &str) -> Result<Value> {
    let doc: Value = match serde_json::from_str(data) {
        Ok(v) => v,
        Err(e) => return Ok(json!({ "ok": false, "error": format!("invalid backup: {e}") })),
    };
    if doc.get("app").and_then(|v| v.as_str()) != Some(BACKUP_TAG) {
        return Ok(json!({ "ok": false, "error": "not a Forge Launcher backup" }));
    }

    let tx = conn.unchecked_transaction()?;
    for (name, _) in EXPORT_TABLES {
        if name == "app_registry" {
            continue; // rebuilt from the device on next sync
        }
        tx.execute(&format!("DELETE FROM {name}"), [])?;
    }
    tx.commit()?;

    let mut restored = Map::new();
    restored.insert(
        "settings".into(),
        json!(insert_rows(conn, "settings", &["key", "value"], rows_of(&doc, "settings"))?),
    );
    restored.insert(
        "app_config".into(),
        json!(insert_rows(
            conn,
            "app_config",
            &[
                "package",
                "hidden",
                "category",
                "category_locked",
                "label_override",
                "sort_order",
                "last_opened",
                "launch_count",
            ],
            rows_of(&doc, "app_config")
        )?),
    );
    restored.insert(
        "app_timers".into(),
        json!(insert_rows(
            conn,
            "app_timers",
            &[
                "package",
                "limit_seconds",
                "enabled",
                "warn_seconds",
                "reset_minutes",
                "restricted",
                "warned",
                "used_seconds",
                "usage_date",
                "last_reset_at",
            ],
            rows_of(&doc, "app_timers")
        )?),
    );
    restored.insert(
        "app_categories".into(),
        json!(insert_rows(
            conn,
            "app_categories",
            &["package", "usage_category", "remind_enabled", "updated_at"],
            rows_of(&doc, "app_categories")
        )?),
    );
    restored.insert(
        "app_continuous".into(),
        json!(insert_rows(
            conn,
            "app_continuous",
            &[
                "package",
                "continuous_seconds",
                "next_reminder_seconds",
                "session_date",
                "last_seen_at",
                "last_reminder_at",
            ],
            rows_of(&doc, "app_continuous")
        )?),
    );
    restored.insert(
        "usage_log".into(),
        json!(insert_rows(
            conn,
            "usage_log",
            &["package", "date", "used_seconds"],
            rows_of(&doc, "usage_log")
        )?),
    );
    restored.insert(
        "checklist_items".into(),
        json!(insert_rows(
            conn,
            "checklist_items",
            &["id", "title", "position", "archived", "created_at", "updated_at"],
            rows_of(&doc, "checklist_items")
        )?),
    );
    restored.insert(
        "checklist_completions".into(),
        json!(insert_rows(
            conn,
            "checklist_completions",
            &["item_id", "date", "completed_at"],
            rows_of(&doc, "checklist_completions")
        )?),
    );
    restored.insert(
        "habits".into(),
        json!(insert_rows(
            conn,
            "habits",
            &["id", "name", "hidden", "position", "created_at"],
            rows_of(&doc, "habits")
        )?),
    );
    restored.insert(
        "habit_completions".into(),
        json!(insert_rows(
            conn,
            "habit_completions",
            &["habit_id", "date", "completed_at"],
            rows_of(&doc, "habit_completions")
        )?),
    );
    restored.insert(
        "reminders".into(),
        json!(insert_rows(
            conn,
            "reminders",
            &[
                "id",
                "title",
                "description",
                "interval_minutes",
                "start_minutes",
                "end_minutes",
                "enabled",
                "created_at",
                "last_fired_at",
                "next_fire_at",
            ],
            rows_of(&doc, "reminders")
        )?),
    );

    restored.insert(
        "home_pages".into(),
        json!(insert_rows(
            conn,
            "home_pages",
            &["id", "position", "created_at"],
            rows_of(&doc, "home_pages")
        )?),
    );
    restored.insert(
        "home_items".into(),
        json!(insert_rows(
            conn,
            "home_items",
            &[
                "id", "page_id", "kind", "package", "widget", "cell_x", "cell_y", "span_x",
                "span_y", "parent_id", "created_at",
            ],
            rows_of(&doc, "home_items")
        )?),
    );
    restored.insert(
        "dock_items".into(),
        json!(insert_rows(
            conn,
            "dock_items",
            &["id", "position", "package", "created_at"],
            rows_of(&doc, "dock_items")
        )?),
    );
    restored.insert(
        "app_icons".into(),
        json!(insert_rows(
            conn,
            "app_icons",
            &[
                "package",
                "source",
                "icon_key",
                "style",
                "image_path",
                "crop_scale",
                "crop_offset_x",
                "crop_offset_y",
                "padding",
                "bg_color",
                "fg_color",
                "outline_color",
                "stroke",
                "updated_at",
            ],
            rows_of(&doc, "app_icons")
        )?),
    );
    restored.insert(
        "recent_searches".into(),
        json!(insert_rows(
            conn,
            "recent_searches",
            &["query", "used_at"],
            rows_of(&doc, "recent_searches")
        )?),
    );

    Ok(json!({ "ok": true, "restored": restored }))
}

/// Clears user content (tasks, habits, reminders, timers, history) while
/// keeping appearance preferences.
pub fn reset_user_data(conn: &Connection) -> Result<Value> {
    let tx = conn.unchecked_transaction()?;
    for table in [
        "checklist_items",
        "checklist_completions",
        "habits",
        "habit_completions",
        "reminders",
        "app_timers",
        "app_categories",
        "app_continuous",
        "usage_log",
        "home_items",
        "home_pages",
        "dock_items",
        "app_icons",
        "recent_searches",
    ] {
        tx.execute(&format!("DELETE FROM {table}"), [])?;
    }
    tx.execute("UPDATE app_config SET hidden = 0, category_locked = 0, label_override = NULL", [])?;
    tx.commit()?;
    Ok(json!({ "ok": true }))
}

/// Summary shown in Settings → About. Nothing here leaves the device.
pub fn about_json(conn: &Connection, ctx: &Ctx) -> Result<Value> {
    let count = |sql: &str| -> i64 { conn.query_row(sql, [], |r| r.get(0)).unwrap_or(0) };
    Ok(json!({
        "engine_version": ENGINE_VERSION,
        "schema_version": crate::storage::database::SCHEMA_VERSION,
        "apps": count("SELECT COUNT(1) FROM app_registry WHERE installed = 1"),
        "tasks": count("SELECT COUNT(1) FROM checklist_items WHERE archived = 0"),
        "habits": count("SELECT COUNT(1) FROM habits"),
        "reminders": count("SELECT COUNT(1) FROM reminders"),
        "timers": count("SELECT COUNT(1) FROM app_timers"),
        "restricted": count("SELECT COUNT(1) FROM app_timers WHERE restricted = 1"),
        "categorized": count("SELECT COUNT(1) FROM app_categories WHERE usage_category <> 'none'"),
        "pages": count("SELECT COUNT(1) FROM home_pages"),
        "shortcuts": count("SELECT COUNT(1) FROM home_items WHERE kind = 'shortcut'"),
        "widgets": count("SELECT COUNT(1) FROM home_items WHERE kind = 'widget'"),
        "dock": count("SELECT COUNT(1) FROM dock_items"),
        "custom_icons": count("SELECT COUNT(1) FROM app_icons"),
        "network": false,
        "today": ctx.today,
    }))
}

/// Everything the launcher UI needs, in one call.
pub fn bootstrap(conn: &Connection, ctx: &Ctx) -> Result<Value> {
    workspace::ensure_seeded(conn, ctx.now_ms)?;
    let settings = Settings::load(conn);
    Ok(json!({
        "version": ENGINE_VERSION,
        "theme": themes::to_json(&themes::resolve(conn)),
        "themes": themes::catalog_json(),
        "settings": settings.to_json(),
        "clock": settings.clock.to_json(),
        "checklist": checklist::list(conn, &ctx.today)?,
        "habits": habits::list(conn, &ctx.today)?,
        "reminders": reminders::list_json(conn)?,
        "timers": app_timers::list_json(conn)?,
        "apps": applications::list_json(conn)?,
        "icons": app_icons::list_json(conn)?,
        "workspace": workspace::bootstrap_json(conn)?,
        "recent_searches": crate::core::launcher::recent_searches_json(conn),
        "overlay": {
            "x": crate::usage::floating_overlay::position(conn).0,
            "y": crate::usage::floating_overlay::position(conn).1,
            "enabled": settings.overlay_enabled,
        },
        "about": about_json(conn, ctx)?,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    fn ctx() -> Ctx {
        Ctx { now_ms: 1_800_000_000_000, tz_minutes: 0, today: "2026-11-13".into() }
    }

    #[test]
    fn settings_update_round_trips() {
        let db = Db::open(":memory:").unwrap();
        let out = update_setting(&db.conn, &json!({"key": "grid_columns", "value": 5})).unwrap();
        assert_eq!(out["ok"], true);
        assert_eq!(out["settings"]["grid_columns"], 5);
    }

    #[test]
    fn theme_selection_and_reset() {
        let db = Db::open(":memory:").unwrap();
        let out = select_theme(&db.conn, "purple").unwrap();
        assert_eq!(out["theme"]["accent"], "#A78BCA");
        assert_eq!(select_theme(&db.conn, "neon").unwrap()["ok"], false);

        set_custom_color(&db.conn, preferences::KEY_CUSTOM_BG, "#101010").unwrap();
        assert_eq!(Settings::load(&db.conn).custom_bg, "#101010");
        reset_theme(&db.conn).unwrap();
        assert_eq!(Settings::load(&db.conn).custom_bg, "");
    }

    #[test]
    fn backup_round_trip_restores_everything() {
        let db = Db::open(":memory:").unwrap();
        let apps = json!([{"package": "com.pkg", "label": "Pkg", "category": "app"}]);
        applications::sync(&db.conn, apps.as_array().unwrap(), 1).unwrap();
        let task = checklist::add(&db.conn, "Study", 1).unwrap();
        checklist::toggle(&db.conn, task, "2026-11-13", 2).unwrap();
        let habit = habits::add(&db.conn, "Reading", 1).unwrap();
        habits::toggle(&db.conn, habit, "2026-11-13", 2).unwrap();
        reminders::add(&db.conn, "Water", "", 45, 0, 1439, true, 1, 0).unwrap();
        app_timers::set(&db.conn, "com.pkg", 1800, true, 0, 0, &ctx()).unwrap();
        applications::set_hidden(&db.conn, "com.pkg", true).unwrap();

        let dump = export_json(&db.conn, 1).unwrap();
        assert!(dump.contains("forge-launcher"));

        reset_user_data(&db.conn).unwrap();
        assert_eq!(bootstrap(&db.conn, &ctx()).unwrap()["checklist"]["total"], 0);

        let res = import_json(&db.conn, &dump).unwrap();
        assert_eq!(res["ok"], true);

        let boot = bootstrap(&db.conn, &ctx()).unwrap();
        assert_eq!(boot["checklist"]["total"], 1);
        assert_eq!(boot["checklist"]["done"], 1);
        assert_eq!(boot["habits"][0]["streak"], 1);
        assert_eq!(boot["reminders"][0]["interval_minutes"], 45);
        assert_eq!(boot["timers"][0]["limit_seconds"], 1800);
        let apps = boot["apps"].as_array().unwrap();
        assert_eq!(apps[0]["hidden"], true);
    }

    #[test]
    fn import_rejects_foreign_documents() {
        let db = Db::open(":memory:").unwrap();
        let out = import_json(&db.conn, "{\"app\":\"other\"}").unwrap();
        assert_eq!(out["ok"], false);
        let out = import_json(&db.conn, "not json").unwrap();
        assert_eq!(out["ok"], false);
    }

    #[test]
    fn bootstrap_has_every_section() {
        let db = Db::open(":memory:").unwrap();
        let boot = bootstrap(&db.conn, &ctx()).unwrap();
        for key in ["theme", "themes", "settings", "checklist", "habits", "reminders", "timers", "apps", "overlay", "about"] {
            assert!(boot.get(key).is_some(), "missing {key}");
        }
    }
}
