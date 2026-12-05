use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};

use rusqlite::{params, params_from_iter, Connection, Row};

use crate::error::CoreError;
use crate::tags::TrackMeta;
use crate::text::fold;

const SCHEMA_V1: &str = r#"
CREATE TABLE tracks (
    id            INTEGER PRIMARY KEY,
    path          TEXT    NOT NULL UNIQUE,
    title         TEXT,
    artist        TEXT,
    album         TEXT,
    album_artist  TEXT,
    genre         TEXT,
    track_number  INTEGER,
    disc_number   INTEGER,
    duration_ms   INTEGER NOT NULL,
    bitrate_kbps  INTEGER,
    sample_rate   INTEGER,
    has_artwork   INTEGER NOT NULL DEFAULT 0,
    search_key    TEXT    NOT NULL
);
CREATE INDEX idx_tracks_album ON tracks(album_artist, album, disc_number, track_number);
CREATE INDEX idx_tracks_artist ON tracks(artist);
"#;

const TRACK_COLUMNS: &str = "path, title, artist, album, album_artist, genre, track_number, \
     disc_number, duration_ms, bitrate_kbps, sample_rate, has_artwork";

const UPSERT: &str = r#"
INSERT INTO tracks (path, title, artist, album, album_artist, genre, track_number,
                    disc_number, duration_ms, bitrate_kbps, sample_rate, has_artwork, search_key)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
ON CONFLICT(path) DO UPDATE SET
    title = excluded.title, artist = excluded.artist, album = excluded.album,
    album_artist = excluded.album_artist, genre = excluded.genre,
    track_number = excluded.track_number, disc_number = excluded.disc_number,
    duration_ms = excluded.duration_ms, bitrate_kbps = excluded.bitrate_kbps,
    sample_rate = excluded.sample_rate, has_artwork = excluded.has_artwork,
    search_key = excluded.search_key
"#;

/// Cơ sở dữ liệu thư viện nhạc (SQLite, WAL).
#[derive(uniffi::Object)]
pub struct MusicLibrary {
    conn: Mutex<Connection>,
}

impl MusicLibrary {
    fn conn(&self) -> MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn migrate(conn: &Connection) -> Result<(), CoreError> {
        let version: i32 = conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
        if version < 1 {
            conn.execute_batch(SCHEMA_V1)?;
            conn.pragma_update(None, "user_version", 1)?;
        }
        Ok(())
    }

    fn search_key(t: &TrackMeta) -> String {
        let file_name = Path::new(&t.path)
            .file_stem()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_default();
        let parts = [
            t.title.as_deref(),
            t.artist.as_deref(),
            t.album.as_deref(),
            t.album_artist.as_deref(),
            Some(file_name.as_str()),
        ];
        fold(&parts.iter().flatten().copied().collect::<Vec<_>>().join(" "))
    }

    fn row_to_track(r: &Row<'_>) -> rusqlite::Result<TrackMeta> {
        Ok(TrackMeta {
            path: r.get(0)?,
            title: r.get(1)?,
            artist: r.get(2)?,
            album: r.get(3)?,
            album_artist: r.get(4)?,
            genre: r.get(5)?,
            track_number: r.get(6)?,
            disc_number: r.get(7)?,
            duration_ms: r.get::<_, i64>(8)? as u64,
            bitrate_kbps: r.get(9)?,
            sample_rate: r.get(10)?,
            has_artwork: r.get(11)?,
        })
    }
}

fn escape_like(s: &str) -> String {
    s.replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_")
}

#[uniffi::export]
impl MusicLibrary {
    #[uniffi::constructor]
    pub fn open(db_path: String) -> Result<Arc<Self>, CoreError> {
        let conn = Connection::open(&db_path)?;
        conn.pragma_update_and_check(None, "journal_mode", "WAL", |r| r.get::<_, String>(0))?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        Self::migrate(&conn)?;
        Ok(Arc::new(Self {
            conn: Mutex::new(conn),
        }))
    }

