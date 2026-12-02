//! Small dependency-free helpers: calendar math, colour math and JSON access.
//!
//! The engine deliberately avoids pulling a date/time crate: every timestamp
//! that reaches Rust comes with the device's UTC offset (supplied by the
//! Kotlin layer), which is all that is needed for local day boundaries,
//! streaks and reset schedules.

use serde_json::Value;

// ---------------------------------------------------------------------------
// Integer helpers
// ---------------------------------------------------------------------------

/// Floor division (Rust's `/` truncates towards zero).
pub fn div_floor(a: i64, b: i64) -> i64 {
    let q = a / b;
    if (a % b != 0) && ((a < 0) != (b < 0)) {
        q - 1
    } else {
        q
    }
}

pub fn clamp_i64(v: i64, lo: i64, hi: i64) -> i64 {
    v.max(lo).min(hi)
}

// ---------------------------------------------------------------------------
// Calendar math (Howard Hinnant's civil-from-days algorithms)
// ---------------------------------------------------------------------------

/// Days since 1970-01-01 for a proleptic Gregorian date.
pub fn days_from_civil(y: i64, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let mp = ((m + 9) % 12) as i64;
    let doy = (153 * mp + 2) / 5 + d as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146097 + doe - 719468
}

/// Inverse of [`days_from_civil`].
pub fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

pub fn format_date(days: i64) -> String {
    let (y, m, d) = civil_from_days(days);
    format!("{y:04}-{m:02}-{d:02}")
}

pub fn parse_date(s: &str) -> Option<i64> {
    let mut it = s.split('-');
    let y: i64 = it.next()?.parse().ok()?;
    let m: u32 = it.next()?.parse().ok()?;
    let d: u32 = it.next()?.parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
        return None;
    }
    Some(days_from_civil(y, m, d))
}

pub fn date_add_days(s: &str, delta: i64) -> Option<String> {
    parse_date(s).map(|d| format_date(d + delta))
}

pub fn date_diff_days(a: &str, b: &str) -> Option<i64> {
    Some(parse_date(a)? - parse_date(b)?)
}

/// Index of the "usage day" a timestamp belongs to, honouring a daily reset
/// time expressed as minutes past local midnight.
pub fn local_day_index(now_ms: i64, tz_minutes: i64, reset_minutes: i64) -> i64 {
    div_floor(
        now_ms + tz_minutes * 60_000 - reset_minutes * 60_000,
        86_400_000,
    )
}

pub fn local_date(now_ms: i64, tz_minutes: i64) -> String {
    format_date(div_floor(now_ms + tz_minutes * 60_000, 86_400_000))
}

/// Epoch millis of local midnight for the day containing `now_ms`.
pub fn local_day_start(now_ms: i64, tz_minutes: i64) -> i64 {
    div_floor(now_ms + tz_minutes * 60_000, 86_400_000) * 86_400_000 - tz_minutes * 60_000
}

pub fn minutes_of_day(now_ms: i64, tz_minutes: i64) -> i64 {
    div_floor(now_ms + tz_minutes * 60_000, 60_000).rem_euclid(1440)
}

// ---------------------------------------------------------------------------
// Colour math
// ---------------------------------------------------------------------------

pub type Rgb = (u8, u8, u8);

pub fn parse_hex(s: &str) -> Option<Rgb> {
    let s = s.trim().trim_start_matches('#');
    let s = if s.len() == 8 { &s[2..] } else { s };
    if s.len() != 6 {
        return None;
    }
    let v = u32::from_str_radix(s, 16).ok()?;
    Some((((v >> 16) & 0xff) as u8, ((v >> 8) & 0xff) as u8, (v & 0xff) as u8))
}

pub fn hex(c: Rgb) -> String {
    format!("#{:02X}{:02X}{:02X}", c.0, c.1, c.2)
}

pub fn mix(a: Rgb, b: Rgb, t: f32) -> Rgb {
    let t = t.clamp(0.0, 1.0);
    let f = |x: u8, y: u8| (x as f32 + (y as f32 - x as f32) * t).round() as u8;
    (f(a.0, b.0), f(a.1, b.1), f(a.2, b.2))
}

