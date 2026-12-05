//! musiccore — lõi thư viện nhạc offline.
//!
//! Phạm vi: quét/đọc tag, lưu SQLite, tìm kiếm. KHÔNG xử lý phát nhạc
//! (phát nhạc nằm ở Kotlin/Media3).

uniffi::setup_scaffolding!();

mod artwork;
mod clean;
mod collections;
mod db;
mod error;
mod lyrics;
mod queue;
mod sync;
mod tags;
mod text;

#[cfg(test)]
mod tests;

pub use collections::{M3uImport, PlaylistItem, PlaylistSummary};
pub use db::{AlbumSummary, ArtistSummary, FolderSummary, MusicLibrary, SearchResults, Track, TrackSort};
pub use error::CoreError;
pub use lyrics::{read_lyrics, LyricLine, Lyrics, LyricsSource};
pub use queue::QueueState;
pub use sync::{MediaStoreEntry, ScanListener, SyncReport};
pub use tags::{read_track, scan_tags, ScanFailure, ScanReport, TrackMeta};
pub use text::{fold, fold_for_search};

/// Phiên bản lõi Rust — dùng để kiểm tra binding hoạt động.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
