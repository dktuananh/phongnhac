# Chính sách quyền riêng tư

*Cập nhật: 6/12/2026*

**Phòng nhạc** là trình phát nhạc offline: chỉ phát các file nhạc đã có sẵn trên thiết bị của bạn.

## Tóm tắt

- App **không thu thập, không gửi và không chia sẻ** dữ liệu nào của bạn.
- App **không có quyền truy cập Internet** (không khai báo quyền `INTERNET`). Không quảng cáo, không phân tích sử dụng, không báo lỗi tự động.
- Mọi dữ liệu app tạo ra nằm trên thiết bị của bạn.

## Quyền app sử dụng

| Quyền | Để làm gì |
|---|---|
| Đọc file âm thanh (`READ_MEDIA_AUDIO`; Android 12 trở xuống: `READ_EXTERNAL_STORAGE`) | Tìm và phát nhạc trên máy, đọc tag (tên bài, nghệ sĩ, ảnh bìa, lời bài). |
| Thư mục nhạc bạn tự chọn trong Cài đặt (không bắt buộc, Android 13+) | Chỉ đọc ảnh bìa (cover.jpg, folder.jpg) đặt cạnh nhạc trong thư mục đó. Bỏ chọn bất cứ lúc nào trong Cài đặt. |
| Thông báo (`POST_NOTIFICATIONS`) | Hiện điều khiển phát nhạc trên thanh thông báo và màn hình khoá. |
| Dịch vụ nền phát media (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`) | Tiếp tục phát khi tắt màn hình hoặc chuyển app. |

## Dữ liệu lưu trên thiết bị

- Danh sách bài hát và thông tin đọc từ tag, ảnh bìa trích từ file nhạc.
- Playlist, bài yêu thích, lịch sử nghe (để hiện "Nghe gần đây", "Nghe nhiều"), hàng đợi đang phát.
- Cài đặt (thư mục ẩn, độ dài tối thiểu, equalizer, tốc độ phát…).

Bạn có thể xoá lịch sử nghe trong Cài đặt của app, hoặc xoá toàn bộ dữ liệu bằng cách gỡ app hay
"Xoá dữ liệu" trong Cài đặt Android.

**Sao lưu:** nếu bạn bật sao lưu của Android, hệ thống có thể sao lưu playlist, yêu thích, lịch sử nghe và cài đặt
vào tài khoản Google của bạn (do Google thực hiện và mã hoá; app không gửi gì). Ảnh bìa không được sao lưu.

**Android Auto và các trình phát khác trên máy:** khi bạn kết nối, app cung cấp danh sách nhạc và ảnh bìa
cho chúng để hiển thị — dữ liệu chỉ đi giữa các app trên thiết bị (hoặc tới màn hình xe), không qua Internet.

## Trẻ em

App không thu thập dữ liệu của bất kỳ ai, kể cả trẻ em.

## Liên hệ

Email: dk.tuananh@gmail.com — mã nguồn và góp ý: https://github.com/dktuananh/phongnhac

---

# Privacy Policy (English)

*Last updated: December 6, 2026*

**Phòng nhạc** is an offline music player that only plays audio files already stored on your device.

- The app **does not collect, transmit or share** any of your data. It has **no Internet permission**,
  no ads, no analytics and no crash reporting.
- Permissions: read audio files (to find and play your music), notifications (playback controls),
  foreground media service and wake lock (keep playing with the screen off).
  Optionally (Android 13+), a music folder you pick in Settings: only to read cover images (cover.jpg, folder.jpg)
  stored next to your music. You can remove it in Settings at any time.
- Stored on your device only: the music library index and extracted cover art, playlists, favorites,
  play history, the playback queue and settings. Clear them in the app's settings, by clearing app data,
  or by uninstalling.
- If you enabled Android backup, Android may back up playlists, favorites, history and settings to your
  Google account (handled by Google). Cover art is not backed up.
- When you connect Android Auto or another media controller on your device, the app provides your music list
  and cover art to it for display; this stays on your device or car display.

Contact: dk.tuananh@gmail.com — source code and feedback: https://github.com/dktuananh/phongnhac
