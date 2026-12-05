use std::borrow::Cow;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::time::Instant;

use lofty::picture::{MimeType, PictureType};
use lofty::prelude::*;
use lofty::tag::ItemKey;
use rayon::prelude::*;

/// Metadata của một bài, đọc trực tiếp từ file.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TrackMeta {
    pub path: String,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album: Option<String>,
    pub album_artist: Option<String>,
    pub genre: Option<String>,
    pub track_number: Option<u32>,
    pub disc_number: Option<u32>,
    pub year: Option<u32>,
    pub duration_ms: u64,
    pub bitrate_kbps: Option<u32>,
    pub sample_rate: Option<u32>,
    pub has_artwork: bool,
    /// ReplayGain (dB) và đỉnh (biên độ tuyến tính, 1.0 = full scale) — nếu file có tag.
    pub rg_track_gain: Option<f32>,
    pub rg_track_peak: Option<f32>,
    pub rg_album_gain: Option<f32>,
    pub rg_album_peak: Option<f32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ScanFailure {
    pub path: String,
    pub reason: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ScanReport {
    pub tracks: Vec<TrackMeta>,
    pub failures: Vec<ScanFailure>,
    pub elapsed_ms: u64,
    pub threads: u32,
}

fn clean(s: Option<Cow<'_, str>>) -> Option<String> {
    s.map(|v| v.trim().to_string()).filter(|v| !v.is_empty())
}

fn clean_str(s: Option<&str>) -> Option<String> {
    clean(s.map(Cow::Borrowed))
}

/// "-7.89 dB", "+1.2 dB", "-7,89" → số; bỏ giá trị vô lý.
pub(crate) fn parse_gain(s: &str) -> Option<f32> {
    let num: String = s
        .trim()
        .trim_end_matches(|c: char| c.is_alphabetic() || c.is_whitespace())
        .replace(',', ".");
    num.trim().parse::<f32>().ok().filter(|g| g.is_finite() && (-60.0..=60.0).contains(g))
}

/// "0.988547" → 0.988547; 0 hoặc âm coi như không có.
pub(crate) fn parse_peak(s: &str) -> Option<f32> {
    s.trim().replace(',', ".").parse::<f32>().ok().filter(|p| p.is_finite() && *p > 0.0 && *p < 100.0)
}

/// Ảnh bìa nhúng trong file: dữ liệu + đuôi file phù hợp.
pub(crate) struct EmbeddedPicture {
    pub data: Vec<u8>,
    pub ext: &'static str,
}

fn picture_ext(mime: Option<&MimeType>) -> &'static str {
    match mime {
        Some(MimeType::Png) => "png",
        Some(MimeType::Bmp) => "bmp",
        Some(MimeType::Gif) => "gif",
        Some(MimeType::Tiff) => "tiff",
        _ => "jpg",
    }
}

/// Đọc tag + thông số âm thanh của một file.
pub fn read_track(path: &str) -> Result<TrackMeta, String> {
    parse_file(path, false).map(|(meta, _)| meta)
}

/// Đọc tag; nếu `with_picture` thì lấy thêm ảnh bìa (ưu tiên Front Cover).
pub(crate) fn parse_file(
    path: &str,
    with_picture: bool,
) -> Result<(TrackMeta, Option<EmbeddedPicture>), String> {
    let tagged = lofty::read_from_path(path).map_err(|e| e.to_string())?;
    let props = tagged.properties();
    let tag = tagged.primary_tag().or_else(|| tagged.first_tag());

    let picture = if with_picture {
        tag.and_then(|t| {
            let pics = t.pictures();
            pics.iter()
                .find(|p| p.pic_type() == PictureType::CoverFront)
                .or_else(|| pics.first())
                .filter(|p| !p.data().is_empty())
                .map(|p| EmbeddedPicture {
                    data: p.data().to_vec(),
                    ext: picture_ext(p.mime_type()),
                })
        })
    } else {
        None
    };

    let meta = TrackMeta {
        path: path.to_string(),
        title: clean(tag.and_then(|t| t.title())),
        artist: clean(tag.and_then(|t| t.artist())),
        album: clean(tag.and_then(|t| t.album())),
        album_artist: clean_str(tag.and_then(|t| t.get_string(&ItemKey::AlbumArtist))),
        genre: clean(tag.and_then(|t| t.genre())),
        track_number: tag.and_then(|t| t.track()),
        disc_number: tag.and_then(|t| t.disk()),
        year: tag.and_then(|t| t.year()),
        duration_ms: props.duration().as_millis() as u64,
        bitrate_kbps: props.audio_bitrate(),
        sample_rate: props.sample_rate(),
        has_artwork: tag.is_some_and(|t| !t.pictures().is_empty()),
        rg_track_gain: tag.and_then(|t| t.get_string(&ItemKey::ReplayGainTrackGain)).and_then(parse_gain),
        rg_track_peak: tag.and_then(|t| t.get_string(&ItemKey::ReplayGainTrackPeak)).and_then(parse_peak),
        rg_album_gain: tag.and_then(|t| t.get_string(&ItemKey::ReplayGainAlbumGain)).and_then(parse_gain),
        rg_album_peak: tag.and_then(|t| t.get_string(&ItemKey::ReplayGainAlbumPeak)).and_then(parse_peak),
    };
    Ok((meta, picture))
}

