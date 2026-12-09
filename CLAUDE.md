# Music App — hướng dẫn cho Claude

App nghe nhạc **offline** "Phòng nhạc" (`io.github.dktuananh.phongnhac`): chỉ quét và phát file nhạc có sẵn trên máy. Không streaming, không server,
không tải nhạc. Ưu tiên Android; iOS có thể làm sau và sẽ dùng lại lõi Rust. Một người phát triển cùng Claude.
Người dùng giao tiếp bằng tiếng Việt; chuỗi hiển thị trên UI viết tiếng Việt.

## Kiến trúc

- `android/app` — package `dev.musicapp`:
  - `MusicApp`/`AppContainer`: DI thủ công (không dùng Hilt). Lấy qua `context.appContainer`.
  - `data/MediaStoreScanner`: danh sách file từ MediaStore → `MediaStoreEntry`, lọc theo `ScanSettings`.
  - `data/LibrarySettings`: cài đặt quét (độ dài tối thiểu, thư mục ẩn) trong SharedPreferences; đổi → tự quét lại.
  - `data/LibraryRepository`: mọi lời gọi Rust (trên `Dispatchers.IO`), sync tăng dần, ContentObserver
    tự quét lại (debounce 1,5 s). UI quan sát `version` và truy vấn lại khi nó tăng — `version` chỉ tăng khi
    sync thật sự đổi gì (thư viện lớn: mỗi lần tải lại ~100 ms). Log `Library` (logcat): thời gian sync, truy vấn ≥ 16 ms.
    Playlist/yêu thích/lịch sử đổi → `collectionsVersion` tăng (không đụng `version`); `favoriteIds` là StateFlow.
  - `data/FolderCovers`: Android 13+ chỉ có quyền đọc file âm thanh → cover.jpg/folder.jpg thấy được nhưng không mở được
    (EACCES). Sau mỗi sync: ảnh ngoài không đọc được → `loadThumbnail` của bài (MediaStore đọc bằng quyền của nó)
    → `filesDir/artwork/folder-<sha1>.jpg` → `replace_artwork`. Không xin quyền ảnh (chính sách Play).
    Thứ tự: (1) SAF — người dùng chọn thư mục nhạc trong Cài đặt (`data/SafFolders`, quyền lưu lâu dài, URI trong
    `LibrarySettings.coverTrees`), chép nguyên file; (2) MediaStore `loadThumbnail` — trên Galaxy S24 FE (Android 17)
    chỉ nhận ảnh tên chứa "albumart" (emulator nhận cả cover.jpg). Không lấy được → artwork NULL; cấp quyền thư mục
    sau đó → `reread_artless(folder)` đọc lại tag các bài chưa có ảnh trong đó (giữ id).
  - `data/M3uFiles`: đọc/ghi `.m3u` qua SAF (UTF-8, fallback Windows-1252; suy ra thư mục chứa file với bộ nhớ trong).
  - `player/PlayerController`: bọc `MediaController`; `PlayerState` (hàng đợi theo thứ tự phát, xáo trộn/lặp,
    hẹn giờ đọc từ session extras), thao tác hàng đợi. `Track.toMediaItem()`: `mediaId` = id bài trong DB,
    URI MediaStore, metadata từ tag Rust, extras `album_key`/`artist_key`.
  - `player/LibraryQueueStore`: cài `QueueStore` + `PlayHistory` bằng lõi Rust; `MusicApp` cài `PlaybackHost` để service lấy nó.
  - `player/LibraryCatalog`: cây duyệt cho Android Auto (`MediaCatalog`): gốc 4 tab Playlist/Album/Nghệ sĩ/Bài hát.
    Mã mục bài = `"<mã danh sách>|<id bài>"` → chọn bài phát cả danh sách từ bài đó; hàng đợi vẫn dùng id bài.
    `data/ArtworkProvider` (`content://io.github.dktuananh.phongnhac.artwork/<đường dẫn>`, exported, chỉ đọc, chỉ ảnh trong
    `filesDir/artwork` hoặc cover.jpg/folder.jpg…) để Auto đọc ảnh bìa.
  - `AppShortcuts`: phím tắt "Phát ngẫu nhiên"/"Tiếp tục phát" (`res/xml/shortcuts.xml`, xử lý trong `MainActivity`).
  - `ui/`: `MusicAppRoot` (quyền, NavHost, `LocalTrackActions` cho menu ⋮ của bài), `player/MiniPlayer`
    (thanh tiến trình trong dải chạm 18 dp: chạm/kéo trên dải → tua tới điểm đó; chạm chỗ khác → Đang phát;
    nhấn giữ + kéo ngang → tua tương đối; thả tay mới seek),
    `library/` (5 tab: Bài hát, Playlist — kèm Yêu thích/Nghe gần đây/Nghe nhiều, Album, Nghệ sĩ, Thư mục; cột A–Z
    `components/FastScroller` khi ≥ 40 mục), `detail/` (`DetailSource`: album/nghệ sĩ/thư mục/playlist/3 danh sách tự động;
    playlist kéo thả, đổi tên, xuất .m3u8, xoá), `search/` (bài + album + nghệ sĩ), `components/PlaylistDialogs`,
    `player/` (Đang phát + nút tim/lời/âm thanh/tốc độ, Hàng đợi kéo thả — `sh.calvin.reorderable`, `LyricsScreen`:
    lời đồng bộ tự cuộn + chạm để tua), `settings/` (Cài đặt, xoá lịch sử, `SoundScreen`: tốc độ, ReplayGain, EQ).
