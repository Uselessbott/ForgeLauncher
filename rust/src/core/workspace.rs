//! Home-screen workspace: swipeable pages, placed widgets/shortcuts and the
//! persistent bottom dock.

use rusqlite::{params, Connection, OptionalExtension, Result};
use serde_json::{json, Value};

use crate::storage::preferences::Settings;
use crate::util::{get_i64, get_str};

pub const WIDGETS: [&str; 4] = ["clock", "checklist", "habits", "reminders"];
const MAX_ROWS: i64 = 200;

fn page_ids(conn: &Connection) -> Result<Vec<i64>> {
    let mut stmt = conn.prepare("SELECT id FROM home_pages ORDER BY position ASC, id ASC")?;
    let rows = stmt.query_map([], |r| r.get::<_, i64>(0))?;
    Ok(rows.collect::<Result<Vec<_>>>()?)
}

fn next_page_position(conn: &Connection) -> Result<i64> {
    Ok(conn
        .query_row(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM home_pages",
            [],
            |r| r.get(0),
        )
        .unwrap_or(0))
}

fn create_page(conn: &Connection, now_ms: i64) -> Result<i64> {
    let position = next_page_position(conn)?;
    conn.execute(
        "INSERT INTO home_pages(position, created_at) VALUES(?1, ?2)",
        params![position, now_ms],
    )?;
    Ok(conn.last_insert_rowid())
}

pub fn ensure_seeded(conn: &Connection, now_ms: i64) -> Result<()> {
    if !page_ids(conn)?.is_empty() {
        return Ok(());
    }
    let cols = Settings::load(conn).workspace_columns.max(3);
    let page = create_page(conn, now_ms)?;
    let half = (cols / 2).max(1);
    insert_item(
        conn,
        page,
        "widget",
        None,
        Some("clock"),
        0,
        0,
        cols,
        2,
        now_ms,
    )?;
    insert_item(
        conn,
        page,
        "widget",
        None,
        Some("checklist"),
        0,
        2,
        half,
        4,
        now_ms,
    )?;
    insert_item(
        conn,
        page,
        "widget",
        None,
        Some("habits"),
        half,
        2,
        cols - half,
        4,
        now_ms,
    )?;
    insert_item(
        conn,
        page,
        "widget",
        None,
        Some("reminders"),
        0,
        6,
        cols,
        4,
        now_ms,
    )?;
    crate::storage::database::set_setting(
        conn,
        crate::storage::preferences::KEY_HOME_DEFAULT_PAGE,
        &page.to_string(),
    )?;
    Ok(())
}

pub fn default_page(conn: &Connection) -> Result<i64> {
    let pages = page_ids(conn)?;
    let first = pages.first().copied().unwrap_or(0);
    let stored = Settings::load(conn).home_default_page;
    if pages.contains(&stored) {
        Ok(stored)
    } else {
        Ok(first)
    }
}

fn item_json(r: &rusqlite::Row<'_>) -> Result<Value> {
    Ok(json!({
        "id": r.get::<_, i64>(0)?,
        "page_id": r.get::<_, i64>(1)?,
        "kind": r.get::<_, String>(2)?,
        "package": r.get::<_, Option<String>>(3)?,
        "widget": r.get::<_, Option<String>>(4)?,
        "cell_x": r.get::<_, i64>(5)?,
        "cell_y": r.get::<_, i64>(6)?,
        "span_x": r.get::<_, i64>(7)?,
        "span_y": r.get::<_, i64>(8)?,
        "parent_id": r.get::<_, Option<i64>>(9)?,
    }))
}

