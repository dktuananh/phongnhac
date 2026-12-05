//! Test tích hợp: sync tăng dần, nhóm album/nghệ sĩ/thư mục, ảnh bìa.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::Arc;

use lofty::config::WriteOptions;
use lofty::picture::{MimeType, Picture, PictureType};
use lofty::prelude::*;
use lofty::tag::{ItemKey, Tag, TagType};

use crate::db::{MusicLibrary, TrackSort};
use crate::queue::QueueState;
use crate::sync::{MediaStoreEntry, ScanListener};

struct TestDir(PathBuf);

impl TestDir {
    fn new(name: &str) -> Self {
        let dir = std::env::temp_dir().join(format!("musiccore-it-{}-{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        Self(dir)
    }
    fn path(&self, rel: &str) -> PathBuf {
        self.0.join(rel)
    }
    fn library(&self) -> Arc<MusicLibrary> {
        MusicLibrary::open(self.path("lib.db").to_string_lossy().into_owned()).unwrap()
    }
    fn art_dir(&self) -> PathBuf {
        self.path("art")
    }
}

impl Drop for TestDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

struct Song<'a> {
    title: &'a str,
    artist: &'a str,
    album: Option<&'a str>,
    track: u32,
    picture: Option<&'a [u8]>,
}

fn write_song(path: &Path, song: &Song<'_>) {
    std::fs::create_dir_all(path.parent().unwrap()).unwrap();
    static SEQ: AtomicU32 = AtomicU32::new(0);
    let tmp_name = format!("tmp-song-{}", SEQ.fetch_add(1, Ordering::Relaxed));
    let wav = crate::tags::tests::write_silent_wav(&tmp_name, 1);
    std::fs::rename(&wav, path).unwrap();
    let mut file = lofty::read_from_path(path).unwrap();
    let mut tag = Tag::new(TagType::Id3v2);
    tag.set_title(song.title.to_string());
    tag.set_artist(song.artist.to_string());
    if let Some(album) = song.album {
        tag.set_album(album.to_string());
        tag.insert_text(ItemKey::AlbumArtist, song.artist.to_string());
    }
    tag.set_track(song.track);
    if let Some(data) = song.picture {
        tag.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Png),
            None,
            data.to_vec(),
        ));
    }
    file.insert_tag(tag);
    file.save_to_path(path, WriteOptions::default()).unwrap();
}

fn entry(id: i64, path: &Path, mtime: i64) -> MediaStoreEntry {
    MediaStoreEntry {
        media_id: id,
        path: path.to_string_lossy().into_owned(),
        size: std::fs::metadata(path).unwrap().len(),
        modified_s: mtime,
        added_s: 1_000 + id,
        duration_ms: 1_000,
        title: None,
        artist: None,
        album: None,
    }
}

#[derive(Default)]
struct CountingListener(AtomicU32);

impl ScanListener for CountingListener {
    fn on_progress(&self, done: u32, _total: u32) {
        self.0.store(done, Ordering::Relaxed);
    }
}

