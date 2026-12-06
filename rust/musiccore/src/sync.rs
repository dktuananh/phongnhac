//! Đồng bộ thư viện với danh sách file từ MediaStore — quét TĂNG DẦN:
//! chỉ đọc tag của file mới hoặc đã đổi (size/mtime), xoá file không còn.

use std::collections::{HashMap, HashSet};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::Instant;

use rayon::prelude::*;
use rusqlite::params;

use crate::artwork::{folder_cover, prune, store_embedded};
use crate::clean::{dedupe_artists, meaningful, split_artists, title_from_filename};
use crate::db::MusicLibrary;
use crate::error::CoreError;
use crate::tags::{parse_file, TrackMeta};
use crate::text::{fold, sort_key};

/// Một file nhạc theo MediaStore (nguồn danh sách file + dữ liệu dự phòng khi tag lỗi).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MediaStoreEntry {
    pub media_id: i64,
    pub path: String,
    pub size: u64,
    pub modified_s: i64,
    pub added_s: i64,
    pub duration_ms: u64,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct SyncReport {
    pub total: u32,
    pub added: u32,
    pub updated: u32,
    pub removed: u32,
    pub unchanged: u32,
    /// Bài không đổi nội dung nhưng MediaStore cấp id mới (URI phát nhạc đổi).
    pub media_id_changed: u32,
    /// File đọc tag lỗi — vẫn được thêm vào thư viện bằng dữ liệu MediaStore.
    pub tag_failures: u32,
    pub elapsed_ms: u64,
}

#[uniffi::export(callback_interface)]
pub trait ScanListener: Send + Sync {
    /// Gọi từ luồng nền, khoảng 100 lần cho mỗi lượt quét.
    fn on_progress(&self, done: u32, total: u32);
}

struct Parsed {
    entry: MediaStoreEntry,
    is_new: bool,
    meta: Option<TrackMeta>,
    artwork: Option<String>,
}

/// Khoá nhóm album: (nghệ sĩ album || nghệ sĩ) + tên album, đã bỏ dấu.
/// Khoá album: nghệ sĩ album (hoặc nghệ sĩ CHÍNH của bài — "A feat. B" vẫn cùng album với "A") + tên album.
pub(crate) fn album_key(album_artist: Option<&str>, artist: Option<&str>, album: Option<&str>) -> String {
    let owner = album_artist
        .or(artist)
        .and_then(|a| split_artists(a).into_iter().next())
        .unwrap_or_default();
    format!("{}\u{1f}{}", fold(&owner), fold(album.unwrap_or("")))
}

