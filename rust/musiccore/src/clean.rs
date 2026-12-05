//! Làm sạch metadata "bẩn" hay gặp ở nhạc tải về: tag quảng cáo (NhacCuaTui.com, audio-joiner.com…),
//! nghệ sĩ lặp lại, và tên bài lấy từ tên file ("01 - Tên bài (320 Kbps)").

use crate::text::fold;

/// Tên miền/nguồn hay bị ghi vào tag thay cho thông tin thật (so sánh sau khi `fold`).
const JUNK_SOURCES: &[&str] = &[
    "nhaccuatui",
    "zingmp3",
    "zing mp3",
    "mp3.zing",
    "chiasenhac",
    "keeng",
    "nhacvn",
    "audio-joiner",
    "youtube",
    "soundcloud",
    "y2mate",
    "ytmp3",
];

/// Giá trị tag là quảng cáo/nguồn tải chứ không phải thông tin bài hát.
pub(crate) fn is_junk(value: &str) -> bool {
    let f = fold(value);
    if f.contains("://") || f.contains("www.") {
        return true;
    }
    if JUNK_SOURCES.iter().any(|j| f.contains(j)) {
        return true;
    }
    // Một "từ" có dạng tên miền: abc.com, xyz.vn…
    f.split_whitespace().any(|w| {
        let w = w.trim_matches(|c: char| !c.is_alphanumeric() && c != '.');
        [".com", ".net", ".org", ".vn", ".info"]
            .iter()
            .any(|tld| w.len() > tld.len() + 1 && w.ends_with(tld))
    })
}

/// Bỏ giá trị rỗng, `<unknown>` và tag quảng cáo.
pub(crate) fn meaningful(value: Option<&str>) -> Option<String> {
    value
        .map(str::trim)
        .filter(|v| !v.is_empty() && *v != "<unknown>" && !is_junk(v))
        .map(str::to_string)
}

/// "A, A, B, A; B" → "A, B". Giữ thứ tự xuất hiện đầu tiên, so sánh không phân biệt hoa/dấu.
/// Bỏ đuôi kênh YouTube khỏi từng tên: "TUNG DUONG OFFICIAL" → "TUNG DUONG", "X - Topic" → "X".
pub(crate) fn dedupe_artists(value: &str) -> String {
    let mut seen = Vec::<String>::new();
    let mut raw = Vec::<&str>::new();
    for part in value.split([',', ';', '/', '\0']).map(str::trim).filter(|p| !p.is_empty()) {
        let key = fold(part);
        // Bỏ trùng, và bỏ mảnh bị cắt cụt (tag dài bị cắt: "TUNG DUONG OF" khi đã có "TUNG DUONG OFFICIAL").
        if !seen.iter().any(|s| s.starts_with(&key)) {
            seen.push(key);
            raw.push(part);
        }
    }
    if raw.is_empty() {
        return strip_channel_suffix(value.trim()).to_string();
    }
    // Bỏ đuôi rồi bỏ trùng lần nữa ("A Official, A" → "A").
    let mut keys = Vec::<String>::new();
    let mut out = Vec::<&str>::new();
    for part in raw {
        let name = strip_channel_suffix(part);
        let key = fold(name);
        if !keys.contains(&key) {
            keys.push(key);
            out.push(name);
        }
    }
    out.join(", ")
}

/// Đuôi tên kênh tải nhạc hay dính vào tên nghệ sĩ (so sánh không phân biệt hoa thường).
const CHANNEL_SUFFIXES: &[&str] = &[" official channel", " official", " channel", " - topic", " vevo"];

/// Bỏ đuôi kênh; nếu bỏ xong không còn gì thì giữ nguyên.
pub(crate) fn strip_channel_suffix(name: &str) -> &str {
    let mut s = name.trim();
    loop {
        let before = s.len();
        for suf in CHANNEL_SUFFIXES {
            if s.len() > suf.len() && s.is_char_boundary(s.len() - suf.len()) {
                let (head, tail) = s.split_at(s.len() - suf.len());
                if tail.eq_ignore_ascii_case(suf) && !head.trim().is_empty() {
                    s = head.trim_end();
                }
            }
        }
        if s.len() == before {
            return s;
        }
    }
}

