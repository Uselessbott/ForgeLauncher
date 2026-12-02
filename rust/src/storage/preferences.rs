//! Typed launcher preferences.
//!
//! Preferences are stored as strings in the `settings` table but are always
//! read back through this module so that a corrupted or hand-edited database
//! cannot crash the launcher or push the UI into an invalid state.

use rusqlite::{Connection, Result};
use serde_json::{json, Value};

use super::database as db;
use crate::util::{clamp_i64, get_bool, get_f64, get_i64, get_str};

pub const KEY_THEME: &str = "theme_id";
pub const KEY_GRID_COLUMNS: &str = "grid_columns";
pub const KEY_ICON_SIZE: &str = "icon_size";
pub const KEY_SHOW_LABELS: &str = "show_labels";
pub const KEY_CARD_OPACITY: &str = "card_opacity";
pub const KEY_FONT_SCALE: &str = "font_scale";
pub const KEY_OVERLAY_ENABLED: &str = "overlay_enabled";
pub const KEY_TIMERS_ENABLED: &str = "timers_enabled";
pub const KEY_CHECKLIST_ENABLED: &str = "checklist_enabled";
pub const KEY_HABITS_ENABLED: &str = "habits_enabled";
pub const KEY_REMINDERS_ENABLED: &str = "reminders_enabled";
pub const KEY_SORT_MODE: &str = "sort_mode";
pub const KEY_ICON_STYLE: &str = "icon_style";
pub const KEY_CUSTOM_BG: &str = "custom_bg";
pub const KEY_CUSTOM_ACCENT: &str = "custom_accent";
pub const KEY_CUSTOM_STROKE: &str = "custom_stroke";
pub const KEY_DAILY_RESET: &str = "daily_reset_minutes";

// Home workspace, dock and drawer layout.
pub const KEY_WORKSPACE_COLUMNS: &str = "workspace_columns";
pub const KEY_DOCK_COLUMNS: &str = "dock_columns";
pub const KEY_DOCK_LABELS: &str = "dock_labels";
pub const KEY_DRAWER_LABELS: &str = "drawer_labels";
pub const KEY_DRAWER_CATEGORY: &str = "drawer_category";
pub const KEY_HOME_DEFAULT_PAGE: &str = "home_default_page";
pub const KEY_CLOCK_CONFIG: &str = "clock_config";
/// Height (dp) of the top-edge zone that moves a drawer drag onto the home
/// screen. Measured from the home content top, which is already inset below the
/// status bar.
pub const KEY_DRAWER_EDGE_ZONE: &str = "drawer_edge_zone";

// Category reminders (Productive / Distracting) and their per-category profile.
pub const KEY_USAGE_REMINDERS_ENABLED: &str = "usage_reminders_enabled";
pub const KEY_PRODUCTIVE_REMINDERS_ENABLED: &str = "productive_reminders_enabled";
pub const KEY_PRODUCTIVE_FIRST: &str = "productive_first_minutes";
pub const KEY_PRODUCTIVE_REPEAT: &str = "productive_repeat_minutes";
pub const KEY_PRODUCTIVE_TITLE: &str = "productive_title";
pub const KEY_PRODUCTIVE_MESSAGE: &str = "productive_message";
pub const KEY_DISTRACTING_REMINDERS_ENABLED: &str = "distracting_reminders_enabled";
pub const KEY_DISTRACTING_FIRST: &str = "distracting_first_minutes";
pub const KEY_DISTRACTING_REPEAT: &str = "distracting_repeat_minutes";
pub const KEY_DISTRACTING_TITLE: &str = "distracting_title";
pub const KEY_DISTRACTING_MESSAGE: &str = "distracting_message";
pub const KEY_REMINDER_COOLDOWN: &str = "reminder_cooldown_minutes";

pub const SORT_MODES: [&str; 4] = ["manual", "alphabetical", "recent", "used"];