impl MusicLibrary {
    pub(crate) fn sync_impl(
        &self,
        entries: Vec<MediaStoreEntry>,
        art_dir: &Path,
        listener: Option<&dyn ScanListener>,
    ) -> Result<SyncReport, CoreError> {
        let start = Instant::now();
        let mut report = SyncReport::default();

        // 0. Ảnh bìa đã mất (khôi phục từ bản sao lưu — thư mục artwork không được sao lưu — hoặc
        //    bị xoá): đánh dấu đọc lại tag các bài đó để trích ảnh lại.
        self.invalidate_missing_artwork()?;

        // 1. Trạng thái hiện có trong DB.
        let existing: HashMap<String, (u64, i64, i64)> = {
            let conn = self.conn();
            let mut stmt = conn.prepare("SELECT path, size, modified_s, media_id FROM tracks")?;
            let rows = stmt.query_map([], |r| {
                Ok((r.get::<_, String>(0)?, (r.get::<_, i64>(1)? as u64, r.get(2)?, r.get(3)?)))
            })?;
            rows.collect::<Result<_, _>>()?
        };

        // 2. Phân loại: mới / đã đổi / chỉ đổi media_id / không đổi.
        let mut seen: HashSet<String> = HashSet::with_capacity(entries.len());
        let mut to_parse = Vec::new();
        let mut id_only = Vec::new();
        for e in entries {
            if !seen.insert(e.path.clone()) {
                continue;
            }
            match existing.get(&e.path) {
                Some(&(size, mtime, media_id)) if size == e.size && mtime == e.modified_s => {
                    if media_id != e.media_id {
                        id_only.push(e);
                    }
                    report.unchanged += 1;
                }
                Some(_) => to_parse.push((e, false)),
                None => to_parse.push((e, true)),
            }
        }
        // MediaStore trả về rỗng trong khi thư viện đang có bài: gần như chắc là MediaStore chưa sẵn sàng
        // (khởi động máy, đang quét lại, thẻ nhớ chưa gắn) chứ không phải người dùng xoá hết nhạc.
        // Không xoá gì — xoá nhầm thì mất id bài (hàng đợi đã lưu) và phải trích lại toàn bộ ảnh bìa.
        let removed: Vec<&String> = if seen.is_empty() {
            Vec::new()
        } else {
            existing.keys().filter(|p| !seen.contains(*p)).collect()
        };
        report.total = seen.len() as u32;
        report.media_id_changed = id_only.len() as u32;

        // 3. Đọc tag + ảnh bìa song song (không giữ khoá DB trong lúc này).
        if !to_parse.is_empty() {
            std::fs::create_dir_all(art_dir).map_err(|e| CoreError::Io { msg: e.to_string() })?;
        }
        let total = to_parse.len() as u32;
        let step = (total / 100).max(1);
        let done = AtomicU32::new(0);
        if let Some(l) = listener {
            l.on_progress(0, total);
        }
        let parsed: Vec<Parsed> = to_parse
            .into_par_iter()
            .map(|(entry, is_new)| {
                let result = catch_unwind(AssertUnwindSafe(|| parse_file(&entry.path, true)))
                    .unwrap_or_else(|_| Err("parser panic".to_string()));
                let (meta, embedded) = match result {
                    Ok((m, pic)) => (Some(m), pic),
                    Err(_) => (None, None),
                };
                let artwork = embedded
                    .and_then(|pic| store_embedded(art_dir, &pic))
                    .or_else(|| Path::new(&entry.path).parent().and_then(folder_cover));
                let n = done.fetch_add(1, Ordering::Relaxed) + 1;
                if let Some(l) = listener {
                    if n.is_multiple_of(step) || n == total {
                        l.on_progress(n, total);
                    }
                }
                Parsed { entry, is_new, meta, artwork }
            })
            .collect();

        // 4. Ghi trong một transaction.
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        {
            let mut upsert = tx.prepare_cached(UPSERT)?;
            let mut artists = ArtistWriter::new(&tx)?;
            for p in &parsed {
                if p.meta.is_none() {
                    report.tag_failures += 1;
                }
                if p.is_new {
                    report.added += 1;
                } else {
                    report.updated += 1;
                }
                write_row(&mut upsert, &mut artists, p)?;
            }
            let mut update_id =
                tx.prepare_cached("UPDATE tracks SET media_id = ?1, added_s = ?2 WHERE path = ?3")?;
            for e in &id_only {
                update_id.execute(params![e.media_id, e.added_s, e.path])?;
            }
            let mut delete = tx.prepare_cached("DELETE FROM tracks WHERE path = ?1")?;
            for path in &removed {
                delete.execute([path])?;
            }
        }
        tx.commit()?;
        drop(conn); // nhả khoá DB trước khi prune_artwork khoá lại
        report.removed = removed.len() as u32;
        if report.removed > 0 || report.updated > 0 {
            self.prune_artwork(art_dir)?;
        }
        report.elapsed_ms = start.elapsed().as_millis() as u64;
        Ok(report)
    }
}

impl MusicLibrary {
    /// Bài có ảnh bìa trỏ tới file không còn → `modified_s = -1` để lần sync này đọc lại tag.
    /// Một lần kiểm tra file cho mỗi ảnh khác nhau (thường bằng số album), không phải mỗi bài.
    fn invalidate_missing_artwork(&self) -> Result<u32, CoreError> {
        let conn = self.conn();
        let missing: Vec<String> = {
            let mut stmt = conn.prepare("SELECT DISTINCT artwork FROM tracks WHERE artwork IS NOT NULL")?;
            let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
            rows.filter_map(Result::ok).filter(|p| !Path::new(p).exists()).collect()
        };
        let mut stmt = conn.prepare("UPDATE tracks SET modified_s = -1 WHERE artwork = ?1")?;
        let mut count = 0;
        for path in &missing {
            count += stmt.execute([path])? as u32;
        }
        Ok(count)
    }

    fn prune_artwork(&self, art_dir: &Path) -> Result<u32, CoreError> {
        let referenced: HashSet<String> = {
            let conn = self.conn();
            let mut stmt = conn.prepare("SELECT DISTINCT artwork FROM tracks WHERE artwork IS NOT NULL")?;
            let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
            rows.filter_map(Result::ok)
                .filter_map(|p| Path::new(&p).file_name().map(|n| n.to_string_lossy().into_owned()))
                .collect()
        };
        Ok(prune(art_dir, &referenced))
    }
}

