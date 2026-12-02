//! Command router and process-wide core state.
//!
//! The Kotlin layer talks to the engine through a single `dispatch(action,
//! payload)` entry point. Actions are namespaced strings (`apps.search`,
//! `checklist.toggle`, …) and every payload/response is JSON, which keeps the
//! JNI surface tiny and stable while letting the engine evolve freely.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, OnceLock};

use rusqlite::Connection;
use serde_json::{json, Value};

use crate::core::{app_icons, applications, configuration, workspace};
use crate::productivity::{checklist, habits, reminders};
use crate::storage::database::Db;
use crate::storage::preferences;
use crate::ui::themes;
use crate::usage::{app_categories, app_timers, app_usage, floating_overlay, usage_reminders};
use crate::util::{date_add_days, get_i64, get_str, Ctx};

static CORE: OnceLock<Mutex<Db>> = OnceLock::new();

/// Opens (or creates) the database and prepares the engine.
pub fn init(db_path: &str) -> Result<(), String> {
    if CORE.get().is_some() {
        return Ok(());
    }
    let db = Db::open(db_path).map_err(|e| format!("cannot open database: {e}"))?;
    CORE.set(Mutex::new(db))
        .map_err(|_| "engine already initialised".to_string())
}

pub fn is_ready() -> bool {
    CORE.get().is_some()
}

/// Executes an action and returns a JSON response string. Never panics across
/// the FFI boundary: a poisoned mutex is recovered and panics are converted
/// into error responses.
pub fn call(action: &str, payload_json: &str) -> String {
    let payload: Value = if payload_json.trim().is_empty() {
        json!({})
    } else {
        serde_json::from_str(payload_json).unwrap_or_else(|_| json!({}))
    };

    let Some(core) = CORE.get() else {
        return json!({ "ok": false, "error": "engine not initialised" }).to_string();
    };
    let guard = core.lock().unwrap_or_else(|poisoned| poisoned.into_inner());

    match catch_unwind(AssertUnwindSafe(|| dispatch(&guard.conn, action, &payload))) {
        Ok(value) => value.to_string(),
        Err(_) => json!({ "ok": false, "error": "internal engine error" }).to_string(),
    }
}

fn ok(data: Value) -> Value {
    json!({ "ok": true, "data": data })
}

fn fail(message: &str) -> Value {
    json!({ "ok": false, "error": message })
}

fn string_list(payload: &Value, key: &str) -> Vec<String> {
    payload
        .get(key)
        .and_then(|v| v.as_array())
        .map(|rows| {
            rows.iter()
                .filter_map(|v| v.as_str().map(|s| s.to_string()))
                .collect()
        })
        .unwrap_or_default()
}

fn i64_list(payload: &Value, key: &str) -> Vec<i64> {
    payload
        .get(key)
        .and_then(|v| v.as_array())
        .map(|rows| rows.iter().filter_map(|v| v.as_i64()).collect())
        .unwrap_or_default()
}

fn required_str(payload: &Value, key: &str) -> Result<String, String> {
    get_str(payload, key)
        .map(|s| s.to_string())
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| format!("missing '{key}'"))
}

fn required_i64(payload: &Value, key: &str) -> Result<i64, String> {
    get_i64(payload, key).ok_or_else(|| format!("missing '{key}'"))
}

/// The most recent drawer searches, newest first. Never fails: a broken table
/// simply yields an empty list rather than an error the UI must handle.
pub fn recent_searches_json(conn: &Connection) -> Value {
    let Ok(mut stmt) =
        conn.prepare("SELECT query FROM recent_searches ORDER BY used_at DESC LIMIT 8")
    else {
        return json!([]);
    };
    let Ok(rows) = stmt.query_map([], |r| r.get::<_, String>(0)) else {
        return json!([]);
    };
    json!(rows.filter_map(|r| r.ok()).collect::<Vec<_>>())
}