/// Icon rendering styles. Every style is a genuinely different rendering of the
/// same vector set (stroke weight, joins, caps or fill), generated ahead of time
/// as `ic_forge_<category>__<style>.xml`. `original` uses the real package icon.
pub const ICON_STYLES: [&str; 8] = [
    "linear",
    "thin",
    "bold",
    "rounded",
    "geometric",
    "mono",
    "filled",
    "original",
];

/// Human labels for the icon style picker, mirroring [`ICON_STYLES`].
pub const ICON_STYLE_LABELS: [(&str, &str); 8] = [
    ("linear", "Minimal linear"),
    ("thin", "Thin outline"),
    ("bold", "Bold outline"),
    ("rounded", "Rounded linear"),
    ("geometric", "Geometric"),
    ("mono", "Minimal monochrome"),
    ("filled", "Filled minimal"),
    ("original", "Original icon"),
];

/// The fifteen clock styles. Each maps to a distinct rendering in the UI.
pub const CLOCK_STYLES: [&str; 15] = [
    "minimal",
    "large",
    "thin",
    "bold",
    "stacked",
    "editorial",
    "analog_minimal",
    "analog_geometric",
    "split",
    "compact",
    "vertical",
    "modern",
    "mono",
    "serif",
    "amoled",
];

pub const CLOCK_FONTS: [&str; 4] = ["default", "sans", "serif", "mono"];
pub const CLOCK_ALIGNS: [&str; 3] = ["start", "center", "end"];
pub const CLOCK_DATE_FORMATS: [&str; 6] = ["full", "medium", "short", "numeric", "day", "none"];

pub const DEFAULT_PRODUCTIVE_TITLE: &str = "Take a break";
pub const DEFAULT_PRODUCTIVE_MESSAGE: &str =
    "You've been focused on {app} for {minutes} minutes. Step away for a moment.";
pub const DEFAULT_DISTRACTING_TITLE: &str = "Time check";
pub const DEFAULT_DISTRACTING_MESSAGE: &str = "You've spent {minutes} minutes on {app}.";

/// User configuration for the clock widget(s).
///
/// Stored as one JSON document so the shape can grow without adding a settings
/// key per field. Every value is clamped on load and on write.
#[derive(Debug, Clone)]
pub struct ClockConfig {
    pub style: String,
    pub font: String,
    pub weight: i64,
    pub size: i64,
    pub align: String,
    pub color: String,
    pub alpha: f64,
    pub show_date: bool,
    pub date_format: String,
    pub hour24: bool,
    pub spacing: i64,
}

impl Default for ClockConfig {
    fn default() -> Self {
        ClockConfig {
            style: "minimal".to_string(),
            font: "default".to_string(),
            weight: 300,
            size: 40,
            align: "start".to_string(),
            color: String::new(),
            alpha: 1.0,
            show_date: true,
            date_format: "full".to_string(),
            hour24: true,
            spacing: 4,
        }
    }
}

impl ClockConfig {
    pub fn load(conn: &Connection) -> ClockConfig {
        let raw = db::get_text(conn, KEY_CLOCK_CONFIG, "");
        if raw.trim().is_empty() {
            return ClockConfig::default();
        }
        let doc: Value = match serde_json::from_str(&raw) {
            Ok(v) => v,
            Err(_) => return ClockConfig::default(),
        };
        ClockConfig::from_value(&doc)
    }

    fn from_value(doc: &Value) -> ClockConfig {
        let d = ClockConfig::default();
        ClockConfig {
            style: normalize_choice(
                get_str(doc, "style").unwrap_or(&d.style),
                &CLOCK_STYLES,
                &d.style,
            ),
            font: normalize_choice(get_str(doc, "font").unwrap_or(&d.font), &CLOCK_FONTS, &d.font),
            weight: clamp_i64(get_i64(doc, "weight").unwrap_or(d.weight), 100, 900),
            size: clamp_i64(get_i64(doc, "size").unwrap_or(d.size), 20, 72),
            align: normalize_choice(
                get_str(doc, "align").unwrap_or(&d.align),
                &CLOCK_ALIGNS,
                &d.align,
            ),
            color: normalize_color(get_str(doc, "color").unwrap_or("")),
            alpha: get_f64(doc, "alpha").unwrap_or(d.alpha).clamp(0.2, 1.0),
            show_date: get_bool(doc, "show_date").unwrap_or(d.show_date),
            date_format: normalize_choice(
                get_str(doc, "date_format").unwrap_or(&d.date_format),
                &CLOCK_DATE_FORMATS,
                &d.date_format,
            ),
            hour24: get_bool(doc, "hour24").unwrap_or(d.hour24),
            spacing: clamp_i64(get_i64(doc, "spacing").unwrap_or(d.spacing), 0, 24),
        }
    }

