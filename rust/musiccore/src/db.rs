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
     genre, track_number, disc_number, year, duration_ms, artwork, album_key, artist_key, folder,      rg_track_gain, rg_track_peak, rg_album_gain, rg_album_peak";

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
    /// ReplayGain (dB) và đỉnh (tuyến tính) từ tag, nếu có.
    pub rg_track_gain: Option<f32>,
    pub rg_track_peak: Option<f32>,
    pub rg_album_gain: Option<f32>,
    pub rg_album_peak: Option<f32>,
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
        if version < 6 {
            // v6: playlist, yêu thích, lịch sử nghe, bảng nghệ sĩ đã tách. Điền track_artists
            // từ cột artist hiện có (không cần quét lại).
            let tx = conn.unchecked_transaction()?;
            tx.execute_batch(crate::collections::SCHEMA_V6)?;
            {
                type Row6 = (i64, Option<String>, Option<String>, Option<String>);
                let rows: Vec<Row6> = {
                    let mut stmt = tx.prepare("SELECT id, artist, album_artist, album FROM tracks")?;
                    let r = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)))?;
                    r.collect::<Result<_, _>>()?
                };
                let mut writer = crate::sync::ArtistWriter::new(&tx)?;
                let mut set_keys =
                    tx.prepare("UPDATE tracks SET artist_key = ?2, album_key = ?3 WHERE id = ?1")?;
                for (id, artist, album_artist, album) in rows {
                    let key = writer.write(id, artist.as_deref())?;
                    let album_key =
                        crate::sync::album_key(album_artist.as_deref(), artist.as_deref(), album.as_deref());
                    set_keys.execute(rusqlite::params![id, key, album_key])?;
                }
            }
            tx.pragma_update(None, "user_version", 6)?;
            tx.commit()?;
        }
        if version < 7 {
            // v7: ReplayGain; bỏ đuôi kênh ("OFFICIAL") khỏi tên nghệ sĩ. Đọc lại tag, giữ id.
            conn.execute_batch(
                "ALTER TABLE tracks ADD COLUMN rg_track_gain REAL;
                 ALTER TABLE tracks ADD COLUMN rg_track_peak REAL;
                 ALTER TABLE tracks ADD COLUMN rg_album_gain REAL;
                 ALTER TABLE tracks ADD COLUMN rg_album_peak REAL;
                 UPDATE tracks SET modified_s = -1;",
            )?;
            conn.pragma_update(None, "user_version", 7)?;
        }
        Ok(())
    }

    pub(crate) fn row_to_track(r: &Row<'_>) -> rusqlite::Result<Track> {
        Self::row_to_track_at(r, 0)
    }

    /// Đọc [Track] từ các cột [TRACK_COLUMNS] bắt đầu ở cột `b`.
    pub(crate) fn row_to_track_at(r: &Row<'_>, b: usize) -> rusqlite::Result<Track> {
        Ok(Track {
            id: r.get(b)?,
            media_id: r.get(b + 1)?,
            path: r.get(b + 2)?,
            title: r.get(b + 3)?,
            artist: r.get(b + 4)?,
            album: r.get(b + 5)?,
            album_artist: r.get(b + 6)?,
            genre: r.get(b + 7)?,
            track_number: r.get(b + 8)?,
            disc_number: r.get(b + 9)?,
            year: r.get(b + 10)?,
            duration_ms: r.get::<_, i64>(b + 11)? as u64,
            artwork: r.get(b + 12)?,
            album_key: r.get(b + 13)?,
            artist_key: r.get(b + 14)?,
            folder: r.get(b + 15)?,
            rg_track_gain: r.get(b + 16)?,
            rg_track_peak: r.get(b + 17)?,
            rg_album_gain: r.get(b + 18)?,
            rg_album_peak: r.get(b + 19)?,
        })
    }

    fn albums_where(&self, clause: &str, args: &[String], limit: Option<u32>) -> Result<Vec<AlbumSummary>, CoreError> {
        let limit = limit.map(|l| format!(" LIMIT {l}")).unwrap_or_default();
        let sql = format!(
            "SELECT album_key, MAX(album), MAX(COALESCE(album_artist, artist)), MAX(year),
                    COUNT(*), SUM(duration_ms), MAX(artwork)
             FROM tracks {clause} GROUP BY album_key
             ORDER BY (MAX(album) IS NULL), MIN(album_sort), MIN(artist_sort){limit}"
        );
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&sql)?;
        let rows = stmt.query_map(params_from_iter(args.iter()), |r| {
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

    fn artists_where(&self, clause: &str, args: &[String], limit: Option<u32>) -> Result<Vec<ArtistSummary>, CoreError> {
        let limit = limit.map(|l| format!(" LIMIT {l}")).unwrap_or_default();
        let sql = format!(
            "SELECT a.key, MAX(a.name), COUNT(DISTINCT t.album_key), COUNT(*), MAX(t.artwork)
             FROM track_artists a JOIN tracks t ON t.id = a.track_id {clause}
             GROUP BY a.key
             ORDER BY (MAX(a.name) IS NULL), MIN(a.sort_name){limit}"
        );
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&sql)?;
        let rows = stmt.query_map(params_from_iter(args.iter()), |r| {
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

/// Cột của bảng tracks có tiền tố `t.` (để JOIN).
pub(crate) fn track_columns_t() -> String {
    TRACK_COLUMNS.split(',').map(|c| format!("t.{}", c.trim())).collect::<Vec<_>>().join(", ")
}

/// Mẫu LIKE cho từng từ của truy vấn (đã fold).
fn like_patterns(query: &str) -> Vec<String> {
    fold(query).split_whitespace().map(|t| format!("%{}%", escape_like(t))).collect()
}

/// `col LIKE ?1 ESCAPE '\' AND col LIKE ?2 …`
fn like_clauses(col: &str, n: usize) -> String {
    (1..=n).map(|i| format!("{col} LIKE ?{i} ESCAPE '\\'")).collect::<Vec<_>>().join(" AND ")
}

/// Kết quả tìm kiếm gộp.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SearchResults {
    pub tracks: Vec<Track>,
    pub albums: Vec<AlbumSummary>,
    pub artists: Vec<ArtistSummary>,
}

pub(crate) fn escape_like(s: &str) -> String {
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
        let sql = format!(
            "SELECT {} FROM track_artists a JOIN tracks t ON t.id = a.track_id WHERE a.key = ?1
             ORDER BY t.album_sort, COALESCE(t.disc_number, 1), COALESCE(t.track_number, 9999), t.title_sort",
            track_columns_t()
        );
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&sql)?;
        let rows = stmt.query_map([artist_key], Self::row_to_track)?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn folder_tracks(&self, folder: String) -> Result<Vec<Track>, CoreError> {
        self.query_tracks("WHERE folder = ?1", "path", Some(&folder))
    }

    pub fn albums(&self) -> Result<Vec<AlbumSummary>, CoreError> {
        self.albums_where("", &[], None)
    }

    /// Nghệ sĩ đã tách: bài "A feat. B" có mặt ở cả A và B.
    pub fn artists(&self) -> Result<Vec<ArtistSummary>, CoreError> {
        self.artists_where("", &[], None)
    }

    /// Tên hiển thị của nghệ sĩ theo khoá (None = nghệ sĩ không rõ hoặc không còn).
    pub fn artist_name(&self, artist_key: String) -> Result<Option<String>, CoreError> {
        Ok(self.conn().query_row(
            "SELECT MAX(name) FROM track_artists WHERE key = ?1",
            [artist_key],
            |r| r.get(0),
        )?)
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

    /// Tìm bài theo mọi từ trong `query` (không phân biệt dấu/hoa thường).
    pub fn search(&self, query: String, limit: u32) -> Result<Vec<Track>, CoreError> {
        let patterns = like_patterns(&query);
        if patterns.is_empty() {
            return Ok(Vec::new());
        }
        let sql = format!(
            "SELECT {TRACK_COLUMNS} FROM tracks WHERE {} ORDER BY title_sort LIMIT {limit}",
            like_clauses("search_key", patterns.len())
        );
        let conn = self.conn();
        let mut stmt = conn.prepare_cached(&sql)?;
        let rows = stmt.query_map(params_from_iter(patterns.iter()), Self::row_to_track)?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    /// Tìm cùng lúc bài, album (theo tên album + nghệ sĩ album) và nghệ sĩ.
    pub fn search_all(&self, query: String, limit: u32) -> Result<SearchResults, CoreError> {
        let patterns = like_patterns(&query);
        if patterns.is_empty() {
            return Ok(SearchResults { tracks: Vec::new(), albums: Vec::new(), artists: Vec::new() });
        }
        let albums = self.albums_where(
            &format!("WHERE album IS NOT NULL AND {}", like_clauses("album_key", patterns.len())),
            &patterns,
            Some(limit),
        )?;
        let artists = self.artists_where(
            &format!("WHERE {}", like_clauses("a.key", patterns.len())),
            &patterns,
            Some(limit),
        )?;
        Ok(SearchResults { tracks: self.search(query, limit)?, albums, artists })
    }
}