/// Tách chuỗi nghệ sĩ thành từng người: "A feat. B", "A ft B", "A x B", "A & B", "A, B", "A; B".
/// Giữ thứ tự, bỏ trùng (không phân biệt hoa/dấu). Không tách theo "/" (AC/DC).
pub(crate) fn split_artists(value: &str) -> Vec<String> {
    // Chuẩn hoá các từ nối về dấu phẩy, so khớp không phân biệt hoa thường trên chuỗi gốc.
    let lower = value.to_lowercase();
    let mut cuts: Vec<(usize, usize)> = Vec::new(); // (start, end) byte trong `value`
    for sep in [" feat. ", " feat ", " ft. ", " ft ", " featuring ", " x ", " & ", " vs. ", " vs "] {
        let mut from = 0;
        while let Some(i) = lower[from..].find(sep) {
            let start = from + i;
            cuts.push((start, start + sep.len()));
            from = start + sep.len();
        }
    }
    // Ngoặc kiểu "Bài (feat. B)" đã nằm ở tên bài, không ở đây; bỏ ngoặc thừa quanh tên.
    cuts.sort_unstable();
    let mut normalized = String::with_capacity(value.len());
    let mut pos = 0;
    for (start, end) in cuts {
        if start < pos {
            continue; // chồng lấn (vd " ft. " và " ft ")
        }
        // `to_lowercase` có thể đổi độ dài byte với vài ký tự hiếm → chỉ cắt khi là ranh giới hợp lệ.
        if !value.is_char_boundary(start) || !value.is_char_boundary(end) || end > value.len() {
            continue;
        }
        normalized.push_str(&value[pos..start]);
        normalized.push(',');
        pos = end;
    }
    normalized.push_str(&value[pos..]);

    let mut seen = Vec::<String>::new();
    let mut out = Vec::new();
    for part in normalized.split([',', ';', '\0']) {
        let name = part.trim().trim_matches(['(', ')']).trim();
        if name.is_empty() {
            continue;
        }
        let key = fold(name);
        if !seen.contains(&key) {
            seen.push(key);
            out.push(name.to_string());
        }
    }
    out
}

/// Tên bài + số thứ tự đoán từ tên file (không đuôi).
/// "03 - Tên bài (320 Kbps)" → ("Tên bài", Some(3)); "Bài - YouTube" → ("Bài", None).
pub(crate) fn title_from_filename(stem: &str) -> (String, Option<u32>) {
    let mut s = stem.replace('_', " ");
    s = collapse_spaces(&s);

    // Số thứ tự đầu tên: "03 - ", "3. ", "03) ".
    let mut track = None;
    let digits: String = s.chars().take_while(|c| c.is_ascii_digit()).collect();
    if (1..=3).contains(&digits.len()) {
        let rest = &s[digits.len()..];
        let after = rest.trim_start_matches([' ', '-', '.', ')', '–']);
        // Cần dấu phân cách thật (không chỉ khoảng trắng): "7 Years" là tên bài, không phải bài số 7.
        let had_separator = rest[..rest.len() - after.len()].contains(['-', '.', ')', '–']);
        if had_separator && after.chars().next().is_some_and(|c| !c.is_ascii_digit()) {
            track = digits.parse().ok();
            s = after.to_string();
        }
    }

    // Đuôi rác lặp lại tới khi không còn gì để bỏ.
    loop {
        let before = s.clone();
        s = strip_bracketed_junk(&s);
        let t = s.trim_end_matches([' ', '-', '–', '.']).to_string();
        s = t;
        for suffix in ["youtube", "mp3", "official", "lyrics", "audio"] {
            if let Some(stripped) = strip_suffix_word(&s, suffix) {
                s = stripped;
            }
        }
        // Hậu tố trình duyệt thêm khi tải trùng: "Bài (1)", "Bài-2".
        s = strip_duplicate_counter(&s);
        if s == before {
            break;
        }
    }
    let s = s.trim().to_string();
    if s.is_empty() {
        (stem.trim().to_string(), None)
    } else {
        (s, track)
    }
}