    pub fn to_json(&self) -> Value {
        json!({
            "style": self.style,
            "font": self.font,
            "weight": self.weight,
            "size": self.size,
            "align": self.align,
            "color": self.color,
            "alpha": self.alpha,
            "show_date": self.show_date,
            "date_format": self.date_format,
            "hour24": self.hour24,
            "spacing": self.spacing,
        })
    }
}

/// Merges a partial clock config payload into the stored configuration.
pub fn apply_clock(conn: &Connection, payload: &Value) -> Result<Value> {
    let current = ClockConfig::load(conn);
    let mut merged = current.to_json();
    if let (Some(dst), Some(src)) = (merged.as_object_mut(), payload.as_object()) {
        for (k, v) in src {
            if matches!(
                k.as_str(),
                "style"
                    | "font"
                    | "weight"
                    | "size"
                    | "align"
                    | "color"
                    | "alpha"
                    | "show_date"
                    | "date_format"
                    | "hour24"
                    | "spacing"
            ) {
                dst.insert(k.clone(), v.clone());
            }
        }
    }
    let next = ClockConfig::from_value(&merged);
    db::set_setting(conn, KEY_CLOCK_CONFIG, &next.to_json().to_string())?;
    Ok(next.to_json())
}

/// The clock style catalogue, for the appearance picker.
pub fn clock_catalog_json() -> Value {
    let styles: Vec<Value> = CLOCK_STYLES
        .iter()
        .map(|id| json!({ "id": id, "label": clock_style_label(id) }))
        .collect();
    let fonts: Vec<Value> = CLOCK_FONTS
        .iter()
        .map(|id| json!({ "id": id, "label": id }))
        .collect();
    json!({ "styles": styles, "fonts": fonts })
}

fn clock_style_label(id: &str) -> &'static str {
    match id {
        "minimal" => "Minimal digital",
        "large" => "Large typography",
        "thin" => "Thin modern",
        "bold" => "Bold modern",
        "stacked" => "Stacked",
        "editorial" => "Editorial",
        "analog_minimal" => "Minimal analog",
        "analog_geometric" => "Geometric analog",
        "split" => "Split",
        "compact" => "Ultra compact",
        "vertical" => "Vertical",
        "modern" => "Modern expressive",
        "mono" => "Monospaced",
        "serif" => "Minimalist serif",
        "amoled" => "AMOLED minimal",
        _ => "Clock",
    }
}

/// Immutable snapshot of every user-facing preference.
#[derive(Debug, Clone)]
pub struct Settings {
    pub theme_id: String,
    pub grid_columns: i64,
    pub icon_size: i64,
    pub show_labels: bool,
    pub card_opacity: f64,
    pub font_scale: f64,
    pub overlay_enabled: bool,
    pub timers_enabled: bool,
    pub checklist_enabled: bool,
    pub habits_enabled: bool,
    pub reminders_enabled: bool,
    pub sort_mode: String,
    pub icon_style: String,
    pub custom_bg: String,
    pub custom_accent: String,
    pub custom_stroke: String,
    pub daily_reset_minutes: i64,
    pub usage_reminders_enabled: bool,
    pub productive_reminders_enabled: bool,
    pub productive_first_minutes: i64,
    pub productive_repeat_minutes: i64,
    pub productive_title: String,
    pub productive_message: String,
    pub distracting_reminders_enabled: bool,
    pub distracting_first_minutes: i64,
    pub distracting_repeat_minutes: i64,
    pub distracting_title: String,
    pub distracting_message: String,
    pub reminder_cooldown_minutes: i64,
    pub workspace_columns: i64,
    pub dock_columns: i64,
    pub dock_labels: bool,
    pub drawer_labels: bool,
    pub drawer_category: String,
    pub home_default_page: i64,
    pub drawer_edge_zone: i64,
    pub clock: ClockConfig,
}

