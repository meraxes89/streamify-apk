//! Port of `server/src/slices/catalog/mappers.js` — maps innertube-rs
//! typed models into the exact Node response shapes.

use innertube_rs::{
    MusicAlbumView, MusicArtistPage, MusicHomeFeed, MusicHomeItem, MusicPlaylistView,
    MusicSearchResults, MusicTrackItem, MusicWatchPage, PlaylistPanelItem,
};
use serde_json::{json, Value};

/// Port of `parseDurationToSeconds`.
pub fn parse_duration_to_seconds(duration_str: &str) -> u64 {
    if duration_str.is_empty() {
        return 0;
    }
    let parts: Vec<&str> = duration_str.trim().split(':').collect();
    if parts.len() == 2 {
        parts[0].parse::<u64>().unwrap_or(0) * 60
            + parts[1].parse::<u64>().unwrap_or(0)
    } else if parts.len() == 3 {
        parts[0].parse::<u64>().unwrap_or(0) * 3600
            + parts[1].parse::<u64>().unwrap_or(0) * 60
            + parts[2].parse::<u64>().unwrap_or(0)
    } else {
        duration_str.trim().parse::<u64>().unwrap_or(0)
    }
}

/// Port of `formatThumbnails` for innertube's single-URL thumbnails.
///
/// * `//`-prefixed URLs are upgraded to `https://`.
/// * googleusercontent/ggpht URLs are rewritten through the thumb proxy
///   (`PUBLIC_BASE_URL`/`baseUrl` prefix, empty by default).
/// * A `https://i.ytimg.com/vi/{videoId}/hqdefault.jpg` entry is appended
///   whenever a videoId is present.
pub fn format_thumbnails(
    single_url: Option<&str>,
    video_id: Option<&str>,
    base_url: &str,
) -> Vec<Value> {
    let mut list: Vec<Value> = Vec::new();
    if let Some(raw) = single_url {
        let mut url = raw.to_string();
        if url.starts_with("//") {
            url = format!("https:{url}");
        }
        if !url.is_empty()
            && (url.contains("googleusercontent.com") || url.contains("ggpht.com"))
        {
            let prefix = base_url.trim_end_matches('/');
            url = format!(
                "{prefix}/api/yt/thumb?url={}",
                percent_encoding::utf8_percent_encode(&url, percent_encoding::NON_ALPHANUMERIC)
            );
        }
        list.push(json!({ "url": url, "width": 120, "height": 120 }));
    }
    if let Some(video_id) = video_id {
        if !video_id.is_empty() {
            list.push(json!({
                "url": format!("https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"),
                "width": 480,
                "height": 360,
            }));
        }
    }
    list
}

/// Duration (string + parsed seconds) with the duration_ms fallback.
fn duration_fields(track: &MusicTrackItem) -> (String, u64) {
    let duration = track.duration.clone().unwrap_or_default();
    let mut seconds = parse_duration_to_seconds(&duration);
    if seconds == 0 {
        if let Some(ms) = track.duration_ms {
            seconds = ms / 1000;
        }
    }
    (duration, seconds)
}

/// Full song shape used by search results (port of `mapSearchResults`).
pub fn map_song(track: &MusicTrackItem, base_url: &str) -> Value {
    let (duration, duration_seconds) = duration_fields(track);
    let artists: Vec<Value> = track
        .artists
        .iter()
        .map(|a| json!({ "id": a.browse_id, "name": a.name }))
        .collect();
    let album = track
        .album
        .as_ref()
        .map(|a| json!({ "id": a.browse_id.clone().unwrap_or_default(), "name": a.title }));
    json!({
        "videoId": track.video_id,
        "title": track.title,
        "artists": artists,
        "album": album,
        "duration": duration,
        "durationSeconds": duration_seconds,
        "thumbnails": format_thumbnails(track.thumbnail.as_deref(), Some(&track.video_id), base_url),
        "category": "Song",
        "resultType": "Song",
        "isExplicit": track.is_explicit,
        "videoType": null,
        "feedbackTokens": null,
        "year": "",
    })
}

/// Port of `mapSearchResults`.
pub fn map_search_results(results: &MusicSearchResults, base_url: &str) -> Value {
    Value::Array(results.songs.iter().map(|t| map_song(t, base_url)).collect())
}

/// Port of `mapNextQueue` (queue track shape).
fn map_queue_track(track: &MusicTrackItem, base_url: &str) -> Value {
    let (duration, duration_seconds) = duration_fields(track);
    let artists: Vec<Value> = track
        .artists
        .iter()
        .map(|a| json!({ "id": a.browse_id, "name": a.name }))
        .collect();
    let album = track
        .album
        .as_ref()
        .map(|a| json!({ "id": a.browse_id, "name": a.title }));
    json!({
        "videoId": track.video_id,
        "title": track.title,
        "artists": artists,
        "album": album,
        "duration": duration,
        "durationSeconds": duration_seconds,
        "thumbnails": format_thumbnails(track.thumbnail.as_deref(), Some(&track.video_id), base_url),
        "year": null,
    })
}

