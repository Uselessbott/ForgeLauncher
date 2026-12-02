//! Daily checklist.
//!
//! Tasks are persistent; completion is tracked per local date. That keeps the
//! widget naturally "today's tasks", resets every midnight without a service
//! and preserves a full completion history for free.

use rusqlite::{params, Connection, OptionalExtension, Result};
use serde_json::{json, Value};

pub fn list(conn: &Connection, today: &str) -> Result<Value> {
    let mut stmt = conn.prepare(
        "SELECT i.id, i.title, i.position,
                (SELECT COUNT(1) FROM checklist_completions c
                  WHERE c.item_id = i.id AND c.date = ?1) AS done
           FROM checklist_items i
          WHERE i.archived = 0
          ORDER BY i.position ASC, i.id ASC",
    )?;
    let rows = stmt.query_map(params![today], |r| {
        Ok(json!({
            "id": r.get::<_, i64>(0)?,
            "title": r.get::<_, String>(1)?,
            "position": r.get::<_, i64>(2)?,
            "completed": r.get::<_, i64>(3)? > 0,
        }))
    })?;
    let items: Vec<Value> = rows.collect::<Result<Vec<_>>>()?;
    let total = items.len() as i64;
    let done = items
        .iter()
        .filter(|i| i.get("completed").and_then(|v| v.as_bool()).unwrap_or(false))
        .count() as i64;
    Ok(json!({ "items": items, "done": done, "total": total }))
}

pub fn add(conn: &Connection, title: &str, now_ms: i64) -> Result<i64> {
    let title = title.trim();
    let next: i64 = conn
        .query_row(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM checklist_items",
            [],
            |r| r.get(0),
        )
        .unwrap_or(0);
    conn.execute(
        "INSERT INTO checklist_items(title, position, archived, created_at, updated_at)
         VALUES(?1, ?2, 0, ?3, ?3)",
        params![title, next, now_ms],
    )?;
    Ok(conn.last_insert_rowid())
}

/// Toggles completion for `today`. Returns the new state.
pub fn toggle(conn: &Connection, id: i64, today: &str, now_ms: i64) -> Result<bool> {
    let existing: Option<i64> = conn
        .query_row(
            "SELECT 1 FROM checklist_completions WHERE item_id = ?1 AND date = ?2",
            params![id, today],
            |r| r.get(0),
        )
        .optional()?;
    if existing.is_some() {
        conn.execute(
            "DELETE FROM checklist_completions WHERE item_id = ?1 AND date = ?2",
            params![id, today],
        )?;
        Ok(false)
    } else {
        conn.execute(
            "INSERT INTO checklist_completions(item_id, date, completed_at) VALUES(?1, ?2, ?3)",
            params![id, today, now_ms],
        )?;
        Ok(true)
    }
}

pub fn rename(conn: &Connection, id: i64, title: &str, now_ms: i64) -> Result<()> {
    conn.execute(
        "UPDATE checklist_items SET title = ?2, updated_at = ?3 WHERE id = ?1",
        params![id, title.trim(), now_ms],
    )?;
    Ok(())
}

/// Archives a task (history is kept so streaks/records survive).
pub fn remove(conn: &Connection, id: i64, now_ms: i64) -> Result<()> {
    conn.execute(
        "UPDATE checklist_items SET archived = 1, updated_at = ?2 WHERE id = ?1",
        params![id, now_ms],
    )?;
    Ok(())
}

pub fn restore(conn: &Connection, id: i64) -> Result<()> {
    conn.execute(
        "UPDATE checklist_items SET archived = 0 WHERE id = ?1",
        params![id],
    )?;
    Ok(())
}

/// Applies an explicit order (list of item ids, front to back).
pub fn reorder(conn: &Connection, ids: &[i64]) -> Result<()> {
    let tx = conn.unchecked_transaction()?;
    for (i, id) in ids.iter().enumerate() {
        tx.execute(
            "UPDATE checklist_items SET position = ?2 WHERE id = ?1",
            params![id, i as i64],
        )?;
    }
    tx.commit()?;
    Ok(())
}

/// Moves one task up or down by one slot.
pub fn move_by(conn: &Connection, id: i64, delta: i64) -> Result<()> {
    let ids: Vec<i64> = {
        let mut stmt = conn.prepare(
            "SELECT id FROM checklist_items WHERE archived = 0 ORDER BY position ASC, id ASC",
        )?;
        let rows = stmt.query_map([], |r| r.get::<_, i64>(0))?;
        rows.collect::<Result<Vec<_>>>()?
    };
    let Some(index) = ids.iter().position(|x| *x == id) else {
        return Ok(());
    };
    let target = (index as i64 + delta).clamp(0, ids.len() as i64 - 1) as usize;
    if target == index {
        return Ok(());
    }
    let mut reordered = ids.clone();
    let item = reordered.remove(index);
    reordered.insert(target, item);
    reorder(conn, &reordered)
}

/// Removes today's completed tasks from the active list (archives them).
pub fn clear_completed(conn: &Connection, today: &str, now_ms: i64) -> Result<()> {
    conn.execute(
        "UPDATE checklist_items SET archived = 1, updated_at = ?2
          WHERE archived = 0 AND id IN (
              SELECT item_id FROM checklist_completions WHERE date = ?1)",
        params![today, now_ms],
    )?;
    Ok(())
}

/// Number of consecutive days (ending today or yesterday) with at least one
/// completed task — used for the small summary line in the widget.
pub fn completion_dates(conn: &Connection, limit: i64) -> Result<Vec<String>> {
    let mut stmt = conn.prepare(
        "SELECT DISTINCT date FROM checklist_completions ORDER BY date DESC LIMIT ?1",
    )?;
    let rows = stmt.query_map(params![limit], |r| r.get::<_, String>(0))?;
    rows.collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    #[test]
    fn add_toggle_and_count() {
        let db = Db::open(":memory:").unwrap();
        let a = add(&db.conn, "Study mathematics", 1).unwrap();
        add(&db.conn, "Exercise", 2).unwrap();
        assert!(toggle(&db.conn, a, "2026-11-13", 3).unwrap());

        let v = list(&db.conn, "2026-11-13").unwrap();
        assert_eq!(v["total"], 2);
        assert_eq!(v["done"], 1);

        // A new day starts fresh but the history remains.
        let v2 = list(&db.conn, "2026-11-14").unwrap();
        assert_eq!(v2["done"], 0);
        assert_eq!(completion_dates(&db.conn, 10).unwrap().len(), 1);
    }

    #[test]
    fn reorder_and_move() {
        let db = Db::open(":memory:").unwrap();
        let a = add(&db.conn, "A", 1).unwrap();
        let b = add(&db.conn, "B", 2).unwrap();
        let c = add(&db.conn, "C", 3).unwrap();
        move_by(&db.conn, c, -1).unwrap();
        let ids: Vec<i64> = list(&db.conn, "2026-11-13").unwrap()["items"]
            .as_array()
            .unwrap()
            .iter()
            .map(|i| i["id"].as_i64().unwrap())
            .collect();
        assert_eq!(ids, vec![a, c, b]);
    }

    #[test]
    fn archived_tasks_disappear_but_keep_history() {
        let db = Db::open(":memory:").unwrap();
        let a = add(&db.conn, "A", 1).unwrap();
        toggle(&db.conn, a, "2026-11-13", 2).unwrap();
        remove(&db.conn, a, 3).unwrap();
        assert_eq!(list(&db.conn, "2026-11-13").unwrap()["total"], 0);
        assert_eq!(completion_dates(&db.conn, 10).unwrap().len(), 1);
    }
}