/// Ảnh bìa nằm ngoài thư mục ảnh của app (cover.jpg… cạnh file nhạc) và một bài dùng nó.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ExternalCover {
    pub path: String,
    /// `media_id` MediaStore của một bài dùng ảnh này (để xin MediaStore ảnh thu nhỏ của bài).
    pub media_id: i64,
}

#[uniffi::export]
impl MusicLibrary {
    /// Các ảnh bìa nằm ngoài `art_dir`, mỗi ảnh một lần. Android 13+ chỉ có quyền đọc file âm thanh,
    /// nên app thấy cover.jpg nhưng không mở được: Kotlin nhờ MediaStore tạo ảnh rồi [Self::replace_artwork].
    pub fn external_covers(&self, art_dir: String) -> Result<Vec<ExternalCover>, CoreError> {
        let art_dir = Path::new(&art_dir);
        let conn = self.conn();
        let mut stmt =
            conn.prepare("SELECT artwork, MIN(media_id) FROM tracks WHERE artwork IS NOT NULL GROUP BY artwork")?;
        let rows = stmt.query_map([], |r| Ok(ExternalCover { path: r.get(0)?, media_id: r.get(1)? }))?;
        Ok(rows.filter_map(Result::ok).filter(|c| !Path::new(&c.path).starts_with(art_dir)).collect())
    }

    /// Đổi ảnh bìa `old` thành `new` (None = không có ảnh) cho mọi bài đang dùng nó. Trả về số bài đổi.
    pub fn replace_artwork(&self, old: String, new: Option<String>) -> Result<u32, CoreError> {
        let n = self.conn().execute("UPDATE tracks SET artwork = ?2 WHERE artwork = ?1", params![old, new])?;
        Ok(n as u32)
    }

    /// Đánh dấu đọc lại tag (giữ id) các bài CHƯA có ảnh bìa trong thư mục `folder` (kể cả thư mục con),
    /// để lần sync sau tìm lại cover.jpg — dùng sau khi người dùng cấp quyền đọc thư mục (SAF).
    pub fn reread_artless(&self, folder: String) -> Result<u32, CoreError> {
        let folder = folder.trim_end_matches('/');
        let n = self.conn().execute(
            "UPDATE tracks SET modified_s = -1
             WHERE artwork IS NULL AND (folder = ?1 OR folder LIKE ?2 ESCAPE '\\')",
            params![folder, format!("{}/%", crate::db::escape_like(folder))],
        )?;
        Ok(n as u32)
    }

    /// Đồng bộ với danh sách file hiện có. `art_dir`: thư mục lưu ảnh bìa trích ra.
    pub fn sync(
        &self,
        entries: Vec<MediaStoreEntry>,
        art_dir: String,
        listener: Box<dyn ScanListener>,
    ) -> Result<SyncReport, CoreError> {
        self.sync_impl(entries, Path::new(&art_dir), Some(listener.as_ref()))
    }
}

const UPSERT: &str = r#"
INSERT INTO tracks (
    media_id, path, folder, size, modified_s, added_s, title, artist, album, album_artist,
    genre, track_number, disc_number, year, duration_ms, bitrate_kbps, sample_rate, artwork,
    tag_ok, album_key, artist_key, title_sort, artist_sort, album_sort, search_key,
    rg_track_gain, rg_track_peak, rg_album_gain, rg_album_peak)
VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18,
        ?19, ?20, ?21, ?22, ?23, ?24, ?25, ?26, ?27, ?28, ?29)
ON CONFLICT(path) DO UPDATE SET
    media_id = excluded.media_id, folder = excluded.folder, size = excluded.size,
    modified_s = excluded.modified_s, added_s = excluded.added_s, title = excluded.title,
    artist = excluded.artist, album = excluded.album, album_artist = excluded.album_artist,
    genre = excluded.genre, track_number = excluded.track_number,
    disc_number = excluded.disc_number, year = excluded.year, duration_ms = excluded.duration_ms,
    bitrate_kbps = excluded.bitrate_kbps, sample_rate = excluded.sample_rate,
    artwork = excluded.artwork, tag_ok = excluded.tag_ok, album_key = excluded.album_key,
    artist_key = excluded.artist_key, title_sort = excluded.title_sort,
    artist_sort = excluded.artist_sort, album_sort = excluded.album_sort,
    search_key = excluded.search_key, rg_track_gain = excluded.rg_track_gain,
    rg_track_peak = excluded.rg_track_peak, rg_album_gain = excluded.rg_album_gain,
    rg_album_peak = excluded.rg_album_peak
RETURNING id
"#;