#[test]
fn sync_is_incremental() {
    let dir = TestDir::new("incremental");
    let lib = dir.library();
    let a = dir.path("Music/a.wav");
    let b = dir.path("Music/b.wav");
    write_song(&a, &Song { title: "A", artist: "X", album: Some("Al"), track: 1, picture: None });
    write_song(&b, &Song { title: "B", artist: "X", album: Some("Al"), track: 2, picture: None });

    let listener = CountingListener::default();
    let r1 = lib
        .sync_impl(vec![entry(1, &a, 10), entry(2, &b, 10)], &dir.art_dir(), Some(&listener))
        .unwrap();
    assert_eq!((r1.added, r1.updated, r1.removed, r1.unchanged), (2, 0, 0, 0));
    assert_eq!(listener.0.load(Ordering::Relaxed), 2);

    // Không đổi gì → không đọc lại file nào.
    let r2 = lib.sync_impl(vec![entry(1, &a, 10), entry(2, &b, 10)], &dir.art_dir(), None).unwrap();
    assert_eq!((r2.added, r2.updated, r2.removed, r2.unchanged), (0, 0, 0, 2));
    assert_eq!(r2.media_id_changed, 0);

    // MediaStore cấp id mới cho b (vd quét lại thẻ nhớ) → chỉ cập nhật id.
    let r2b = lib.sync_impl(vec![entry(1, &a, 10), entry(9, &b, 10)], &dir.art_dir(), None).unwrap();
    assert_eq!((r2b.updated, r2b.unchanged, r2b.media_id_changed), (0, 2, 1));

    // a đổi mtime + tag; b bị xoá.
    write_song(&a, &Song { title: "A mới", artist: "X", album: Some("Al"), track: 1, picture: None });
    let r3 = lib.sync_impl(vec![entry(1, &a, 20)], &dir.art_dir(), None).unwrap();
    assert_eq!((r3.added, r3.updated, r3.removed, r3.unchanged), (0, 1, 1, 0));
    let tracks = lib.tracks(TrackSort::Title).unwrap();
    assert_eq!(tracks.len(), 1);
    assert_eq!(tracks[0].title, "A mới");
}

#[test]
fn groups_albums_artists_and_folders() {
    let dir = TestDir::new("groups");
    let lib = dir.library();
    let files = [
        ("Music/Den/1.wav", Song { title: "Đi Theo Bóng Mặt Trời", artist: "Đen Vâu", album: Some("Dạo"), track: 2, picture: None }),
        ("Music/Den/2.wav", Song { title: "Bài Này Chill Phết", artist: "Đen Vâu", album: Some("Dạo"), track: 1, picture: None }),
        ("Music/MyTam/3.wav", Song { title: "Ước Gì", artist: "Mỹ Tâm", album: Some("Âm Thầm"), track: 1, picture: None }),
        ("Music/Loose/4.wav", Song { title: "Không Album", artist: "Mỹ Tâm", album: None, track: 1, picture: None }),
    ];
    let mut entries = Vec::new();
    for (i, (rel, song)) in files.iter().enumerate() {
        let p = dir.path(rel);
        write_song(&p, song);
        entries.push(entry(i as i64 + 1, &p, 1));
    }
    lib.sync_impl(entries, &dir.art_dir(), None).unwrap();

    // Album có tên xếp trước, theo thứ tự bỏ dấu: "Âm Thầm" (am) < "Dạo" (dao); album không tên ở cuối.
    let albums = lib.albums().unwrap();
    let titles: Vec<_> = albums.iter().map(|a| a.title.as_deref()).collect();
    assert_eq!(titles, vec![Some("Âm Thầm"), Some("Dạo"), None]);
    assert_eq!(albums[1].track_count, 2);
    assert_eq!(albums[1].artist.as_deref(), Some("Đen Vâu"));

    // Bài trong album sắp theo số track.
    let in_album = lib.album_tracks(albums[1].key.clone()).unwrap();
    assert_eq!(in_album[0].title, "Bài Này Chill Phết");

    // "Đen Vâu" (den) đứng trước "Mỹ Tâm" (my); Mỹ Tâm có 2 album (kể cả album trống).
    let artists = lib.artists().unwrap();
    assert_eq!(artists[0].name.as_deref(), Some("Đen Vâu"));
    assert_eq!((artists[1].album_count, artists[1].track_count), (2, 2));

    let folders = lib.folders().unwrap();
    assert_eq!(folders.iter().map(|f| f.name.as_str()).collect::<Vec<_>>(), vec!["Den", "Loose", "MyTam"]);
    assert_eq!(lib.folder_tracks(folders[0].path.clone()).unwrap().len(), 2);

    assert_eq!(lib.search("chill phet".into(), 10).unwrap().len(), 1);
}

