//! Cơ sở dữ liệu thư viện nhạc (SQLite, WAL) và các truy vấn cho UI.
//!
//! Album / nghệ sĩ / thư mục KHÔNG có bảng riêng: chúng được nhóm từ bảng `tracks`
//! theo các cột khoá đã chuẩn hoá (`album_key`, `artist_key`, `folder`) có index.
//! Cách này luôn nhất quán sau mỗi lần sync và đủ nhanh cho vài chục nghìn bài.

use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};

use rusqlite::{params_from_iter, Connection, Row};

use crate::error::CoreError;
use crate::text::{fold, sort_key};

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

/// v2 (Giai đoạn 1): bảng tracks đầy đủ cho sync tăng dần. Dữ liệu v1 chỉ là dữ liệu thử
/// của Giai đoạn 0 nên được bỏ; lần sync kế tiếp sẽ quét lại toàn bộ.
const SCHEMA_V2: &str = r#"
DROP TABLE IF EXISTS tracks;
CREATE TABLE tracks (
    id            INTEGER PRIMARY KEY,
    media_id      INTEGER NOT NULL,
    path          TEXT    NOT NULL UNIQUE,
    folder        TEXT    NOT NULL,
    size          INTEGER NOT NULL,
    modified_s    INTEGER NOT NULL,
    added_s       INTEGER NOT NULL,
    title         TEXT    NOT NULL,
    artist        TEXT,
    album         TEXT,
    album_artist  TEXT,
    genre         TEXT,
    track_number  INTEGER,
    disc_number   INTEGER,
    year          INTEGER,
    duration_ms   INTEGER NOT NULL,
    bitrate_kbps  INTEGER,
    sample_rate   INTEGER,
    artwork       TEXT,
    tag_ok        INTEGER NOT NULL,
    album_key     TEXT    NOT NULL,
    artist_key    TEXT    NOT NULL,
    title_sort    TEXT    NOT NULL,
    artist_sort   TEXT    NOT NULL,
    album_sort    TEXT    NOT NULL,
    search_key    TEXT    NOT NULL
);
CREATE INDEX idx_tracks_album_key  ON tracks(album_key);
CREATE INDEX idx_tracks_artist_key ON tracks(artist_key);
CREATE INDEX idx_tracks_folder     ON tracks(folder);
CREATE INDEX idx_tracks_title_sort ON tracks(title_sort);
"#;

pub(crate) const TRACK_COLUMNS: &str = "id, media_id, path, title, artist, album, album_artist, \
     genre, track_number, disc_number, year, duration_ms, artwork, album_key, artist_key, folder";