fn collapse_spaces(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Bỏ "(320 Kbps)", "[128kbps]", "(Official MV)", "(Lyrics)", "(Audio)" ở cuối.
fn strip_bracketed_junk(s: &str) -> String {
    let t = s.trim_end();
    let Some(close) = t.chars().last().filter(|c| *c == ')' || *c == ']') else {
        return t.to_string();
    };
    let open = if close == ')' { '(' } else { '[' };
    let Some(start) = t.rfind(open) else {
        return t.to_string();
    };
    let inner = fold(&t[start + 1..t.len() - 1]);
    let junk = inner.contains("kbps")
        || inner.starts_with("official")
        || inner.contains("lyric")
        || inner == "audio"
        || inner == "mv"
        || inner == "hd"
        || inner.contains("youtube");
    if junk {
        t[..start].trim_end().to_string()
    } else {
        t.to_string()
    }
}

/// Bỏ một từ đứng cuối sau dấu " - " hoặc khoảng trắng: "Bài - YouTube" → "Bài".
fn strip_suffix_word(s: &str, word: &str) -> Option<String> {
    let f = fold(s);
    if !f.ends_with(word) || f.len() == word.len() {
        return None;
    }
    // `fold` có thể đổi độ dài byte (bỏ dấu) → cắt theo số ký tự.
    let keep_chars = f.chars().count() - word.chars().count();
    let head: String = s.chars().take(keep_chars).collect();
    let last = head.chars().last()?;
    if last == ' ' || last == '-' {
        Some(head.trim_end_matches([' ', '-', '–']).to_string())
    } else {
        None
    }
}

fn strip_duplicate_counter(s: &str) -> String {
    let t = s.trim_end();
    // "Bài (1)"
    if let Some(inner) = t.strip_suffix(')').and_then(|x| x.rsplit_once(" (")) {
        if !inner.1.is_empty() && inner.1.len() <= 2 && inner.1.chars().all(|c| c.is_ascii_digit()) {
            return inner.0.to_string();
        }
    }
    // "Bài-2" (một chữ số, ngay sau chữ cái)
    let chars: Vec<char> = t.chars().collect();
    if chars.len() > 3 {
        let n = chars.len();
        if chars[n - 1].is_ascii_digit() && chars[n - 2] == '-' && chars[n - 3].is_alphabetic() {
            return chars[..n - 2].iter().collect();
        }
    }
    t.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_junk_tags() {
        assert!(is_junk("NhacCuaTui.Com"));
        assert!(is_junk("NhacCuaTui.com"));
        assert!(is_junk("Mix by audio-joiner.com"));
        assert!(is_junk("www.chiasenhac.vn"));
        assert!(is_junk("Zing MP3"));
        assert!(!is_junk("Brand Music 2024"));
        assert!(!is_junk("V.A"));
        assert!(!is_junk("Hà Nội Mùa Thu"));
        assert!(!is_junk("Mr. Siro"));
    }

    #[test]
    fn dedupes_repeated_artists() {
        assert_eq!(
            dedupe_artists("TUNG DUONG OFFICIAL, TUNG DUONG OFFICIAL, ROSÉ, ROSÉ, Tung Duong Official"),
            "TUNG DUONG, ROSÉ"
        );
        assert_eq!(dedupe_artists("TUNG DUONG OFFICIAL, ROSÉ, TUNG DUONG OF"), "TUNG DUONG, ROSÉ");
        // Tên ngắn đứng trước vẫn giữ: chỉ bỏ mảnh đứng sau là phần đầu của tên đã có.
        assert_eq!(dedupe_artists("Mỹ, Mỹ Tâm"), "Mỹ, Mỹ Tâm");
        assert_eq!(dedupe_artists("Đen Vâu"), "Đen Vâu");
        assert_eq!(dedupe_artists("Masew; Khoi Vu"), "Masew, Khoi Vu");
    }

    #[test]
    fn strips_channel_suffixes() {
        assert_eq!(dedupe_artists("TUNG DUONG OFFICIAL"), "TUNG DUONG");
        assert_eq!(dedupe_artists("Hà Anh Tuấn Official Channel"), "Hà Anh Tuấn");
        assert_eq!(dedupe_artists("Đen - Topic"), "Đen");
        assert_eq!(dedupe_artists("Mỹ Tâm Official, Mỹ Tâm"), "Mỹ Tâm");
        assert_eq!(dedupe_artists("TUNG DUONG OFFICIAL, TUNG DUONG OF"), "TUNG DUONG");
        // Không bỏ khi tên chỉ có đúng chữ đó, hoặc chữ nằm giữa tên.
        assert_eq!(dedupe_artists("Official"), "Official");
        assert_eq!(dedupe_artists("Channel Orange Band"), "Channel Orange Band");
        assert_eq!(dedupe_artists("Vevo"), "Vevo");
    }

    #[test]
    fn splits_multiple_artists() {
        assert_eq!(split_artists("Masew, Khoi Vu"), vec!["Masew", "Khoi Vu"]);
        assert_eq!(split_artists("Sơn Tùng M-TP feat. Snoop Dogg"), vec!["Sơn Tùng M-TP", "Snoop Dogg"]);
        assert_eq!(split_artists("Đen ft MIN"), vec!["Đen", "MIN"]);
        assert_eq!(split_artists("Masew x Bray x Phát Huy T4"), vec!["Masew", "Bray", "Phát Huy T4"]);
        assert_eq!(split_artists("Hồ Ngọc Hà & Noo Phước Thịnh"), vec!["Hồ Ngọc Hà", "Noo Phước Thịnh"]);
        assert_eq!(split_artists("Yong Anhh FT. Bé Minh"), vec!["Yong Anhh", "Bé Minh"]);
        assert_eq!(split_artists("A; B; a"), vec!["A", "B"]);
        // Không tách nhầm.
        assert_eq!(split_artists("AC/DC"), vec!["AC/DC"]);
        assert_eq!(split_artists("Lexie Liu"), vec!["Lexie Liu"]);
        assert_eq!(split_artists("Xuân Mai"), vec!["Xuân Mai"]);
        assert_eq!(split_artists("   "), Vec::<String>::new());
    }

    #[test]
    fn cleans_titles_from_filenames() {
        assert_eq!(
            title_from_filename("1 - Múa - Sáng hơn cả ánh trăng"),
            ("Múa - Sáng hơn cả ánh trăng".into(), Some(1))
        );
        assert_eq!(
            title_from_filename("13 - Bài Ca Tôm Cá - Yong Anhh ft. Bé Nguyễn Minh Chiến - OST Anh Thầy Ngôi Sao - YouTube"),
            ("Bài Ca Tôm Cá - Yong Anhh ft. Bé Nguyễn Minh Chiến - OST Anh Thầy Ngôi Sao".into(), Some(13))
        );
        assert_eq!(
            title_from_filename("9 - Dance mashup Trung Thu - (320 Kbps)"),
            ("Dance mashup Trung Thu".into(), Some(9))
        );
        assert_eq!(title_from_filename("14 - Ho ren len ray-1"), ("Ho ren len ray".into(), Some(14)));
        assert_eq!(
            title_from_filename("12 - BEAT Chuan LK LA CO + GIAI DIEU TU HAO - MP3"),
            ("BEAT Chuan LK LA CO + GIAI DIEU TU HAO".into(), Some(12))
        );
        assert_eq!(title_from_filename("6 - Bieu dien Trung Thu -"), ("Bieu dien Trung Thu".into(), Some(6)));
        assert_eq!(title_from_filename("Em Của Ngày Hôm Qua (1)"), ("Em Của Ngày Hôm Qua".into(), None));
        assert_eq!(title_from_filename("Lạc Trôi (Official MV)"), ("Lạc Trôi".into(), None));
        // Không đụng vào tên có số là một phần của tên bài.
        assert_eq!(title_from_filename("1989"), ("1989".into(), None));
        assert_eq!(title_from_filename("7 Years"), ("7 Years".into(), None));
        assert_eq!(title_from_filename("365 ngày"), ("365 ngày".into(), None));
        assert_eq!(title_from_filename("03. Hạ Trắng"), ("Hạ Trắng".into(), Some(3)));
    }
}
