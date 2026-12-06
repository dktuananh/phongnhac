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

#[test]
fn missing_artwork_is_extracted_again() {
    // Khôi phục từ bản sao lưu: DB còn, thư mục artwork thì không (bị loại khỏi sao lưu).
    let dir = TestDir::new("restore-art");
    let lib = dir.library();
    let a = dir.path("Music/A/a.wav");
    let b = dir.path("Music/B/b.wav");
    write_song(&a, &Song { title: "A", artist: "X", album: Some("A"), track: 1, picture: Some(b"art-a") });
    write_song(&b, &Song { title: "B", artist: "Y", album: Some("B"), track: 1, picture: None });
    let entries = vec![entry(1, &a, 1), entry(2, &b, 1)];
    lib.sync_impl(entries.clone(), &dir.art_dir(), None).unwrap();
    let id_a = lib.tracks(TrackSort::Title).unwrap()[0].id;

    std::fs::remove_dir_all(dir.art_dir()).unwrap();
    let r = lib.sync_impl(entries.clone(), &dir.art_dir(), None).unwrap();
    assert_eq!((r.updated, r.unchanged), (1, 1), "chỉ bài có ảnh được đọc lại");
    let t = &lib.tracks(TrackSort::Title).unwrap()[0];
    assert_eq!(t.id, id_a, "giữ id bài");
    assert_eq!(std::fs::read(t.artwork.as_ref().unwrap()).unwrap(), b"art-a");

    // Lần sau không còn gì để làm.
    let r = lib.sync_impl(entries, &dir.art_dir(), None).unwrap();
    assert_eq!((r.updated, r.unchanged), (0, 2));
}

#[test]
fn empty_mediastore_result_removes_nothing() {
    // MediaStore chưa sẵn sàng / thẻ nhớ chưa gắn → danh sách rỗng: không được xoá sạch thư viện.
    let dir = TestDir::new("empty-scan");
    let lib = dir.library();
    let a = dir.path("Music/A/a.wav");
    let b = dir.path("Music/A/b.wav");
    write_song(&a, &Song { title: "A", artist: "X", album: Some("A"), track: 1, picture: Some(b"art") });
    write_song(&b, &Song { title: "B", artist: "X", album: Some("A"), track: 2, picture: None });
    lib.sync_impl(vec![entry(1, &a, 1), entry(2, &b, 1)], &dir.art_dir(), None).unwrap();
    let ids: Vec<i64> = lib.tracks(TrackSort::Title).unwrap().iter().map(|t| t.id).collect();

    let r = lib.sync_impl(vec![], &dir.art_dir(), None).unwrap();
    assert_eq!(r.removed, 0);
    let after = lib.tracks(TrackSort::Title).unwrap();
    assert_eq!(after.iter().map(|t| t.id).collect::<Vec<_>>(), ids, "giữ nguyên bài và id");
    assert!(std::fs::metadata(after[0].artwork.as_ref().unwrap()).is_ok(), "ảnh bìa không bị dọn");

    // Danh sách không rỗng thì vẫn xoá bài mất như thường.
    let r = lib.sync_impl(vec![entry(1, &a, 1)], &dir.art_dir(), None).unwrap();
    assert_eq!(r.removed, 1);
}