impl Settings {
    pub fn load(conn: &Connection) -> Settings {
        Settings {
            theme_id: db::get_text(conn, KEY_THEME, "graphite"),
            grid_columns: clamp_i64(db::get_int(conn, KEY_GRID_COLUMNS, 4), 3, 7),
            icon_size: clamp_i64(db::get_int(conn, KEY_ICON_SIZE, 44), 32, 72),
            show_labels: db::get_bool(conn, KEY_SHOW_LABELS, true),
            card_opacity: db::get_float(conn, KEY_CARD_OPACITY, 0.60).clamp(0.0, 1.0),
            font_scale: db::get_float(conn, KEY_FONT_SCALE, 1.0).clamp(0.8, 1.4),
            overlay_enabled: db::get_bool(conn, KEY_OVERLAY_ENABLED, true),
            timers_enabled: db::get_bool(conn, KEY_TIMERS_ENABLED, true),
            checklist_enabled: db::get_bool(conn, KEY_CHECKLIST_ENABLED, true),
            habits_enabled: db::get_bool(conn, KEY_HABITS_ENABLED, true),
            reminders_enabled: db::get_bool(conn, KEY_REMINDERS_ENABLED, true),
            sort_mode: normalize_choice(
                &db::get_text(conn, KEY_SORT_MODE, "manual"),
                &SORT_MODES,
                "manual",
            ),
            icon_style: normalize_choice(
                &db::get_text(conn, KEY_ICON_STYLE, "linear"),
                &ICON_STYLES,
                "linear",
            ),
            custom_bg: normalize_color(&db::get_text(conn, KEY_CUSTOM_BG, "")),
            custom_accent: normalize_color(&db::get_text(conn, KEY_CUSTOM_ACCENT, "")),
            custom_stroke: normalize_color(&db::get_text(conn, KEY_CUSTOM_STROKE, "")),
            daily_reset_minutes: clamp_i64(db::get_int(conn, KEY_DAILY_RESET, 0), 0, 1439),
            usage_reminders_enabled: db::get_bool(conn, KEY_USAGE_REMINDERS_ENABLED, true),
            productive_reminders_enabled: db::get_bool(conn, KEY_PRODUCTIVE_REMINDERS_ENABLED, true),
            productive_first_minutes: clamp_i64(db::get_int(conn, KEY_PRODUCTIVE_FIRST, 45), 1, 1440),
            productive_repeat_minutes: clamp_i64(db::get_int(conn, KEY_PRODUCTIVE_REPEAT, 45), 1, 1440),
            productive_title: db::get_text(conn, KEY_PRODUCTIVE_TITLE, DEFAULT_PRODUCTIVE_TITLE),
            productive_message: db::get_text(conn, KEY_PRODUCTIVE_MESSAGE, DEFAULT_PRODUCTIVE_MESSAGE),
            distracting_reminders_enabled: db::get_bool(conn, KEY_DISTRACTING_REMINDERS_ENABLED, true),
            distracting_first_minutes: clamp_i64(db::get_int(conn, KEY_DISTRACTING_FIRST, 20), 1, 1440),
            distracting_repeat_minutes: clamp_i64(db::get_int(conn, KEY_DISTRACTING_REPEAT, 15), 1, 1440),
            distracting_title: db::get_text(conn, KEY_DISTRACTING_TITLE, DEFAULT_DISTRACTING_TITLE),
            distracting_message: db::get_text(conn, KEY_DISTRACTING_MESSAGE, DEFAULT_DISTRACTING_MESSAGE),
            reminder_cooldown_minutes: clamp_i64(db::get_int(conn, KEY_REMINDER_COOLDOWN, 5), 0, 720),
            workspace_columns: clamp_i64(db::get_int(conn, KEY_WORKSPACE_COLUMNS, 4), 3, 6),
            dock_columns: clamp_i64(db::get_int(conn, KEY_DOCK_COLUMNS, 5), 3, 8),
            dock_labels: db::get_bool(conn, KEY_DOCK_LABELS, true),
            drawer_labels: db::get_bool(conn, KEY_DRAWER_LABELS, true),
            drawer_category: db::get_text(conn, KEY_DRAWER_CATEGORY, "all"),
            home_default_page: db::get_int(conn, KEY_HOME_DEFAULT_PAGE, 0),
            drawer_edge_zone: clamp_i64(db::get_int(conn, KEY_DRAWER_EDGE_ZONE, 72), 24, 200),
            clock: ClockConfig::load(conn),
        }
    }

