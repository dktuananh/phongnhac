# Music App — hướng dẫn cho Claude

App nghe nhạc **offline**: chỉ quét và phát file nhạc có sẵn trên máy. Không streaming, không server,
không tải nhạc. Ưu tiên Android; iOS có thể làm sau và sẽ dùng lại lõi Rust. Một người phát triển cùng Claude.
Người dùng giao tiếp bằng tiếng Việt; chuỗi hiển thị trên UI viết tiếng Việt.

## Kiến trúc

- `android/app` — package `dev.musicapp`:
  - `MusicApp`/`AppContainer`: DI thủ công (không dùng Hilt). Lấy qua `context.appContainer`.
  - `data/MediaStoreScanner`: danh sách file từ MediaStore → `MediaStoreEntry`.
  - `data/LibraryRepository`: mọi lời gọi Rust (trên `Dispatchers.IO`), sync tăng dần, ContentObserver
    tự quét lại (debounce 1,5 s). UI quan sát `version` và truy vấn lại khi nó tăng.
  - `player/PlayerController`: bọc `MediaController`; `Track.toMediaItem()` (URI MediaStore + metadata từ tag Rust).
  - `ui/`: `MusicAppRoot` (quyền, NavHost, mini player), `library/` (4 tab), `detail/` (album/nghệ sĩ/thư mục).
- `android/playback` — `MusicService` (Media3 `MediaSessionService` + ExoPlayer), `PlayerConnection`.
  **Mọi thứ về phát nhạc nằm ở đây, bằng Kotlin/Media3. Không đưa phát nhạc vào Rust.**
- `android/core-rust` — module Android chứa `.so` và binding Kotlin sinh tự động (package `dev.musicapp.core`).
- `rust/musiccore` — lõi thư viện:
  - `sync.rs`: so `(path, size, mtime)` với DB, chỉ đọc tag file mới/đổi (song song, rayon), xoá file mất.
    File đọc tag lỗi vẫn được thêm bằng dữ liệu MediaStore.
  - `artwork.rs`: ảnh nhúng lưu một lần theo hash nội dung (`filesDir/artwork`), fallback cover.jpg/folder.jpg.
  - `db.rs`: SQLite (WAL). Album/nghệ sĩ/thư mục **không có bảng riêng** — GROUP BY trên `tracks`
    theo `album_key`/`artist_key`/`folder`. Sắp xếp theo cột `*_sort` (bỏ dấu + sắp xếp tự nhiên số).
  - `text.rs`: `fold` (bỏ dấu, `đ`→`d`) và `sort_key` (fold + đệm số).
  - Xuất API qua UniFFI proc-macro (`#[uniffi::export]`, `uniffi::Record`, `uniffi::Object`).
- `rust/uniffi-bindgen` — binary sinh binding.

Ranh giới Rust ↔ Kotlin giữ hẹp: Rust nhận đường dẫn/record, trả record. Không giữ đối tượng Android trong Rust.

## Lệnh

```powershell
# Test lõi Rust (chạy trên máy Windows)
cd rust; cargo test -p musiccore; cargo clippy -p musiccore -- -D warnings

# Sinh nhạc mẫu (WAV có tag tiếng Việt) rồi đẩy lên emulator/máy + quét lại MediaStore
cargo run -p musiccore --example make_fixtures -- <thư-mục-ra> 30
adb push <thư-mục-ra>\. /sdcard/Music/Phase0Test/
adb shell content call --uri content://media/ --method scan_volume --arg external_primary

# Build .so cho Android + sinh binding Kotlin (bắt buộc trước khi build Android, và sau mỗi lần đổi API Rust)
powershell -File scripts/build-rust.ps1

# Build/cài app (từ thư mục android/; Gradle chạy bằng JDK đi kèm Android Studio)
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew :app:installDebug
.\gradlew :app:installRelease   # để đo hiệu năng
```

## Quy ước

- Không sửa tay `android/core-rust/src/main/kotlin-generated/` và `jniLibs/` (đã gitignore, sinh lại bằng script).
- Đổi API Rust → chạy lại `build-rust.ps1` → sửa chỗ gọi bên Kotlin.
- Hàm Rust gọi từ Kotlin là blocking: luôn gọi trong `Dispatchers.IO`/`Default`, không gọi trên main thread
  (ngoại lệ: `foldForSearch`, `coreVersion` rất rẻ).
- Đổi schema SQLite: thêm migration mới theo `PRAGMA user_version` trong `db.rs`, không sửa `SCHEMA_V1`.
- Tìm kiếm luôn đi qua `fold()` (bỏ dấu, `đ`→`d`, chữ thường).
- Phiên bản thư viện khai báo tập trung trong `android/gradle/libs.versions.toml`.
- minSdk 26, compileSdk 37.2 (`release(37) { minorApiLevel = 2 }`), targetSdk 37, bytecode JVM 17.
- AGP 9 có Kotlin tích hợp: KHÔNG thêm plugin `org.jetbrains.kotlin.android`. Nguồn Kotlin thêm qua `kotlin.directories`.
- Không đặt tên type Rust trùng tên class JNA (vd `Library`, `Pointer`, `Structure`) — binding sẽ lỗi.
- Script build strip `.so` trong jniLibs; bản trong `rust/target` giữ symbol để uniffi-bindgen đọc.
- Thêm test Rust cho mọi logic mới trong `musiccore`; dùng `write_silent_wav` trong `tags.rs` để tạo file mẫu.

## Trạng thái

- Giai đoạn 0 (xong): nền móng Rust ↔ Kotlin, phát nền. Benchmark emulator: Rust 35 ms/file vs
  `MediaMetadataRetriever` 269 ms/file. MediaStore không đọc tag WAV → thông tin bài lấy từ tag Rust.
- Giai đoạn 1 (xong): sync tăng dần + tự quét lại, ảnh bìa, tab Bài hát (4 kiểu sắp xếp)/Album/Nghệ sĩ/Thư mục,
  màn chi tiết, mini player.
- Tiếp theo — Giai đoạn 2 (phát nhạc): màn hình Đang phát đầy đủ (seekbar), hàng đợi (xem/kéo thả/phát tiếp theo),
  xáo trộn/lặp, lưu & khôi phục hàng đợi + vị trí, hẹn giờ tắt.
- Còn nợ: cuộn nhanh A–Z, danh sách >10k bài nên phân trang (hiện tải hết một lần), tách nhiều nghệ sĩ ("feat.").