#[test]
fn external_covers_can_be_replaced() {
    let dir = TestDir::new("external-covers");
    let lib = dir.library();
    let a = dir.path("Music/Al/a.wav");
    let b = dir.path("Music/Al/b.wav");
    let c = dir.path("Music/Emb/c.wav");
    write_song(&a, &Song { title: "A", artist: "X", album: Some("Al"), track: 1, picture: None });
    write_song(&b, &Song { title: "B", artist: "X", album: Some("Al"), track: 2, picture: None });
    write_song(&c, &Song { title: "C", artist: "Y", album: Some("Emb"), track: 1, picture: Some(b"emb") });
    let cover = dir.path("Music/Al/folder.jpg");
    std::fs::write(&cover, b"jpg").unwrap();
    lib.sync_impl(vec![entry(10, &a, 1), entry(11, &b, 1), entry(12, &c, 1)], &dir.art_dir(), None)
        .unwrap();

    let art_dir = dir.art_dir().to_string_lossy().into_owned();
    let covers = lib.external_covers(art_dir.clone()).unwrap();
    assert_eq!(covers.len(), 1, "ảnh nhúng (trong art_dir) không tính; mỗi ảnh ngoài một lần");
    assert_eq!(Path::new(&covers[0].path), cover.as_path());
    assert_eq!(covers[0].media_id, 10);

    let copy = dir.art_dir().join("folder-copy.jpg");
    std::fs::write(&copy, b"jpg").unwrap();
    let copy = copy.to_string_lossy().into_owned();
    assert_eq!(lib.replace_artwork(covers[0].path.clone(), Some(copy.clone())).unwrap(), 2);
    assert!(lib.external_covers(art_dir).unwrap().is_empty());
    let tracks = lib.tracks(TrackSort::Title).unwrap();
    assert_eq!(tracks[0].artwork.as_deref(), Some(copy.as_str()));

    // Sync sau (không đổi gì) giữ ảnh đã chuyển, và không dọn nó đi.
    let r = lib.sync_impl(vec![entry(10, &a, 1), entry(11, &b, 1), entry(12, &c, 1)], &dir.art_dir(), None)
        .unwrap();
    assert_eq!(r.unchanged, 3);
    assert_eq!(lib.tracks(TrackSort::Title).unwrap()[1].artwork.as_deref(), Some(copy.as_str()));
}

#[test]
fn reread_artless_finds_new_folder_cover() {
    // Người dùng cấp quyền thư mục (SAF) sau khi bài đã mất ảnh (MediaStore không tạo được ảnh → artwork NULL).
    let dir = TestDir::new("reread-artless");
    let lib = dir.library();
    let a = dir.path("Music/Al/a.wav");
    let sub = dir.path("Music/Al/CD2/b.wav");
    let other = dir.path("Music/Al2/c.wav"); // cùng tiền tố chuỗi "Music/Al" nhưng là thư mục khác
    for (p, t) in [(&a, "A"), (&sub, "B"), (&other, "C")] {
        write_song(p, &Song { title: t, artist: "X", album: Some(t), track: 1, picture: None });
    }
    let entries = vec![entry(1, &a, 1), entry(2, &sub, 1), entry(3, &other, 1)];
    lib.sync_impl(entries.clone(), &dir.art_dir(), None).unwrap();
    assert!(lib.tracks(TrackSort::Title).unwrap().iter().all(|t| t.artwork.is_none()));

    for d in ["Music/Al", "Music/Al/CD2", "Music/Al2"] {
        std::fs::write(dir.path(&format!("{d}/cover.jpg")), b"jpg").unwrap();
    }
    let folder = dir.path("Music/Al").to_string_lossy().into_owned();
    assert_eq!(lib.reread_artless(folder + "/").unwrap(), 2, "thư mục và thư mục con, không gồm Al2");
    let id_a = lib.tracks(TrackSort::Title).unwrap()[0].id;

    let r = lib.sync_impl(entries, &dir.art_dir(), None).unwrap();
    assert_eq!((r.updated, r.unchanged), (2, 1));
    let tracks = lib.tracks(TrackSort::Title).unwrap();
    assert_eq!(tracks[0].id, id_a, "giữ id bài");
    assert!(tracks[0].artwork.as_deref().unwrap().ends_with("cover.jpg"));
    assert!(tracks[1].artwork.is_some());
    assert!(tracks[2].artwork.is_none(), "Al2 không được đọc lại");
}

