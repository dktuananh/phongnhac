# Nội dung trang Play Store (bản nháp)

> Phần trong [ngoặc vuông] cần bạn quyết định. **applicationId** `io.github.dktuananh.phongnhac` đã chốt —
> không đổi được sau lần phát hành đầu.

## Tên app (tối đa 30 ký tự)

Phòng Nhạc – Nghe nhạc offline

(Tên hiển thị dưới icon trên máy: "Phòng nhạc". Phần "– Nghe nhạc offline" giúp tìm thấy và tránh nhầm với app phòng thu/karaoke.)

## Mô tả ngắn (tối đa 80 ký tự)

Nghe nhạc có sẵn trên máy: nhanh, gọn, không quảng cáo, không cần mạng.

## Mô tả đầy đủ (tối đa 4000 ký tự)

Phòng nhạc là trình nghe nhạc dành cho nhạc bạn đã có trên máy — không streaming, không tài khoản,
không quảng cáo, thậm chí không có quyền truy cập Internet.

**Thư viện gọn gàng, kể cả với hàng chục nghìn bài**
• Tự quét nhạc trên máy và cập nhật khi bạn thêm/xoá file.
• Xem theo Bài hát, Album, Nghệ sĩ, Thư mục; cuộn nhanh theo chữ cái.
• Tự làm sạch thông tin bài tải về: bỏ tên trang web quảng cáo trong tag, tách "feat."/"ft." thành từng nghệ sĩ.
• Tìm kiếm không cần gõ dấu: "son tung" ra "Sơn Tùng".

**Phát nhạc**
• Phát liền mạch (gapless) giữa các bài của một album.
• Cân bằng âm lượng ReplayGain theo bài hoặc theo album.
• Equalizer 10 kiểu sẵn và tuỳ chỉnh, chỉnh tốc độ phát giữ nguyên cao độ.
• Lời bài hát từ file .lrc hoặc lời nhúng, tự cuộn theo nhạc; chạm một dòng để tua tới đó.
• Hẹn giờ tắt (nhỏ dần cho dễ ngủ, hoặc dừng khi hết bài).
• Hàng đợi kéo thả; mở lại app vẫn tiếp tục đúng bài, đúng chỗ.

**Sắp xếp theo ý bạn**
• Playlist kéo thả, nhập/xuất file .m3u.
• Yêu thích, Nghe gần đây, Nghe nhiều.

**Ở khắp nơi**
• Android Auto, widget màn hình chính, điều khiển trên màn hình khoá và tai nghe Bluetooth.
• Phím tắt "Phát ngẫu nhiên" khi nhấn giữ icon.
• Màu giao diện theo hình nền (Material You), chế độ tối.

**Riêng tư**
Không thu thập dữ liệu. Không quảng cáo. Không cần mạng. Mọi thứ ở trên máy của bạn.

## Phân loại

- Danh mục: Nhạc & Âm thanh (Music & Audio).
- Thẻ: trình phát nhạc, offline.
- Phân loại nội dung (IARC): không có nội dung nhạy cảm → dự kiến "Mọi người"/PEGI 3.

## Mục "An toàn dữ liệu" (Data safety) — câu trả lời

- App có thu thập hoặc chia sẻ dữ liệu người dùng không? **Không.**
  (Dữ liệu chỉ xử lý trên thiết bị không tính là "thu thập". Sao lưu Android do Google thực hiện.)
- Mã hoá khi truyền: không áp dụng (không truyền dữ liệu).
- Yêu cầu xoá dữ liệu: người dùng tự xoá trong app / gỡ app.

## Quyền cần giải thích khi gửi duyệt

- `FOREGROUND_SERVICE_MEDIA_PLAYBACK`: phát nhạc nền (Play yêu cầu khai báo loại dịch vụ nền + video minh hoạ
  ngắn: phát nhạc → tắt màn hình → nhạc vẫn phát, có điều khiển trên notification).

## Hình ảnh cần chuẩn bị

- Icon 512×512 (từ icon thích ứng hiện có).
- Ảnh nổi bật (feature graphic) 1024×500.
- Ít nhất 2 ảnh chụp màn hình điện thoại (đề xuất: Thư viện, Đang phát, Lời bài, Equalizer, Widget, Android Auto).

## Chính sách quyền riêng tư

URL: https://dktuananh.github.io/phongnhac/privacy-policy (GitHub Pages, dựng từ `docs/` trên nhánh main —
sửa `docs/privacy-policy.md` rồi merge vào main là trang tự cập nhật).

## Liên hệ (email nhà phát triển trên Play Store)

dk.tuananh@gmail.com
