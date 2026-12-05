//! Sinh album thử Giai đoạn 5 (gapless, ReplayGain, lời bài).
//!
//! cargo run -p musiccore --example make_sound_fixtures -- <thư-mục-ra>
//!
//! Thư mục "Thử âm thanh" gồm:
//! - "Liền mạch 1..3": một hợp âm kéo dài cắt thành 3 file, pha liên tục giữa các file.
//!   Phát liền nhau nếu nghe thấy "tách" hoặc khoảng lặng ở chỗ chuyển bài = không gapless.
//! - "To" (ReplayGain −12 dB) và "Nhỏ" (+0 dB, không tag): bật ReplayGain → hai bài nghe to gần bằng nhau.
//! - "Liền mạch 1" có file .lrc đồng bộ; "Liền mạch 2" có lời nhúng trong tag (không đồng bộ).

use std::f64::consts::TAU;
use std::io::Write;
use std::path::Path;

use lofty::config::WriteOptions;
use lofty::prelude::*;
use lofty::tag::{ItemKey, Tag, TagType};

const SR: u32 = 44_100;
const ALBUM: &str = "Thử âm thanh";
const ARTIST: &str = "Máy phát sóng";

/// Ghi WAV 16-bit mono, mẫu thứ `start`..`start+n` của tín hiệu `signal(i)`.
fn write_wav(path: &Path, start: u64, n: u64, signal: impl Fn(u64) -> f64) -> std::io::Result<()> {
    let data_len = (n * 2) as u32;
    let mut f = std::io::BufWriter::new(std::fs::File::create(path)?);
    f.write_all(b"RIFF")?;
    f.write_all(&(36 + data_len).to_le_bytes())?;
    f.write_all(b"WAVEfmt ")?;
    f.write_all(&16u32.to_le_bytes())?;
    f.write_all(&1u16.to_le_bytes())?;
    f.write_all(&1u16.to_le_bytes())?;
    f.write_all(&SR.to_le_bytes())?;
    f.write_all(&(SR * 2).to_le_bytes())?;
    f.write_all(&2u16.to_le_bytes())?;
    f.write_all(&16u16.to_le_bytes())?;
    f.write_all(b"data")?;
    f.write_all(&data_len.to_le_bytes())?;
    for i in start..start + n {
        let s = signal(i).clamp(-1.0, 1.0);
        f.write_all(&((s * i16::MAX as f64) as i16).to_le_bytes())?;
    }
    f.flush()
}

fn tag(path: &Path, title: &str, track: u32, extra: impl Fn(&mut Tag)) -> Result<(), Box<dyn std::error::Error>> {
    let mut file = lofty::read_from_path(path)?;
    let mut t = Tag::new(TagType::Id3v2);
    t.set_title(title.to_string());
    t.set_artist(ARTIST.to_string());
    t.set_album(ALBUM.to_string());
    t.set_track(track);
    extra(&mut t);
    file.insert_tag(t);
    file.save_to_path(path, WriteOptions::default())?;
    println!("{}", path.display());
    Ok(())
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let out = std::env::args().nth(1).ok_or("thiếu thư mục ra")?;
    let dir = Path::new(&out).join(ALBUM);
    std::fs::create_dir_all(&dir)?;

    // Hợp âm La trưởng, âm lượng nhịp chậm 0,5 Hz để dễ nghe chỗ đứt. Chỉ fade ở đầu bài 1 và cuối bài 3.
    let part = SR as u64 * 35; // > 30 s: mặc định app bỏ qua file ngắn hơn 30 s
    let total = part * 3;
    let chord = move |i: u64| {
        let t = i as f64 / SR as f64;
        let fade = ((i as f64).min((total - i) as f64) / (SR as f64 * 0.5)).min(1.0);
        let swell = 0.75 + 0.25 * (TAU * 0.5 * t).sin();
        let s = (TAU * 220.0 * t).sin() + (TAU * 277.18 * t).sin() * 0.7 + (TAU * 329.63 * t).sin() * 0.6;
        s * 0.2 * swell * fade
    };
    for k in 0..3u64 {
        let path = dir.join(format!("0{} - Liền mạch {}.wav", k + 1, k + 1));
        write_wav(&path, k * part, part, chord)?;
        tag(&path, &format!("Liền mạch {}", k + 1), k as u32 + 1, |t| {
            if k == 1 {
                t.insert_text(
                    ItemKey::Lyrics,
                    "Đây là lời nhúng trong tag\nKhông có thời gian nên hiện cả bài\n\nĐoạn hai\nHết".to_string(),
                );
            }
        })?;
        if k == 0 {
            // Một dòng mỗi 2 giây, khớp với nhịp âm lượng.
            let mut lrc = String::from("[ar:Máy phát sóng]\n[ti:Liền mạch 1]\n");
            let lines = ["Một", "Hai", "Ba", "Bốn — chữ có dấu: Đường đến ngày vinh quang", "Năm", "Sáu (sắp chuyển bài)"];
            for (j, l) in lines.iter().enumerate() {
                lrc.push_str(&format!("[00:{:02}.00]{l}\n", j * 2));
            }
            std::fs::write(dir.join("01 - Liền mạch 1.lrc"), lrc)?;
        }
    }

    // Bài to (gần full scale) có tag ReplayGain; bài nhỏ không tag (dùng mức mặc định −6 dB).
    let tone = |amp: f64| move |i: u64| (TAU * 440.0 * i as f64 / SR as f64).sin() * amp;
    let loud = dir.join("04 - To.wav");
    write_wav(&loud, 0, SR as u64 * 35, tone(0.9))?;
    tag(&loud, "To (ReplayGain −12 dB)", 4, |t| {
        t.insert_text(ItemKey::ReplayGainTrackGain, "-12.00 dB".to_string());
        t.insert_text(ItemKey::ReplayGainTrackPeak, "0.900000".to_string());
    })?;
    let quiet = dir.join("05 - Nhỏ.wav");
    write_wav(&quiet, 0, SR as u64 * 35, tone(0.45))?;
    tag(&quiet, "Nhỏ (không tag)", 5, |_| {})?;
    Ok(())
}