/// Thư viện nhỏ 4 bài để thử playlist/yêu thích/lịch sử. Trả về (thư mục, thư viện, id theo tên bài).
fn small_library(name: &str) -> (TestDir, Arc<MusicLibrary>, std::collections::HashMap<String, i64>) {
    let dir = TestDir::new(name);
    let lib = dir.library();
    let songs = [
        ("Music/A/01 Một.wav", "Một", "Sơn Tùng M-TP feat. Snoop Dogg", Some("Album A")),
        ("Music/A/02 Hai.wav", "Hai", "Sơn Tùng M-TP", Some("Album A")),
        ("Music/B/Ba.wav", "Ba", "Đen ft MIN", Some("Bài Hát Hay")),
        ("Music/B/Bốn.wav", "Bốn", "", None),
    ];
    let mut entries = Vec::new();
    for (i, (rel, title, artist, album)) in songs.iter().enumerate() {
        let p = dir.path(rel);
        write_song(&p, &Song { title, artist, album: *album, track: 0, picture: None });
        entries.push(entry(i as i64 + 1, &p, 1));
    }
    lib.sync_impl(entries, &dir.art_dir(), None).unwrap();
    let ids = lib.tracks(TrackSort::Title).unwrap().into_iter().map(|t| (t.title, t.id)).collect();
    (dir, lib, ids)
}

#[test]
fn artists_are_split_into_separate_entries() {
    let (_dir, lib, ids) = small_library("split");
    let artists = lib.artists().unwrap();
    let names: Vec<_> = artists.iter().map(|a| a.name.clone()).collect();
    assert_eq!(
        names,
        vec![Some("Đen".into()), Some("MIN".into()), Some("Snoop Dogg".into()), Some("Sơn Tùng M-TP".into()), None]
    );
    let son_tung = artists.iter().find(|a| a.name.as_deref() == Some("Sơn Tùng M-TP")).unwrap();
    assert_eq!(son_tung.track_count, 2);
    assert_eq!(lib.artist_tracks(son_tung.key.clone()).unwrap().len(), 2);
    let snoop = artists.iter().find(|a| a.name.as_deref() == Some("Snoop Dogg")).unwrap();
    assert_eq!(lib.artist_tracks(snoop.key.clone()).unwrap()[0].id, ids["Một"]);
    assert_eq!(lib.artist_name(snoop.key.clone()).unwrap().as_deref(), Some("Snoop Dogg"));
    assert_eq!(lib.artist_name("khong-co".into()).unwrap(), None);
    // artist_key của bài = nghệ sĩ chính → "Đi tới nghệ sĩ" mở đúng trang.
    let mot = lib.tracks_by_ids(vec![ids["Một"]]).unwrap();
    assert_eq!(mot[0].artist_key, son_tung.key);
    assert_eq!(mot[0].artist.as_deref(), Some("Sơn Tùng M-TP feat. Snoop Dogg"));
}

#[test]
fn search_all_finds_tracks_albums_and_artists() {
    let (_dir, lib, _ids) = small_library("search_all");
    let r = lib.search_all("son tung".into(), 20).unwrap();
    assert_eq!(r.tracks.len(), 2);
    assert_eq!(r.artists.len(), 1);
    assert_eq!(r.albums.len(), 1); // Album A (nghệ sĩ album = Sơn Tùng)
    let r = lib.search_all("bai hat".into(), 20).unwrap();
    assert_eq!(r.albums.len(), 1);
    assert_eq!(r.albums[0].title.as_deref(), Some("Bài Hát Hay"));
    assert!(r.artists.is_empty());
    let r = lib.search_all("min".into(), 20).unwrap();
    assert_eq!(r.artists[0].name.as_deref(), Some("MIN"));
    assert!(lib.search_all("  ".into(), 20).unwrap().tracks.is_empty());
}

