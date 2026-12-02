//! Theme engine.
//!
//! Every colour the launcher renders is derived here from a small preset plus
//! optional user overrides. Nothing in the UI hardcodes a colour: Kotlin asks
//! the engine for the resolved palette and applies it to text, icons, widget
//! indicators, checkboxes, streak counters, the floating timer and highlights.

use rusqlite::Connection;
use serde_json::{json, Value};

use crate::storage::preferences::{Settings, KEY_CUSTOM_ACCENT, KEY_CUSTOM_BG, KEY_CUSTOM_STROKE};
use crate::util::{darken, hex, lighten, luminance, mix, parse_hex, Rgb, WHITE};

/// A fully resolved palette.
#[derive(Debug, Clone)]
pub struct Theme {
    pub id: String,
    pub name: String,
    pub bg: Rgb,
    pub surface: Rgb,
    pub surface_high: Rgb,
    pub accent: Rgb,
    pub accent_dim: Rgb,
    pub text: Rgb,
    pub text_muted: Rgb,
    pub border: Rgb,
    pub danger: Rgb,
    /// Stroke colour for the universal linear icon system.
    pub icon_stroke: Rgb,
}

struct Preset {
    id: &'static str,
    name: &'static str,
    bg: &'static str,
    accent: &'static str,
}

/// Initial palette set. All are deliberately muted and dark.
const PRESETS: [Preset; 8] = [
    Preset { id: "amoled", name: "AMOLED Black", bg: "#000000", accent: "#B0B0B0" },
    Preset { id: "graphite", name: "Graphite", bg: "#171717", accent: "#A6A6A6" },
    Preset { id: "purple", name: "Dark Purple", bg: "#17121F", accent: "#A78BCA" },
    Preset { id: "blue", name: "Dark Blue", bg: "#101820", accent: "#80A9C9" },
    Preset { id: "forest", name: "Forest Green", bg: "#111C17", accent: "#8EAE96" },
    Preset { id: "maroon", name: "Dark Maroon", bg: "#201315", accent: "#C18C91" },
    Preset { id: "charcoal", name: "Charcoal", bg: "#202020", accent: "#B5B5B5" },
    Preset { id: "brown", name: "Dark Brown", bg: "#211B16", accent: "#C0A58A" },
];

pub fn exists(id: &str) -> bool {
    PRESETS.iter().any(|p| p.id == id)
}

fn preset(id: &str) -> &'static Preset {
    PRESETS
        .iter()
        .find(|p| p.id == id)
        .unwrap_or(&PRESETS[1]) // graphite
}

/// Builds a palette from a background + accent pair, deriving every other
/// colour so the result always has consistent contrast.
pub fn build(id: &str, name: &str, bg: Rgb, accent: Rgb, icon_stroke: Rgb) -> Theme {
    let dark_bg = luminance(bg) < 0.5;
    // Text is a desaturated near-white (or near-black for a light custom bg).
    let text = if dark_bg {
        mix(WHITE, accent, 0.10)
    } else {
        darken(bg, 0.85)
    };
    let text_muted = if dark_bg {
        mix(bg, text, 0.55)
    } else {
        mix(bg, text, 0.55)
    };
    let surface = if dark_bg { lighten(bg, 0.06) } else { darken(bg, 0.05) };
    let surface_high = if dark_bg { lighten(bg, 0.11) } else { darken(bg, 0.09) };
    Theme {
        id: id.to_string(),
        name: name.to_string(),
        bg,
        surface,
        surface_high,
        accent,
        accent_dim: mix(bg, accent, 0.55),
        text,
        text_muted,
        border: mix(bg, accent, 0.22),
        danger: (0xC9, 0x7A, 0x7A),
        icon_stroke,
    }
}

/// Resolves the active theme, applying user colour overrides on top of the
/// selected preset.
pub fn resolve(conn: &Connection) -> Theme {
    let settings = Settings::load(conn);
    let p = preset(&settings.theme_id);
    let mut bg = parse_hex(p.bg).unwrap_or((0x17, 0x17, 0x17));
    let mut accent = parse_hex(p.accent).unwrap_or((0xA6, 0xA6, 0xA6));
    let mut stroke = accent;
    let mut custom = false;

    if let Some(c) = parse_hex(&settings.custom_bg) {
        bg = c;
        custom = true;
    }
    if let Some(c) = parse_hex(&settings.custom_accent) {
        accent = c;
        stroke = c;
        custom = true;
    }
    if let Some(c) = parse_hex(&settings.custom_stroke) {
        stroke = c;
        custom = true;
    }

    let name = if custom {
        "Custom".to_string()
    } else {
        p.name.to_string()
    };
    let id = if custom {
        "custom".to_string()
    } else {
        p.id.to_string()
    };
    build(&id, &name, bg, accent, stroke)
}

pub fn to_json(t: &Theme) -> Value {
    json!({
        "id": t.id,
        "name": t.name,
        "bg": hex(t.bg),
        "surface": hex(t.surface),
        "surface_high": hex(t.surface_high),
        "accent": hex(t.accent),
        "accent_dim": hex(t.accent_dim),
        "text": hex(t.text),
        "text_muted": hex(t.text_muted),
        "border": hex(t.border),
        "danger": hex(t.danger),
        "icon_stroke": hex(t.icon_stroke),
    })
}

/// Catalogue for the appearance settings screen.
pub fn catalog_json() -> Value {
    let list: Vec<Value> = PRESETS
        .iter()
        .map(|p| {
            let bg = parse_hex(p.bg).unwrap();
            let accent = parse_hex(p.accent).unwrap();
            let t = build(p.id, p.name, bg, accent, accent);
            to_json(&t)
        })
        .collect();
    json!(list)
}

/// Clears every colour override, returning the user to the preset palette.
pub fn reset_overrides(conn: &Connection) -> rusqlite::Result<()> {
    for key in [KEY_CUSTOM_BG, KEY_CUSTOM_ACCENT, KEY_CUSTOM_STROKE] {
        crate::storage::preferences::clear_color(conn, key)?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    #[test]
    fn catalog_has_all_presets() {
        let list = catalog_json();
        assert_eq!(list.as_array().unwrap().len(), 8);
        assert!(exists("purple"));
        assert!(!exists("neon"));
    }

    #[test]
    fn derived_colours_are_consistent() {
        let t = build("t", "T", (0x17, 0x12, 0x1F), (0xA7, 0x8B, 0xCA), (0xA7, 0x8B, 0xCA));
        assert!(luminance(t.text) > luminance(t.bg));
        assert!(luminance(t.text) > luminance(t.text_muted));
        assert!(luminance(t.surface) > luminance(t.bg));
    }

    #[test]
    fn custom_overrides_apply() {
        let db = Db::open(":memory:").unwrap();
        crate::storage::database::set_setting(&db.conn, KEY_CUSTOM_ACCENT, "#112233").unwrap();
        let t = resolve(&db.conn);
        assert_eq!(t.accent, (0x11, 0x22, 0x33));
        assert_eq!(t.id, "custom");
    }
}