    pub fn to_json(&self) -> Value {
        json!({
            "theme_id": self.theme_id,
            "grid_columns": self.grid_columns,
            "icon_size": self.icon_size,
            "show_labels": self.show_labels,
            "card_opacity": self.card_opacity,
            "font_scale": self.font_scale,
            "overlay_enabled": self.overlay_enabled,
            "timers_enabled": self.timers_enabled,
            "checklist_enabled": self.checklist_enabled,
            "habits_enabled": self.habits_enabled,
            "reminders_enabled": self.reminders_enabled,
            "sort_mode": self.sort_mode,
            "icon_style": self.icon_style,
            "custom_bg": self.custom_bg,
            "custom_accent": self.custom_accent,
            "custom_stroke": self.custom_stroke,
            "daily_reset_minutes": self.daily_reset_minutes,
            "usage_reminders_enabled": self.usage_reminders_enabled,
            "productive_reminders_enabled": self.productive_reminders_enabled,
            "productive_first_minutes": self.productive_first_minutes,
            "productive_repeat_minutes": self.productive_repeat_minutes,
            "productive_title": self.productive_title,
            "productive_message": self.productive_message,
            "distracting_reminders_enabled": self.distracting_reminders_enabled,
            "distracting_first_minutes": self.distracting_first_minutes,
            "distracting_repeat_minutes": self.distracting_repeat_minutes,
            "distracting_title": self.distracting_title,
            "distracting_message": self.distracting_message,
            "reminder_cooldown_minutes": self.reminder_cooldown_minutes,
            "workspace_columns": self.workspace_columns,
            "dock_columns": self.dock_columns,
            "dock_labels": self.dock_labels,
            "drawer_labels": self.drawer_labels,
            "drawer_category": self.drawer_category,
            "home_default_page": self.home_default_page,
            "drawer_edge_zone": self.drawer_edge_zone,
            "clock": self.clock.to_json(),
        })
    }
}

fn normalize_choice(value: &str, allowed: &[&str], fallback: &str) -> String {
    if allowed.contains(&value) {
        value.to_string()
    } else {
        fallback.to_string()
    }
}

fn normalize_color(value: &str) -> String {
    if value.trim().is_empty() {
        String::new()
    } else if crate::util::parse_hex(value).is_some() {
        crate::util::hex(crate::util::parse_hex(value).unwrap())
    } else {
        String::new()
    }
}