pub fn map_watch_page(page: &MusicWatchPage, base_url: &str) -> Value {
    json!({
        "tracks": page.tracks.iter().map(|t| map_queue_track(t, base_url)).collect::<Vec<_>>(),
        "continuation": page.continuation_token,
    })
}

pub fn map_playlist_panel_items(items: &[PlaylistPanelItem], base_url: &str) -> Value {
    let tracks: Vec<Value> = items
        .iter()
        .map(|item| {
            let duration = String::new();
            json!({
                "videoId": item.video_id,
                "title": item.title,
                "artists": [{ "id": null, "name": item.author }],
                "album": null,
                "duration": duration,
                "durationSeconds": 0,
                "thumbnails": format_thumbnails(
                    item.thumbnails.first().map(|t| t.url.as_str()),
                    Some(&item.video_id),
                    base_url
                ),
                "year": null,
            })
        })
        .collect();
    json!({ "tracks": tracks, "continuation": null })
}

/// Port of `mapHomeSections`.
pub fn map_home_sections(feed: &MusicHomeFeed, base_url: &str) -> Value {
    let mut shelves: Vec<Value> = Vec::new();

    for shelf in &feed.shelves {
        let title = if shelf.title.is_empty() {
            "Featured".to_string()
        } else {
            shelf.title.clone()
        };
        let contents: Vec<Value> = shelf
            .items
            .iter()
            .map(|item| map_home_item(item, base_url))
            .collect();
        if contents.is_empty() {
            continue;
        }

        let is_quick_picks = title.to_lowercase().contains("quick pick")
            || title.to_lowercase().contains("song mix");
        let title = if is_quick_picks {
            "Quick picks".to_string()
        } else {
            title
        };

        shelves.push(json!({
            "title": title,
            "subtitle": null,
            "contents": contents,
            "thumbnail": contents.first()
                .and_then(|c| c.get("thumbnails"))
                .cloned()
                .unwrap_or(Value::Null),
            "itemsPerColumn": if is_quick_picks { json!(4) } else { Value::Null },
        }));
    }

    // Pinned Quick Picks guarantee: ensure Quick Picks is at index 0 and
    // never shuffles.
    let qp_idx = shelves.iter().position(|s| {
        s.get("itemsPerColumn") == Some(&json!(4)) || s.get("title") == Some(&json!("Quick picks"))
    });
    match qp_idx {
        Some(idx) if idx > 0 => {
            let qp = shelves.remove(idx);
            shelves.insert(0, qp);
        }
        Some(_) => {}
        None => {
            if !shelves.is_empty() {
                let song_shelf_idx = shelves.iter().position(|s| {
                    let contents = s.get("contents").and_then(Value::as_array);
                    contents
                        .map(|c| {
                            c.len() >= 8
                                && c.iter()
                                    .all(|i| i.get("videoId").is_some_and(|v| !v.is_null()))
                        })
                        .unwrap_or(false)
                });
                if let Some(idx) = song_shelf_idx {
                    let mut shelf = shelves.remove(idx);
                    if let Some(obj) = shelf.as_object_mut() {
                        obj.insert("itemsPerColumn".into(), json!(4));
                        obj.insert("title".into(), json!("Quick picks"));
                    }
                    shelves.insert(0, shelf);
                }
            }
        }
    }

    json!({ "items": shelves, "continuation": Value::Null })
}