#[test]
fn artwork_is_deduplicated_and_folder_cover_is_used() {
    let dir = TestDir::new("artwork");
    let lib = dir.library();
    let png = b"\x89PNG\r\n\x1a\nfake-image-bytes";
    let a = dir.path("Music/Al/a.wav");
    let b = dir.path("Music/Al/b.wav");
    let c = dir.path("Music/Other/c.wav");
    write_song(&a, &Song { title: "A", artist: "X", album: Some("Al"), track: 1, picture: Some(png) });
    write_song(&b, &Song { title: "B", artist: "X", album: Some("Al"), track: 2, picture: Some(png) });
    write_song(&c, &Song { title: "C", artist: "Y", album: Some("Other"), track: 1, picture: None });
    std::fs::write(dir.path("Music/Other/cover.jpg"), b"jpg").unwrap();

    lib.sync_impl(vec![entry(1, &a, 1), entry(2, &b, 1), entry(3, &c, 1)], &dir.art_dir(), None)
        .unwrap();
    let tracks = lib.tracks(TrackSort::Title).unwrap();
    let art_a = tracks[0].artwork.clone().unwrap();
    assert_eq!(tracks[1].artwork.as_deref(), Some(art_a.as_str()), "cùng ảnh → cùng file");
    assert!(art_a.ends_with(".png"));
    assert_eq!(std::fs::read(&art_a).unwrap(), png);
    assert!(tracks[2].artwork.as_deref().unwrap().ends_with("cover.jpg"));
    assert_eq!(std::fs::read_dir(dir.art_dir()).unwrap().count(), 1);
}

#[test]
fn queue_round_trip_skips_removed_tracks() {
    let dir = TestDir::new("queue");
    let lib = dir.library();
    assert_eq!(lib.load_queue().unwrap(), None);

    let paths: Vec<PathBuf> = (0..4).map(|i| dir.path(&format!("Music/{i}.wav"))).collect();
    for (i, p) in paths.iter().enumerate() {
        let title = format!("Bài {i}");
        write_song(p, &Song { title: &title, artist: "X", album: Some("Al"), track: i as u32 + 1, picture: None });
    }
    let entries: Vec<_> = paths.iter().enumerate().map(|(i, p)| entry(i as i64 + 1, p, 1)).collect();
    lib.sync_impl(entries.clone(), &dir.art_dir(), None).unwrap();
    let ids: Vec<i64> = lib.album_tracks(lib.albums().unwrap()[0].key.clone()).unwrap().iter().map(|t| t.id).collect();

    // Hàng đợi: [3, 0, 2, 1] (theo thứ tự bài), đang phát phần tử thứ 2 (bài 2) ở 42 s.
    let order = vec![ids[3], ids[0], ids[2], ids[1]];
    lib.save_queue(QueueState { track_ids: order.clone(), index: 2, position_ms: 42_000, shuffle: true, repeat_mode: 2 })
        .unwrap();
    let loaded = lib.load_queue().unwrap().unwrap();
    assert_eq!(loaded.track_ids, order);
    assert_eq!((loaded.index, loaded.position_ms, loaded.shuffle, loaded.repeat_mode), (2, 42_000, true, 2));

    lib.save_queue_position(3, 5_000).unwrap();
    assert_eq!(lib.load_queue().unwrap().unwrap().index, 3);
    let titles: Vec<String> = lib.tracks_by_ids(order.clone()).unwrap().into_iter().map(|t| t.title).collect();
    assert_eq!(titles, vec!["Bài 3", "Bài 0", "Bài 2", "Bài 1"]);

    // Xoá bài 0 (đứng trước) → index lùi 1, vẫn giữ vị trí.
    lib.save_queue_position(2, 42_000).unwrap();
    let without_0: Vec<_> = entries.iter().filter(|e| !e.path.ends_with("0.wav")).cloned().collect();
    lib.sync_impl(without_0.clone(), &dir.art_dir(), None).unwrap();
    let loaded = lib.load_queue().unwrap().unwrap();
    assert_eq!(loaded.track_ids, vec![ids[3], ids[2], ids[1]]);
    assert_eq!((loaded.index, loaded.position_ms), (1, 42_000));

    // Xoá chính bài đang phát (bài 2) → chuyển sang bài kế tiếp, vị trí về 0.
    let without_2: Vec<_> = without_0.into_iter().filter(|e| !e.path.ends_with("2.wav")).collect();
    lib.sync_impl(without_2, &dir.art_dir(), None).unwrap();
    let loaded = lib.load_queue().unwrap().unwrap();
    assert_eq!(loaded.track_ids, vec![ids[3], ids[1]]);
    assert_eq!((loaded.index, loaded.position_ms), (1, 0));
}