#[test]
fn playlists_add_move_remove_and_survive_rescan() {
    let (dir, lib, ids) = small_library("playlists");
    let id = lib.create_playlist("  Chạy bộ ".into()).unwrap();
    assert_eq!(lib.add_to_playlist(id, vec![ids["Ba"], ids["Một"], ids["Ba"]]).unwrap(), 2);
    assert_eq!(lib.add_to_playlist(id, vec![ids["Một"], ids["Hai"]]).unwrap(), 1);
    let titles = |lib: &MusicLibrary| -> Vec<String> {
        lib.playlist_items(id).unwrap().into_iter().map(|i| i.track.title).collect()
    };
    assert_eq!(titles(&lib), ["Ba", "Một", "Hai"]);
    lib.move_in_playlist(id, 2, 0).unwrap();
    assert_eq!(titles(&lib), ["Hai", "Ba", "Một"]);
    lib.remove_from_playlist(id, 1).unwrap();
    assert_eq!(titles(&lib), ["Hai", "Một"]);

    let summary = &lib.playlists().unwrap()[0];
    assert_eq!(summary.name, "Chạy bộ");
    assert_eq!(summary.track_count, 2);

    // Bài "Hai" biến mất (thẻ nhớ rút ra) rồi quay lại với id mới: playlist vẫn giữ.
    let all: Vec<_> = lib.tracks(TrackSort::Title).unwrap();
    let keep: Vec<_> = all
        .iter()
        .filter(|t| t.title != "Hai")
        .map(|t| entry(t.media_id, Path::new(&t.path), 1))
        .collect();
    lib.sync_impl(keep.clone(), &dir.art_dir(), None).unwrap();
    assert_eq!(titles(&lib), ["Một"]);
    assert_eq!(lib.playlists().unwrap()[0].track_count, 1);
    let hai = all.iter().find(|t| t.title == "Hai").unwrap();
    let mut back = keep;
    back.push(entry(99, Path::new(&hai.path), 1));
    lib.sync_impl(back, &dir.art_dir(), None).unwrap();
    assert_eq!(titles(&lib), ["Hai", "Một"]);

    lib.rename_playlist(id, "Đi bộ".into()).unwrap();
    assert_eq!(lib.playlists().unwrap()[0].name, "Đi bộ");
    lib.delete_playlist(id).unwrap();
    assert!(lib.playlists().unwrap().is_empty());
}

#[test]
fn favorites_and_play_history() {
    let (_dir, lib, ids) = small_library("history");
    lib.set_favorite(ids["Hai"], true).unwrap();
    lib.set_favorite(ids["Ba"], true).unwrap();
    lib.set_favorite(ids["Ba"], true).unwrap();
    lib.set_favorite(ids["Hai"], false).unwrap();
    assert_eq!(lib.favorite_ids().unwrap(), vec![ids["Ba"]]);
    assert_eq!(lib.favorite_tracks().unwrap()[0].title, "Ba");

    for t in ["Một", "Ba", "Một", "Hai", "Một", "Ba"] {
        lib.record_play(ids[t]).unwrap();
    }
    let recent: Vec<_> = lib.recent_tracks(10).unwrap().into_iter().map(|t| t.title).collect();
    assert_eq!(recent, ["Ba", "Một", "Hai"]);
    let most: Vec<_> = lib.most_played(10).unwrap().into_iter().map(|t| t.title).collect();
    assert_eq!(most, ["Một", "Ba"]); // "Hai" mới nghe 1 lần
    assert_eq!(lib.play_count(ids["Một"]).unwrap(), 3);
    lib.clear_history().unwrap();
    assert!(lib.recent_tracks(10).unwrap().is_empty());
}

