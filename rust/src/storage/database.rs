//! SQLite persistence: schema, migrations and small typed accessors.
//!
//! Everything Forge stores lives in a single database file inside the app's
//! private directory. There is no network access, no cloud sync and no
//! telemetry: the file never leaves the device unless the user explicitly
//! exports a backup.

use rusqlite::{params, Connection, OptionalExtension, Result};

pub const SCHEMA_VERSION: i64 = 4;

/// True when `table` already exposes `column`. Used for in-place upgrades of
/// databases created by earlier schema versions.
fn has_column(conn: &Connection, table: &str, column: &str) -> Result<bool> {
    let mut stmt = conn.prepare(&format!("PRAGMA table_info({table})"))?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let name: String = row.get(1)?;
        if name == column {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Thin wrapper so the rest of the engine never touches raw connections.
pub struct Db {
    pub conn: Connection,
}

impl Db {
    pub fn open(path: &str) -> Result<Db> {
        let conn = Connection::open(path)?;
        // WAL keeps reads fast and avoids blocking the UI thread.
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = NORMAL;
             PRAGMA foreign_keys = ON;
             PRAGMA busy_timeout = 4000;
             PRAGMA temp_store = MEMORY;",
        )?;
        let db = Db { conn };
        db.migrate()?;
        Ok(db)
    }

    fn migrate(&self) -> Result<()> {
        self.conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS meta (
                 key   TEXT PRIMARY KEY,
                 value TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS settings (
                 key   TEXT PRIMARY KEY,
                 value TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS app_registry (
                 package    TEXT PRIMARY KEY,
                 label      TEXT NOT NULL,
                 category   TEXT NOT NULL DEFAULT 'app',
                 installed  INTEGER NOT NULL DEFAULT 1,
                 updated_at INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS app_config (
                 package         TEXT PRIMARY KEY,
                 hidden          INTEGER NOT NULL DEFAULT 0,
                 category        TEXT,
                 category_locked INTEGER NOT NULL DEFAULT 0,
                 label_override  TEXT,
                 sort_order      INTEGER NOT NULL DEFAULT 0,
                 last_opened     INTEGER NOT NULL DEFAULT 0,
                 launch_count    INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS app_timers (
                 package       TEXT PRIMARY KEY,
                 limit_seconds INTEGER NOT NULL,
                 enabled       INTEGER NOT NULL DEFAULT 1,
                 warn_seconds  INTEGER NOT NULL DEFAULT 0,
                 reset_minutes INTEGER NOT NULL DEFAULT 0,
                 restricted    INTEGER NOT NULL DEFAULT 0,
                 warned        INTEGER NOT NULL DEFAULT 0,
                 used_seconds  INTEGER NOT NULL DEFAULT 0,
                 usage_date    TEXT NOT NULL DEFAULT '',
                 last_reset_at INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS usage_log (
                 package      TEXT NOT NULL,
                 date         TEXT NOT NULL,
                 used_seconds INTEGER NOT NULL DEFAULT 0,
                 PRIMARY KEY (package, date)
             );
             -- Productive / distracting / none, chosen by the user. Distinct
             -- from app_registry.category, which is the icon category.
             CREATE TABLE IF NOT EXISTS app_categories (
                 package        TEXT PRIMARY KEY,
                 usage_category TEXT NOT NULL DEFAULT 'none',
                 remind_enabled INTEGER NOT NULL DEFAULT 1,
                 updated_at     INTEGER NOT NULL DEFAULT 0
             );
             -- Continuous (uninterrupted) foreground time per application, used
             -- for category reminders. Separate from the daily usage totals.
             CREATE TABLE IF NOT EXISTS app_continuous (
                 package               TEXT PRIMARY KEY,
                 continuous_seconds    INTEGER NOT NULL DEFAULT 0,
                 next_reminder_seconds INTEGER NOT NULL DEFAULT 0,
                 session_date          TEXT NOT NULL DEFAULT '',
                 last_seen_at          INTEGER NOT NULL DEFAULT 0,
                 last_reminder_at      INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS checklist_items (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 title      TEXT NOT NULL,
                 position   INTEGER NOT NULL DEFAULT 0,
                 archived   INTEGER NOT NULL DEFAULT 0,
                 created_at INTEGER NOT NULL DEFAULT 0,
                 updated_at INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS checklist_completions (
                 item_id      INTEGER NOT NULL,
                 date         TEXT NOT NULL,
                 completed_at INTEGER NOT NULL DEFAULT 0,
                 PRIMARY KEY (item_id, date)
             );
             CREATE TABLE IF NOT EXISTS habits (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 name       TEXT NOT NULL,
                 hidden     INTEGER NOT NULL DEFAULT 0,
                 position   INTEGER NOT NULL DEFAULT 0,
                 created_at INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS habit_completions (
                 habit_id     INTEGER NOT NULL,
                 date         TEXT NOT NULL,
                 completed_at INTEGER NOT NULL DEFAULT 0,
                 PRIMARY KEY (habit_id, date)
             );
             CREATE TABLE IF NOT EXISTS reminders (
                 id               INTEGER PRIMARY KEY AUTOINCREMENT,
                 title            TEXT NOT NULL,
                 description      TEXT NOT NULL DEFAULT '',
                 interval_minutes INTEGER NOT NULL,
                 start_minutes    INTEGER NOT NULL DEFAULT 0,
                 end_minutes      INTEGER NOT NULL DEFAULT 1439,
                 enabled          INTEGER NOT NULL DEFAULT 1,
                 created_at       INTEGER NOT NULL DEFAULT 0,
                 last_fired_at    INTEGER NOT NULL DEFAULT 0,
                 next_fire_at     INTEGER NOT NULL DEFAULT 0
             );
             -- Home-screen workspace: swipeable pages and the widgets/shortcuts
             -- placed on them. `kind` is 'shortcut' (a launchable app, keyed by
             -- `package`) or 'widget' (a built-in panel, keyed by `widget`).
             CREATE TABLE IF NOT EXISTS home_pages (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 position   INTEGER NOT NULL DEFAULT 0,
                 created_at INTEGER NOT NULL DEFAULT 0
             );
             CREATE TABLE IF NOT EXISTS home_items (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 page_id    INTEGER NOT NULL,
                 kind       TEXT NOT NULL,
                 package    TEXT,
                 widget     TEXT,
                 cell_x     INTEGER NOT NULL DEFAULT 0,
                 cell_y     INTEGER NOT NULL DEFAULT 0,
                 span_x     INTEGER NOT NULL DEFAULT 1,
                 span_y     INTEGER NOT NULL DEFAULT 1,
                 parent_id  INTEGER,
                 created_at INTEGER NOT NULL DEFAULT 0
             );
             -- The persistent bottom dock. Ordered by `position`.
             CREATE TABLE IF NOT EXISTS dock_items (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 position   INTEGER NOT NULL DEFAULT 0,
                 package    TEXT NOT NULL,
                 created_at INTEGER NOT NULL DEFAULT 0
             );
             -- Per-application custom icon. `source` is 'library' (a built-in
             -- vector), 'image' (a local file imported by the user) or
             -- 'original' (the real package icon).
             CREATE TABLE IF NOT EXISTS app_icons (
                 package       TEXT PRIMARY KEY,
                 source        TEXT NOT NULL DEFAULT 'library',
                 icon_key      TEXT NOT NULL DEFAULT 'app',
                 style         TEXT NOT NULL DEFAULT 'linear',
                 image_path    TEXT NOT NULL DEFAULT '',
                 crop_scale    REAL NOT NULL DEFAULT 1.0,
                 crop_offset_x REAL NOT NULL DEFAULT 0.0,
                 crop_offset_y REAL NOT NULL DEFAULT 0.0,
                 padding       INTEGER NOT NULL DEFAULT 0,
                 bg_color      TEXT NOT NULL DEFAULT '',
                 fg_color      TEXT NOT NULL DEFAULT '',
                 outline_color TEXT NOT NULL DEFAULT '',
                 stroke        REAL NOT NULL DEFAULT 2.0,
                 updated_at    INTEGER NOT NULL DEFAULT 0
             );
             -- Optional recent search history for the application drawer.
             CREATE TABLE IF NOT EXISTS recent_searches (
                 query   TEXT PRIMARY KEY,
                 used_at INTEGER NOT NULL DEFAULT 0
             );
             CREATE INDEX IF NOT EXISTS idx_checklist_comp_date ON checklist_completions(date);
             CREATE INDEX IF NOT EXISTS idx_habit_comp_date ON habit_completions(date);
             CREATE INDEX IF NOT EXISTS idx_usage_date ON usage_log(date);
             CREATE INDEX IF NOT EXISTS idx_app_config_order ON app_config(sort_order);
             CREATE INDEX IF NOT EXISTS idx_home_items_page ON home_items(page_id);
             CREATE INDEX IF NOT EXISTS idx_home_pages_pos ON home_pages(position);",
        )?;
        // v4: home-screen folders. `parent_id` links a shortcut to the folder
        // that contains it. Databases created before v4 are upgraded in place.
        // The column must exist before any index can reference it, so this
        // upgrade runs before `idx_home_items_parent` is created.
        if !has_column(&self.conn, "home_items", "parent_id")? {
            self.conn
                .execute_batch("ALTER TABLE home_items ADD COLUMN parent_id INTEGER;")?;
        }
        self.conn.execute_batch(
            "CREATE INDEX IF NOT EXISTS idx_home_items_parent ON home_items(parent_id);",
        )?;
        self.conn.execute(
            "INSERT INTO meta(key, value) VALUES('schema_version', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![SCHEMA_VERSION.to_string()],
        )?;
        Ok(())
    }
}

// ---------------------------------------------------------------------------
// Settings accessors
// ---------------------------------------------------------------------------

pub fn get_setting(conn: &Connection, key: &str) -> Option<String> {
    conn.query_row(
        "SELECT value FROM settings WHERE key = ?1",
        params![key],
        |r| r.get::<_, String>(0),
    )
    .optional()
    .ok()
    .flatten()
}

pub fn set_setting(conn: &Connection, key: &str, value: &str) -> Result<()> {
    conn.execute(
        "INSERT INTO settings(key, value) VALUES(?1, ?2)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![key, value],
    )?;
    Ok(())
}

pub fn get_int(conn: &Connection, key: &str, default: i64) -> i64 {
    get_setting(conn, key)
        .and_then(|v| v.parse::<i64>().ok())
        .unwrap_or(default)
}

pub fn get_float(conn: &Connection, key: &str, default: f64) -> f64 {
    get_setting(conn, key)
        .and_then(|v| v.parse::<f64>().ok())
        .unwrap_or(default)
}

pub fn get_bool(conn: &Connection, key: &str, default: bool) -> bool {
    get_setting(conn, key)
        .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
        .unwrap_or(default)
}

pub fn get_text(conn: &Connection, key: &str, default: &str) -> String {
    get_setting(conn, key).unwrap_or_else(|| default.to_string())
}