/// Applies a single preference change, coercing and clamping the value.
///
/// Returns `false` when the key is unknown so the caller can report an error
/// instead of silently ignoring a typo.
pub fn apply(conn: &Connection, key: &str, value: &Value) -> Result<bool> {
    let stored: Option<String> = match key {
        KEY_THEME => get_str(value, "value")
            .filter(|v| crate::ui::themes::exists(v))
            .map(|v| v.to_string()),
        KEY_GRID_COLUMNS => get_i64(value, "value")
            .map(|v| clamp_i64(v, 3, 7).to_string()),
        KEY_ICON_SIZE => get_i64(value, "value").map(|v| clamp_i64(v, 32, 72).to_string()),
        KEY_SHOW_LABELS => get_bool(value, "value").map(|v| bool_str(v)),
        KEY_CARD_OPACITY => get_f64(value, "value")
            .map(|v| format!("{:.2}", v.clamp(0.0, 1.0))),
        KEY_FONT_SCALE => get_f64(value, "value").map(|v| format!("{:.2}", v.clamp(0.8, 1.4))),
        KEY_OVERLAY_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_TIMERS_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_CHECKLIST_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_HABITS_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_REMINDERS_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_SORT_MODE => get_str(value, "value")
            .filter(|v| SORT_MODES.contains(v))
            .map(|v| v.to_string()),
        KEY_ICON_STYLE => get_str(value, "value")
            .filter(|v| ICON_STYLES.contains(v))
            .map(|v| v.to_string()),
        KEY_CUSTOM_BG | KEY_CUSTOM_ACCENT | KEY_CUSTOM_STROKE => {
            let raw = get_str(value, "value").unwrap_or("");
            let trimmed = raw.trim();
            if trimmed.is_empty() || trimmed == "none" {
                Some(String::new())
            } else {
                crate::util::parse_hex(trimmed).map(crate::util::hex)
            }
        }
        KEY_DAILY_RESET => get_i64(value, "value")
            .map(|v| clamp_i64(v, 0, 1439).to_string()),
        KEY_USAGE_REMINDERS_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_PRODUCTIVE_REMINDERS_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_PRODUCTIVE_FIRST => get_i64(value, "value")
            .map(|v| clamp_i64(v, 1, 1440).to_string()),
        KEY_PRODUCTIVE_REPEAT => get_i64(value, "value")
            .map(|v| clamp_i64(v, 1, 1440).to_string()),
        KEY_PRODUCTIVE_TITLE => get_str(value, "value")
            .map(|v| clean_text(v, 80, DEFAULT_PRODUCTIVE_TITLE)),
        KEY_PRODUCTIVE_MESSAGE => get_str(value, "value")
            .map(|v| clean_text(v, 200, DEFAULT_PRODUCTIVE_MESSAGE)),
        KEY_DISTRACTING_REMINDERS_ENABLED => get_bool(value, "value").map(bool_str),
        KEY_DISTRACTING_FIRST => get_i64(value, "value")
            .map(|v| clamp_i64(v, 1, 1440).to_string()),
        KEY_DISTRACTING_REPEAT => get_i64(value, "value")
            .map(|v| clamp_i64(v, 1, 1440).to_string()),
        KEY_DISTRACTING_TITLE => get_str(value, "value")
            .map(|v| clean_text(v, 80, DEFAULT_DISTRACTING_TITLE)),
        KEY_DISTRACTING_MESSAGE => get_str(value, "value")
            .map(|v| clean_text(v, 200, DEFAULT_DISTRACTING_MESSAGE)),
        KEY_REMINDER_COOLDOWN => get_i64(value, "value")
            .map(|v| clamp_i64(v, 0, 720).to_string()),
        KEY_WORKSPACE_COLUMNS => get_i64(value, "value")
            .map(|v| clamp_i64(v, 3, 6).to_string()),
        KEY_DOCK_COLUMNS => get_i64(value, "value").map(|v| clamp_i64(v, 3, 8).to_string()),
        KEY_DOCK_LABELS => get_bool(value, "value").map(bool_str),
        KEY_DRAWER_LABELS => get_bool(value, "value").map(bool_str),
        KEY_DRAWER_CATEGORY => get_str(value, "value")
            .map(|v| v.trim().chars().take(40).collect::<String>()),
        KEY_HOME_DEFAULT_PAGE => get_i64(value, "value").map(|v| v.max(0).to_string()),
        KEY_DRAWER_EDGE_ZONE => get_i64(value, "value").map(|v| clamp_i64(v, 24, 200).to_string()),
        _ => return Ok(false),
    };

    match stored {
        Some(v) => {
            db::set_setting(conn, key, &v)?;
            Ok(true)
        }
        None => Ok(false),
    }
}