- `android/playback` — `MusicService` (Media3 `MediaLibraryService` + ExoPlayer), `PlayerConnection`, `PlaybackHost`
  (interface `QueueStore`, `PlayHistory`, lệnh tuỳ chỉnh `PlaybackCommands`). Service lưu hàng đợi (debounce 400 ms + mỗi 15 s
  khi phát), khôi phục khi tạo lại và qua `onPlaybackResumption`, hẹn giờ tắt (phút + fade 5 s, hoặc hết bài), bỏ qua bài lỗi,
  ghi một lượt nghe khi bài đã phát thật 30 s (hoặc nửa bài nếu ngắn hơn 1 phút).
  Controller của notification KHÔNG có `COMMAND_GET_TIMELINE` → hàng đợi không được đẩy lên MediaSession của hệ thống
  (hàng đợi 10.000 bài làm tiến trình Bluetooth hết bộ nhớ, crash liên tục). Đừng bỏ chỗ này.
  `PlaybackSettings` (singleton, SharedPreferences "playback" + StateFlow, UI ghi / service đọc): tốc độ
  (`PlaybackParameters`, giữ cao độ), ReplayGain qua `player.volume` (≤ 1 nên gain dương bị chặn; giới hạn bởi peak;
  bài không tag −6 dB; nhân với `fadeFactor` của hẹn giờ), EQ `audiofx.Equalizer` trên `audioSessionId` — mô hình 5 dải
  riêng (60…14k Hz) nội suy theo log tần số sang dải của thiết bị. Tag ReplayGain đi qua extras của `MediaItem`.
  Android Auto: `MediaLibrarySession` lấy cây từ `PlaybackHost.catalog`; `onSetMediaItems`/`onAddMediaItems` đổi mục chỉ có
  mediaId/searchQuery (Auto, lệnh giọng nói; query rỗng = phát ngẫu nhiên tất cả) thành hàng đợi có URI. Auto không thấy
  hàng đợi (cùng lý do `COMMAND_GET_TIMELINE` ở trên). 5 bài lỗi liên tiếp → dừng, không nhảy qua cả hàng đợi.
  `NowPlayingWidget` (RemoteViews, màu Material You trên Android 12+): service cập nhật khi đổi bài/trạng thái và lưu
  trạng thái cuối. Nút ▶ gửi qua `MediaButtonReceiver` (khởi động được service đã chết); ⏮/⏭ gửi thẳng vào service —
  `MediaButtonReceiver` của Media3 bỏ qua mọi phím khác ▶.
  Module này không phụ thuộc Rust.
  **Mọi thứ về phát nhạc nằm ở đây, bằng Kotlin/Media3. Không đưa phát nhạc vào Rust.**