fn map_home_item(item: &MusicHomeItem, base_url: &str) -> Value {
    match item {
        MusicHomeItem::Track(track) => {
            let description = track
                .artists
                .iter()
                .map(|a| a.name.as_str())
                .collect::<Vec<_>>()
                .join(", ");
            let artists: Vec<Value> = track
                .artists
                .iter()
                .map(|a| json!({ "id": a.browse_id, "name": a.name }))
                .collect();
            json!({
                "title": track.title,
                "description": description,
                "videoId": track.video_id,
                "browseId": null,
                "playlistId": null,
                "thumbnails": format_thumbnails(
                    track.thumbnail.as_deref(),
                    Some(&track.video_id),
                    base_url
                ),
                "artists": artists,
                "album": track.album.as_ref().map(|a| json!({ "id": a.browse_id, "name": a.title })),
                "isExplicit": track.is_explicit,
                "views": null,
            })
        }
        MusicHomeItem::Album(album) => json!({
            "title": album.title,
            "description": album.artist.clone().unwrap_or_default(),
            "videoId": null,
            "browseId": album.browse_id,
            "playlistId": null,
            "thumbnails": format_thumbnails(album.thumbnail.as_deref(), None, base_url),
            "artists": [],
            "album": null,
            "isExplicit": false,
            "views": null,
        }),
        MusicHomeItem::Artist(artist) => json!({
            "title": artist.name,
            "description": Value::Null,
            "videoId": null,
            "browseId": artist.browse_id,
            "playlistId": null,
            "thumbnails": format_thumbnails(artist.thumbnail.as_deref(), None, base_url),
            "artists": [],
            "album": null,
            "isExplicit": false,
            "views": null,
        }),
        MusicHomeItem::Playlist(playlist) => json!({
            "title": playlist.title,
            "description": playlist.description.clone().unwrap_or_default(),
            "videoId": null,
            "browseId": null,
            "playlistId": playlist.browse_id,
            "thumbnails": format_thumbnails(playlist.thumbnail.as_deref(), None, base_url),
            "artists": [],
            "album": null,
            "isExplicit": false,
            "views": null,
        }),
    }
}

/// Port of `mapBrowseResult` — artist / album / playlist entities.
pub fn map_browse_artist(page: &MusicArtistPage, browse_id: &str, base_url: &str) -> Value {
    json!({
        "type": "artist",
        "id": browse_id,
        "name": page.name,
        "description": page.description,
        "subscribers": page.subscribers,
        "thumbnails": format_thumbnails(page.thumbnail.as_deref(), None, base_url),
        "songs": page.top_songs.iter().map(|t| map_song(t, base_url)).collect::<Vec<_>>(),
    })
}

pub fn map_browse_album(view: &MusicAlbumView, base_url: &str) -> Value {
    let subtitle = view
        .artists
        .iter()
        .map(|a| a.name.as_str())
        .collect::<Vec<_>>()
        .join(", ");
    json!({
        "type": "album",
        "id": view.browse_id,
        "title": view.title,
        "description": view.description,
        "subtitle": subtitle,
        "thumbnails": format_thumbnails(view.thumbnail.as_deref(), None, base_url),
        "trackCount": view.tracks.len(),
        "tracks": view.tracks.iter().map(|t| map_song(t, base_url)).collect::<Vec<_>>(),
    })
}

