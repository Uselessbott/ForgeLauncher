//! Per-application custom icons.
//!
//! Every installed application may have its own icon: a built-in vector from
//! the launcher library (with a chosen style and optional colours), an imported
//! image, or the real package icon. Only metadata is stored here — imported
//! image files live in the app's private storage and are referenced by name.

use rusqlite::{params, Connection, Result};
use serde_json::{json, Value};

use crate::util::{clamp_i64, get_f64, get_i64, get_str, parse_hex};

pub const SOURCES: [&str; 3] = ["library", "image", "original"];

fn normalize_color(value: &str) -> String {
    let trimmed = value.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("none") {
        String::new()
    } else {
        parse_hex(trimmed).map(crate::util::hex).unwrap_or_default()
    }
}

fn row_json(r: &rusqlite::Row<'_>) -> Result<Value> {
    Ok(json!({
        "package": r.get::<_, String>(0)?,
        "source": r.get::<_, String>(1)?,
        "icon_key": r.get::<_, String>(2)?,
        "style": r.get::<_, String>(3)?,
        "image_path": r.get::<_, String>(4)?,
        "crop_scale": r.get::<_, f64>(5)?,
        "crop_offset_x": r.get::<_, f64>(6)?,
        "crop_offset_y": r.get::<_, f64>(7)?,
        "padding": r.get::<_, i64>(8)?,
        "bg_color": r.get::<_, String>(9)?,
        "fg_color": r.get::<_, String>(10)?,
        "outline_color": r.get::<_, String>(11)?,
        "stroke": r.get::<_, f64>(12)?,
    }))
}

pub fn list_json(conn: &Connection) -> Result<Value> {
    let mut stmt = conn.prepare(
        "SELECT package, source, icon_key, style, image_path, crop_scale, crop_offset_x,
                crop_offset_y, padding, bg_color, fg_color, outline_color, stroke
           FROM app_icons ORDER BY package ASC",
    )?;
    let rows = stmt.query_map([], row_json)?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

/// Inserts or updates one application's icon customisation.
pub fn set(conn: &Connection, payload: &Value, now_ms: i64) -> Result<Value> {
    let Some(package) = get_str(payload, "package").filter(|p| !p.trim().is_empty()) else {
        return list_json(conn);
    };
    let existing: Option<Value> = conn
        .query_row(
            "SELECT package, source, icon_key, style, image_path, crop_scale, crop_offset_x,
                    crop_offset_y, padding, bg_color, fg_color, outline_color, stroke
               FROM app_icons WHERE package = ?1",
            params![package],
            row_json,
        )
        .ok();

    let base = existing.unwrap_or_else(|| {
        json!({
            "package": package,
            "source": "library",
            "icon_key": "app",
            "style": "linear",
            "image_path": "",
            "crop_scale": 1.0,
            "crop_offset_x": 0.0,
            "crop_offset_y": 0.0,
            "padding": 0,
            "bg_color": "",
            "fg_color": "",
            "outline_color": "",
            "stroke": 2.0,
        })
    });

    let source = get_str(payload, "source")
        .filter(|s| SOURCES.contains(s))
        .map(|s| s.to_string())
        .unwrap_or_else(|| base["source"].as_str().unwrap_or("library").to_string());
    let icon_key = get_str(payload, "icon_key")
        .map(|s| s.trim().chars().take(40).collect::<String>())
        .unwrap_or_else(|| base["icon_key"].as_str().unwrap_or("app").to_string());
    let style = get_str(payload, "style")
        .map(|s| s.trim().chars().take(24).collect::<String>())
        .unwrap_or_else(|| base["style"].as_str().unwrap_or("linear").to_string());
    let image_path = get_str(payload, "image_path")
        .map(|s| s.trim().chars().take(160).collect::<String>())
        .unwrap_or_else(|| base["image_path"].as_str().unwrap_or("").to_string());

    let crop_scale = get_f64(payload, "crop_scale")
        .unwrap_or_else(|| base["crop_scale"].as_f64().unwrap_or(1.0))
        .clamp(0.5, 4.0);
    let crop_offset_x = get_f64(payload, "crop_offset_x")
        .unwrap_or_else(|| base["crop_offset_x"].as_f64().unwrap_or(0.0))
        .clamp(-1.0, 1.0);
    let crop_offset_y = get_f64(payload, "crop_offset_y")
        .unwrap_or_else(|| base["crop_offset_y"].as_f64().unwrap_or(0.0))
        .clamp(-1.0, 1.0);
    let padding = clamp_i64(
        get_i64(payload, "padding").unwrap_or_else(|| base["padding"].as_i64().unwrap_or(0)),
        0,
        40,
    );
    let stroke = get_f64(payload, "stroke")
        .unwrap_or_else(|| base["stroke"].as_f64().unwrap_or(2.0))
        .clamp(0.0, 6.0);

    let bg_color = match get_str(payload, "bg_color") {
        Some(v) => normalize_color(v),
        None => base["bg_color"].as_str().unwrap_or("").to_string(),
    };
    let fg_color = match get_str(payload, "fg_color") {
        Some(v) => normalize_color(v),
        None => base["fg_color"].as_str().unwrap_or("").to_string(),
    };
    let outline_color = match get_str(payload, "outline_color") {
        Some(v) => normalize_color(v),
        None => base["outline_color"].as_str().unwrap_or("").to_string(),
    };

    conn.execute(
        "INSERT INTO app_icons(package, source, icon_key, style, image_path, crop_scale,
             crop_offset_x, crop_offset_y, padding, bg_color, fg_color, outline_color, stroke, updated_at)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
         ON CONFLICT(package) DO UPDATE SET
             source = excluded.source,
             icon_key = excluded.icon_key,
             style = excluded.style,
             image_path = excluded.image_path,
             crop_scale = excluded.crop_scale,
             crop_offset_x = excluded.crop_offset_x,
             crop_offset_y = excluded.crop_offset_y,
             padding = excluded.padding,
             bg_color = excluded.bg_color,
             fg_color = excluded.fg_color,
             outline_color = excluded.outline_color,
             stroke = excluded.stroke,
             updated_at = excluded.updated_at",
        params![
            package, source, icon_key, style, image_path, crop_scale, crop_offset_x,
            crop_offset_y, padding, bg_color, fg_color, outline_color, stroke, now_ms
        ],
    )?;
    list_json(conn)
}

