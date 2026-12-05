//! musiccore — lõi thư viện nhạc offline.
//!
//! Phạm vi: quét/đọc tag, lưu SQLite, tìm kiếm. KHÔNG xử lý phát nhạc
//! (phát nhạc nằm ở Kotlin/Media3).

uniffi::setup_scaffolding!();

mod db;
mod error;
mod tags;
mod text;

pub use db::MusicLibrary;
pub use error::CoreError;
pub use tags::{read_track, scan_tags, ScanFailure, ScanReport, TrackMeta};
pub use text::{fold, fold_for_search};

/// Phiên bản lõi Rust — dùng để kiểm tra binding hoạt động.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