fn record_search(conn: &Connection, query: &str, now_ms: i64) -> rusqlite::Result<()> {
    let trimmed = query.trim();
    if trimmed.is_empty() || trimmed.len() > 40 {
        return Ok(());
    }
    conn.execute(
        "INSERT INTO recent_searches(query, used_at) VALUES(?1, ?2)
         ON CONFLICT(query) DO UPDATE SET used_at = excluded.used_at",
        rusqlite::params![trimmed, now_ms],
    )?;
    Ok(())
}

/// The single dispatch table. Returns a full JSON envelope.
pub fn dispatch(conn: &Connection, action: &str, payload: &Value) -> Value {
    let ctx = Ctx::from(payload);
    let result: Result<Value, String> = (|| match action {
        // ---- lifecycle -------------------------------------------------
        "bootstrap" => {
            // Opportunistic retention: drop usage history older than 90 days.
            if let Some(cutoff) = date_add_days(&ctx.today, -90) {
                let _ = app_usage::prune(conn, &cutoff);
            }
            Ok(configuration::bootstrap(conn, &ctx).map_err(db_err)?)
        }
        "about" => Ok(configuration::about_json(conn, &ctx).map_err(db_err)?),
        "ping" => Ok(json!({ "engine": configuration::ENGINE_VERSION })),

        // ---- preferences & theme --------------------------------------
        "settings.update" => Ok(configuration::update_setting(conn, payload).map_err(db_err)?),
        "theme.select" => Ok(configuration::select_theme(conn, &required_str(payload, "id")?)
            .map_err(db_err)?),
        "theme.custom" => Ok(configuration::set_custom_color(
            conn,
            &required_str(payload, "key")?,
            get_str(payload, "value").unwrap_or(""),
        )
        .map_err(db_err)?),
        "theme.reset" => Ok(configuration::reset_theme(conn).map_err(db_err)?),
        "theme.catalog" => Ok(themes::catalog_json()),

        // ---- applications ---------------------------------------------
        "apps.sync" => {
            let apps = payload
                .get("apps")
                .and_then(|v| v.as_array())
                .cloned()
                .unwrap_or_default();
            let n = applications::sync(conn, &apps, ctx.now_ms).map_err(db_err)?;
            Ok(json!({ "synced": n, "apps": applications::list_json(conn).map_err(db_err)? }))
        }
        "apps.list" => Ok(applications::list_json(conn).map_err(db_err)?),
        "apps.visible" => Ok(applications::visible_json(conn).map_err(db_err)?),
        "apps.search" => Ok(applications::search_json(
            conn,
            get_str(payload, "q").unwrap_or(""),
            get_i64(payload, "limit").unwrap_or(40),
        )
        .map_err(db_err)?),
        "apps.hide" => {
            applications::set_hidden(
                conn,
                &required_str(payload, "package")?,
                crate::util::get_bool(payload, "hidden").unwrap_or(true),
            )
            .map_err(db_err)?;
            Ok(applications::list_json(conn).map_err(db_err)?)
        }
        "apps.category" => {
            applications::set_category(
                conn,
                &required_str(payload, "package")?,
                get_str(payload, "category").unwrap_or("app"),
            )
            .map_err(db_err)?;
            Ok(applications::list_json(conn).map_err(db_err)?)
        }
        "apps.label" => {
            applications::set_label(
                conn,
                &required_str(payload, "package")?,
                get_str(payload, "label").unwrap_or(""),
            )
            .map_err(db_err)?;
            Ok(applications::list_json(conn).map_err(db_err)?)
        }
        "apps.launch" => {
            applications::record_launch(conn, &required_str(payload, "package")?, ctx.now_ms)
                .map_err(db_err)?;
            Ok(json!({ "launched": true }))
        }
        "apps.reorder" => {
            applications::reorder(conn, &string_list(payload, "packages")).map_err(db_err)?;
            Ok(applications::list_json(conn).map_err(db_err)?)
        }

        // ---- checklist -------------------------------------------------
        "checklist.list" => Ok(checklist::list(conn, &ctx.today).map_err(db_err)?),
        "checklist.add" => {
            checklist::add(conn, &required_str(payload, "title")?, ctx.now_ms).map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.toggle" => {
            checklist::toggle(conn, required_i64(payload, "id")?, &ctx.today, ctx.now_ms)
                .map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.rename" => {
            checklist::rename(
                conn,
                required_i64(payload, "id")?,
                get_str(payload, "title").unwrap_or(""),
                ctx.now_ms,
            )
            .map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.remove" => {
            checklist::remove(conn, required_i64(payload, "id")?, ctx.now_ms).map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.restore" => {
            checklist::restore(conn, required_i64(payload, "id")?).map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.move" => {
            checklist::move_by(
                conn,
                required_i64(payload, "id")?,
                get_i64(payload, "delta").unwrap_or(0),
            )
            .map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.reorder" => {
            checklist::reorder(conn, &i64_list(payload, "ids")).map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }
        "checklist.clear_completed" => {
            checklist::clear_completed(conn, &ctx.today, ctx.now_ms).map_err(db_err)?;
            Ok(checklist::list(conn, &ctx.today).map_err(db_err)?)
        }

        // ---- habits ----------------------------------------------------
        "habits.list" => Ok(habits::list(conn, &ctx.today).map_err(db_err)?),
        "habits.add" => {
            habits::add(conn, &required_str(payload, "name")?, ctx.now_ms).map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }
        "habits.toggle" => {
            habits::toggle(conn, required_i64(payload, "id")?, &ctx.today, ctx.now_ms)
                .map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }
        "habits.rename" => {
            habits::rename(
                conn,
                required_i64(payload, "id")?,
                get_str(payload, "name").unwrap_or(""),
            )
            .map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }
        "habits.hide" => {
            habits::set_hidden(
                conn,
                required_i64(payload, "id")?,
                crate::util::get_bool(payload, "hidden").unwrap_or(true),
            )
            .map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }
        "habits.remove" => {
            habits::remove(conn, required_i64(payload, "id")?).map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }
        "habits.move" => {
            habits::move_by(
                conn,
                required_i64(payload, "id")?,
                get_i64(payload, "delta").unwrap_or(0),
            )
            .map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }
        "habits.reorder" => {
            habits::reorder(conn, &i64_list(payload, "ids")).map_err(db_err)?;
            Ok(habits::list(conn, &ctx.today).map_err(db_err)?)
        }

        // ---- reminders -------------------------------------------------
        "reminders.list" => Ok(reminders::list_json(conn).map_err(db_err)?),
        "reminders.add" => {
            reminders::add(
                conn,
                &required_str(payload, "title")?,
                get_str(payload, "description").unwrap_or(""),
                get_i64(payload, "interval_minutes").unwrap_or(60),
                get_i64(payload, "start_minutes").unwrap_or(0),
                get_i64(payload, "end_minutes").unwrap_or(1439),
                crate::util::get_bool(payload, "enabled").unwrap_or(true),
                ctx.now_ms,
                ctx.tz_minutes,
            )
            .map_err(db_err)?;
            Ok(reminders::list_json(conn).map_err(db_err)?)
        }
        "reminders.update" => {
            let changed = reminders::update(conn, payload, &ctx).map_err(db_err)?;
            Ok(json!({ "updated": changed, "reminders": reminders::list_json(conn).map_err(db_err)? }))
        }
        "reminders.toggle" => {
            let changed = reminders::set_enabled(
                conn,
                required_i64(payload, "id")?,
                crate::util::get_bool(payload, "enabled").unwrap_or(true),
                &ctx,
            )
            .map_err(db_err)?;
            Ok(json!({ "updated": changed, "reminders": reminders::list_json(conn).map_err(db_err)? }))
        }
        "reminders.delete" => {
            reminders::remove(conn, required_i64(payload, "id")?).map_err(db_err)?;
            Ok(reminders::list_json(conn).map_err(db_err)?)
        }
        "reminders.schedule" => Ok(reminders::schedule(conn, &ctx).map_err(db_err)?),
        "reminders.fired" => Ok(reminders::fired(conn, required_i64(payload, "id")?, &ctx)
            .map_err(db_err)?),

        // ---- timers & usage -------------------------------------------
        "timers.list" => Ok(app_timers::list_json(conn).map_err(db_err)?),
        "timers.set" => {
            app_timers::set(
                conn,
                &required_str(payload, "package")?,
                get_i64(payload, "limit_seconds").unwrap_or(1800),
                crate::util::get_bool(payload, "enabled").unwrap_or(true),
                get_i64(payload, "warn_seconds").unwrap_or(0),
                get_i64(payload, "reset_minutes").unwrap_or(0),
                &ctx,
            )
            .map_err(db_err)?;
            Ok(app_timers::list_json(conn).map_err(db_err)?)
        }
        "timers.delete" => {
            app_timers::remove(conn, &required_str(payload, "package")?).map_err(db_err)?;
            Ok(app_timers::list_json(conn).map_err(db_err)?)
        }
        "timers.restore" => {
            app_timers::restore(conn, &required_str(payload, "package")?, &ctx).map_err(db_err)?;
            Ok(app_timers::list_json(conn).map_err(db_err)?)
        }
        "usage.record" => Ok(app_usage::record_samples(conn, payload, &ctx).map_err(db_err)?),
        "usage.tick" => Ok(app_usage::tick(conn, &ctx).map_err(db_err)?),
        "usage.recent" => Ok(app_usage::recent_totals(conn, get_i64(payload, "limit").unwrap_or(30))
            .map_err(db_err)?),
        "usage.preview" => Ok(
            usage_reminders::preview(conn, &required_str(payload, "package")?, &ctx)
                .map_err(db_err)?,
        ),

        // ---- usage categories (Productive / Distracting / None) -------
        "categories.list" => Ok(app_categories::list_json(conn).map_err(db_err)?),
        "categories.set" => {
            app_categories::set(
                conn,
                &required_str(payload, "package")?,
                get_str(payload, "category").unwrap_or("none"),
                ctx.now_ms,
            )
            .map_err(db_err)?;
            Ok(app_categories::list_json(conn).map_err(db_err)?)
        }
        "categories.remind" => {
            app_categories::set_remind(
                conn,
                &required_str(payload, "package")?,
                crate::util::get_bool(payload, "enabled").unwrap_or(true),
                ctx.now_ms,
            )
            .map_err(db_err)?;
            Ok(app_categories::list_json(conn).map_err(db_err)?)
        }

        // ---- floating overlay -----------------------------------------
        "overlay.position" => {
            floating_overlay::set_position(
                conn,
                get_i64(payload, "x").unwrap_or(floating_overlay::UNSET),
                get_i64(payload, "y").unwrap_or(floating_overlay::UNSET),
            )
            .map_err(db_err)?;
            Ok(json!({ "x": get_i64(payload, "x"), "y": get_i64(payload, "y") }))
        }
        "overlay.reset" => {
            floating_overlay::reset_position(conn).map_err(db_err)?;
            Ok(json!({ "ok": true }))
        }
        "overlay.state" => Ok(floating_overlay::state_json(
            conn,
            get_str(payload, "active").unwrap_or(""),
            get_i64(payload, "pending_seconds").unwrap_or(0),
            &ctx,
        )
        .map_err(db_err)?),

        // ---- home workspace -------------------------------------------
        "home.add_page" => Ok(workspace::add_page(conn, ctx.now_ms).map_err(db_err)?),
        "home.delete_page" => {
            Ok(workspace::delete_page(conn, required_i64(payload, "id")?).map_err(db_err)?)
        }
        "home.reorder_pages" => {
            Ok(workspace::reorder_pages(conn, &i64_list(payload, "ids")).map_err(db_err)?)
        }
        "home.set_default" => {
            Ok(workspace::set_default_page(conn, required_i64(payload, "id")?).map_err(db_err)?)
        }
        "home.add_item" => Ok(workspace::add_item(conn, payload, ctx.now_ms).map_err(db_err)?),
        "home.move_item" => Ok(workspace::move_item(conn, payload).map_err(db_err)?),
        "home.resize_item" => Ok(workspace::resize_item(conn, payload).map_err(db_err)?),
        "home.remove_item" => {
            Ok(workspace::remove_item(conn, required_i64(payload, "id")?).map_err(db_err)?)
        }
        "home.drop" => Ok(workspace::drop_item(conn, payload, ctx.now_ms).map_err(db_err)?),

        // ---- dock ------------------------------------------------------
        "dock.add" => {
            Ok(workspace::dock_add(conn, &required_str(payload, "package")?, ctx.now_ms)
                .map_err(db_err)?)
        }
        "dock.remove" => {
            Ok(workspace::dock_remove(conn, &required_str(payload, "package")?).map_err(db_err)?)
        }
        "dock.reorder" => {
            Ok(workspace::dock_reorder(conn, &string_list(payload, "packages")).map_err(db_err)?)
        }

        // ---- per-application icons ------------------------------------
        "icons.list" => Ok(app_icons::list_json(conn).map_err(db_err)?),
        "icons.set" => Ok(app_icons::set(conn, payload, ctx.now_ms).map_err(db_err)?),
        "icons.reset" => {
            Ok(app_icons::reset(conn, &required_str(payload, "package")?).map_err(db_err)?)
        }

        // ---- clock -----------------------------------------------------
        "clock.update" => {
            let clock = preferences::apply_clock(conn, payload).map_err(db_err)?;
            Ok(json!({
                "clock": clock,
                "settings": preferences::Settings::load(conn).to_json(),
            }))
        }
        "clock.catalog" => Ok(preferences::clock_catalog_json()),

        // ---- recent apps & searches -----------------------------------
        "apps.recent" => Ok(applications::recent_json(conn, get_i64(payload, "limit").unwrap_or(12))
            .map_err(db_err)?),
        "search.record" => {
            if let Some(q) = get_str(payload, "q") {
                record_search(conn, q, ctx.now_ms).map_err(db_err)?;
            }
            Ok(json!({ "recent_searches": recent_searches_json(conn) }))
        }
        "search.clear" => {
            conn.execute("DELETE FROM recent_searches", []).map_err(db_err)?;
            Ok(json!({ "recent_searches": json!([]) }))
        }

        // ---- backup ----------------------------------------------------
        "backup.export" => Ok(json!({ "data": configuration::export_json(conn, ctx.now_ms).map_err(db_err)? })),
        "backup.import" => {
            let data = required_str(payload, "data")?;
            Ok(configuration::import_json(conn, &data).map_err(db_err)?)
        }
        "data.reset" => Ok(configuration::reset_user_data(conn).map_err(db_err)?),

        other => Err(format!("unknown action '{other}'")),
    })();

    match result {
        Ok(data) => ok(data),
        Err(message) => fail(&message),
    }
}

