//! Lời bài hát: file `.lrc` cạnh file nhạc (ưu tiên) hoặc lời nhúng trong tag (USLT, ©lyr, LYRICS).
//! Đọc khi mở màn Lời bài, không lưu vào DB.

use std::path::Path;

use lofty::prelude::*;
use lofty::tag::ItemKey;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LyricsSource {
    /// File `.lrc` cùng tên cạnh file nhạc.
    LrcFile,
    /// Lời nhúng trong tag.
    Embedded,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LyricLine {
    /// Thời điểm bắt đầu (ms); None với lời không đồng bộ.
    pub time_ms: Option<u64>,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Lyrics {
    pub source: LyricsSource,
    /// true: mọi dòng có thời điểm, đã sắp theo thời gian.
    pub synced: bool,
    pub lines: Vec<LyricLine>,
}

/// Lời bài của file nhạc `path`, hoặc None nếu không có.
#[uniffi::export]
pub fn read_lyrics(path: String) -> Option<Lyrics> {
    if let Some(text) = sidecar_lrc(Path::new(&path)) {
        if let Some(l) = parse_lyrics(&text, LyricsSource::LrcFile) {
            return Some(l);
        }
    }
    let tagged = lofty::read_from_path(&path).ok()?;
    let text = tagged
        .tags()
        .iter()
        .find_map(|t| t.get_string(&ItemKey::Lyrics).map(str::to_string))?;
    parse_lyrics(&text, LyricsSource::Embedded)
}

/// `Bài.mp3` → `Bài.lrc` (hoặc `.LRC`) trong cùng thư mục.
fn sidecar_lrc(audio: &Path) -> Option<String> {
    let stem = audio.file_stem()?.to_string_lossy().to_string();
    let dir = audio.parent()?;
    let direct = [dir.join(format!("{stem}.lrc")), dir.join(format!("{stem}.LRC"))]
        .into_iter()
        .find(|p| p.is_file());
    let found = direct.or_else(|| {
        // Hệ thống file phân biệt hoa thường: tìm "bài.Lrc"…
        std::fs::read_dir(dir).ok()?.flatten().map(|e| e.path()).find(|p| {
            p.file_stem().is_some_and(|s| s.to_string_lossy() == stem)
                && p.extension().is_some_and(|e| e.eq_ignore_ascii_case("lrc"))
        })
    })?;
    let bytes = std::fs::read(found).ok()?;
    Some(decode_text(&bytes))
}

/// UTF-8 (có/không BOM) hoặc UTF-16 có BOM; còn lại đọc UTF-8 thay ký tự lỗi.
pub(crate) fn decode_text(bytes: &[u8]) -> String {
    if let Some(rest) = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]) {
        return String::from_utf8_lossy(rest).into_owned();
    }
    let utf16 = |rest: &[u8], le: bool| {
        let units: Vec<u16> = rest
            .as_chunks::<2>()
            .0
            .iter()
            .map(|&c| if le { u16::from_le_bytes(c) } else { u16::from_be_bytes(c) })
            .collect();
        String::from_utf16_lossy(&units)
    };
    if let Some(rest) = bytes.strip_prefix(&[0xFF, 0xFE]) {
        return utf16(rest, true);
    }
    if let Some(rest) = bytes.strip_prefix(&[0xFE, 0xFF]) {
        return utf16(rest, false);
    }
    String::from_utf8_lossy(bytes).into_owned()
}