- `android/core-rust` — module Android chứa `.so` và binding Kotlin sinh tự động (package `dev.musicapp.core`).
- `rust/musiccore` — lõi thư viện:
  - `sync.rs`: so `(path, size, mtime)` với DB, chỉ đọc tag file mới/đổi (song song, rayon), xoá file mất.
    Danh sách MediaStore rỗng mà DB có bài → KHÔNG xoá gì (MediaStore chưa sẵn sàng/thẻ nhớ chưa gắn);
    cursor null → Kotlin báo lỗi thay vì danh sách rỗng.
    File đọc tag lỗi vẫn được thêm bằng dữ liệu MediaStore.
  - `artwork.rs`: ảnh nhúng lưu một lần theo hash nội dung (`filesDir/artwork`), fallback cover.jpg/folder.jpg.
    Sau sync có xoá/cập nhật thì `prune` xoá ảnh không còn bài nào dùng.
  - `clean.rs`: làm sạch metadata nhạc tải về — bỏ tag quảng cáo (NhacCuaTui.com, tên miền…), bỏ nghệ sĩ
    lặp/cắt cụt, đuôi kênh ("X OFFICIAL", " - Topic", "VEVO"), tên bài + số thứ tự từ tên file khi không có tag ("03 - Tên (320 Kbps)").
    `split_artists`: tách "feat."/"ft."/" x "/" & "/"vs."/","/";" (không tách "/" — "AC/DC").
  - `db.rs`: SQLite (WAL). Album/thư mục **không có bảng riêng** — GROUP BY trên `tracks` theo `album_key`/`folder`.
    Nghệ sĩ: bảng `track_artists` (mỗi bài một dòng cho từng nghệ sĩ đã tách; khoá "" = không rõ), sync ghi lại mỗi lần
    upsert. `tracks.artist_key` = nghệ sĩ chính; `album_key` dùng nghệ sĩ album hoặc nghệ sĩ chính ("A feat. B" cùng album
    với "A"). Sắp xếp theo cột `*_sort` (bỏ dấu + sắp xếp tự nhiên số). `search_all`: bài + album + nghệ sĩ.
  - `queue.rs`: bảng `queue_state`/`queue_items` (migration v4); `load_queue` bỏ bài đã mất khỏi thư viện.
  - `collections.rs` (migration v6): playlist, yêu thích, lượt nghe (`plays`), nhập/xuất m3u. Tham chiếu bài theo
    **đường dẫn**, không theo id → bài mất rồi quay lại (rút thẻ nhớ, quét lại) vẫn còn trong playlist; bài mất chỉ bị ẩn.
    Nhập m3u khớp: đường dẫn tuyệt đối → tương đối với thư mục file → tên file nếu duy nhất (không phân biệt dấu/hoa).
    v6 điền `track_artists` + tính lại khoá từ dữ liệu sẵn có (không cần quét lại).
  - Migration v5 không đổi schema: đặt `modified_s = -1` để sync sau đọc lại tag mà giữ id bài.
    Dùng cách này khi đổi logic đọc/làm sạch tag (đừng `DELETE FROM tracks`: mất id → mất hàng đợi đã lưu).
  - Migration v7: cột `rg_track_gain/peak`, `rg_album_gain/peak` + đọc lại tag (cách v5). 10.000 bài trên emulator: ~20 s, một lần.
  - `lyrics.rs`: `read_lyrics(path)` — `.lrc` cùng tên (không phân biệt hoa đuôi) rồi lời nhúng; UTF-8/UTF-16 BOM;
    nhiều mốc thời gian/dòng, `[offset:]`, `mm:ss:cc`. Đọc khi mở màn Lời, không lưu DB.
  - `text.rs`: `fold` (bỏ dấu, `đ`→`d`) và `sort_key` (fold + đệm số).
  - Xuất API qua UniFFI proc-macro (`#[uniffi::export]`, `uniffi::Record`, `uniffi::Object`).
- `rust/uniffi-bindgen` — binary sinh binding.
- `android/baselineprofile` — sinh Baseline Profile (`BaselineProfileGenerator`: mở app, cuộn danh sách bài, đổi tab,
  mở Đang phát) vào `app/src/release/generated/baselineProfiles/` (có commit) + `StartupBenchmark` đo khởi động lạnh.
  UiAutomator tìm phần tử Compose qua `testTag` (bật `testTagsAsResourceId` ở `MainActivity`). TTFD báo bằng
  `ReportDrawnWhen` khi danh sách bài đã tải.