pub const WHITE: Rgb = (255, 255, 255);
pub const BLACK: Rgb = (0, 0, 0);

pub fn lighten(c: Rgb, amount: f32) -> Rgb {
    mix(c, WHITE, amount)
}

pub fn darken(c: Rgb, amount: f32) -> Rgb {
    mix(c, BLACK, amount)
}

/// Relative luminance, used to pick readable text over a custom background.
pub fn luminance(c: Rgb) -> f32 {
    (0.2126 * c.0 as f32 + 0.7152 * c.1 as f32 + 0.0722 * c.2 as f32) / 255.0
}

// ---------------------------------------------------------------------------
// JSON payload helpers
// ---------------------------------------------------------------------------

pub fn get_i64(v: &Value, key: &str) -> Option<i64> {
    v.get(key).and_then(|x| x.as_i64())
}

pub fn get_f64(v: &Value, key: &str) -> Option<f64> {
    v.get(key).and_then(|x| x.as_f64())
}

pub fn get_str<'a>(v: &'a Value, key: &str) -> Option<&'a str> {
    v.get(key).and_then(|x| x.as_str())
}

pub fn get_bool(v: &Value, key: &str) -> Option<bool> {
    v.get(key).and_then(|x| x.as_bool())
}

pub fn get_string(v: &Value, key: &str) -> String {
    get_str(v, key).unwrap_or("").to_string()
}

/// Request context supplied by the Kotlin layer with every call.
#[derive(Debug, Clone)]
pub struct Ctx {
    pub now_ms: i64,
    pub tz_minutes: i64,
    /// Device local date (YYYY-MM-DD) used for checklist/habit day boundaries.
    pub today: String,
}

impl Ctx {
    pub fn from(payload: &Value) -> Ctx {
        let now_ms = get_i64(payload, "now_ms").unwrap_or(0);
        let tz_minutes = get_i64(payload, "tz").unwrap_or(0);
        let today = match get_str(payload, "today") {
            Some(s) if parse_date(s).is_some() => s.to_string(),
            _ => local_date(now_ms, tz_minutes),
        };
        Ctx {
            now_ms,
            tz_minutes,
            today,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn civil_round_trip() {
        for &(y, m, d) in &[(1970, 1, 1), (2000, 2, 29), (2026, 11, 13), (1969, 12, 31)] {
            let days = days_from_civil(y, m, d);
            assert_eq!(civil_from_days(days), (y, m, d));
            assert_eq!(parse_date(&format_date(days)).unwrap(), days);
        }
    }

    #[test]
    fn epoch_origin() {
        assert_eq!(days_from_civil(1970, 1, 1), 0);
        assert_eq!(format_date(0), "1970-01-01");
    }

    #[test]
    fn floor_division() {
        assert_eq!(div_floor(-1, 86_400_000), -1);
        assert_eq!(div_floor(0, 86_400_000), 0);
        assert_eq!(div_floor(86_400_000, 86_400_000), 1);
    }

    #[test]
    fn colours() {
        assert_eq!(parse_hex("#17121F"), Some((0x17, 0x12, 0x1F)));
        assert_eq!(hex((0x17, 0x12, 0x1F)), "#17121F");
        assert_eq!(mix(BLACK, WHITE, 0.5), (128, 128, 128));
        assert!(luminance((0, 0, 0)) < luminance((255, 255, 255)));
    }

    #[test]
    fn usage_day_boundaries() {
        // 2026-11-13T00:30 local, tz +0, reset at 04:00 -> still "12th" usage day.
        let now = days_from_civil(2026, 11, 13) * 86_400_000 + 30 * 60_000;
        let day = local_day_index(now, 0, 4 * 60);
        assert_eq!(format_date(day), "2026-11-12");
        let day2 = local_day_index(now, 0, 0);
        assert_eq!(format_date(day2), "2026-11-13");
    }
}