/// Phân tích lời: nếu có dòng dạng `[mm:ss.xx]` thì coi là LRC đồng bộ, ngược lại là lời thường.
pub(crate) fn parse_lyrics(text: &str, source: LyricsSource) -> Option<Lyrics> {
    let mut offset_ms: i64 = 0;
    let mut timed: Vec<(i64, String)> = Vec::new();
    let mut plain: Vec<String> = Vec::new();

    for raw in text.lines() {
        let line = raw.trim().trim_start_matches('\u{feff}');
        let (stamps, rest) = leading_tags(line);
        if stamps.is_empty() {
            plain.push(line.to_string());
            continue;
        }
        let mut times = Vec::new();
        for tag in stamps {
            if let Some(t) = parse_timestamp(tag) {
                times.push(t);
            } else if let Some(v) = tag.strip_prefix("offset:") {
                offset_ms = v.trim().parse().unwrap_or(0);
            }
            // Thẻ khác ([ar:], [ti:], [by:]…) bỏ qua.
        }
        for t in times {
            timed.push((t, rest.trim().to_string()));
        }
    }

    if !timed.is_empty() {
        // Thẻ [offset] dương = lời hiện sớm hơn.
        timed.sort_by_key(|(t, _)| *t);
        let lines = timed
            .into_iter()
            .map(|(t, text)| LyricLine { time_ms: Some((t - offset_ms).max(0) as u64), text })
            .collect();
        return Some(Lyrics { source, synced: true, lines });
    }

    // Lời thường: bỏ dòng trống ở đầu/cuối, gộp nhiều dòng trống liên tiếp.
    let mut lines: Vec<LyricLine> = Vec::new();
    for l in plain {
        if l.is_empty() && lines.last().is_none_or(|p| p.text.is_empty()) {
            continue;
        }
        lines.push(LyricLine { time_ms: None, text: l });
    }
    while lines.last().is_some_and(|l| l.text.is_empty()) {
        lines.pop();
    }
    if lines.is_empty() {
        None
    } else {
        Some(Lyrics { source, synced: false, lines })
    }
}

/// Tách các thẻ `[...]` ở đầu dòng: "[00:12.00][01:30.5]Lời" → (["00:12.00", "01:30.5"], "Lời").
fn leading_tags(line: &str) -> (Vec<&str>, &str) {
    let mut tags = Vec::new();
    let mut rest = line;
    while let Some(after) = rest.strip_prefix('[') {
        let Some(end) = after.find(']') else { break };
        tags.push(&after[..end]);
        rest = after[end + 1..].trim_start();
    }
    (tags, rest)
}

/// "mm:ss", "mm:ss.x", "mm:ss.xx", "mm:ss.xxx", "mm:ss:xx", "h:mm:ss.xx" → ms.
fn parse_timestamp(tag: &str) -> Option<i64> {
    let parts: Vec<&str> = tag.split(':').collect();
    if parts.len() < 2 || parts.len() > 3 || !parts.iter().all(|p| !p.is_empty()) {
        return None;
    }
    let digits = |s: &str| s.chars().all(|c| c.is_ascii_digit() || c == '.');
    if !parts.iter().all(|p| digits(p)) {
        return None;
    }
    match parts.as_slice() {
        [m, s] => Some(m.parse::<i64>().ok()? * 60_000 + frac_ms(s)?),
        // "mm:ss:cc" — vài trình tạo LRC dùng dấu hai chấm cho phần trăm giây.
        [m, s, c] if !s.contains('.') && !c.contains('.') && c.len() == 2 => {
            Some(m.parse::<i64>().ok()? * 60_000 + frac_ms(&format!("{s}.{c}"))?)
        }
        // "h:mm:ss.xx"
        [h, m, s] if !m.contains('.') => {
            Some(h.parse::<i64>().ok()? * 3_600_000 + m.parse::<i64>().ok()? * 60_000 + frac_ms(s)?)
        }
        _ => None,
    }
}

