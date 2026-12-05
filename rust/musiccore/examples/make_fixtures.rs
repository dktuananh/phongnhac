//! Sinh file nhạc mẫu (WAV sóng sine, có tag tiếng Việt) để thử app trên emulator.
//!
//! cargo run -p musiccore --example make_fixtures -- <thư-mục-ra> [số-file] [--tiny]
//!
//! `--tiny`: file siêu nhỏ (~31 KB: 31 s, 1 kHz, 8-bit) và mỗi 12 bài một album riêng, để thử
//! thư viện hàng chục nghìn bài mà không tốn nhiều dung lượng.

use std::f32::consts::TAU;
use std::io::Write;
use std::path::Path;

use lofty::config::WriteOptions;
use lofty::picture::{MimeType, Picture, PictureType};
use lofty::prelude::*;
use lofty::tag::{ItemKey, Tag, TagType};

const ARTISTS: &[&str] = &["Sơn Tùng M-TP", "Đen Vâu", "Mỹ Tâm", "Hà Anh Tuấn", "Vũ."];
const ALBUMS: &[&str] = &["Đường Đến Ngày Vinh Quang", "Hà Nội Mùa Thu", "Thanh Âm Đêm"];
const WORDS: &[&str] = &[
    "Bài", "Ca", "Mưa", "Nắng", "Đêm", "Phố", "Biển", "Gió", "Nhớ", "Xa", "Trăng", "Hoa",
];

fn write_wav(path: &Path, secs: u32, freq: f32, tiny: bool) -> std::io::Result<()> {
    let (sr, bytes) = if tiny { (1_000u32, 1u32) } else { (16_000u32, 2u32) };
    let n = sr * secs;
    let data_len = n * bytes;
    let mut f = std::io::BufWriter::new(std::fs::File::create(path)?);
    f.write_all(b"RIFF")?;
    f.write_all(&(36 + data_len).to_le_bytes())?;
    f.write_all(b"WAVEfmt ")?;
    f.write_all(&16u32.to_le_bytes())?;
    f.write_all(&1u16.to_le_bytes())?;
    f.write_all(&1u16.to_le_bytes())?;
    f.write_all(&sr.to_le_bytes())?;
    f.write_all(&(sr * bytes).to_le_bytes())?;
    f.write_all(&(bytes as u16).to_le_bytes())?;
    f.write_all(&(bytes as u16 * 8).to_le_bytes())?;
    f.write_all(b"data")?;
    f.write_all(&data_len.to_le_bytes())?;
    for i in 0..n {
        let t = i as f32 / sr as f32;
        let fade = (t.min(secs as f32 - t) * 4.0).min(1.0); // tránh tiếng "bụp" đầu/cuối
        let s = (TAU * freq * t).sin() * 0.25 * fade;
        if tiny {
            f.write_all(&[(128.0 + s * 127.0) as u8])?; // PCM 8-bit không dấu
        } else {
            f.write_all(&((s * i16::MAX as f32) as i16).to_le_bytes())?;
        }
    }
    f.flush()
}

/// Ảnh BMP 24-bit 256×256, dải màu theo `hue` — đủ để thử hiển thị ảnh bìa.
fn make_bmp(hue: u8, w: u32) -> Vec<u8> {
    let h = w;
    let row = w * 3; // w là bội của 4 → mỗi hàng đã căn 4 byte
    let data_len = row * h;
    let mut b = Vec::with_capacity(54 + data_len as usize);
    b.extend_from_slice(b"BM");
    b.extend_from_slice(&(54 + data_len).to_le_bytes());
    b.extend_from_slice(&0u32.to_le_bytes());
    b.extend_from_slice(&54u32.to_le_bytes());
    b.extend_from_slice(&40u32.to_le_bytes());
    b.extend_from_slice(&(w as i32).to_le_bytes());
    b.extend_from_slice(&(h as i32).to_le_bytes());
    b.extend_from_slice(&1u16.to_le_bytes());
    b.extend_from_slice(&24u16.to_le_bytes());
    b.extend_from_slice(&[0u8; 24]);
    for y in 0..h {
        for x in 0..w {
            let (x8, y8) = ((x * 256 / w) as u8, (y * 256 / h) as u8);
            let (r, g, bl) = match hue % 3 {
                0 => (x8, 60, y8),
                1 => (40, y8, x8),
                _ => (y8, x8, 80),
            };
            b.extend_from_slice(&[bl, g, r]);
        }
    }
    b
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = std::env::args().skip(1);
    let out = args.next().ok_or("thiếu thư mục ra")?;
    let mut count = 30usize;
    let mut tiny = false;
    for a in args {
        if a == "--tiny" {
            tiny = true;
        } else {
            count = a.parse()?;
        }
    }
    std::fs::create_dir_all(&out)?;

    let cover_size = if tiny { 32 } else { 256 };
    let covers: Vec<Vec<u8>> = (0..ALBUMS.len() as u8).map(|h| make_bmp(h, cover_size)).collect();

    for i in 0..count {
        let (artist, album_idx, album) = if tiny {
            let a = i / 12;
            let name = format!("{} {} {}", WORDS[a % WORDS.len()], WORDS[(a / WORDS.len()) % WORDS.len()], a + 1);
            (ARTISTS[a % ARTISTS.len()], a % ALBUMS.len(), name)
        } else {
            let idx = i % ALBUMS.len();
            (ARTISTS[i % ARTISTS.len()], idx, ALBUMS[idx].to_string())
        };
        let title = format!("{} {} {}", WORDS[i % WORDS.len()], WORDS[(i * 7 + 3) % WORDS.len()], i + 1);
        let dir = Path::new(&out).join(&album);
        std::fs::create_dir_all(&dir)?;
        let path = dir.join(format!("{:02} - {artist} - {title}.wav", i + 1));
        let secs = if tiny { 31 } else { 35 };
        write_wav(&path, secs, 220.0 * 2f32.powf((i % 12) as f32 / 12.0), tiny)?;

        let mut file = lofty::read_from_path(&path)?;
        for tag_type in [TagType::Id3v2, TagType::RiffInfo] {
            let mut tag = Tag::new(tag_type);
            tag.set_title(title.clone());
            tag.set_artist(artist.to_string());
            tag.set_album(album.clone());
            tag.set_genre("V-Pop".to_string());
            tag.set_track(if tiny { (i % 12 + 1) as u32 } else { (i / ALBUMS.len() + 1) as u32 });
            tag.insert_text(ItemKey::AlbumArtist, "Nhiều nghệ sĩ".to_string());
            // Album cuối không có ảnh bìa để thử hiển thị placeholder.
            if tag_type == TagType::Id3v2 && album_idx + 1 < ALBUMS.len() {
                tag.push_picture(Picture::new_unchecked(
                    PictureType::CoverFront,
                    Some(MimeType::Bmp),
                    None,
                    covers[album_idx].clone(),
                ));
            }
            file.insert_tag(tag);
        }
        file.save_to_path(&path, WriteOptions::default())?;
        if !tiny || i % 1000 == 999 {
            println!("{}", path.display());
        }
    }
    Ok(())
}
