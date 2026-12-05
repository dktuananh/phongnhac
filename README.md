# Music App (offline)

App nghe nhạc offline cho Android: Kotlin + Jetpack Compose + Media3, lõi thư viện bằng Rust (UniFFI).

## Cài môi trường (Windows, làm một lần)

1. **Android Studio** (bản Stable mới nhất) → mở *SDK Manager*:
   - SDK Platforms: Android SDK Platform **37.2**
   - SDK Tools: **NDK (Side by side)**, Android SDK Command-line Tools
2. **Visual Studio Build Tools 2022** với workload *Desktop development with C++*
   (Rust trên Windows cần linker MSVC).
3. **Rust**: cài từ <https://rustup.rs>, rồi:

   ```powershell
   rustup target add aarch64-linux-android x86_64-linux-android
   cargo install cargo-ndk
   ```

4. Gradle wrapper (Gradle 9.9.3) đã có sẵn trong `android/`. Khi build bằng dòng lệnh, dùng JDK của Studio:

   ```powershell
   $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
   ```

## Build

```powershell
# 1. Test lõi Rust
cd rust
cargo test -p musiccore
cd ..

# 2. Build .so + binding Kotlin
powershell -File scripts/build-rust.ps1

# 3. Build/cài APK (hoặc mở android/ trong Android Studio → Run 'app')
cd android
.\gradlew.bat :app:installDebug      # hoặc :app:installRelease để đo hiệu năng
```

## Giai đoạn 0 — cần kiểm tra trên máy thật

Mở app → cấp quyền → lần lượt bấm:

1. **Quét MediaStore** — xem số bài và thời gian.
2. **Benchmark đọc tag** — so sánh ms/file giữa Rust (lofty, đa luồng) và `MediaMetadataRetriever`.
   Ghi lại số liệu; nên chạy bản **release** (`installRelease`) để số liệu sát thực tế.
3. **Ghi vào SQLite** — thời gian ghi toàn bộ thư viện.
4. Bấm một bài để phát → tắt màn hình, kiểm tra thông báo, màn hình khoá, nút tai nghe Bluetooth,
   rút tai nghe (phải tự dừng).
5. Gõ tìm kiếm không dấu (ví dụ `son tung`).

Tiêu chí qua Giai đoạn 0: binding Rust chạy trên máy thật; phát nền ổn định trên ít nhất 1 máy
Xiaomi/Oppo/Samsung; đọc tag Rust không chậm hơn Android và tỷ lệ file lỗi thấp.

## Cấu trúc

```
rust/musiccore/      lõi Rust: tags.rs (lofty), db.rs (SQLite), text.rs (bỏ dấu)
rust/uniffi-bindgen/ sinh binding Kotlin
android/app/         UI Compose + Phase0ViewModel
android/playback/    MusicService (Media3) + PlayerConnection
android/core-rust/   .so + binding (sinh tự động, gitignored)
scripts/             build-rust.ps1
```