/// "12.5" → 12500, "07" → 7000.
fn frac_ms(sec: &str) -> Option<i64> {
    let (whole, frac) = sec.split_once('.').unwrap_or((sec, ""));
    let whole: i64 = whole.parse().ok()?;
    if whole >= 60 {
        return None;
    }
    let frac_ms = match frac.len() {
        0 => 0,
        1 => frac.parse::<i64>().ok()? * 100,
        2 => frac.parse::<i64>().ok()? * 10,
        _ => frac[..3].parse::<i64>().ok()?,
    };
    Some(whole * 1000 + frac_ms)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn times(l: &Lyrics) -> Vec<Option<u64>> {
        l.lines.iter().map(|l| l.time_ms).collect()
    }

    #[test]
    fn parses_synced_lrc() {
        let text = "[ar:Sơn Tùng M-TP]\n[ti:Nơi này có anh]\n\n[00:12.50]Em là ai từ đâu bước đến\n\
                    [01:02.3][00:30.00]Điệp khúc\n[00:45]\n[1:05.123]Hết";
        let l = parse_lyrics(text, LyricsSource::LrcFile).unwrap();
        assert!(l.synced);
        assert_eq!(times(&l), [Some(12_500), Some(30_000), Some(45_000), Some(62_300), Some(65_123)]);
        assert_eq!(l.lines[0].text, "Em là ai từ đâu bước đến");
        assert_eq!(l.lines[1].text, "Điệp khúc");
        assert_eq!(l.lines[2].text, ""); // dòng trống giữ để ngắt đoạn
    }

    #[test]
    fn applies_offset_and_odd_formats() {
        let l = parse_lyrics("[offset:500]\n[00:10.00]A\n[00:00.20]B\n[00:20:50]C", LyricsSource::LrcFile).unwrap();
        assert_eq!(times(&l), [Some(0), Some(9_500), Some(20_000)]);
    }

    #[test]
    fn plain_lyrics_are_unsynced() {
        let l = parse_lyrics("\n\nDòng một\nDòng hai\n\n\n\nĐoạn hai\n\n", LyricsSource::Embedded).unwrap();
        assert!(!l.synced);
        let texts: Vec<_> = l.lines.iter().map(|l| l.text.as_str()).collect();
        assert_eq!(texts, ["Dòng một", "Dòng hai", "", "Đoạn hai"]);
        assert!(parse_lyrics("  \n \n", LyricsSource::Embedded).is_none());
        // Ngoặc vuông không phải thời gian → lời thường.
        let l = parse_lyrics("[Điệp khúc]\nLa la", LyricsSource::Embedded).unwrap();
        assert!(!l.synced);
    }

    #[test]
    fn decodes_bom_variants() {
        assert_eq!(decode_text(&[0xEF, 0xBB, 0xBF, b'A']), "A");
        let mut le = vec![0xFF, 0xFE];
        for u in "Đen".encode_utf16() {
            le.extend_from_slice(&u.to_le_bytes());
        }
        assert_eq!(decode_text(&le), "Đen");
    }

    #[test]
    fn prefers_sidecar_then_embedded() {
        let dir = std::env::temp_dir().join(format!("musiccore-lyrics-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let wav = crate::tags::tests::write_silent_wav("lyrics", 1);
        let song = dir.join("Bài hát.wav");
        std::fs::rename(&wav, &song).unwrap();
        let path = song.to_string_lossy().to_string();

        assert_eq!(read_lyrics(path.clone()), None);

        // Lời nhúng.
        let mut file = lofty::read_from_path(&song).unwrap();
        let mut tag = lofty::tag::Tag::new(lofty::tag::TagType::Id3v2);
        tag.insert_text(ItemKey::Lyrics, "Lời nhúng\nDòng 2".into());
        file.insert_tag(tag);
        file.save_to_path(&song, lofty::config::WriteOptions::default()).unwrap();
        let l = read_lyrics(path.clone()).unwrap();
        assert_eq!(l.source, LyricsSource::Embedded);
        assert_eq!(l.lines.len(), 2);

        // File .lrc (đuôi viết hoa khác) thắng lời nhúng.
        std::fs::write(dir.join("Bài hát.Lrc"), "[00:01.00]Từ file lrc").unwrap();
        let l = read_lyrics(path).unwrap();
        assert_eq!(l.source, LyricsSource::LrcFile);
        assert!(l.synced);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