#[test]
fn unreadable_file_falls_back_to_mediastore_data() {
    let dir = TestDir::new("fallback");
    let lib = dir.library();
    let bad = dir.path("Music/hỏng.mp3");
    std::fs::create_dir_all(bad.parent().unwrap()).unwrap();
    std::fs::write(&bad, b"not audio").unwrap();
    let mut e = entry(7, &bad, 1);
    e.title = Some("Tựa từ MediaStore".into());
    e.artist = Some("<unknown>".into());
    e.duration_ms = 1234;

    let report = lib.sync_impl(vec![e], &dir.art_dir(), None).unwrap();
    assert_eq!((report.added, report.tag_failures), (1, 1));
    let t = &lib.tracks(TrackSort::Title).unwrap()[0];
    assert_eq!(t.title, "Tựa từ MediaStore");
    assert_eq!(t.artist, None);
    assert_eq!(t.duration_ms, 1234);
    assert_eq!(t.media_id, 7);
}

#[test]
fn cleans_junk_tags_and_filename_titles() {
    let dir = TestDir::new("junk");
    let lib = dir.library();

    // Bài có tag nhưng album là quảng cáo, nghệ sĩ lặp lại.
    let tagged = dir.path("Music/nct.wav");
    write_song(
        &tagged,
        &Song {
            title: "Ếch Ngoài Đáy Giếng",
            artist: "Phương Mỹ Chi, Phương Mỹ Chi, ROSÉ",
            album: Some("NhacCuaTui.com"),
            track: 0,
            picture: None,
        },
    );
    // File không đọc được tag, MediaStore chỉ có tên file.
    let bad = dir.path("Music/03 - Bài Ca Tôm Cá - YouTube (320 Kbps).mp3");
    std::fs::write(&bad, b"not audio").unwrap();
    let mut e = entry(2, &bad, 1);
    e.title = Some("03 - Bài Ca Tôm Cá - YouTube (320 Kbps)".into());

    lib.sync_impl(vec![entry(1, &tagged, 1), e], &dir.art_dir(), None).unwrap();
    let tracks = lib.tracks(TrackSort::Title).unwrap();

    let t = tracks.iter().find(|t| t.media_id == 1).unwrap();
    assert_eq!(t.album, None);
    assert_eq!(t.album_artist.as_deref(), Some("Phương Mỹ Chi, ROSÉ"));
    assert_eq!(t.artist.as_deref(), Some("Phương Mỹ Chi, ROSÉ"));

    let t = tracks.iter().find(|t| t.media_id == 2).unwrap();
    assert_eq!(t.title, "Bài Ca Tôm Cá");
    assert_eq!(t.track_number, Some(3));
}