/// Đọc tag song song cho nhiều file. File lỗi (kể cả panic trong parser)
/// được ghi vào `failures`, không làm hỏng cả lượt quét.
#[uniffi::export]
pub fn scan_tags(paths: Vec<String>) -> ScanReport {
    let start = Instant::now();
    let results: Vec<Result<TrackMeta, ScanFailure>> = paths
        .par_iter()
        .map(|p| {
            let outcome = catch_unwind(AssertUnwindSafe(|| read_track(p)))
                .unwrap_or_else(|_| Err("parser panic".to_string()));
            outcome.map_err(|reason| ScanFailure {
                path: p.clone(),
                reason,
            })
        })
        .collect();

    let mut tracks = Vec::with_capacity(results.len());
    let mut failures = Vec::new();
    for r in results {
        match r {
            Ok(t) => tracks.push(t),
            Err(f) => failures.push(f),
        }
    }

    ScanReport {
        tracks,
        failures,
        elapsed_ms: start.elapsed().as_millis() as u64,
        threads: rayon::current_num_threads() as u32,
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::io::Write;
    use std::path::PathBuf;

    /// Tạo file WAV PCM 16-bit mono toàn im lặng (không có tag).
    pub(crate) fn write_silent_wav(name: &str, secs: u32) -> PathBuf {
        let sample_rate = 8_000u32;
        let data_len = sample_rate * secs * 2;
        let mut bytes = Vec::with_capacity(44 + data_len as usize);
        bytes.extend_from_slice(b"RIFF");
        bytes.extend_from_slice(&(36 + data_len).to_le_bytes());
        bytes.extend_from_slice(b"WAVEfmt ");
        bytes.extend_from_slice(&16u32.to_le_bytes());
        bytes.extend_from_slice(&1u16.to_le_bytes()); // PCM
        bytes.extend_from_slice(&1u16.to_le_bytes()); // mono
        bytes.extend_from_slice(&sample_rate.to_le_bytes());
        bytes.extend_from_slice(&(sample_rate * 2).to_le_bytes()); // byte rate
        bytes.extend_from_slice(&2u16.to_le_bytes()); // block align
        bytes.extend_from_slice(&16u16.to_le_bytes()); // bits per sample
        bytes.extend_from_slice(b"data");
        bytes.extend_from_slice(&data_len.to_le_bytes());
        bytes.resize(44 + data_len as usize, 0);

        let path = std::env::temp_dir().join(format!("musiccore-{}-{name}.wav", std::process::id()));
        std::fs::File::create(&path).unwrap().write_all(&bytes).unwrap();
        path
    }

    #[test]
    fn parses_replaygain_values() {
        assert_eq!(parse_gain("-7.89 dB"), Some(-7.89));
        assert_eq!(parse_gain("+1.50 dB"), Some(1.5));
        assert_eq!(parse_gain("-3,2"), Some(-3.2));
        assert_eq!(parse_gain("abc"), None);
        assert_eq!(parse_gain("-999 dB"), None);
        assert_eq!(parse_peak("0.988547"), Some(0.988547));
        assert_eq!(parse_peak("0"), None);
    }

    #[test]
    fn reads_duration_from_wav() {
        let path = write_silent_wav("dur", 1);
        let meta = read_track(path.to_str().unwrap()).unwrap();
        assert!((990..=1010).contains(&meta.duration_ms), "duration = {}", meta.duration_ms);
        assert_eq!(meta.sample_rate, Some(8_000));
        assert_eq!(meta.title, None);
        assert!(!meta.has_artwork);
        std::fs::remove_file(path).ok();
    }

    #[test]
    fn scan_collects_failures_without_aborting() {
        let good = write_silent_wav("scan", 1);
        let report = scan_tags(vec![
            good.to_string_lossy().into_owned(),
            "/khong/ton/tai.mp3".to_string(),
        ]);
        assert_eq!(report.tracks.len(), 1);
        assert_eq!(report.failures.len(), 1);
        assert_eq!(report.failures[0].path, "/khong/ton/tai.mp3");
        std::fs::remove_file(good).ok();
    }
}