/// Một bài trong thư viện, đã hợp nhất tag (Rust) với dữ liệu dự phòng từ MediaStore.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Track {
    pub id: i64,
    /// `_ID` của MediaStore — dùng để tạo content URI khi phát.
    pub media_id: i64,
    pub path: String,
    pub title: String,
    pub artist: Option<String>,
    pub album: Option<String>,
    pub album_artist: Option<String>,
    pub genre: Option<String>,
    pub track_number: Option<u32>,
    pub disc_number: Option<u32>,
    pub year: Option<u32>,
    pub duration_ms: u64,
    /// Đường dẫn tuyệt đối tới file ảnh bìa (nếu có).
    pub artwork: Option<String>,
    pub album_key: String,
    pub artist_key: String,
    pub folder: String,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AlbumSummary {
    pub key: String,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub year: Option<u32>,
    pub track_count: u32,
    pub duration_ms: u64,
    pub artwork: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ArtistSummary {
    pub key: String,
    pub name: Option<String>,
    pub album_count: u32,
    pub track_count: u32,
    pub artwork: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FolderSummary {
    pub path: String,
    pub name: String,
    pub track_count: u32,
    pub artwork: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TrackSort {
    Title,
    Artist,
    Album,
    RecentlyAdded,
}

impl TrackSort {
    fn order_by(self) -> &'static str {
        match self {
            TrackSort::Title => "title_sort, artist_sort",
            TrackSort::Artist => {
                "artist_sort, album_sort, COALESCE(disc_number, 1), COALESCE(track_number, 9999), title_sort"
            }
            TrackSort::Album => {
                "album_sort, COALESCE(disc_number, 1), COALESCE(track_number, 9999), title_sort"
            }
            TrackSort::RecentlyAdded => "added_s DESC, title_sort",
        }
    }
}

const ALBUM_ORDER: &str = "COALESCE(disc_number, 1), COALESCE(track_number, 9999), title_sort";

/// Cơ sở dữ liệu thư viện nhạc (SQLite, WAL).
#[derive(uniffi::Object)]
pub struct MusicLibrary {
    conn: Mutex<Connection>,
}

impl MusicLibrary {
    pub(crate) fn conn(&self) -> MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn migrate(conn: &Connection) -> Result<(), CoreError> {
        let version: i32 = conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
        if version < 1 {
            conn.execute_batch(SCHEMA_V1)?;
            conn.pragma_update(None, "user_version", 1)?;
        }
        if version < 2 {
            conn.execute_batch(SCHEMA_V2)?;
            conn.pragma_update(None, "user_version", 2)?;
        }
        if version < 3 {
            // v3: khoá sắp xếp tự nhiên (đệm số). Xoá dữ liệu để lần sync sau tính lại toàn bộ;
            // ảnh bìa trên đĩa vẫn giữ nên quét lại nhanh.
            conn.execute_batch("DELETE FROM tracks;")?;
            conn.pragma_update(None, "user_version", 3)?;
        }
        if version < 4 {
            conn.execute_batch(crate::queue::SCHEMA_V4)?;
            conn.pragma_update(None, "user_version", 4)?;
        }
        if version < 5 {
            // v5: làm sạch tag rác/tên file (clean.rs). Đánh dấu mọi bài "đã đổi" để lần sync sau
            // đọc lại tag mà vẫn giữ id (hàng đợi đã lưu không bị mất).
            conn.execute_batch("UPDATE tracks SET modified_s = -1;")?;
            conn.pragma_update(None, "user_version", 5)?;
        }
        Ok(())
    }

    pub(crate) fn row_to_track(r: &Row<'_>) -> rusqlite::Result<Track> {
        Ok(Track {
            id: r.get(0)?,
            media_id: r.get(1)?,
            path: r.get(2)?,
            title: r.get(3)?,
            artist: r.get(4)?,
            album: r.get(5)?,
            album_artist: r.get(6)?,
            genre: r.get(7)?,
            track_number: r.get(8)?,
            disc_number: r.get(9)?,
            year: r.get(10)?,
            duration_ms: r.get::<_, i64>(11)? as u64,
            artwork: r.get(12)?,
            album_key: r.get(13)?,
            artist_key: r.get(14)?,
            folder: r.get(15)?,
        })
    }

    fn query_tracks(&self, where_clause: &str, order: &str, arg: Option<&str>) -> Result<Vec<Track>, CoreError> {
        let sql = format!("SELECT {TRACK_COLUMNS} FROM tracks {where_clause} ORDER BY {order}");
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&sql)?;
        let rows = match arg {
            Some(a) => stmt.query_map([a], Self::row_to_track)?.collect::<Result<Vec<_>, _>>()?,
            None => stmt.query_map([], Self::row_to_track)?.collect::<Result<Vec<_>, _>>()?,
        };
        Ok(rows)
    }
}

fn escape_like(s: &str) -> String {
    s.replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_")
}

fn folder_name(path: &str) -> String {
    Path::new(path)
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| path.to_string())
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

    pub fn track_count(&self) -> Result<u64, CoreError> {
        let n: i64 = self
            .conn()
            .query_row("SELECT COUNT(*) FROM tracks", [], |r| r.get(0))?;
        Ok(n as u64)
    }

    pub fn tracks(&self, sort: TrackSort) -> Result<Vec<Track>, CoreError> {
        self.query_tracks("", sort.order_by(), None)
    }

    pub fn album_tracks(&self, album_key: String) -> Result<Vec<Track>, CoreError> {
        self.query_tracks("WHERE album_key = ?1", ALBUM_ORDER, Some(&album_key))
    }

    pub fn artist_tracks(&self, artist_key: String) -> Result<Vec<Track>, CoreError> {
        let order = format!("album_sort, {ALBUM_ORDER}");
        self.query_tracks("WHERE artist_key = ?1", &order, Some(&artist_key))
    }

    pub fn folder_tracks(&self, folder: String) -> Result<Vec<Track>, CoreError> {
        self.query_tracks("WHERE folder = ?1", "path", Some(&folder))
    }

    pub fn albums(&self) -> Result<Vec<AlbumSummary>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(
            "SELECT album_key, MAX(album), MAX(COALESCE(album_artist, artist)), MAX(year),
                    COUNT(*), SUM(duration_ms), MAX(artwork)
             FROM tracks GROUP BY album_key
             ORDER BY (MAX(album) IS NULL), MIN(album_sort), MIN(artist_sort)",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(AlbumSummary {
                key: r.get(0)?,
                title: r.get(1)?,
                artist: r.get(2)?,
                year: r.get(3)?,
                track_count: r.get(4)?,
                duration_ms: r.get::<_, i64>(5)? as u64,
                artwork: r.get(6)?,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn artists(&self) -> Result<Vec<ArtistSummary>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(
            "SELECT artist_key, MAX(artist), COUNT(DISTINCT album_key), COUNT(*), MAX(artwork)
             FROM tracks GROUP BY artist_key
             ORDER BY (MAX(artist) IS NULL), MIN(artist_sort)",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(ArtistSummary {
                key: r.get(0)?,
                name: r.get(1)?,
                album_count: r.get(2)?,
                track_count: r.get(3)?,
                artwork: r.get(4)?,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn folders(&self) -> Result<Vec<FolderSummary>, CoreError> {
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(
            "SELECT folder, COUNT(*), MAX(artwork) FROM tracks GROUP BY folder",
        )?;
        let rows = stmt.query_map([], |r| {
            let path: String = r.get(0)?;
            Ok(FolderSummary {
                name: folder_name(&path),
                path,
                track_count: r.get(1)?,
                artwork: r.get(2)?,
            })
        })?;
        let mut folders = rows.collect::<Result<Vec<_>, _>>()?;
        folders.sort_by_cached_key(|f| (sort_key(&f.name), sort_key(&f.path)));
        Ok(folders)
    }

    /// Tìm theo mọi từ trong `query` (không phân biệt dấu/hoa thường).
    /// Dùng LIKE; sẽ chuyển sang FTS5 ở giai đoạn 3.
    pub fn search(&self, query: String, limit: u32) -> Result<Vec<Track>, CoreError> {
        let patterns: Vec<String> = fold(&query)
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
            "SELECT {TRACK_COLUMNS} FROM tracks WHERE {clauses} ORDER BY title_sort LIMIT {limit}"
        );
        let conn = self.conn();
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(params_from_iter(patterns.iter()), Self::row_to_track)?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }
}