/// Đo hiệu năng với thư viện lớn. Chạy tay:
/// `cargo test -p musiccore --release -- --ignored bench_large_library --nocapture`
/// (BENCH_TRACKS=20000 để đổi số bài).
#[test]
#[ignore]
fn bench_large_library() {
    use std::time::Instant;
    let n: usize = std::env::var("BENCH_TRACKS").ok().and_then(|v| v.parse().ok()).unwrap_or(20_000);
    let dir = TestDir::new("bench");
    let lib = dir.library();
    let artists = ["Sơn Tùng M-TP", "Mỹ Tâm", "Đen Vâu", "Hà Anh Tuấn", "Vũ.", "Hoàng Dũng", "Bích Phương"];
    let words = ["Nắng", "Mưa", "Gió", "Biển", "Trăng", "Hoa", "Đêm", "Phố", "Em", "Anh"];

    let t = Instant::now();
    let mut entries = Vec::with_capacity(n);
    for i in 0..n {
        let artist = artists[i % artists.len()];
        let album = format!("Album {} {}", words[(i / 12) % words.len()], i / 12);
        let path = dir.path(&format!("Music/{}/{album}/{:02} - bai {i}.wav", artist, i % 12 + 1));
        let title = format!("{} {} {i}", words[i % words.len()], words[(i / 7) % words.len()]);
        write_song(&path, &Song { title: &title, artist, album: Some(&album), track: (i % 12 + 1) as u32, picture: None });
        entries.push(entry(i as i64 + 1, &path, 1));
    }
    eprintln!("tạo {n} file: {:?}", t.elapsed());

    let t = Instant::now();
    let r = lib.sync_impl(entries.clone(), &dir.art_dir(), None).unwrap();
    eprintln!("sync lần đầu: {:?} (added={}, fail={})", t.elapsed(), r.added, r.tag_failures);
    let t = Instant::now();
    lib.sync_impl(entries, &dir.art_dir(), None).unwrap();
    eprintln!("sync không đổi: {:?}", t.elapsed());

    let time = |label: &str, f: &dyn Fn() -> usize| {
        let t = Instant::now();
        let rows = f();
        eprintln!("{label}: {:?} ({rows} dòng)", t.elapsed());
    };
    time("tracks(Title)", &|| lib.tracks(TrackSort::Title).unwrap().len());
    time("tracks(Artist)", &|| lib.tracks(TrackSort::Artist).unwrap().len());
    time("albums", &|| lib.albums().unwrap().len());
    time("artists", &|| lib.artists().unwrap().len());
    time("folders", &|| lib.folders().unwrap().len());
    time("search(\"nang\")", &|| lib.search("nang".into(), 200).unwrap().len());
    time("search(\"bien trang 1\")", &|| lib.search("bien trang 1".into(), 200).unwrap().len());
    let key = lib.albums().unwrap()[0].key.clone();
    time("album_tracks", &|| lib.album_tracks(key.clone()).unwrap().len());
    let artist_key = lib.artists().unwrap()[0].key.clone();
    time("artist_tracks", &|| lib.artist_tracks(artist_key.clone()).unwrap().len());
}

#[test]
fn unused_artwork_is_pruned() {
    let dir = TestDir::new("prune");
    let lib = dir.library();
    let a = dir.path("Music/A/a.wav");
    let b = dir.path("Music/B/b.wav");
    let (pa, pb) = (b"art-a".to_vec(), b"art-b".to_vec());
    write_song(&a, &Song { title: "A", artist: "X", album: Some("A"), track: 1, picture: Some(&pa) });
    write_song(&b, &Song { title: "B", artist: "Y", album: Some("B"), track: 1, picture: Some(&pb) });
    lib.sync_impl(vec![entry(1, &a, 1), entry(2, &b, 1)], &dir.art_dir(), None).unwrap();
    let count = || std::fs::read_dir(dir.art_dir()).unwrap().count();
    assert_eq!(count(), 2);

    // Một file tạm sót lại từ lần ghi dở cũng bị dọn.
    std::fs::write(dir.art_dir().join("dead.0.tmp"), b"x").unwrap();
    // b bị xoá → ảnh của b không còn ai dùng.
    lib.sync_impl(vec![entry(1, &a, 1)], &dir.art_dir(), None).unwrap();
    assert_eq!(count(), 1);
    let left = lib.tracks(TrackSort::Title).unwrap()[0].artwork.clone().unwrap();
    assert!(Path::new(&left).exists());
}