/// Removes the customisation, returning the app to its original icon.
pub fn reset(conn: &Connection, package: &str) -> Result<Value> {
    conn.execute("DELETE FROM app_icons WHERE package = ?1", params![package])?;
    list_json(conn)
}

/// Drops customisations for applications that are no longer installed.
pub fn cleanup_missing(conn: &Connection) -> Result<()> {
    conn.execute(
        "DELETE FROM app_icons WHERE package NOT IN
            (SELECT package FROM app_registry WHERE installed = 1)",
        [],
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    #[test]
    fn icon_customisation_round_trips_and_clamps() {
        let db = Db::open(":memory:").unwrap();
        set(
            &db.conn,
            &json!({"package": "com.a", "source": "library", "icon_key": "camera", "style": "bold"}),
            1,
        )
        .unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list[0]["icon_key"], "camera");
        assert_eq!(list[0]["style"], "bold");

        // A second, partial update keeps the fields it does not mention.
        set(&db.conn, &json!({"package": "com.a", "padding": 8, "bg_color": "#112233"}), 2).unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list[0]["icon_key"], "camera");
        assert_eq!(list[0]["padding"], 8);
        assert_eq!(list[0]["bg_color"], "#112233");

        // Out-of-range values are clamped rather than rejected.
        set(&db.conn, &json!({"package": "com.a", "padding": 999, "crop_scale": 99.0}), 3).unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list[0]["padding"], 40);
        assert_eq!(list[0]["crop_scale"], 4.0);

        reset(&db.conn, "com.a").unwrap();
        assert!(list_json(&db.conn).unwrap().as_array().unwrap().is_empty());
    }

    #[test]
    fn cleanup_drops_uninstalled_apps() {
        let db = Db::open(":memory:").unwrap();
        crate::core::applications::sync(
            &db.conn,
            json!([{"package": "com.a", "label": "A", "category": "app"}]).as_array().unwrap(),
            1,
        )
        .unwrap();
        set(&db.conn, &json!({"package": "com.a"}), 1).unwrap();
        set(&db.conn, &json!({"package": "com.gone"}), 1).unwrap();
        cleanup_missing(&db.conn).unwrap();
        let list = list_json(&db.conn).unwrap();
        assert_eq!(list.as_array().unwrap().len(), 1);
        assert_eq!(list[0]["package"], "com.a");
    }
}
