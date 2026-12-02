//! Daily habits with consecutive-day streaks.

use rusqlite::{params, Connection, Result};
use serde_json::{json, Value};

use super::streaks;

pub fn list(conn: &Connection, today: &str) -> Result<Value> {
    let mut stmt = conn.prepare(
        "SELECT h.id, h.name, h.hidden, h.position,
                (SELECT COUNT(1) FROM habit_completions c
                  WHERE c.habit_id = h.id AND c.date = ?1) AS done
           FROM habits h
          ORDER BY h.position ASC, h.id ASC",
    )?;
    let base: Vec<(i64, String, bool, i64, bool)> = stmt
        .query_map(params![today], |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i64>(2)? > 0,
                r.get::<_, i64>(3)?,
                r.get::<_, i64>(4)? > 0,
            ))
        })?
        .collect::<Result<Vec<_>>>()?;

    let mut out = Vec::with_capacity(base.len());
    for (id, name, hidden, position, done) in base {
        out.push(json!({
            "id": id,
            "name": name,
            "hidden": hidden,
            "position": position,
            "done": done,
            "streak": streaks::current_streak(conn, id, today)?,
            "best": streaks::best_streak(conn, id)?,
            "total": streaks::total_completions(conn, id)?,
        }));
    }
    Ok(json!(out))
}

pub fn add(conn: &Connection, name: &str, now_ms: i64) -> Result<i64> {
    let next: i64 = conn
        .query_row("SELECT COALESCE(MAX(position), -1) + 1 FROM habits", [], |r| {
            r.get(0)
        })
        .unwrap_or(0);
    conn.execute(
        "INSERT INTO habits(name, hidden, position, created_at) VALUES(?1, 0, ?2, ?3)",
        params![name.trim(), next, now_ms],
    )?;
    Ok(conn.last_insert_rowid())
}

pub fn rename(conn: &Connection, id: i64, name: &str) -> Result<()> {
    conn.execute(
        "UPDATE habits SET name = ?2 WHERE id = ?1",
        params![id, name.trim()],
    )?;
    Ok(())
}

pub fn set_hidden(conn: &Connection, id: i64, hidden: bool) -> Result<()> {
    conn.execute(
        "UPDATE habits SET hidden = ?2 WHERE id = ?1",
        params![id, if hidden { 1 } else { 0 }],
    )?;
    Ok(())
}

pub fn remove(conn: &Connection, id: i64) -> Result<()> {
    let tx = conn.unchecked_transaction()?;
    tx.execute("DELETE FROM habit_completions WHERE habit_id = ?1", params![id])?;
    tx.execute("DELETE FROM habits WHERE id = ?1", params![id])?;
    tx.commit()?;
    Ok(())
}

pub fn toggle(conn: &Connection, id: i64, today: &str, now_ms: i64) -> Result<bool> {
    let done: i64 = conn.query_row(
        "SELECT COUNT(1) FROM habit_completions WHERE habit_id = ?1 AND date = ?2",
        params![id, today],
        |r| r.get(0),
    )?;
    if done > 0 {
        conn.execute(
            "DELETE FROM habit_completions WHERE habit_id = ?1 AND date = ?2",
            params![id, today],
        )?;
        Ok(false)
    } else {
        conn.execute(
            "INSERT INTO habit_completions(habit_id, date, completed_at) VALUES(?1, ?2, ?3)",
            params![id, today, now_ms],
        )?;
        Ok(true)
    }
}

pub fn reorder(conn: &Connection, ids: &[i64]) -> Result<()> {
    let tx = conn.unchecked_transaction()?;
    for (i, id) in ids.iter().enumerate() {
        tx.execute(
            "UPDATE habits SET position = ?2 WHERE id = ?1",
            params![id, i as i64],
        )?;
    }
    tx.commit()?;
    Ok(())
}

pub fn move_by(conn: &Connection, id: i64, delta: i64) -> Result<()> {
    let ids: Vec<i64> = {
        let mut stmt =
            conn.prepare("SELECT id FROM habits ORDER BY position ASC, id ASC")?;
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::database::Db;

    #[test]
    fn habit_lifecycle() {
        let db = Db::open(":memory:").unwrap();
        let id = add(&db.conn, "Exercise", 1).unwrap();
        assert!(toggle(&db.conn, id, "2026-11-13", 2).unwrap());

        let items = list(&db.conn, "2026-11-13").unwrap();
        assert_eq!(items[0]["done"], true);
        assert_eq!(items[0]["streak"], 1);

        rename(&db.conn, id, "Morning run").unwrap();
        set_hidden(&db.conn, id, true).unwrap();
        let items = list(&db.conn, "2026-11-13").unwrap();
        assert_eq!(items[0]["name"], "Morning run");
        assert_eq!(items[0]["hidden"], true);

        remove(&db.conn, id).unwrap();
        assert_eq!(list(&db.conn, "2026-11-13").unwrap().as_array().unwrap().len(), 0);
    }

    #[test]
    fn move_reorders() {
        let db = Db::open(":memory:").unwrap();
        let a = add(&db.conn, "A", 1).unwrap();
        let b = add(&db.conn, "B", 2).unwrap();
        move_by(&db.conn, b, -1).unwrap();
        let items = list(&db.conn, "2026-11-13").unwrap();
        assert_eq!(items[0]["id"], b);
        assert_eq!(items[1]["id"], a);
    }
}
