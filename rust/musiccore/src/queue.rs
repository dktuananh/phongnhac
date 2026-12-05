//! Lưu & khôi phục hàng đợi phát (danh sách id bài, vị trí đang phát, xáo trộn/lặp).

use rusqlite::{params, OptionalExtension};

use crate::db::{MusicLibrary, Track, TRACK_COLUMNS};
use crate::error::CoreError;

pub(crate) const SCHEMA_V4: &str = r#"
CREATE TABLE IF NOT EXISTS queue_state (
    id            INTEGER PRIMARY KEY CHECK (id = 1),
    current_index INTEGER NOT NULL,
    position_ms   INTEGER NOT NULL,
    shuffle       INTEGER NOT NULL,
    repeat_mode   INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS queue_items (
    position INTEGER PRIMARY KEY,
    track_id INTEGER NOT NULL
);
"#;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct QueueState {
    pub track_ids: Vec<i64>,
    pub index: u32,
    pub position_ms: u64,
    pub shuffle: bool,
    /// Giá trị `Player.REPEAT_MODE_*` của Media3 (0 tắt, 1 một bài, 2 tất cả).
    pub repeat_mode: u8,
}

#[uniffi::export]
impl MusicLibrary {
    /// Ghi đè toàn bộ hàng đợi.
    pub fn save_queue(&self, state: QueueState) -> Result<(), CoreError> {
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM queue_items", [])?;
        {
            let mut insert = tx.prepare_cached("INSERT INTO queue_items (position, track_id) VALUES (?1, ?2)")?;
            for (i, id) in state.track_ids.iter().enumerate() {
                insert.execute(params![i as i64, id])?;
            }
        }
        tx.execute(
            "INSERT INTO queue_state (id, current_index, position_ms, shuffle, repeat_mode)
             VALUES (1, ?1, ?2, ?3, ?4)
             ON CONFLICT(id) DO UPDATE SET current_index = excluded.current_index,
                 position_ms = excluded.position_ms, shuffle = excluded.shuffle,
                 repeat_mode = excluded.repeat_mode",
            params![state.index, state.position_ms as i64, state.shuffle, state.repeat_mode],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// Chỉ cập nhật bài đang phát + vị trí (gọi thường xuyên, rất nhẹ).
    pub fn save_queue_position(&self, index: u32, position_ms: u64) -> Result<(), CoreError> {
        self.conn().execute(
            "UPDATE queue_state SET current_index = ?1, position_ms = ?2 WHERE id = 1",
            params![index, position_ms as i64],
        )?;
        Ok(())
    }

    /// Hàng đợi đã lưu, bỏ các bài không còn trong thư viện (index được chỉnh lại theo).
    /// Nếu chính bài đang phát đã mất thì chuyển sang bài kế tiếp còn lại, vị trí về 0.
    pub fn load_queue(&self) -> Result<Option<QueueState>, CoreError> {
        let conn = self.conn();
        let state = conn
            .query_row(
                "SELECT current_index, position_ms, shuffle, repeat_mode FROM queue_state WHERE id = 1",
                [],
                |r| Ok((r.get::<_, u32>(0)?, r.get::<_, i64>(1)? as u64, r.get::<_, bool>(2)?, r.get::<_, u8>(3)?)),
            )
            .optional()?;
        let Some((index, position_ms, shuffle, repeat_mode)) = state else {
            return Ok(None);
        };

        let mut stmt = conn.prepare(
            "SELECT q.position, q.track_id FROM queue_items q
             JOIN tracks t ON t.id = q.track_id ORDER BY q.position",
        )?;
        let rows: Vec<(u32, i64)> = stmt
            .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?
            .collect::<Result<_, _>>()?;
        if rows.is_empty() {
            return Ok(None);
        }

        let new_index = rows.iter().position(|(pos, _)| *pos >= index).unwrap_or(rows.len() - 1);
        let current_kept = rows[new_index].0 == index;
        Ok(Some(QueueState {
            track_ids: rows.into_iter().map(|(_, id)| id).collect(),
            index: new_index as u32,
            position_ms: if current_kept { position_ms } else { 0 },
            shuffle,
            repeat_mode,
        }))
    }

    /// Lấy bài theo danh sách id, GIỮ thứ tự, bỏ id không tồn tại.
    pub fn tracks_by_ids(&self, ids: Vec<i64>) -> Result<Vec<Track>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&format!("SELECT {TRACK_COLUMNS} FROM tracks WHERE id = ?1"))?;
        let mut out = Vec::with_capacity(ids.len());
        for id in ids {
            if let Some(t) = stmt.query_row([id], MusicLibrary::row_to_track).optional()? {
                out.push(t);
            }
        }
        Ok(out)
    }
}