pub fn map_browse_playlist(view: &MusicPlaylistView, base_url: &str) -> Value {
    let subtitle = view
        .author
        .as_ref()
        .map(|a| a.name.clone())
        .unwrap_or_default();
    json!({
        "type": "playlist",
        "id": view.id,
        "title": view.title,
        "description": view.description,
        "subtitle": subtitle,
        "thumbnails": format_thumbnails(view.thumbnail.as_deref(), None, base_url),
        "trackCount": view.tracks.len(),
        "tracks": view.tracks.iter().map(|t| map_song(t, base_url)).collect::<Vec<_>>(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn duration_parsing() {
        assert_eq!(parse_duration_to_seconds("3:42"), 222);
        assert_eq!(parse_duration_to_seconds("1:03:42"), 3822);
        assert_eq!(parse_duration_to_seconds(""), 0);
        assert_eq!(parse_duration_to_seconds("0:00"), 0);
    }

    #[test]
    fn thumbnails_rewrite_googleusercontent() {
        let thumbs = format_thumbnails(Some("https://yt3.googleusercontent.com/x=y"), Some("abc"), "");
        assert_eq!(thumbs.len(), 2);
        assert_eq!(
            thumbs[0]["url"],
            "/api/yt/thumb?url=https%3A%2F%2Fyt3%2Egoogleusercontent%2Ecom%2Fx%3Dy"
        );
        assert_eq!(
            thumbs[1]["url"],
            "https://i.ytimg.com/vi/abc/hqdefault.jpg"
        );
    }

    #[test]
    fn thumbnails_protocol_relative_and_plain() {
        let thumbs = format_thumbnails(Some("//i.ytimg.com/vi/a/b.jpg"), Some("a"), "");
        assert_eq!(thumbs[0]["url"], "https://i.ytimg.com/vi/a/b.jpg");
        // No rewrite for ytimg (not googleusercontent/ggpht).
        let thumbs = format_thumbnails(Some("https://i.ytimg.com/vi/a/b.jpg"), None, "");
        assert_eq!(thumbs[0]["url"], "https://i.ytimg.com/vi/a/b.jpg");
        assert_eq!(thumbs[0]["width"], 120);
    }

    fn track_fixture() -> MusicTrackItem {
        MusicTrackItem {
            video_id: "H3Kzh6RrnMc".into(),
            title: "Yellow".into(),
            artists: vec![innertube_rs::MusicArtistRef {
                name: "Coldplay".into(),
                browse_id: Some("UC0Cev0V7wX9".into()),
            }],
            album: Some(innertube_rs::MusicAlbumRef {
                title: "Parachutes".into(),
                browse_id: Some("MPREb_1".into()),
            }),
            duration: Some("4:29".into()),
            duration_ms: Some(269_000),
            thumbnail: None,
            is_explicit: false,
            like_status: innertube_rs::MusicLikeStatus::Indifferent,
        }
    }

    #[test]
    fn song_shape_matches_node() {
        let v = map_song(&track_fixture(), "");
        assert_eq!(v["videoId"], json!("H3Kzh6RrnMc"));
        assert_eq!(v["title"], json!("Yellow"));
        assert_eq!(v["duration"], json!("4:29"));
        assert_eq!(v["durationSeconds"], json!(269));
        assert_eq!(v["artists"][0]["name"], json!("Coldplay"));
        assert_eq!(v["album"]["name"], json!("Parachutes"));
        assert_eq!(v["category"], json!("Song"));
        assert_eq!(v["resultType"], json!("Song"));
        assert_eq!(v["isExplicit"], json!(false));
        assert_eq!(v["year"], json!(""));
        assert!(v["thumbnails"].as_array().unwrap().len() == 1);
    }

    #[test]
    fn queue_track_shape() {
        let page = MusicWatchPage {
            tracks: vec![track_fixture()],
            continuation_token: Some("NEXTTOKEN".into()),
        };
        let v = map_watch_page(&page, "");
        assert!(v["tracks"].as_array().unwrap().len() == 1);
        assert_eq!(v["continuation"], json!("NEXTTOKEN"));
        assert_eq!(v["tracks"][0]["durationSeconds"], json!(269));
        assert_eq!(v["tracks"][0]["year"], Value::Null);
    }

    #[test]
    fn home_sections_pins_quick_picks() {
        use innertube_rs::{MusicHomeItem, MusicShelf};
        let feed = MusicHomeFeed {
            shelves: vec![
                MusicShelf {
                    title: "Albums".into(),
                    subtitle: None,
                    items: vec![MusicHomeItem::Album(innertube_rs::MusicAlbumItem {
                        browse_id: "MPREb_x".into(),
                        title: "Album A".into(),
                        artist: None,
                        artists: vec![],
                        year: None,
                        thumbnail: None,
                        track_count: None,
                    })],
                    tracks: vec![],
                    albums: vec![],
                    artists: vec![],
                    playlists: vec![],
                },
                MusicShelf {
                    title: "Quick picks".into(),
                    subtitle: None,
                    items: (0..4).map(|_| MusicHomeItem::Track(track_fixture())).collect(),
                    tracks: vec![],
                    albums: vec![],
                    artists: vec![],
                    playlists: vec![],
                },
            ],
            continuation_token: None,
        };
        let v = map_home_sections(&feed, "");
        let items = v["items"].as_array().unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0]["title"], json!("Quick picks"));
        assert_eq!(items[0]["itemsPerColumn"], json!(4));
        // Track contents shape:
        let c = &items[0]["contents"][0];
        assert_eq!(c["videoId"], json!("H3Kzh6RrnMc"));
        assert_eq!(c["description"], json!("Coldplay"));
    }

    #[test]
    fn home_sections_promotes_song_shelf_when_no_quickpicks() {
        use innertube_rs::{MusicHomeItem, MusicShelf};
        let feed = MusicHomeFeed {
            shelves: vec![
                MusicShelf {
                    title: "Albums".into(),
                    subtitle: None,
                    items: vec![MusicHomeItem::Album(innertube_rs::MusicAlbumItem {
                        browse_id: "MPREb_y".into(),
                        title: "Album B".into(),
                        artist: None,
                        artists: vec![],
                        year: None,
                        thumbnail: None,
                        track_count: None,
                    })],
                    tracks: vec![],
                    albums: vec![],
                    artists: vec![],
                    playlists: vec![],
                },
                MusicShelf {
                    title: "Listen again".into(),
                    subtitle: None,
                    items: (0..8).map(|_| MusicHomeItem::Track(track_fixture())).collect(),
                    tracks: vec![],
                    albums: vec![],
                    artists: vec![],
                    playlists: vec![],
                },
            ],
            continuation_token: None,
        };
        let v = map_home_sections(&feed, "");
        let items = v["items"].as_array().unwrap();
        assert_eq!(items[0]["title"], json!("Quick picks"));
        assert_eq!(items[0]["itemsPerColumn"], json!(4));
        assert_eq!(items[0]["contents"].as_array().unwrap().len(), 8);
    }
}
