# Music App — hướng dẫn cho Claude

App nghe nhạc **offline**: chỉ quét và phát file nhạc có sẵn trên máy. Không streaming, không server,
không tải nhạc. Ưu tiên Android; iOS có thể làm sau và sẽ dùng lại lõi Rust. Một người phát triển cùng Claude.
Người dùng giao tiếp bằng tiếng Việt; chuỗi hiển thị trên UI viết tiếng Việt.

## Kiến trúc

- `android/app` — UI Jetpack Compose + ViewModel. Package `dev.musicapp`.
- `android/playback` — `MusicService` (Media3 `MediaSessionService` + ExoPlayer), `PlayerConnection`.
  **Mọi thứ về phát nhạc nằm ở đây, bằng Kotlin/Media3. Không đưa phát nhạc vào Rust.**
- `android/core-rust` — module Android chứa `.so` và binding Kotlin sinh tự động (package `dev.musicapp.core`).
- `rust/musiccore` — lõi thư viện: đọc tag (`lofty`), SQLite (`rusqlite` bundled), tìm kiếm bỏ dấu.
  Xuất API qua UniFFI proc-macro (`#[uniffi::export]`, `uniffi::Record`, `uniffi::Object`).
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

Giai đoạn 0 (nền móng): màn hình thử nghiệm `Phase0Screen` — quét MediaStore, benchmark đọc tag
Rust vs `MediaMetadataRetriever`, ghi SQLite, phát nhạc nền, tìm kiếm bỏ dấu.
Tiếp theo: Giai đoạn 1 — thư viện nhạc (quét tăng dần, ảnh bìa, tab Bài hát/Album/Nghệ sĩ/Thư mục).