    /// Thêm hoặc cập nhật bài theo `path`, trong một transaction.
    pub fn upsert_tracks(&self, tracks: Vec<TrackMeta>) -> Result<u32, CoreError> {
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        {
            let mut stmt = tx.prepare_cached(UPSERT)?;
            for t in &tracks {
                stmt.execute(params![
                    t.path,
                    t.title,
                    t.artist,
                    t.album,
                    t.album_artist,
                    t.genre,
                    t.track_number,
                    t.disc_number,
                    t.duration_ms as i64,
                    t.bitrate_kbps,
                    t.sample_rate,
                    t.has_artwork,
                    Self::search_key(t),
                ])?;
            }
        }
        tx.commit()?;
        Ok(tracks.len() as u32)
    }

    pub fn track_count(&self) -> Result<u64, CoreError> {
        let n: i64 = self
            .conn()
            .query_row("SELECT COUNT(*) FROM tracks", [], |r| r.get(0))?;
        Ok(n as u64)
    }

    /// Tìm theo mọi từ trong `query` (không phân biệt dấu/hoa thường).
    /// Giai đoạn 0 dùng LIKE; sẽ chuyển sang FTS5 ở giai đoạn 3.
    pub fn search(&self, query: String, limit: u32) -> Result<Vec<TrackMeta>, CoreError> {
        let folded = fold(&query);
        let patterns: Vec<String> = folded
            .split_whitespace()
            .map(|t| format!("%{}%", escape_like(t)))
            .collect();
        if patterns.is_empty() {
            return Ok(Vec::new());
        }
        let clauses = (1..=patterns.len())
            .map(|i| format!("search_key LIKE ?{i} ESCAPE '\\'"))
            .collect::<Vec<_>>()
            .join(" AND ");
        let sql = format!(
            "SELECT {TRACK_COLUMNS} FROM tracks WHERE {clauses} \
             ORDER BY title COLLATE NOCASE LIMIT {limit}"
        );
        let conn = self.conn();
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(params_from_iter(patterns.iter()), Self::row_to_track)?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_db(name: &str) -> String {
        let p = std::env::temp_dir().join(format!("musiccore-{}-{name}.db", std::process::id()));
        for ext in ["", "-wal", "-shm"] {
            std::fs::remove_file(format!("{}{ext}", p.display())).ok();
        }
        p.to_string_lossy().into_owned()
    }

    fn track(path: &str, title: &str, artist: &str) -> TrackMeta {
        TrackMeta {
            path: path.into(),
            title: Some(title.into()),
            artist: Some(artist.into()),
            album: None,
            album_artist: None,
            genre: None,
            track_number: Some(1),
            disc_number: None,
            duration_ms: 200_000,
            bitrate_kbps: Some(320),
            sample_rate: Some(44_100),
            has_artwork: false,
        }
    }

    #[test]
    fn upsert_is_idempotent_by_path() {
        let lib = MusicLibrary::open(temp_db("upsert")).unwrap();
        lib.upsert_tracks(vec![track("/m/a.mp3", "A", "X")]).unwrap();
        lib.upsert_tracks(vec![track("/m/a.mp3", "A2", "X")]).unwrap();
        assert_eq!(lib.track_count().unwrap(), 1);
        assert_eq!(lib.search("a2".into(), 10).unwrap()[0].title.as_deref(), Some("A2"));
    }

    #[test]
    fn search_ignores_vietnamese_diacritics() {
        let lib = MusicLibrary::open(temp_db("search")).unwrap();
        lib.upsert_tracks(vec![
            track("/m/1.mp3", "Hãy Trao Cho Anh", "Sơn Tùng M-TP"),
            track("/m/2.mp3", "Đi Theo Bóng Mặt Trời", "Đen Vâu"),
        ])
        .unwrap();
        let hits = lib.search("son tung".into(), 10).unwrap();
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].path, "/m/1.mp3");
        assert_eq!(lib.search("den vau mat troi".into(), 10).unwrap().len(), 1);
        assert!(lib.search("100%".into(), 10).unwrap().is_empty());
    }
}