/// Ghi bảng `track_artists` (mỗi bài một dòng cho từng nghệ sĩ sau khi tách "feat.", ","…).
pub(crate) struct ArtistWriter<'c> {
    delete: rusqlite::CachedStatement<'c>,
    insert: rusqlite::CachedStatement<'c>,
}

impl<'c> ArtistWriter<'c> {
    pub(crate) fn new(conn: &'c rusqlite::Connection) -> Result<Self, CoreError> {
        Ok(Self {
            delete: conn.prepare_cached("DELETE FROM track_artists WHERE track_id = ?1")?,
            insert: conn.prepare_cached(
                "INSERT OR IGNORE INTO track_artists (track_id, name, key, sort_name) VALUES (?1, ?2, ?3, ?4)",
            )?,
        })
    }

    /// Ghi lại danh sách nghệ sĩ của bài; trả về khoá nghệ sĩ chính (rỗng = không rõ).
    pub(crate) fn write(&mut self, track_id: i64, artist: Option<&str>) -> Result<String, CoreError> {
        self.delete.execute([track_id])?;
        let names = artist.map(split_artists).unwrap_or_default();
        if names.is_empty() {
            self.insert.execute(params![track_id, Option::<String>::None, "", ""])?;
            return Ok(String::new());
        }
        for n in &names {
            self.insert.execute(params![track_id, n, fold(n), sort_key(n)])?;
        }
        Ok(fold(&names[0]))
    }
}


fn write_row(stmt: &mut rusqlite::CachedStatement<'_>, artists: &mut ArtistWriter<'_>, p: &Parsed) -> Result<(), CoreError> {
    let e = &p.entry;
    let m = p.meta.as_ref();
    let path = Path::new(&e.path);
    let file_stem = path
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| e.path.clone());
    let folder = path
        .parent()
        .map(|d| d.to_string_lossy().into_owned())
        .unwrap_or_default();

    // Tag → MediaStore → tên file (đã làm sạch). MediaStore đặt title = tên file khi không có tag.
    let tag_title = meaningful(m.and_then(|m| m.title.as_deref()))
        .or_else(|| meaningful(e.title.as_deref()))
        .filter(|t| *t != file_stem);
    let (title, filename_track) = match tag_title {
        Some(t) => (t, None),
        None => title_from_filename(&file_stem),
    };
    let track_number = m.and_then(|m| m.track_number).or(filename_track);
    let artist = meaningful(m.and_then(|m| m.artist.as_deref()))
        .or_else(|| meaningful(e.artist.as_deref()))
        .map(|a| dedupe_artists(&a));
    // Album chỉ lấy từ tag: MediaStore điền tên thư mục khi file không có tag album.
    let album = meaningful(m.and_then(|m| m.album.as_deref()));
    let album_artist = meaningful(m.and_then(|m| m.album_artist.as_deref())).map(|a| dedupe_artists(&a));
    let duration_ms = m.map(|m| m.duration_ms).filter(|d| *d > 0).unwrap_or(e.duration_ms);

    let key = album_key(album_artist.as_deref(), artist.as_deref(), album.as_deref());
    let artist_key = artist
        .as_deref()
        .and_then(|a| split_artists(a).into_iter().next())
        .map(|a| fold(&a))
        .unwrap_or_default();
    let search_key = fold(
        &[Some(title.as_str()), artist.as_deref(), album.as_deref(), album_artist.as_deref(), Some(&file_stem)]
            .iter()
            .flatten()
            .copied()
            .collect::<Vec<_>>()
            .join(" "),
    );

    let id: i64 = stmt.query_row(params![
        e.media_id,
        e.path,
        folder,
        e.size as i64,
        e.modified_s,
        e.added_s,
        title,
        artist,
        album,
        album_artist,
        meaningful(m.and_then(|m| m.genre.as_deref())),
        track_number,
        m.and_then(|m| m.disc_number),
        m.and_then(|m| m.year),
        duration_ms as i64,
        m.and_then(|m| m.bitrate_kbps),
        m.and_then(|m| m.sample_rate),
        p.artwork,
        m.is_some(),
        key,
        artist_key,
        sort_key(&title),
        sort_key(artist.as_deref().unwrap_or("")),
        sort_key(album.as_deref().unwrap_or("")),
        search_key,
        m.and_then(|m| m.rg_track_gain),
        m.and_then(|m| m.rg_track_peak),
        m.and_then(|m| m.rg_album_gain),
        m.and_then(|m| m.rg_album_peak),
    ], |r| r.get(0))?;
    artists.write(id, artist.as_deref())?;
    Ok(())
}
