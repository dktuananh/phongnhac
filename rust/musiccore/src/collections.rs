//! Playlist, bài yêu thích, lịch sử nghe, nhập/xuất `.m3u`.
//!
//! Tất cả tham chiếu bài theo **đường dẫn file** (không theo id): khi thẻ nhớ tạm rút ra
//! hoặc thư viện bị quét lại từ đầu, bài quay lại thì playlist/yêu thích vẫn còn nguyên.
//! Bài không còn trong thư viện chỉ bị ẩn khi đọc, không bị xoá khỏi playlist.

use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, OptionalExtension};

use crate::db::{track_columns_t, MusicLibrary, Track};
use crate::error::CoreError;
use crate::text::{fold, sort_key};

pub(crate) const SCHEMA_V6: &str = r#"
CREATE TABLE IF NOT EXISTS playlists (
    id        INTEGER PRIMARY KEY,
    name      TEXT    NOT NULL,
    created_s INTEGER NOT NULL,
    updated_s INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS playlist_items (
    playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
    position    INTEGER NOT NULL,
    path        TEXT    NOT NULL,
    PRIMARY KEY (playlist_id, position)
);
CREATE TABLE IF NOT EXISTS favorites (
    path    TEXT PRIMARY KEY,
    added_s INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS plays (
    path     TEXT    NOT NULL,
    played_s INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_plays_path ON plays(path);
CREATE INDEX IF NOT EXISTS idx_plays_time ON plays(played_s);
CREATE TABLE IF NOT EXISTS track_artists (
    track_id  INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
    name      TEXT,
    key       TEXT    NOT NULL,
    sort_name TEXT    NOT NULL,
    PRIMARY KEY (track_id, key)
);
CREATE INDEX IF NOT EXISTS idx_track_artists_key ON track_artists(key);
"#;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlaylistSummary {
    pub id: i64,
    pub name: String,
    /// Số bài còn trong thư viện.
    pub track_count: u32,
    pub duration_ms: u64,
    pub artwork: Option<String>,
    pub updated_s: i64,
}

/// Một dòng của playlist. `position` dùng cho xoá/di chuyển (bài đã mất khỏi thư viện bị ẩn
/// nên vị trí hiển thị có thể khác vị trí lưu).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlaylistItem {
    pub position: u32,
    pub track: Track,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct M3uImport {
    pub playlist_id: i64,
    pub matched: u32,
    /// Dòng trong file không khớp bài nào trong thư viện.
    pub missing: Vec<String>,
}

fn now_s() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

impl MusicLibrary {
    fn path_of(&self, track_id: i64) -> Result<Option<String>, CoreError> {
        Ok(self
            .conn()
            .query_row("SELECT path FROM tracks WHERE id = ?1", [track_id], |r| r.get(0))
            .optional()?)
    }

    fn playlist_paths(&self, id: i64) -> Result<Vec<String>, CoreError> {
        let conn = self.conn();
        let mut stmt =
            conn.prepare_cached("SELECT path FROM playlist_items WHERE playlist_id = ?1 ORDER BY position")?;
        let rows = stmt.query_map([id], |r| r.get(0))?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    fn write_playlist_paths(&self, id: i64, paths: &[String]) -> Result<(), CoreError> {
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM playlist_items WHERE playlist_id = ?1", [id])?;
        {
            let mut ins =
                tx.prepare_cached("INSERT INTO playlist_items (playlist_id, position, path) VALUES (?1, ?2, ?3)")?;
            for (i, p) in paths.iter().enumerate() {
                ins.execute(params![id, i as i64, p])?;
            }
        }
        tx.execute("UPDATE playlists SET updated_s = ?2 WHERE id = ?1", params![id, now_s()])?;
        tx.commit()?;
        Ok(())
    }

    fn tracks_by_sql(&self, sql: &str, args: impl rusqlite::Params) -> Result<Vec<Track>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(sql)?;
        let rows = stmt.query_map(args, Self::row_to_track)?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }
}

#[uniffi::export]
impl MusicLibrary {
    // ---------- Playlist ----------

    pub fn playlists(&self) -> Result<Vec<PlaylistSummary>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(
            "SELECT p.id, p.name, COUNT(t.id), COALESCE(SUM(t.duration_ms), 0), MAX(t.artwork), p.updated_s
             FROM playlists p
             LEFT JOIN playlist_items i ON i.playlist_id = p.id
             LEFT JOIN tracks t ON t.path = i.path
             GROUP BY p.id",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(PlaylistSummary {
                id: r.get(0)?,
                name: r.get(1)?,
                track_count: r.get(2)?,
                duration_ms: r.get::<_, i64>(3)? as u64,
                artwork: r.get(4)?,
                updated_s: r.get(5)?,
            })
        })?;
        let mut list = rows.collect::<Result<Vec<_>, _>>()?;
        list.sort_by_cached_key(|p| sort_key(&p.name));
        Ok(list)
    }

    pub fn create_playlist(&self, name: String) -> Result<i64, CoreError> {
        let now = now_s();
        let conn = self.conn();
        conn.execute(
            "INSERT INTO playlists (name, created_s, updated_s) VALUES (?1, ?2, ?2)",
            params![name.trim(), now],
        )?;
        Ok(conn.last_insert_rowid())
    }

    pub fn rename_playlist(&self, id: i64, name: String) -> Result<(), CoreError> {
        self.conn().execute(
            "UPDATE playlists SET name = ?2, updated_s = ?3 WHERE id = ?1",
            params![id, name.trim(), now_s()],
        )?;
        Ok(())
    }

    pub fn delete_playlist(&self, id: i64) -> Result<(), CoreError> {
        self.conn().execute("DELETE FROM playlists WHERE id = ?1", [id])?;
        Ok(())
    }

    /// Thêm vào cuối playlist; bỏ qua bài đã có. Trả về số bài thực sự thêm.
    pub fn add_to_playlist(&self, id: i64, track_ids: Vec<i64>) -> Result<u32, CoreError> {
        let mut paths = self.playlist_paths(id)?;
        let mut added = 0;
        for tid in track_ids {
            if let Some(p) = self.path_of(tid)? {
                if !paths.contains(&p) {
                    paths.push(p);
                    added += 1;
                }
            }
        }
        if added > 0 {
            self.write_playlist_paths(id, &paths)?;
        }
        Ok(added)
    }

    pub fn remove_from_playlist(&self, id: i64, position: u32) -> Result<(), CoreError> {
        let mut paths = self.playlist_paths(id)?;
        if (position as usize) < paths.len() {
            paths.remove(position as usize);
            self.write_playlist_paths(id, &paths)?;
        }
        Ok(())
    }

    /// Di chuyển dòng ở vị trí lưu `from` tới vị trí lưu `to`.
    pub fn move_in_playlist(&self, id: i64, from: u32, to: u32) -> Result<(), CoreError> {
        let mut paths = self.playlist_paths(id)?;
        let (from, to) = (from as usize, to as usize);
        if from < paths.len() && to < paths.len() && from != to {
            let p = paths.remove(from);
            paths.insert(to, p);
            self.write_playlist_paths(id, &paths)?;
        }
        Ok(())
    }

    pub fn playlist_items(&self, id: i64) -> Result<Vec<PlaylistItem>, CoreError> {
        let sql = format!(
            "SELECT i.position, {} FROM playlist_items i JOIN tracks t ON t.path = i.path
             WHERE i.playlist_id = ?1 ORDER BY i.position",
            track_columns_t()
        );
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&sql)?;
        let rows = stmt.query_map([id], |r| {
            let position: u32 = r.get(0)?;
            Ok((position, Self::row_to_track_at(r, 1)?))
        })?;
        Ok(rows
            .collect::<Result<Vec<_>, _>>()?
            .into_iter()
            .map(|(position, track)| PlaylistItem { position, track })
            .collect())
    }

    // ---------- Yêu thích ----------

    pub fn set_favorite(&self, track_id: i64, favorite: bool) -> Result<(), CoreError> {
        let Some(path) = self.path_of(track_id)? else { return Ok(()) };
        let conn = self.conn();
        if favorite {
            conn.execute(
                "INSERT OR IGNORE INTO favorites (path, added_s) VALUES (?1, ?2)",
                params![path, now_s()],
            )?;
        } else {
            conn.execute("DELETE FROM favorites WHERE path = ?1", [path])?;
        }
        Ok(())
    }

    /// Id các bài yêu thích (để vẽ trạng thái trái tim trong danh sách).
    pub fn favorite_ids(&self) -> Result<Vec<i64>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached("SELECT t.id FROM favorites f JOIN tracks t ON t.path = f.path")?;
        let rows = stmt.query_map([], |r| r.get(0))?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    /// Bài yêu thích, mới thích gần nhất lên đầu.
    pub fn favorite_tracks(&self) -> Result<Vec<Track>, CoreError> {
        let sql = format!(
            "SELECT {} FROM favorites f JOIN tracks t ON t.path = f.path ORDER BY f.added_s DESC, t.title_sort",
            track_columns_t()
        );
        self.tracks_by_sql(&sql, [])
    }

    // ---------- Lịch sử nghe ----------

    /// Ghi một lượt nghe (service gọi khi bài đã phát đủ lâu).
    pub fn record_play(&self, track_id: i64) -> Result<(), CoreError> {
        if let Some(path) = self.path_of(track_id)? {
            self.conn()
                .execute("INSERT INTO plays (path, played_s) VALUES (?1, ?2)", params![path, now_s()])?;
        }
        Ok(())
    }

    /// Bài nghe gần đây (mỗi bài một lần, theo lần nghe cuối).
    pub fn recent_tracks(&self, limit: u32) -> Result<Vec<Track>, CoreError> {
        let sql = format!(
            "SELECT {} FROM (SELECT path, MAX(rowid) AS last FROM plays GROUP BY path) p
             JOIN tracks t ON t.path = p.path ORDER BY p.last DESC LIMIT ?1",
            track_columns_t()
        );
        self.tracks_by_sql(&sql, [limit])
    }

    /// Bài nghe nhiều nhất (ít nhất 2 lượt).
    pub fn most_played(&self, limit: u32) -> Result<Vec<Track>, CoreError> {
        let sql = format!(
            "SELECT {} FROM (SELECT path, COUNT(*) AS n, MAX(rowid) AS last FROM plays GROUP BY path HAVING n >= 2) p
             JOIN tracks t ON t.path = p.path ORDER BY p.n DESC, p.last DESC LIMIT ?1",
            track_columns_t()
        );
        self.tracks_by_sql(&sql, [limit])
    }

    pub fn play_count(&self, track_id: i64) -> Result<u32, CoreError> {
        Ok(self.conn().query_row(
            "SELECT COUNT(*) FROM plays p JOIN tracks t ON t.path = p.path WHERE t.id = ?1",
            [track_id],
            |r| r.get(0),
        )?)
    }

    pub fn clear_history(&self) -> Result<(), CoreError> {
        self.conn().execute("DELETE FROM plays", [])?;
        Ok(())
    }

    // ---------- M3U ----------

    /// Nội dung file `.m3u8` (UTF-8, đường dẫn tuyệt đối) của playlist.
    pub fn export_m3u(&self, id: i64) -> Result<String, CoreError> {
        let mut out = String::from("#EXTM3U\n");
        for item in self.playlist_items(id)? {
            let t = item.track;
            let secs = (t.duration_ms / 1000) as i64;
            let label = match &t.artist {
                Some(a) => format!("{a} - {}", t.title),
                None => t.title.clone(),
            };
            out.push_str(&format!("#EXTINF:{secs},{label}\n{}\n", t.path));
        }
        Ok(out)
    }

    /// Tạo playlist `name` từ nội dung `.m3u`/`.m3u8`. Khớp từng dòng theo: đường dẫn tuyệt đối,
    /// đường dẫn tương đối với `base_dir` (thư mục chứa file, có thể rỗng nếu không biết),
    /// rồi theo tên file nếu tên đó là duy nhất trong thư viện.
    pub fn import_m3u(&self, name: String, content: String, base_dir: String) -> Result<M3uImport, CoreError> {
        // Bảng tra: đường dẫn → có; tên file (fold) → các đường dẫn.
        let all: Vec<String> = {
            let conn = self.conn();
            let mut stmt = conn.prepare_cached("SELECT path FROM tracks")?;
            let rows = stmt.query_map([], |r| r.get(0))?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        let known: std::collections::HashSet<&str> = all.iter().map(String::as_str).collect();
        let mut by_name: std::collections::HashMap<String, Vec<&str>> = std::collections::HashMap::new();
        for p in &all {
            by_name.entry(fold(file_name(p))).or_default().push(p);
        }

        let mut paths = Vec::new();
        let mut missing = Vec::new();
        for line in content.lines() {
            let line = line.trim().trim_start_matches('\u{feff}');
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let entry = line.strip_prefix("file://").unwrap_or(line).replace('\\', "/");
            let joined = if !base_dir.is_empty() && !entry.starts_with('/') {
                Some(format!("{}/{}", base_dir.trim_end_matches('/'), entry.trim_start_matches("./")))
            } else {
                None
            };
            let found = if known.contains(entry.as_str()) {
                Some(entry.clone())
            } else if let Some(j) = joined.filter(|j| known.contains(j.as_str())) {
                Some(j)
            } else {
                match by_name.get(&fold(file_name(&entry))) {
                    Some(v) if v.len() == 1 => Some(v[0].to_string()),
                    _ => None,
                }
            };
            match found {
                Some(p) if !paths.contains(&p) => paths.push(p),
                Some(_) => {}
                None => missing.push(line.to_string()),
            }
        }
        let id = self.create_playlist(name)?;
        self.write_playlist_paths(id, &paths)?;
        Ok(M3uImport { playlist_id: id, matched: paths.len() as u32, missing })
    }
}

fn file_name(path: &str) -> &str {
    path.rsplit(['/', '\\']).next().unwrap_or(path)
}
