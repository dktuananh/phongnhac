//! Lưu ảnh bìa: mỗi ảnh nhúng chỉ ghi ra đĩa MỘT lần (đặt tên theo hash nội dung),
//! nên cả album dùng chung một file. Không có ảnh nhúng thì tìm cover.jpg/folder.jpg cạnh file.

use std::fs;
use std::path::Path;

use crate::tags::EmbeddedPicture;

const FOLDER_COVERS: &[&str] = &[
    "cover.jpg", "Cover.jpg", "folder.jpg", "Folder.jpg", "front.jpg", "Front.jpg",
    "AlbumArt.jpg", "albumart.jpg", "cover.png", "Cover.png", "folder.png", "Folder.png",
];

/// Ghi ảnh nhúng vào `art_dir` (nếu chưa có) và trả về đường dẫn tuyệt đối.
pub(crate) fn store_embedded(art_dir: &Path, pic: &EmbeddedPicture) -> Option<String> {
    let hash = xxhash_rust::xxh3::xxh3_64(&pic.data);
    let target = art_dir.join(format!("{hash:016x}.{}", pic.ext));
    if !target.exists() {
        // Ghi ra file tạm rồi rename để luồng khác không đọc phải file ghi dở.
        let worker = rayon::current_thread_index().unwrap_or(usize::MAX);
        let tmp = art_dir.join(format!("{hash:016x}.{worker}.tmp"));
        fs::write(&tmp, &pic.data).ok()?;
        if fs::rename(&tmp, &target).is_err() {
            let _ = fs::remove_file(&tmp);
            if !target.exists() {
                return None;
            }
        }
    }
    Some(target.to_string_lossy().into_owned())
}

/// Ảnh bìa đặt cạnh file nhạc (cover.jpg, folder.jpg…).
pub(crate) fn folder_cover(dir: &Path) -> Option<String> {
    FOLDER_COVERS
        .iter()
        .map(|name| dir.join(name))
        .find(|p| p.is_file())
        .map(|p| p.to_string_lossy().into_owned())
}