fn db_err(e: rusqlite::Error) -> String {
    format!("database error: {e}")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;
    use crate::util::{days_from_civil, local_date};

    fn fresh() -> (Db, String) {
        let db = Db::open(":memory:").unwrap();
        let day = days_from_civil(2026, 11, 13) * 86_400_000 + 12 * 3_600_000;
        let payload = json!({
            "now_ms": day,
            "tz": 0,
            "today": local_date(day, 0),
        })
        .to_string();
        (db, payload)
    }

    fn call_with(db: &Db, action: &str, extra: Value) -> Value {
        let mut payload: Value = serde_json::from_str(
            &json!({"now_ms": days_from_civil(2026, 11, 13) * 86_400_000 + 12 * 3_600_000,
                    "tz": 0, "today": "2026-11-13"})
            .to_string(),
        )
        .unwrap();
        if let (Some(base), Some(extra_obj)) = (payload.as_object_mut(), extra.as_object()) {
            for (k, v) in extra_obj {
                base.insert(k.clone(), v.clone());
            }
        }
        dispatch(&db.conn, action, &payload)
    }

    #[test]
    fn unknown_actions_are_reported() {
        let (db, _) = fresh();
        let out = call_with(&db, "nope.nope", json!({}));
        assert_eq!(out["ok"], false);
        assert!(out["error"].as_str().unwrap().contains("unknown action"));
    }

    #[test]
    fn missing_required_fields_are_reported() {
        let (db, _) = fresh();
        let out = call_with(&db, "checklist.add", json!({}));
        assert_eq!(out["ok"], false);
    }

    #[test]
    fn checklist_round_trip_through_dispatch() {
        let (db, _) = fresh();
        let out = call_with(&db, "checklist.add", json!({"title": "Study"}));
        assert_eq!(out["ok"], true);
        assert_eq!(out["data"]["total"], 1);
        let id = out["data"]["items"][0]["id"].as_i64().unwrap();
        let out = call_with(&db, "checklist.toggle", json!({"id": id}));
        assert_eq!(out["data"]["done"], 1);
    }

    #[test]
    fn apps_sync_and_search() {
        let (db, _) = fresh();
        let out = call_with(
            &db,
            "apps.sync",
            json!({"apps": [{"package": "com.android.chrome", "label": "Chrome", "category": "browser"}]}),
        );
        assert_eq!(out["data"]["synced"], 1);
        let out = call_with(&db, "apps.search", json!({"q": "chr"}));
        assert_eq!(out["data"][0]["package"], "com.android.chrome");
    }

    #[test]
    fn timers_and_overlay_through_dispatch() {
        let (db, _) = fresh();
        call_with(
            &db,
            "timers.set",
            json!({"package": "com.youtube", "limit_seconds": 1800}),
        );
        let out = call_with(
            &db,
            "usage.record",
            json!({"samples": [{"package": "com.youtube", "seconds": 600}]}),
        );
        assert_eq!(out["data"]["recorded_seconds"], 600);

        let out = call_with(&db, "overlay.state", json!({"active": "com.youtube"}));
        assert_eq!(out["data"]["visible"], true);
        assert_eq!(out["data"]["text"], "20m");

        let out = call_with(
            &db,
            "usage.record",
            json!({"samples": [{"package": "com.youtube", "seconds": 1800}]}),
        );
        assert_eq!(out["data"]["newly_restricted"], json!(["com.youtube"]));

        let out = call_with(&db, "apps.visible", json!({}));
        assert!(out["data"].as_array().unwrap().is_empty());
    }

    #[test]
    fn backup_through_dispatch() {
        let (db, _) = fresh();
        call_with(&db, "habits.add", json!({"name": "Reading"}));
        let out = call_with(&db, "backup.export", json!({}));
        let data = out["data"]["data"].as_str().unwrap().to_string();
        assert!(data.contains("Reading"));
        call_with(&db, "data.reset", json!({}));
        let out = call_with(&db, "backup.import", json!({"data": data}));
        assert_eq!(out["data"]["ok"], true);
        let out = call_with(&db, "habits.list", json!({}));
        assert_eq!(out["data"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn categories_through_dispatch() {
        let (db, _) = fresh();
        call_with(
            &db,
            "apps.sync",
            json!({"apps": [{"package": "com.youtube", "label": "YouTube", "category": "video"}]}),
        );
        let out = call_with(
            &db,
            "categories.set",
            json!({"package": "com.youtube", "category": "distracting"}),
        );
        assert_eq!(out["ok"], true);
        let out = call_with(&db, "apps.list", json!({}));
        assert_eq!(out["data"][0]["usage_category"], "distracting");
        assert_eq!(out["data"][0]["remind_enabled"], true);

        call_with(&db, "categories.remind", json!({"package": "com.youtube", "enabled": false}));
        let out = call_with(&db, "apps.list", json!({}));
        assert_eq!(out["data"][0]["remind_enabled"], false);

        let out = call_with(&db, "usage.preview", json!({"package": "com.youtube"}));
        assert_eq!(out["data"]["usage_category"], "distracting");
        assert_eq!(out["data"]["remind_enabled"], false);
    }

    #[test]
    fn bootstrap_is_complete() {
        let (db, _) = fresh();
        let out = call_with(&db, "bootstrap", json!({}));
        assert_eq!(out["ok"], true);
        assert!(out["data"]["theme"]["bg"].is_string());
        assert!(out["data"]["settings"]["grid_columns"].is_number());
    }
}