pub fn items_json(conn: &Connection) -> Result<Value> {
    let mut stmt = conn.prepare(
        "SELECT id, page_id, kind, package, widget, cell_x, cell_y, span_x, span_y, parent_id
           FROM home_items ORDER BY page_id ASC, cell_y ASC, cell_x ASC, id ASC",
    )?;
    let rows = stmt.query_map([], item_json)?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

pub fn pages_json(conn: &Connection) -> Result<Value> {
    let mut stmt =
        conn.prepare("SELECT id, position FROM home_pages ORDER BY position ASC, id ASC")?;
    let rows = stmt.query_map([], |r| {
        Ok(json!({ "id": r.get::<_, i64>(0)?, "position": r.get::<_, i64>(1)? }))
    })?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

pub fn dock_json(conn: &Connection) -> Result<Value> {
    let mut stmt =
        conn.prepare("SELECT id, position, package FROM dock_items ORDER BY position ASC, id ASC")?;
    let rows = stmt.query_map([], |r| {
        Ok(json!({
            "id": r.get::<_, i64>(0)?,
            "position": r.get::<_, i64>(1)?,
            "package": r.get::<_, String>(2)?,
        }))
    })?;
    Ok(json!(rows.collect::<Result<Vec<_>>>()?))
}

pub fn bootstrap_json(conn: &Connection) -> Result<Value> {
    Ok(json!({
        "pages": pages_json(conn)?,
        "items": items_json(conn)?,
        "dock": dock_json(conn)?,
        "default_page": default_page(conn)?,
    }))
}

pub fn add_page(conn: &Connection, now_ms: i64) -> Result<Value> {
    create_page(conn, now_ms)?;
    bootstrap_json(conn)
}

pub fn delete_page(conn: &Connection, id: i64) -> Result<Value> {
    let pages = page_ids(conn)?;
    if pages.len() <= 1 || !pages.contains(&id) {
        return bootstrap_json(conn);
    }
    let item_count: i64 = conn.query_row(
        "SELECT COUNT(1) FROM home_items WHERE page_id = ?1",
        params![id],
        |r| r.get(0),
    )?;
    // A page with content must be emptied or its items moved first.
    if item_count != 0 {
        return bootstrap_json(conn);
    }
    let tx = conn.unchecked_transaction()?;
    tx.execute("DELETE FROM home_items WHERE page_id = ?1", params![id])?;
    tx.execute("DELETE FROM home_pages WHERE id = ?1", params![id])?;
    tx.commit()?;
    reorder_pages_inner(
        conn,
        &pages.into_iter().filter(|p| *p != id).collect::<Vec<_>>(),
    )?;
    let current = Settings::load(conn).home_default_page;
    if current == id || !page_ids(conn)?.contains(&current) {
        let first = page_ids(conn)?.first().copied().unwrap_or(0);
        crate::storage::database::set_setting(
            conn,
            crate::storage::preferences::KEY_HOME_DEFAULT_PAGE,
            &first.to_string(),
        )?;
    }
    bootstrap_json(conn)
}

fn reorder_pages_inner(conn: &Connection, ids: &[i64]) -> Result<()> {
    let tx = conn.unchecked_transaction()?;
    for (i, id) in ids.iter().enumerate() {
        tx.execute(
            "UPDATE home_pages SET position = ?2 WHERE id = ?1",
            params![id, i as i64],
        )?;
    }
    tx.commit()?;
    Ok(())
}

pub fn reorder_pages(conn: &Connection, ids: &[i64]) -> Result<Value> {
    let existing = page_ids(conn)?;
    let mut ordered: Vec<i64> = ids
        .iter()
        .copied()
        .filter(|i| existing.contains(i))
        .collect();
    for id in &existing {
        if !ordered.contains(id) {
            ordered.push(*id);
        }
    }
    reorder_pages_inner(conn, &ordered)?;
    bootstrap_json(conn)
}

pub fn set_default_page(conn: &Connection, id: i64) -> Result<Value> {
    if page_ids(conn)?.contains(&id) {
        crate::storage::database::set_setting(
            conn,
            crate::storage::preferences::KEY_HOME_DEFAULT_PAGE,
            &id.to_string(),
        )?;
    }
    bootstrap_json(conn)
}

type Rect = (i64, i64, i64, i64);

fn overlaps(a: Rect, b: Rect) -> bool {
    a.0 < b.0 + b.2 && b.0 < a.0 + a.2 && a.1 < b.1 + b.3 && b.1 < a.1 + a.3
}

fn occupied(conn: &Connection, page_id: i64, exclude: Option<i64>) -> Result<Vec<(i64, Rect)>> {
    let mut stmt = conn.prepare(
        "SELECT id, cell_x, cell_y, span_x, span_y FROM home_items
          WHERE page_id = ?1 AND parent_id IS NULL AND (?2 IS NULL OR id <> ?2)",
    )?;
    let rows = stmt.query_map(params![page_id, exclude], |r| {
        Ok((
            r.get::<_, i64>(0)?,
            (
                r.get::<_, i64>(1)?,
                r.get::<_, i64>(2)?,
                r.get::<_, i64>(3)?,
                r.get::<_, i64>(4)?,
            ),
        ))
    })?;
    Ok(rows.collect::<Result<Vec<_>>>()?)
}

fn fits(occ: &[(i64, Rect)], x: i64, y: i64, sx: i64, sy: i64, cols: i64) -> bool {
    if x < 0 || y < 0 || x + sx > cols {
        return false;
    }
    let candidate = (x, y, sx, sy);
    !occ.iter().any(|(_, o)| overlaps(candidate, *o))
}

/// Find the closest free grid origin. Distance ties are resolved top-to-bottom,
/// then left-to-right, so repeated placements produce the same layout.
fn nearest_slot(
    occ: &[(i64, Rect)],
    cols: i64,
    sx: i64,
    sy: i64,
    desired: (i64, i64),
) -> Option<(i64, i64)> {
    let sx = sx.clamp(1, cols);
    let sy = sy.clamp(1, MAX_ROWS);
    (0..MAX_ROWS)
        .flat_map(|y| (0..=(cols - sx).max(0)).map(move |x| (x, y)))
        .filter(|&(x, y)| fits(occ, x, y, sx, sy, cols))
        .min_by_key(|&(x, y)| ((x - desired.0).abs() + (y - desired.1).abs(), y, x))
}

/// Atomically place an item and displace every item it intersects. Returns
/// false without changing data when the page cannot hold the resulting layout.
fn place_with_displacement(
    conn: &Connection,
    item_id: i64,
    page_id: i64,
    desired: (i64, i64),
    sx: i64,
    sy: i64,
    cols: i64,
) -> Result<bool> {
    if desired.0 < 0 || desired.0 + sx > cols || desired.1 < 0 || desired.1 + sy > MAX_ROWS {
        return Ok(false);
    }
    let all = occupied(conn, page_id, Some(item_id))?;
    let target = (desired.0, desired.1, sx, sy);
    let mut displaced: Vec<(i64, Rect)> = all
        .iter()
        .copied()
        .filter(|(_, rect)| overlaps(target, *rect))
        .collect();
    displaced.sort_by_key(|(id, rect)| (rect.1, rect.0, *id));
    let mut remaining: Vec<(i64, Rect)> = all
        .into_iter()
        .filter(|(_, rect)| !overlaps(target, *rect))
        .collect();
    // Reserve the dragged item's destination while finding every replacement.
    remaining.push((i64::MIN, target));
    let mut moves = Vec::with_capacity(displaced.len());
    for (id, rect) in displaced {
        let Some((x, y)) = nearest_slot(&remaining, cols, rect.2, rect.3, (rect.0, rect.1)) else {
            return Ok(false);
        };
        remaining.push((id, (x, y, rect.2, rect.3)));
        moves.push((id, x, y));
    }
    for (id, x, y) in moves {
        conn.execute(
            "UPDATE home_items SET cell_x = ?2, cell_y = ?3 WHERE id = ?1",
            params![id, x, y],
        )?;
    }
    conn.execute(
        "UPDATE home_items SET page_id = ?2, cell_x = ?3, cell_y = ?4, span_x = ?5, span_y = ?6 WHERE id = ?1",
        params![item_id, page_id, desired.0, desired.1, sx, sy],
    )?;
    // A moved folder drags its children along so their page stays consistent.
    conn.execute(
        "UPDATE home_items SET page_id = ?2 WHERE parent_id = ?1",
        params![item_id, page_id],
    )?;
    Ok(true)
}

fn add_item_at(
    conn: &Connection,
    page_id: i64,
    kind: &str,
    package: Option<&str>,
    widget: Option<&str>,
    desired: (i64, i64),
    sx: i64,
    sy: i64,
    cols: i64,
    now_ms: i64,
) -> Result<bool> {
    if desired.0 < 0 || desired.0 + sx > cols || desired.1 < 0 || desired.1 + sy > MAX_ROWS {
        return Ok(false);
    }
    let all = occupied(conn, page_id, None)?;
    let target = (desired.0, desired.1, sx, sy);
    let mut displaced: Vec<(i64, Rect)> = all
        .iter()
        .copied()
        .filter(|(_, rect)| overlaps(target, *rect))
        .collect();
    displaced.sort_by_key(|(id, rect)| (rect.1, rect.0, *id));
    let mut remaining: Vec<(i64, Rect)> = all
        .into_iter()
        .filter(|(_, rect)| !overlaps(target, *rect))
        .collect();
    // The new item owns these cells before displaced items are searched.
    remaining.push((i64::MIN, target));
    let mut moves = Vec::with_capacity(displaced.len());
    for (id, rect) in displaced {
        let Some((x, y)) = nearest_slot(&remaining, cols, rect.2, rect.3, (rect.0, rect.1)) else {
            return Ok(false);
        };
        remaining.push((id, (x, y, rect.2, rect.3)));
        moves.push((id, x, y));
    }
    for (id, x, y) in moves {
        conn.execute(
            "UPDATE home_items SET cell_x = ?2, cell_y = ?3 WHERE id = ?1",
            params![id, x, y],
        )?;
    }
    conn.execute(
        "INSERT INTO home_items(page_id, kind, package, widget, cell_x, cell_y, span_x, span_y, created_at)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
        params![page_id, kind, package, widget, desired.0, desired.1, sx, sy, now_ms],
    )?;
    Ok(true)
}

fn default_span(widget: &str, cols: i64) -> (i64, i64) {
    match widget {
        "clock" => (cols, 2),
        value if value.starts_with("android:") => (cols.min(3), 4),
        _ => (cols, 4),
    }
}

fn insert_item(
    conn: &Connection,
    page_id: i64,
    kind: &str,
    package: Option<&str>,
    widget: Option<&str>,
    cell_x: i64,
    cell_y: i64,
    span_x: i64,
    span_y: i64,
    now_ms: i64,
) -> Result<()> {
    conn.execute(
        "INSERT INTO home_items(page_id, kind, package, widget, cell_x, cell_y, span_x, span_y, created_at)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
        params![page_id, kind, package, widget, cell_x, cell_y, span_x, span_y, now_ms],
    )?;
    Ok(())
}

pub fn add_item(conn: &Connection, payload: &Value, now_ms: i64) -> Result<Value> {
    let kind = get_str(payload, "kind").unwrap_or("shortcut").to_string();
    let cols = Settings::load(conn).workspace_columns.max(3);
    let mut page_id = match get_i64(payload, "page_id") {
        Some(id) if page_ids(conn)?.contains(&id) => id,
        _ => default_page(conn)?,
    };
    let package = get_str(payload, "package").map(|s| s.to_string());
    let widget = get_str(payload, "widget").map(|s| s.to_string());

    let (span_x, span_y) = if kind == "widget" {
        let w = widget.clone().unwrap_or_else(|| "clock".to_string());
        if !WIDGETS.contains(&w.as_str()) {
            return bootstrap_json(conn);
        }
        let (dx, dy) = default_span(&w, cols);
        (
            get_i64(payload, "span_x").unwrap_or(dx).clamp(1, cols),
            get_i64(payload, "span_y").unwrap_or(dy).clamp(1, 40),
        )
    } else {
        (1, 1)
    };

    let desired = match (get_i64(payload, "cell_x"), get_i64(payload, "cell_y")) {
        (Some(x), Some(y)) => Some((x, y)),
        _ => None,
    };
    let mut pos =
        desired.filter(|(x, y)| fits(&[], *x, *y, span_x, span_y, cols) && *y + span_y <= MAX_ROWS);
    if pos.is_none() {
        let occupied_now = occupied(conn, page_id, None)?;
        pos = nearest_slot(
            &occupied_now,
            cols,
            span_x,
            span_y,
            desired.unwrap_or((0, 0)),
        );
    }
    let tx = conn.unchecked_transaction()?;
    // Keep at most one shortcut per application before inserting the new one.
    if kind != "widget" {
        if let Some(pkg) = package.as_deref() {
            dedupe_package(&tx, pkg, None)?;
        }
    }
    let placed = if let Some((x, y)) = pos {
        add_item_at(
            &tx,
            page_id,
            &kind,
            package.as_deref(),
            widget.as_deref(),
            (x, y),
            span_x,
            span_y,
            cols,
            now_ms,
        )?
    } else {
        false
    };
    if !placed {
        page_id = create_page(&tx, now_ms)?;
        if !add_item_at(
            &tx,
            page_id,
            &kind,
            package.as_deref(),
            widget.as_deref(),
            (0, 0),
            span_x,
            span_y,
            cols,
            now_ms,
        )? {
            drop(tx);
            return bootstrap_json(conn);
        }
    }
    tx.commit()?;
    bootstrap_json(conn)
}

pub fn move_item(conn: &Connection, payload: &Value) -> Result<Value> {
    let Some(id) = get_i64(payload, "id") else {
        return bootstrap_json(conn);
    };
    let row: Option<(i64, String, i64, i64)> = conn
        .query_row(
            "SELECT page_id, kind, span_x, span_y FROM home_items WHERE id = ?1",
            params![id],
            |r| {
                Ok((
                    r.get::<_, i64>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, i64>(2)?,
                    r.get::<_, i64>(3)?,
                ))
            },
        )
        .optional()?;
    let Some((current_page, kind, span_x, span_y)) = row else {
        return bootstrap_json(conn);
    };
    let cols = Settings::load(conn).workspace_columns.max(3);
    let page_id = match get_i64(payload, "page_id") {
        Some(p) if page_ids(conn)?.contains(&p) => p,
        _ => current_page,
    };
    let sx = span_x.clamp(1, cols);
    let sy = if kind == "widget" {
        span_y.clamp(1, 40)
    } else {
        1
    };

    let desired = match (get_i64(payload, "cell_x"), get_i64(payload, "cell_y")) {
        (Some(x), Some(y)) => (x, y),
        _ => (0, 0),
    };
    let tx = conn.unchecked_transaction()?;
    if !place_with_displacement(&tx, id, page_id, desired, sx, sy, cols)? {
        // The destination cannot hold the layout; keep the previous one.
        drop(tx);
        return bootstrap_json(conn);
    }
    tx.commit()?;
    bootstrap_json(conn)
}

pub fn resize_item(conn: &Connection, payload: &Value) -> Result<Value> {
    let Some(id) = get_i64(payload, "id") else {
        return bootstrap_json(conn);
    };
    let cols = Settings::load(conn).workspace_columns.max(3);
    let row: Option<(i64, i64, i64)> = conn
        .query_row(
            "SELECT page_id, span_x, span_y FROM home_items WHERE id = ?1",
            params![id],
            |r| {
                Ok((
                    r.get::<_, i64>(0)?,
                    r.get::<_, i64>(1)?,
                    r.get::<_, i64>(2)?,
                ))
            },
        )
        .optional()?;
    let Some((page_id, cur_x, cur_y)) = row else {
        return bootstrap_json(conn);
    };
    let sx = get_i64(payload, "span_x").unwrap_or(cur_x).clamp(1, cols);
    let sy = get_i64(payload, "span_y").unwrap_or(cur_y).clamp(1, 40);
    let desired = match (get_i64(payload, "cell_x"), get_i64(payload, "cell_y")) {
        (Some(x), Some(y)) => Some((x, y)),
        _ => None,
    };
    let old: (i64, i64) = conn.query_row(
        "SELECT cell_x, cell_y FROM home_items WHERE id = ?1",
        params![id],
        |r| Ok((r.get(0)?, r.get(1)?)),
    )?;
    let desired = desired.unwrap_or(old);
    let tx = conn.unchecked_transaction()?;
    if !place_with_displacement(&tx, id, page_id, desired, sx, sy, cols)? {
        // Resizing would not fit; keep the previous layout instead of a partial one.
        drop(tx);
        return bootstrap_json(conn);
    }
    tx.commit()?;
    bootstrap_json(conn)
}

pub fn remove_item(conn: &Connection, id: i64) -> Result<Value> {
    let tx = conn.unchecked_transaction()?;
    // Removing a folder removes the shortcuts it contained.
    tx.execute("DELETE FROM home_items WHERE parent_id = ?1", params![id])?;
    tx.execute("DELETE FROM home_items WHERE id = ?1", params![id])?;
    tx.commit()?;
    bootstrap_json(conn)
}

// ---------------------------------------------------------------------------
// Folders and drag-and-drop
// ---------------------------------------------------------------------------

/// The workspace never shows the same application twice. Every other shortcut
/// carrying `package` (top-level or inside another folder) is removed, keeping
/// at most the row named by `keep`.
fn dedupe_package(conn: &Connection, package: &str, keep: Option<i64>) -> Result<()> {
    conn.execute(
        "DELETE FROM home_items
          WHERE kind = 'shortcut' AND package = ?1 AND (?2 IS NULL OR id <> ?2)",
        params![package, keep],
    )?;
    Ok(())
}

/// Deletes folders that no longer contain any shortcut.
fn cleanup_empty_folders(conn: &Connection) -> Result<()> {
    conn.execute(
        "DELETE FROM home_items
          WHERE kind = 'folder'
            AND NOT EXISTS (SELECT 1 FROM home_items c WHERE c.parent_id = home_items.id)",
        [],
    )?;
    Ok(())
}

fn insert_shortcut_child(
    conn: &Connection,
    folder_id: i64,
    page_id: i64,
    package: &str,
    now_ms: i64,
) -> Result<i64> {
    conn.execute(
        "INSERT INTO home_items(page_id, kind, package, cell_x, cell_y, span_x, span_y, parent_id, created_at)
         VALUES(?1, 'shortcut', ?2, 0, 0, 1, 1, ?3, ?4)",
        params![page_id, package, folder_id, now_ms],
    )?;
    Ok(conn.last_insert_rowid())
}

fn create_folder(conn: &Connection, page_id: i64, x: i64, y: i64, now_ms: i64) -> Result<i64> {
    conn.execute(
        "INSERT INTO home_items(page_id, kind, cell_x, cell_y, span_x, span_y, created_at)
         VALUES(?1, 'folder', ?2, ?3, 1, 1, ?4)",
        params![page_id, x, y, now_ms],
    )?;
    Ok(conn.last_insert_rowid())
}

/// Removes the dragged shortcut from its origin so a move never duplicates it.
fn remove_source(
    conn: &Connection,
    source: &str,
    source_item_id: Option<i64>,
    source_folder_id: Option<i64>,
    package: &str,
) -> Result<()> {
    match source {
        "workspace" => {
            if let Some(id) = source_item_id {
                conn.execute("DELETE FROM home_items WHERE parent_id = ?1", params![id])?;
                conn.execute("DELETE FROM home_items WHERE id = ?1", params![id])?;
            }
        }
        "folder" => {
            if let Some(folder) = source_folder_id {
                conn.execute(
                    "DELETE FROM home_items WHERE parent_id = ?1 AND package = ?2",
                    params![folder, package],
                )?;
            }
        }
        "dock" => {
            conn.execute("DELETE FROM dock_items WHERE package = ?1", params![package])?;
        }
        _ => {}
    }
    Ok(())
}

/// The single transactional entry point for every drag-and-drop move. It
/// resolves the destination, removes the shortcut from its origin, inserts it
/// into the destination, collapses empty folders and commits exactly once.
pub fn drop_item(conn: &Connection, payload: &Value, now_ms: i64) -> Result<Value> {
    let package = match get_str(payload, "package") {
        Some(p) if !p.trim().is_empty() => p.trim().to_string(),
        _ => return bootstrap_json(conn),
    };
    let source = get_str(payload, "source").unwrap_or("drawer").to_string();
    let source_item_id = get_i64(payload, "source_item_id");
    let source_folder_id = get_i64(payload, "source_folder_id");
    let target = get_str(payload, "target").unwrap_or("cell").to_string();
    let target_item_id = get_i64(payload, "target_item_id");
    let dock_index = get_i64(payload, "dock_index");
    let cols = Settings::load(conn).workspace_columns.max(3);

    let tx = conn.unchecked_transaction()?;

    // A widget is repositioned through `home.move_item`; it is never folded and
    // never turned into a shortcut. If one reaches this op anyway, leave the
    // workspace untouched rather than corrupting it.
    if source == "workspace" {
        if let Some(id) = source_item_id {
            let kind: Option<String> = tx
                .query_row(
                    "SELECT kind FROM home_items WHERE id = ?1",
                    params![id],
                    |r| r.get(0),
                )
                .optional()?;
            if kind.as_deref() == Some("widget") {
                drop(tx);
                return bootstrap_json(conn);
            }
        }
    }

    // --- dock destination ---------------------------------------------
    if target == "dock" || target == "dock_slot" {
        remove_source(&tx, &source, source_item_id, source_folder_id, &package)?;
        // A package may sit in the dock only once, whichever surface it came from.
        tx.execute("DELETE FROM dock_items WHERE package = ?1", params![package])?;
        let count: i64 = tx
            .query_row("SELECT COUNT(1) FROM dock_items", [], |r| r.get(0))
            .unwrap_or(0);
        let position = match dock_index {
            Some(i) => {
                let at = i.clamp(0, count);
                tx.execute(
                    "UPDATE dock_items SET position = position + 1 WHERE position >= ?1",
                    params![at],
                )?;
                at
            }
            None => tx
                .query_row(
                    "SELECT COALESCE(MAX(position), -1) + 1 FROM dock_items",
                    [],
                    |r| r.get(0),
                )
                .unwrap_or(0),
        };
        tx.execute(
            "INSERT INTO dock_items(position, package, created_at) VALUES(?1, ?2, ?3)",
            params![position, package, now_ms],
        )?;
        tx.commit()?;
        return bootstrap_json(conn);
    }

    // --- folder destination -------------------------------------------
    if target == "folder" {
        let folder_id = match target_item_id.or(source_folder_id) {
            Some(id) => id,
            None => {
                drop(tx);
                return bootstrap_json(conn);
            }
        };
        // Validate that the destination really is a folder on the workspace.
        let folder_page: Option<i64> = tx
            .query_row(
                "SELECT page_id FROM home_items WHERE id = ?1 AND kind = 'folder'",
                params![folder_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(folder_page) = folder_page else {
            drop(tx);
            return bootstrap_json(conn);
        };
        // Moving a child back into its own folder changes nothing.
        if source == "folder" && source_folder_id == Some(folder_id) {
            drop(tx);
            return bootstrap_json(conn);
        }
        remove_source(&tx, &source, source_item_id, source_folder_id, &package)?;
        // Never leave a second copy of the same application behind.
        dedupe_package(&tx, &package, None)?;
        tx.execute(
            "DELETE FROM home_items WHERE parent_id = ?1 AND package = ?2",
            params![folder_id, package],
        )?;
        insert_shortcut_child(&tx, folder_id, folder_page, &package, now_ms)?;
        cleanup_empty_folders(&tx)?;
        tx.commit()?;
        return bootstrap_json(conn);
    }

    // --- workspace destination ----------------------------------------
    let page_id = match get_i64(payload, "page_id") {
        Some(p) if page_ids(&tx)?.contains(&p) => p,
        _ => default_page(&tx)?,
    };
    let (cell_x, cell_y) = match (get_i64(payload, "cell_x"), get_i64(payload, "cell_y")) {
        (Some(x), Some(y)) => (x.max(0), y.max(0)),
        _ => (0, 0),
    };

    // Resolve the item already occupying the destination cell (if any).
    let mut occupant: Option<(i64, String, Option<String>, i64, i64, i64)> = None;
    if let Some(id) = target_item_id {
        occupant = tx
            .query_row(
                "SELECT id, kind, package, page_id, cell_x, cell_y FROM home_items
                  WHERE id = ?1 AND parent_id IS NULL",
                params![id],
                |r| {
                    Ok((
                        r.get::<_, i64>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, Option<String>>(2)?,
                        r.get::<_, i64>(3)?,
                        r.get::<_, i64>(4)?,
                        r.get::<_, i64>(5)?,
                    ))
                },
            )
            .optional()?;
    }
    if occupant.is_none() {
        let mut stmt = tx.prepare(
            "SELECT id, kind, package, page_id, cell_x, cell_y FROM home_items
              WHERE page_id = ?1 AND parent_id IS NULL
                AND cell_x <= ?2 AND cell_x + span_x > ?2
                AND cell_y <= ?3 AND cell_y + span_y > ?3
              ORDER BY span_x * span_y ASC, id ASC LIMIT 1",
        )?;
        let mut rows = stmt.query(params![page_id, cell_x, cell_y])?;
        if let Some(r) = rows.next()? {
            occupant = Some((
                r.get(0)?,
                r.get(1)?,
                r.get(2)?,
                r.get(3)?,
                r.get(4)?,
                r.get(5)?,
            ));
        }
    }
    // Dropping an item back onto itself changes nothing.
    if let Some((id, _, _, _, _, _)) = &occupant {
        if source == "workspace" && Some(*id) == source_item_id {
            drop(tx);
            return bootstrap_json(conn);
        }
    }

    // Take the shortcut out of its origin first.
    remove_source(&tx, &source, source_item_id, source_folder_id, &package)?;
    // Never leave a second copy of the same application behind.
    dedupe_package(&tx, &package, None)?;

    match occupant {
        Some((id, kind, _, opage, _, _)) if kind == "folder" => {
            tx.execute(
                "DELETE FROM home_items WHERE parent_id = ?1 AND package = ?2",
                params![id, package],
            )?;
            insert_shortcut_child(&tx, id, opage, &package, now_ms)?;
        }
        Some((id, kind, _, opage, ox, oy)) if kind == "shortcut" => {
            // Two apps on one cell become a folder holding both.
            let folder_id = create_folder(&tx, opage, ox, oy, now_ms)?;
            tx.execute(
                "UPDATE home_items SET parent_id = ?2, page_id = ?3, cell_x = 0, cell_y = 0 WHERE id = ?1",
                params![id, folder_id, opage],
            )?;
            insert_shortcut_child(&tx, folder_id, opage, &package, now_ms)?;
        }
        _ => {
            let occupied_now = occupied(&tx, page_id, None)?;
            let (x, y) = nearest_slot(&occupied_now, cols, 1, 1, (cell_x, cell_y))
                .unwrap_or((cell_x, cell_y));
            if !add_item_at(
                &tx,
                page_id,
                "shortcut",
                Some(&package),
                None,
                (x, y),
                1,
                1,
                cols,
                now_ms,
            )? {
                // No room left: roll back so the source item is not lost.
                drop(tx);
                return bootstrap_json(conn);
            }
        }
    }

    cleanup_empty_folders(&tx)?;
    tx.commit()?;
    bootstrap_json(conn)
}

pub fn dock_add(conn: &Connection, package: &str, now_ms: i64) -> Result<Value> {
    let trimmed = package.trim();
    if !trimmed.is_empty() {
        let exists: i64 = conn.query_row(
            "SELECT COUNT(1) FROM dock_items WHERE package = ?1",
            params![trimmed],
            |r| r.get(0),
        )?;
        if exists == 0 {
            let position: i64 = conn
                .query_row(
                    "SELECT COALESCE(MAX(position), -1) + 1 FROM dock_items",
                    [],
                    |r| r.get(0),
                )
                .unwrap_or(0);
            conn.execute(
                "INSERT INTO dock_items(position, package, created_at) VALUES(?1, ?2, ?3)",
                params![position, trimmed, now_ms],
            )?;
        }
    }
    bootstrap_json(conn)
}

pub fn dock_remove(conn: &Connection, package: &str) -> Result<Value> {
    conn.execute(
        "DELETE FROM dock_items WHERE package = ?1",
        params![package],
    )?;
    bootstrap_json(conn)
}

pub fn dock_reorder(conn: &Connection, packages: &[String]) -> Result<Value> {
    let tx = conn.unchecked_transaction()?;
    for (i, p) in packages.iter().enumerate() {
        tx.execute(
            "UPDATE dock_items SET position = ?2 WHERE package = ?1",
            params![p, i as i64],
        )?;
    }
    tx.commit()?;
    bootstrap_json(conn)
}

#[cfg(test)]
mod placement_tests {
    use super::*;
    use crate::storage::database::Db;

    fn assert_page_has_no_collisions(conn: &Connection, page: i64) {
        let entries = occupied(conn, page, None).unwrap();
        for i in 0..entries.len() {
            for j in (i + 1)..entries.len() {
                assert!(
                    !overlaps(entries[i].1, entries[j].1),
                    "items {} and {} overlap",
                    entries[i].0,
                    entries[j].0
                );
            }
        }
    }

    #[test]
    fn widget_add_and_move_rearrange_clock_and_preserve_every_item() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(
            &db.conn,
            &json!({"kind":"widget", "widget":"clock", "page_id":page, "cell_x":0, "cell_y":0}),
            2,
        )
        .unwrap();
        let clock_id: i64 = db
            .conn
            .query_row(
                "SELECT id FROM home_items WHERE widget = 'clock'",
                [],
                |r| r.get(0),
            )
            .unwrap();

        // Adding a smaller widget at the clock's cells must move the full-width clock.
        add_item(&db.conn, &json!({"kind":"widget", "widget":"checklist", "page_id":page, "cell_x":0, "cell_y":0, "span_x":2, "span_y":2}), 3).unwrap();
        assert_page_has_no_collisions(&db.conn, page);
        let clock_y: i64 = db
            .conn
            .query_row(
                "SELECT cell_y FROM home_items WHERE id = ?1",
                params![clock_id],
                |r| r.get(0),
            )
            .unwrap();
        assert!(clock_y > 0);

        // Reverse direction: moving the clock onto Checklist relocates Checklist.
        move_item(
            &db.conn,
            &json!({"id":clock_id, "page_id":page, "cell_x":0, "cell_y":0}),
        )
        .unwrap();
        assert_page_has_no_collisions(&db.conn, page);
        let checklist_y: i64 = db
            .conn
            .query_row(
                "SELECT cell_y FROM home_items WHERE widget = 'checklist'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert!(checklist_y > 0);
        assert_eq!(
            db.conn
                .query_row::<i64, _, _>("SELECT COUNT(*) FROM home_items", [], |r| r.get(0))
                .unwrap(),
            2
        );
    }

    #[test]
    fn resizing_reflows_intersected_items_or_keeps_previous_layout() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(&db.conn, &json!({"kind":"widget", "widget":"checklist", "page_id":page, "cell_x":0, "cell_y":0, "span_x":1, "span_y":1}), 2).unwrap();
        add_item(&db.conn, &json!({"kind":"widget", "widget":"habits", "page_id":page, "cell_x":1, "cell_y":0, "span_x":1, "span_y":1}), 3).unwrap();
        let id: i64 = db
            .conn
            .query_row(
                "SELECT id FROM home_items WHERE widget = 'checklist'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        resize_item(&db.conn, &json!({"id":id, "span_x":2, "span_y":1})).unwrap();
        assert_page_has_no_collisions(&db.conn, page);
        assert_eq!(
            db.conn
                .query_row::<i64, _, _>("SELECT COUNT(*) FROM home_items", [], |r| r.get(0))
                .unwrap(),
            2
        );
    }

    fn count(conn: &Connection, sql: &str) -> i64 {
        conn.query_row(sql, [], |r| r.get(0)).unwrap()
    }

    #[test]
    fn dropping_an_app_on_another_creates_a_folder_with_both_and_no_duplicates() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(
            &db.conn,
            &json!({"kind":"shortcut","package":"a","page_id":page,"cell_x":0,"cell_y":0}),
            2,
        )
        .unwrap();
        let target = count(&db.conn, "SELECT id FROM home_items WHERE package='a'");

        drop_item(
            &db.conn,
            &json!({
                "package":"b","source":"drawer","target":"cell",
                "page_id":page,"cell_x":0,"cell_y":0,"target_item_id":target
            }),
            3,
        )
        .unwrap();

        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='folder'"),
            1
        );
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE parent_id IS NOT NULL"),
            2
        );
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='shortcut' AND parent_id IS NULL"),
            0
        );
        // Each package appears exactly once.
        for pkg in ["a", "b"] {
            assert_eq!(
                count(
                    &db.conn,
                    &format!("SELECT COUNT(*) FROM home_items WHERE package='{pkg}'")
                ),
                1
            );
        }
    }

    #[test]
    fn dropping_an_app_onto_a_widget_places_a_shortcut_instead_of_a_folder() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(
            &db.conn,
            &json!({"kind":"widget","widget":"clock","page_id":page,"cell_x":0,"cell_y":0,"span_x":4,"span_y":2}),
            2,
        )
        .unwrap();

        drop_item(
            &db.conn,
            &json!({
                "package":"b","source":"drawer","target":"cell",
                "page_id":page,"cell_x":0,"cell_y":0
            }),
            3,
        )
        .unwrap();

        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='folder'"),
            0
        );
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='b' AND parent_id IS NULL"),
            1
        );
        assert_page_has_no_collisions(&db.conn, page);
    }

    #[test]
    fn moving_an_app_out_of_a_folder_never_duplicates_and_collapses_the_folder() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(
            &db.conn,
            &json!({"kind":"shortcut","package":"a","page_id":page,"cell_x":0,"cell_y":0}),
            2,
        )
        .unwrap();
        let target = count(&db.conn, "SELECT id FROM home_items WHERE package='a'");
        // a + b become a folder.
        drop_item(
            &db.conn,
            &json!({"package":"b","source":"drawer","target":"cell","page_id":page,"cell_x":0,"cell_y":0,"target_item_id":target}),
            3,
        )
        .unwrap();
        let folder = count(&db.conn, "SELECT id FROM home_items WHERE kind='folder'");

        // Move `b` out to an empty cell.
        drop_item(
            &db.conn,
            &json!({"package":"b","source":"folder","source_folder_id":folder,"target":"cell","page_id":page,"cell_x":2,"cell_y":0}),
            4,
        )
        .unwrap();
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='folder'"),
            1
        );
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='b' AND parent_id IS NULL"),
            1
        );
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='b'"),
            1
        );

        // Move the last child out: the empty folder disappears.
        drop_item(
            &db.conn,
            &json!({"package":"a","source":"folder","source_folder_id":folder,"target":"cell","page_id":page,"cell_x":3,"cell_y":0}),
            5,
        )
        .unwrap();
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='folder'"),
            0
        );
        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items"),
            2
        );
        assert_page_has_no_collisions(&db.conn, page);
    }

    #[test]
    fn dropping_a_workspace_shortcut_onto_another_moves_it_without_a_second_copy() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(&db.conn, &json!({"kind":"shortcut","package":"a","page_id":page,"cell_x":0,"cell_y":0}), 2).unwrap();
        add_item(&db.conn, &json!({"kind":"shortcut","package":"b","page_id":page,"cell_x":1,"cell_y":0}), 3).unwrap();
        let a = count(&db.conn, "SELECT id FROM home_items WHERE package='a'");
        let b = count(&db.conn, "SELECT id FROM home_items WHERE package='b'");

        drop_item(
            &db.conn,
            &json!({"package":"a","source":"workspace","source_item_id":a,"target":"cell","page_id":page,"cell_x":1,"cell_y":0,"target_item_id":b}),
            4,
        )
        .unwrap();

        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='a'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='b'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='folder'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='shortcut' AND parent_id IS NULL"), 0);
    }

    #[test]
    fn dropping_an_app_into_a_folder_adds_it_without_duplication() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(&db.conn, &json!({"kind":"shortcut","package":"a","page_id":page,"cell_x":0,"cell_y":0}), 2).unwrap();
        add_item(&db.conn, &json!({"kind":"shortcut","package":"b","page_id":page,"cell_x":1,"cell_y":0}), 3).unwrap();
        let a = count(&db.conn, "SELECT id FROM home_items WHERE package='a'");
        let b = count(&db.conn, "SELECT id FROM home_items WHERE package='b'");
        // a + b become a folder.
        drop_item(
            &db.conn,
            &json!({"package":"a","source":"workspace","source_item_id":a,"target":"cell","page_id":page,"cell_x":1,"cell_y":0,"target_item_id":b}),
            4,
        )
        .unwrap();
        let folder = count(&db.conn, "SELECT id FROM home_items WHERE kind='folder'");

        // Dropping a child back onto its own folder is a no-op.
        drop_item(
            &db.conn,
            &json!({"package":"b","source":"folder","source_folder_id":folder,"target":"folder","target_item_id":folder}),
            5,
        )
        .unwrap();
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='b'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE parent_id IS NOT NULL"), 2);

        // A drawer app dropped onto the open folder joins it, exactly once.
        drop_item(
            &db.conn,
            &json!({"package":"c","source":"drawer","target":"folder","target_item_id":folder}),
            6,
        )
        .unwrap();
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='c'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='c' AND parent_id IS NOT NULL"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='folder'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE parent_id IS NOT NULL"), 3);
    }

    #[test]
    fn a_widget_drop_never_corrupts_the_workspace() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(&db.conn, &json!({"kind":"widget","widget":"clock","page_id":page,"cell_x":0,"cell_y":0,"span_x":4,"span_y":2}), 2).unwrap();
        let widget = count(&db.conn, "SELECT id FROM home_items WHERE widget='clock'");
        drop_item(
            &db.conn,
            &json!({"package":"appwidget:7","source":"workspace","source_item_id":widget,"target":"cell","page_id":page,"cell_x":1,"cell_y":0}),
            3,
        )
        .unwrap();
        // The widget is untouched and no shortcut was invented from it.
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='widget'"), 1);
        assert_eq!(count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE kind='shortcut'"), 0);
    }

    #[test]
    fn dropping_a_package_into_the_dock_twice_keeps_a_single_entry() {
        let db = Db::open(":memory:").unwrap();
        drop_item(
            &db.conn,
            &json!({"package":"a","source":"drawer","target":"dock"}),
            2,
        )
        .unwrap();
        drop_item(
            &db.conn,
            &json!({"package":"a","source":"drawer","target":"dock"}),
            3,
        )
        .unwrap();

        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM dock_items WHERE package='a'"),
            1
        );
        // Positions stay contiguous after the duplicate is collapsed.
        let positions: Vec<i64> = {
            let mut stmt = db
                .conn
                .prepare("SELECT position FROM dock_items ORDER BY position ASC")
                .unwrap();
            let rows = stmt
                .query_map([], |r| r.get(0))
                .unwrap()
                .collect::<Result<Vec<_>, _>>()
                .unwrap();
            rows
        };
        assert_eq!(positions, vec![0]);
    }

    #[test]
    fn dropping_a_workspace_shortcut_onto_itself_is_a_no_op() {
        let db = Db::open(":memory:").unwrap();
        let page = create_page(&db.conn, 1).unwrap();
        add_item(
            &db.conn,
            &json!({"kind":"shortcut","package":"a","page_id":page,"cell_x":2,"cell_y":1}),
            2,
        )
        .unwrap();
        let a = count(&db.conn, "SELECT id FROM home_items WHERE package='a'");

        drop_item(
            &db.conn,
            &json!({
                "package":"a","source":"workspace","source_item_id":a,
                "target":"cell","page_id":page,"cell_x":2,"cell_y":1,"target_item_id":a
            }),
            3,
        )
        .unwrap();

        assert_eq!(
            count(&db.conn, "SELECT COUNT(*) FROM home_items WHERE package='a'"),
            1
        );
        assert_eq!(
            db.conn
                .query_row::<(i64, i64), _, _>(
                    "SELECT cell_x, cell_y FROM home_items WHERE id = ?1",
                    params![a],
                    |r| Ok((r.get(0)?, r.get(1)?)),
                )
                .unwrap(),
            (2, 1)
        );
    }
}