- Sao lưu Android: sao lưu DB + cài đặt, loại `files/artwork/` (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`).
  Sau khi khôi phục, sync thấy ảnh bìa mất → đọc lại tag các bài đó (`invalidate_missing_artwork` trong `sync.rs`).

Ranh giới Rust ↔ Kotlin giữ hẹp: Rust nhận đường dẫn/record, trả record. Không giữ đối tượng Android trong Rust.

## Lệnh

```powershell
# Test lõi Rust (chạy trên máy Windows)
cd rust; cargo test -p musiccore; cargo clippy -p musiccore -- -D warnings

# Sinh nhạc mẫu (WAV có tag tiếng Việt) rồi đẩy lên emulator/máy + quét lại MediaStore
cargo run -p musiccore --example make_fixtures -- <thư-mục-ra> 30
# --tiny: file ~35 KB (1 kHz 8-bit), mỗi 12 bài một album — để thử 10.000+ bài (10k ≈ 350 MB)
cargo run -p musiccore --release --example make_fixtures -- <thư-mục-ra> 10000 --tiny
# Album "Thử âm thanh": 3 bài liền mạch (thử gapless bằng tai), bài có ReplayGain −12 dB, .lrc và lời nhúng
cargo run -p musiccore --example make_sound_fixtures -- <thư-mục-ra>
adb push <thư-mục-ra>\. /sdcard/Music/Phase0Test/
adb shell content call --uri content://media/ --method scan_volume --arg external_primary

# Benchmark lõi với thư viện lớn (mặc định 20.000 bài, ~5 phút vì phải tạo file)
cargo test -p musiccore --release -- --ignored bench_large_library --nocapture

# Build .so cho Android + sinh binding Kotlin (bắt buộc trước khi build Android, và sau mỗi lần đổi API Rust)
powershell -File scripts/build-rust.ps1

# Build/cài app (từ thư mục android/; Gradle chạy bằng JDK đi kèm Android Studio)
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew :app:installDebug
.\gradlew :app:installRelease   # để đo hiệu năng
# Sinh lại Baseline Profile sau khi đổi màn hình chính/khởi động (~10 phút, emulator có thư viện nhạc).
# Plugin cài bản release đè rồi GỠ app sau khi chạy → mất dữ liệu; đừng chạy trên máy thật đang dùng.
.\gradlew :app:generateBaselineProfile
# Đo khởi động (thư viện benchmark từ chối emulator; số trên emulator không đáng tin)
.\gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest
# Test duyệt thư viện kiểu Android Auto (emulator có thư viện). Thiếu cờ này AGP gỡ app sau test → mất dữ liệu + quyền.
$env:ANDROID_SERIAL = 'emulator-5554'
.\gradlew :app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
```

## Quy ước

- Không sửa tay `android/core-rust/src/main/kotlin-generated/` và `jniLibs/` (đã gitignore, sinh lại bằng script).
- Đổi API Rust → chạy lại `build-rust.ps1` → sửa chỗ gọi bên Kotlin.
- Hàm Rust gọi từ Kotlin là blocking: luôn gọi trong `Dispatchers.IO`/`Default`, không gọi trên main thread
  (ngoại lệ: `foldForSearch`, `coreVersion` rất rẻ).
- Đổi schema SQLite: thêm migration mới theo `PRAGMA user_version` trong `db.rs`, không sửa `SCHEMA_V1`.
- Tìm kiếm luôn đi qua `fold()` (bỏ dấu, `đ`→`d`, chữ thường).
- Phiên bản thư viện khai báo tập trung trong `android/gradle/libs.versions.toml`.
- Ký bản release: `android/keystore.properties` (không commit; mẫu `keystore.properties.example`). Thiếu file →
  ký bằng key debug kèm cảnh báo — bản đó KHÔNG đưa lên Play Store.
- Quyền: app không có `INTERNET`; `ACCESS_NETWORK_STATE` của ExoPlayer bị gỡ bằng `tools:node="remove"`.
  Thêm quyền mới → cập nhật `docs/privacy-policy.md` và mục An toàn dữ liệu trong `docs/play-store-listing.md`.
- CI: `.github/workflows/ci.yml` (Windows runner, dùng nguyên `build-rust.ps1`): test + clippy Rust, build app, unit test,
  lint (lỗi lint làm hỏng CI — vd. `ContentProvider.requireContext()` chỉ có từ API 30 từng gây crash Android 8–10).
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
- Giai đoạn 2 (xong): màn Đang phát (seekbar, xáo trộn/lặp), hàng đợi (kéo thả, xoá, phát tiếp theo/thêm vào hàng đợi),
  lưu & khôi phục hàng đợi + vị trí (kể cả sau force-stop), hẹn giờ tắt, menu ⋮ trên mỗi bài.
- Giai đoạn 3 (xong): thử máy thật Galaxy S24 FE (Android 17) với nhạc thật,
  làm sạch metadata, dọn ảnh bìa mồ côi, màn Cài đặt (độ dài tối thiểu, ẩn thư mục), cột A–Z.
  Số đo: máy thật mở lạnh 130–200 ms, sync ~5 ms/file mới. Emulator 10.000 bài: sync lần đầu 12,6 s,
  mở lại (không đổi) ~70 ms MediaStore + 14–50 ms Rust, tải toàn bộ bài 90–230 ms (gồm UniFFI).
  PC 20.000 bài: `tracks()` 65–110 ms, tìm kiếm 8–13 ms → chưa cần phân trang.
- Giai đoạn 4 (xong): tìm kiếm (bài/album/nghệ sĩ, 29 ms trên emulator 10.000 bài),
  playlist (kéo thả, nhập/xuất .m3u), Yêu thích/Nghe gần đây/Nghe nhiều, tách nhiều nghệ sĩ.
- Giai đoạn 5 (xong): ReplayGain theo bài/album, EQ 10 preset + tuỳ chỉnh, tốc độ phát,
  lời bài (.lrc/nhúng). Đã kiểm trên emulator (EQ gắn vào session, volume −6/−12 dB đúng, tốc độ 1,5)
  và nghe thử trên máy thật (gapless, EQ, ReplayGain ổn).
- Giai đoạn 6 (xong): mini player có thanh tiến trình + nhấn giữ kéo để tua, icon app
  thích ứng (lớp monochrome cho icon theo chủ đề), phím tắt, widget, Android Auto. Auto mới kiểm bằng `AutoBrowseTest`
  (MediaBrowser hệ thống trên emulator), chưa thử trên xe/DHU. File `--tiny` (1 kHz) không phát được trên emulator API 37.
- Giai đoạn 7 (đang làm; phần 1 đã merge vào main): ký release qua keystore.properties, gỡ `ACCESS_NETWORK_STATE`,
  Baseline Profile, CI (chạy được, ~8 phút), repo public github.com/dktuananh/phongnhac, sao lưu bỏ ảnh bìa + tự trích lại, bản nháp
  `docs/privacy-policy.md` + `docs/play-store-listing.md`. Đo khởi động trên emulator không thấy khác biệt
  (TTID ~410 ms, TTFD ~930 ms cả hai) — cần đo trên máy thật. Tên app: "Phòng nhạc" (Play Store: "Phòng Nhạc – Nghe nhạc offline"),
  applicationId `io.github.dktuananh.phongnhac` (namespace/package Kotlin vẫn `dev.musicapp`). Upload key: `../keys/phongnhac-upload.jks`
  (ngoài repo, bản release đã ký bằng nó). Chính sách: https://dktuananh.github.io/phongnhac/privacy-policy
  (GitHub Pages từ `docs/` trên main).
- Còn nợ: chưa đo độ mượt cuộn trên máy thật với thư viện lớn
  (emulator không đo jank đáng tin).
  Khi đang xáo trộn: "Phát tiếp theo" không chắc phát ngay sau (thứ tự xáo trộn của ExoPlayer), kéo thả bị tắt,
  thứ tự xáo trộn không được lưu (khôi phục sẽ xáo lại). Hàng đợi rất dài được dựng lại toàn bộ mỗi lần timeline đổi.