fn bool_str(v: bool) -> String {
    if v { "1" } else { "0" }.to_string()
}

/// Trims and length-limits a free-text preference, falling back to `default`
/// when the user clears it entirely.
fn clean_text(value: &str, max: usize, default: &str) -> String {
    let trimmed = value.trim();
    if trimmed.is_empty() {
        return default.to_string();
    }
    trimmed.chars().take(max).collect()
}

/// Convenience used by the UI to reset a custom colour.
pub fn clear_color(conn: &Connection, key: &str) -> Result<()> {
    db::set_setting(conn, key, "")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    fn temp_db() -> Db {
        Db::open(":memory:").expect("in-memory database")
    }

    #[test]
    fn defaults_are_sane() {
        let db = temp_db();
        let s = Settings::load(&db.conn);
        assert_eq!(s.grid_columns, 4);
        assert_eq!(s.icon_size, 44);
        assert_eq!(s.sort_mode, "manual");
        assert!(s.show_labels);
    }

    #[test]
    fn values_are_clamped() {
        let db = temp_db();
        assert!(apply(&db.conn, KEY_GRID_COLUMNS, &json!({"value": 99})).unwrap());
        assert_eq!(Settings::load(&db.conn).grid_columns, 7);
        assert!(apply(&db.conn, KEY_GRID_COLUMNS, &json!({"value": -4})).unwrap());
        assert_eq!(Settings::load(&db.conn).grid_columns, 3);
    }

    #[test]
    fn invalid_choices_rejected() {
        let db = temp_db();
        assert!(!apply(&db.conn, KEY_SORT_MODE, &json!({"value": "bogus"})).unwrap());
        assert_eq!(Settings::load(&db.conn).sort_mode, "manual");
        assert!(!apply(&db.conn, "not_a_key", &json!({"value": 1})).unwrap());
    }

    #[test]
    fn usage_reminder_prefs_round_trip() {
        let db = temp_db();
        let s = Settings::load(&db.conn);
        assert!(s.usage_reminders_enabled);
        assert_eq!(s.productive_first_minutes, 45);
        assert_eq!(s.distracting_first_minutes, 20);
        assert_eq!(s.reminder_cooldown_minutes, 5);

        apply(&db.conn, KEY_PRODUCTIVE_FIRST, &json!({"value": 0})).unwrap();
        assert_eq!(Settings::load(&db.conn).productive_first_minutes, 1);

        // Blank text falls back to the default; real text is stored.
        apply(&db.conn, KEY_PRODUCTIVE_TITLE, &json!({"value": "  "})).unwrap();
        assert_eq!(Settings::load(&db.conn).productive_title, DEFAULT_PRODUCTIVE_TITLE);
        apply(&db.conn, KEY_PRODUCTIVE_TITLE, &json!({"value": "Stretch"})).unwrap();
        assert_eq!(Settings::load(&db.conn).productive_title, "Stretch");

        apply(&db.conn, KEY_REMINDER_COOLDOWN, &json!({"value": 9999})).unwrap();
        assert_eq!(Settings::load(&db.conn).reminder_cooldown_minutes, 720);
    }

    #[test]
    fn colours_are_normalised() {
        let db = temp_db();
        assert!(apply(&db.conn, KEY_CUSTOM_ACCENT, &json!({"value": "#a78bca"})).unwrap());
        assert_eq!(Settings::load(&db.conn).custom_accent, "#A78BCA");
        // An unparseable colour is rejected rather than silently stored.
        assert!(!apply(&db.conn, KEY_CUSTOM_ACCENT, &json!({"value": "nonsense"})).unwrap());
        assert_eq!(Settings::load(&db.conn).custom_accent, "#A78BCA");
        // An explicit clear is allowed.
        assert!(apply(&db.conn, KEY_CUSTOM_ACCENT, &json!({"value": ""})).unwrap());
        assert_eq!(Settings::load(&db.conn).custom_accent, "");
    }
}