#[test]
fn m3u_export_and_import() {
    let (dir, lib, ids) = small_library("m3u");
    let id = lib.create_playlist("Gốc".into()).unwrap();
    lib.add_to_playlist(id, vec![ids["Ba"], ids["Một"]]).unwrap();
    let text = lib.export_m3u(id).unwrap();
    assert!(text.starts_with("#EXTM3U\n#EXTINF:"));
    assert!(text.contains(",Đen ft MIN - Ba\n"));

    // Nhập lại: đường dẫn tuyệt đối khớp ngay.
    let r = lib.import_m3u("Bản sao".into(), text, String::new()).unwrap();
    assert_eq!(r.matched, 2);
    assert!(r.missing.is_empty());

    // File từ máy khác: đường dẫn tương đối, kiểu Windows, tên file, và một dòng không có.
    let base = dir.path("Music").to_string_lossy().replace('\\', "/");
    let foreign = "\u{feff}#EXTM3U\r\nB\\Ba.wav\r\nC:\\Users\\x\\Music\\02 Hai.wav\r\n./A/01 Một.wav\r\nkhong-co.mp3\r\n";
    let r = lib.import_m3u("Ngoài".into(), foreign.into(), base).unwrap();
    assert_eq!(r.matched, 3);
    assert_eq!(r.missing, vec!["khong-co.mp3".to_string()]);
    let titles: Vec<_> = lib.playlist_items(r.playlist_id).unwrap().into_iter().map(|i| i.track.title).collect();
    assert_eq!(titles, ["Ba", "Hai", "Một"]);
}

#[test]
fn migration_v6_backfills_split_artists() {
    let (dir, lib, _ids) = small_library("migrate6");
    drop(lib);
    // Đưa DB về trạng thái v5: chưa có bảng mới, khoá nghệ sĩ cũ = cả chuỗi.
    {
        let conn = rusqlite::Connection::open(dir.path("lib.db")).unwrap();
        conn.execute_batch(
            "DROP TABLE track_artists; DROP TABLE playlist_items; DROP TABLE playlists;
             DROP TABLE favorites; DROP TABLE plays;
             ALTER TABLE tracks DROP COLUMN rg_track_gain; ALTER TABLE tracks DROP COLUMN rg_track_peak;
             ALTER TABLE tracks DROP COLUMN rg_album_gain; ALTER TABLE tracks DROP COLUMN rg_album_peak;
             UPDATE tracks SET artist_key = 'cu', album_key = 'cu';
             PRAGMA user_version = 5;",
        )
        .unwrap();
    }
    let lib = dir.library();
    let names: Vec<_> = lib.artists().unwrap().into_iter().filter_map(|a| a.name).collect();
    assert_eq!(names, ["Đen", "MIN", "Snoop Dogg", "Sơn Tùng M-TP"]);
    assert_eq!(lib.albums().unwrap().iter().filter(|a| a.title.as_deref() == Some("Album A")).count(), 1);
    assert!(lib.tracks(TrackSort::Title).unwrap().iter().all(|t| t.artist_key != "cu"));
}

#[test]
fn stores_replaygain_and_strips_channel_names() {
    let dir = TestDir::new("rg");
    let lib = dir.library();
    let p = dir.path("Music/rg.wav");
    write_song(&p, &Song { title: "Bài", artist: "Hà Anh Tuấn Official", album: Some("A"), track: 1, picture: None });
    let mut file = lofty::read_from_path(&p).unwrap();
    let tag = file.tag_mut(TagType::Id3v2).unwrap();
    tag.insert_text(ItemKey::ReplayGainTrackGain, "-7.50 dB".into());
    tag.insert_text(ItemKey::ReplayGainTrackPeak, "0.95".into());
    tag.insert_text(ItemKey::ReplayGainAlbumGain, "-6.25 dB".into());
    file.save_to_path(&p, WriteOptions::default()).unwrap();

    lib.sync_impl(vec![entry(1, &p, 1)], &dir.art_dir(), None).unwrap();
    let t = &lib.tracks(TrackSort::Title).unwrap()[0];
    assert_eq!(t.rg_track_gain, Some(-7.5));
    assert_eq!(t.rg_track_peak, Some(0.95));
    assert_eq!(t.rg_album_gain, Some(-6.25));
    assert_eq!(t.rg_album_peak, None);
    assert_eq!(t.artist.as_deref(), Some("Hà Anh Tuấn"));
    assert_eq!(lib.artists().unwrap()[0].name.as_deref(), Some("Hà Anh Tuấn"));
}
