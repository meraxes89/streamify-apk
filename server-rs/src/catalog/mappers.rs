//! Response mappers from raw InnerTube JSON to the Node server's wire
//! shapes. 1:1 port of `server/src/slices/catalog/mappers.js`
//! (`mapHomeSections`, `mapSearchResults`, `mapNextQueue`,
//! `mapBrowseResult`, `parseDurationToSeconds`, `formatThumbnails`).

use serde_json::{json, Value};

use crate::util::encode_uri_component;

/// `parseDurationToSeconds`: "4:05" -> 245; "1:02:03" -> 3723.
pub fn parse_duration_to_seconds(duration_str: Option<&str>) -> u64 {
    let Some(s) = duration_str else { return 0 };
    let s = s.trim();
    if s.is_empty() {
        return 0;
    }
    let parts: Vec<&str> = s.split(':').collect();
    let parse = |v: &str| v.parse::<u64>().unwrap_or(0);
    match parts.len() {
        2 => parse(parts[0]) * 60 + parse(parts[1]),
        3 => parse(parts[0]) * 3600 + parse(parts[1]) * 60 + parse(parts[2]),
        _ => s.parse::<u64>().unwrap_or(0),
    }
}

fn runs_text(runs: Option<&Value>) -> String {
    match runs {
        Some(Value::Array(list)) => list
            .iter()
            .filter_map(|r| r.get("text").and_then(|t| t.as_str()))
            .collect::<Vec<&str>>()
            .join(""),
        _ => String::new(),
    }
}

fn first_run_text(v: Option<&Value>) -> String {
    v.and_then(|x| x.get("runs"))
        .and_then(|r| r.as_array())
        .and_then(|list| list.first())
        .and_then(|r| r.get("text"))
        .and_then(|t| t.as_str())
        .unwrap_or("")
        .to_string()
}

/// `formatThumbnails`: rewrite googleusercontent/ggpht URLs through the
/// local thumb proxy, append the `i.ytimg.com` HQ fallback.
pub fn format_thumbnails(
    raw_thumbnails: Option<&Value>,
    video_id: Option<&str>,
    base_url: &str,
) -> Vec<Value> {
    let mut list: Vec<Value> = Vec::new();
    if let Some(Value::Array(thumbs)) = raw_thumbnails {
        for t in thumbs {
            let mut url = t
                .get("url")
                .and_then(|u| u.as_str())
                .unwrap_or("")
                .to_string();
            if url.starts_with("//") {
                url = format!("https:{}", url);
            }
            if !url.is_empty()
                && (url.contains("googleusercontent.com") || url.contains("ggpht.com"))
            {
                let prefix = std::env::var("PUBLIC_BASE_URL")
                    .ok()
                    .filter(|v| !v.is_empty())
                    .unwrap_or_else(|| base_url.to_string());
                let prefix = prefix.trim_end_matches('/');
                url = format!("{}/api/yt/thumb?url={}", prefix, encode_uri_component(&url));
            }
            list.push(json!({
                "url": url,
                "width": t.get("width").and_then(|w| w.as_u64()).unwrap_or(120),
                "height": t.get("height").and_then(|h| h.as_u64()).unwrap_or(120),
            }));
        }
    }

    if let Some(vid) = video_id {
        if !vid.is_empty() {
            list.push(json!({
                "url": format!("https://i.ytimg.com/vi/{}/hqdefault.jpg", vid),
                "width": 480,
                "height": 360,
            }));
        }
    }
    list
}

/// `mapHomeSections`: shelves from the home feed.
pub fn map_home_sections(data: &Value, base_url: &str) -> Value {
    let mut shelves: Vec<Value> = Vec::new();

    let section_list = data
        .pointer("/contents/singleColumnBrowseResultsRenderer/tabs")
        .and_then(|t| t.as_array())
        .and_then(|tabs| tabs.first())
        .and_then(|tab| tab.get("tabRenderer"))
        .and_then(|tr| tr.pointer("/content/sectionListRenderer/contents"))
        .and_then(|c| c.as_array())
        .cloned()
        .unwrap_or_default();

    for s in &section_list {
        let shelf = s
            .get("musicCarouselShelfRenderer")
            .or_else(|| s.get("musicImmersiveCarouselShelfRenderer"));
        let Some(shelf) = shelf else { continue };

        let mut title = runs_text(shelf.pointer("/header/musicCarouselShelfBasicHeaderRenderer/title/runs"));
        if title.is_empty() {
            title = "Featured".to_string();
        }
        let num_items_per_column: Option<u64> = shelf
            .get("numItemsPerColumn")
            .and_then(|n| n.as_str())
            .and_then(|n| n.parse::<u64>().ok());

        let mut contents: Vec<Value> = Vec::new();
        let shelf_contents = shelf
            .get("contents")
            .and_then(|c| c.as_array())
            .cloned()
            .unwrap_or_default();

        for c in &shelf_contents {
            // musicTwoRowItemRenderer
            if let Some(item) = c.get("musicTwoRowItemRenderer") {
                let item_title = runs_text(item.get("title").and_then(|t| t.get("runs")));
                let item_subtitle = runs_text(item.get("subtitle").and_then(|t| t.get("runs")));
                let video_id = item
                    .pointer("/navigationEndpoint/watchEndpoint/videoId")
                    .and_then(|v| v.as_str());
                let browse_id = item
                    .pointer("/navigationEndpoint/browseEndpoint/browseId")
                    .and_then(|v| v.as_str());
                let playlist_id = item
                    .pointer("/navigationEndpoint/watchEndpoint/playlistId")
                    .and_then(|v| v.as_str());
                let thumbnails = format_thumbnails(
                    item.pointer("/thumbnailRenderer/musicThumbnailRenderer/thumbnail/thumbnails"),
                    video_id,
                    base_url,
                );
                contents.push(json!({
                    "title": item_title,
                    "description": item_subtitle,
                    "videoId": video_id,
                    "browseId": browse_id,
                    "playlistId": playlist_id,
                    "thumbnails": thumbnails,
                    "artists": if item_subtitle.is_empty() {
                        Value::Null
                    } else {
                        json!([{ "id": Value::Null, "name": item_subtitle }])
                    },
                    "album": Value::Null,
                    "isExplicit": false,
                    "views": Value::Null,
                }));
            }
            // musicResponsiveListItemRenderer
            if let Some(list_item) = c.get("musicResponsiveListItemRenderer") {
                let flex_cols = list_item
                    .get("flexColumns")
                    .and_then(|c| c.as_array())
                    .cloned()
                    .unwrap_or_default();
                let item_title = flex_cols
                    .first()
                    .and_then(|c| c.pointer("/musicResponsiveListItemFlexColumnRenderer/text/runs"))
                    .and_then(|runs| runs.as_array())
                    .and_then(|runs| runs.first())
                    .and_then(|r| r.get("text"))
                    .and_then(|t| t.as_str())
                    .unwrap_or("")
                    .to_string();
                let item_subtitle = flex_cols
                    .get(1)
                    .and_then(|c| c.pointer("/musicResponsiveListItemFlexColumnRenderer/text/runs"))
                    .map(runs_text_of)
                    .unwrap_or_default();
                let video_id = list_item
                    .pointer("/playlistItemData/videoId")
                    .and_then(|v| v.as_str())
                    .or_else(|| {
                        list_item
                            .pointer("/doubleTapCommand/watchEndpoint/videoId")
                            .and_then(|v| v.as_str())
                    });
                let thumbnails = format_thumbnails(
                    list_item.pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails"),
                    video_id,
                    base_url,
                );
                contents.push(json!({
                    "title": item_title,
                    "description": item_subtitle,
                    "videoId": video_id,
                    "browseId": Value::Null,
                    "playlistId": Value::Null,
                    "thumbnails": thumbnails,
                    "artists": if item_subtitle.is_empty() {
                        Value::Null
                    } else {
                        json!([{ "id": Value::Null, "name": item_subtitle }])
                    },
                    "album": Value::Null,
                    "isExplicit": false,
                    "views": Value::Null,
                }));
            }
        }

        if !contents.is_empty() {
            let is_quick_picks = num_items_per_column == Some(4)
                || title.to_lowercase().contains("quick pick")
                || title.to_lowercase().contains("song mix");
            let title = if is_quick_picks {
                "Quick picks".to_string()
            } else {
                title
            };
            let thumbnail = contents
                .first()
                .and_then(|c| c.get("thumbnails"))
                .cloned()
                .unwrap_or(Value::Null);
            shelves.push(json!({
                "title": title,
                "subtitle": Value::Null,
                "contents": contents,
                "thumbnail": thumbnail,
                "itemsPerColumn": if is_quick_picks {
                    json!(4)
                } else {
                    num_items_per_column.map(|v| json!(v)).unwrap_or(Value::Null)
                },
            }));
        }
    }

    // Pinned Quick Picks guarantee: ensure Quick Picks is at index 0.
    let qp_idx = shelves
        .iter()
        .position(|s| {
            s.get("itemsPerColumn").and_then(|v| v.as_u64()) == Some(4)
                || s.get("title").and_then(|t| t.as_str()) == Some("Quick picks")
        });
    match qp_idx {
        Some(idx) if idx > 0 => {
            let qp = shelves.remove(idx);
            shelves.insert(0, qp);
        }
        None if !shelves.is_empty() => {
            // Find the first shelf that looks like a song list (>= 8 items,
            // every item has a videoId) and pin it as Quick picks.
            let song_shelf_idx = shelves.iter().position(|s| {
                let contents = s.get("contents").and_then(|c| c.as_array());
                match contents {
                    Some(list) => {
                        list.len() >= 8
                            && list.iter().all(|c| {
                                c.get("videoId")
                                    .and_then(|v| v.as_str())
                                    .map(|v| !v.is_empty())
                                    .unwrap_or(false)
                            })
                    }
                    None => false,
                }
            });
            if let Some(idx) = song_shelf_idx {
                let shelf = shelves.get_mut(idx).expect("index valid");
                shelf["itemsPerColumn"] = json!(4);
                shelf["title"] = json!("Quick picks");
                if idx > 0 {
                    let qp = shelves.remove(idx);
                    shelves.insert(0, qp);
                }
            }
        }
        _ => {}
    }

    json!({
        "items": shelves,
        "continuation": Value::Null,
    })
}

fn runs_text_of(runs: &Value) -> String {
    match runs {
        Value::Array(list) => list
            .iter()
            .filter_map(|r| r.get("text").and_then(|t| t.as_str()))
            .collect::<Vec<&str>>()
            .join(""),
        _ => String::new(),
    }
}

/// `mapSearchResults`: songs from the search shelf.
pub fn map_search_results(data: &Value, base_url: &str) -> Value {
    let contents = data
        .pointer("/contents/tabbedSearchResultsRenderer/tabs")
        .and_then(|t| t.as_array())
        .and_then(|tabs| tabs.first())
        .and_then(|tab| tab.get("tabRenderer"))
        .and_then(|tr| tr.pointer("/content/sectionListRenderer/contents"))
        .and_then(|c| c.as_array())
        .cloned()
        .unwrap_or_default();

    let shelf = contents
        .first()
        .and_then(|c| c.get("musicShelfRenderer"))
        .cloned()
        .unwrap_or(Value::Null);

    let mut songs: Vec<Value> = Vec::new();

    if let Some(items) = shelf
        .get("contents")
        .and_then(|c| c.as_array())
        .cloned()
    {
        for item in &items {
            let Some(r) = item.get("musicResponsiveListItemRenderer") else {
                continue;
            };
            let video_id = r
                .pointer("/playlistItemData/videoId")
                .and_then(|v| v.as_str())
                .or_else(|| {
                    r.pointer("/doubleTapCommand/watchEndpoint/videoId")
                        .and_then(|v| v.as_str())
                });
            let Some(video_id) = video_id else { continue };

            let flex_columns = r
                .get("flexColumns")
                .and_then(|c| c.as_array())
                .cloned()
                .unwrap_or_default();
            let title = flex_columns
                .first()
                .map(|c| col_text(c))
                .unwrap_or_default();
            let col2_runs = flex_columns
                .get(1)
                .and_then(|c| c.pointer("/musicResponsiveListItemFlexColumnRenderer/text/runs"))
                .cloned();
            let col2: Vec<String> = col2_runs
                .as_ref()
                .and_then(|r| r.as_array())
                .map(|list| {
                    list.iter()
                        .filter_map(|run| run.get("text").and_then(|t| t.as_str()))
                        .map(String::from)
                        .collect()
                })
                .unwrap_or_default();

            let artist_name = if !col2.is_empty() {
                col2[0].clone()
            } else {
                "Unknown Artist".to_string()
            };
            let album_name = if col2.len() >= 3 {
                col2[2].clone()
            } else {
                String::new()
            };
            let duration = if col2.len() >= 5 {
                col2[4].clone()
            } else {
                String::new()
            };

            let thumbs = format_thumbnails(
                r.pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails"),
                Some(video_id),
                base_url,
            );

            songs.push(json!({
                "videoId": video_id,
                "title": title,
                "artists": [{ "id": Value::Null, "name": artist_name }],
                "album": if album_name.is_empty() {
                    Value::Null
                } else {
                    json!({ "id": "", "name": album_name })
                },
                "duration": duration,
                "durationSeconds": parse_duration_to_seconds(Some(&duration)),
                "thumbnails": thumbs,
                "category": "Song",
                "resultType": "Song",
                "isExplicit": false,
                "videoType": Value::Null,
                "feedbackTokens": Value::Null,
                "year": "",
            }));
        }
    }

    Value::Array(songs)
}

fn col_text(col: &Value) -> String {
    col.pointer("/musicResponsiveListItemFlexColumnRenderer/text/runs")
        .and_then(|runs| runs.as_array())
        .and_then(|runs| runs.first())
        .and_then(|r| r.get("text"))
        .and_then(|t| t.as_str())
        .unwrap_or("")
        .to_string()
}

/// `mapNextQueue`: queue from /next.
pub fn map_next_queue(data: &Value, continuation: bool, base_url: &str) -> Value {
    let (raw_contents, next_continuation) = if continuation {
        let cont = data
            .pointer("/continuationContents/playlistPanelContinuation")
            .cloned()
            .unwrap_or(Value::Null);
        let contents = cont
            .get("contents")
            .and_then(|c| c.as_array())
            .cloned()
            .unwrap_or_default();
        let next_cont = cont
            .pointer("/continuations/0/nextRadioContinuationData/continuation")
            .and_then(|v| v.as_str())
            .or_else(|| {
                cont.pointer("/continuations/0/nextContinuationData/continuation")
                    .and_then(|v| v.as_str())
            })
            .map(String::from);
        (contents, next_cont)
    } else {
        let queue = data
            .pointer("/contents/singleColumnMusicWatchNextResultsRenderer/tabbedRenderer/watchNextTabbedResultsRenderer/tabs")
            .and_then(|t| t.as_array())
            .and_then(|tabs| tabs.first())
            .and_then(|tab| tab.get("tabRenderer"))
            .and_then(|tr| tr.pointer("/content/musicQueueRenderer/content/playlistPanelRenderer"))
            .cloned()
            .unwrap_or(Value::Null);
        let contents = queue
            .get("contents")
            .and_then(|c| c.as_array())
            .cloned()
            .unwrap_or_default();
        let next_cont = queue
            .pointer("/continuations/0/nextRadioContinuationData/continuation")
            .and_then(|v| v.as_str())
            .or_else(|| {
                queue
                    .pointer("/continuations/0/nextContinuationData/continuation")
                    .and_then(|v| v.as_str())
            })
            .map(String::from);
        (contents, next_cont)
    };

    let mut tracks: Vec<Value> = Vec::new();
    for c in &raw_contents {
        let Some(item) = c.get("playlistPanelVideoRenderer") else {
            continue;
        };
        let v_id = item.get("videoId").and_then(|v| v.as_str());
        let Some(v_id) = v_id else { continue };
        let title = first_run_text(item.get("title"));
        let runs = item
            .get("longBylineText")
            .and_then(|t| t.get("runs"))
            .or_else(|| item.get("shortBylineText").and_then(|t| t.get("runs")))
            .and_then(|r| r.as_array())
            .cloned()
            .unwrap_or_default();

        let mut artists: Vec<Value> = Vec::new();
        let mut album: Value = Value::Null;
        let mut year: Value = Value::Null;
        for r in &runs {
            let text = r
                .get("text")
                .and_then(|t| t.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            if text.is_empty() || text == "•" || text == "," || text == "&" {
                continue;
            }
            let browse_id = r
                .pointer("/navigationEndpoint/browseEndpoint/browseId")
                .and_then(|v| v.as_str());
            let page_type = r
                .pointer("/navigationEndpoint/browseEndpoint/browseEndpointContextSupportedConfigs/browseEndpointContextMusicConfig/pageType")
                .and_then(|v| v.as_str());

            let is_artist = page_type == Some("MUSIC_PAGE_TYPE_ARTIST")
                || browse_id.map(|b| b.starts_with("UC")).unwrap_or(false);
            let is_album = page_type == Some("MUSIC_PAGE_TYPE_ALBUM")
                || browse_id.map(|b| b.starts_with("MPRE")).unwrap_or(false);

            if is_artist {
                artists.push(json!({ "id": browse_id, "name": text }));
            } else if is_album {
                album = json!({ "id": browse_id, "name": text });
            } else if text.len() == 4 && text.chars().all(|c| c.is_ascii_digit()) {
                year = json!(text);
            } else if artists.is_empty() {
                artists.push(json!({ "id": Value::Null, "name": text }));
            }
        }

        let duration = first_run_text(item.get("lengthText"));
        let raw_thumbs = item
            .pointer("/thumbnail/thumbnails")
            .cloned()
            .unwrap_or(Value::Null);
        let thumbnails = format_thumbnails(Some(&raw_thumbs), Some(v_id), base_url);

        tracks.push(json!({
            "videoId": v_id,
            "title": title,
            "artists": artists,
            "album": album,
            "duration": duration,
            "durationSeconds": parse_duration_to_seconds(Some(&duration)),
            "thumbnails": thumbnails,
            "year": year,
        }));
    }

    json!({
        "tracks": tracks,
        "continuation": next_continuation,
    })
}

/// `mapBrowseResult`: artist page or playlist/album.
pub fn map_browse_result(data: &Value, browse_id: &str, base_url: &str) -> Value {
    // 1. Artist page.
    let immersive_header = data
        .pointer("/header/musicImmersiveHeaderRenderer")
        .or_else(|| data.pointer("/header/musicVisualHeaderRenderer"));
    if let Some(header) = immersive_header {
        let name = runs_text(header.pointer("/title/runs"));
        let subs = header
            .pointer("/subscriptionButton/subscribeButtonRenderer/subscriberCountText/runs")
            .map(|r| runs_text_of_array(r))
            .filter(|s| !s.is_empty());
        let thumbs = format_thumbnails(
            header.pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails"),
            None,
            base_url,
        );

        let sec = data
            .pointer("/contents/singleColumnBrowseResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents")
            .and_then(|c| c.as_array())
            .cloned()
            .unwrap_or_default();

        let mut songs: Vec<Value> = Vec::new();
        for s in &sec {
            let shelf = s
                .get("musicShelfRenderer")
                .or_else(|| s.get("musicCarouselShelfRenderer"));
            let contents = shelf
                .and_then(|sh| sh.get("contents"))
                .and_then(|c| c.as_array())
                .cloned()
                .unwrap_or_default();
            for item in &contents {
                let Some(r) = item.get("musicResponsiveListItemRenderer") else {
                    continue;
                };
                let video_id = r
                    .pointer("/playlistItemData/videoId")
                    .and_then(|v| v.as_str())
                    .or_else(|| {
                        r.pointer("/doubleTapCommand/watchEndpoint/videoId")
                            .and_then(|v| v.as_str())
                    });
                let Some(video_id) = video_id else { continue };
                let title = col_text_of_flex(r, 0);
                let col2: Vec<String> = flex_col_runs(r, 1);
                let artist_name = col2
                    .first()
                    .cloned()
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| name.clone());
                let album_name = col2.get(2).cloned().unwrap_or_default();
                let duration = col2.get(4).cloned().unwrap_or_default();
                let item_thumbs = format_thumbnails(
                    r.pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails"),
                    Some(video_id),
                    base_url,
                );
                let final_thumbs = if !item_thumbs.is_empty() {
                    item_thumbs
                } else {
                    thumbs.clone()
                };
                songs.push(json!({
                    "videoId": video_id,
                    "title": title,
                    "artists": [{ "id": Value::Null, "name": artist_name }],
                    "album": if album_name.is_empty() {
                        Value::Null
                    } else {
                        json!({ "id": "", "name": album_name })
                    },
                    "duration": duration,
                    "durationSeconds": parse_duration_to_seconds(Some(&duration)),
                    "thumbnails": final_thumbs,
                    "isExplicit": false,
                    "isAvailable": true,
                    "likeStatus": "INDIFFERENT",
                    "category": "Song",
                    "resultType": "Song",
                    "videoType": Value::Null,
                    "feedbackTokens": Value::Null,
                    "year": Value::Null,
                    "views": Value::Null,
                }));
            }
        }

        return json!({
            "type": "artist",
            "id": browse_id,
            "name": name,
            "description": Value::Null,
            "subscribers": subs,
            "thumbnails": thumbs,
            "songs": songs,
        });
    }

    // 2. Playlist or Album.
    let two_col = data.pointer("/contents/twoColumnBrowseResultsRenderer");
    let header_sec = two_col
        .and_then(|tc| tc.pointer("/tabs/0/tabRenderer/content/sectionListRenderer/contents/0"))
        .cloned()
        .unwrap_or(Value::Null);
    let resp_header = header_sec.get("musicResponsiveHeaderRenderer");

    let title = resp_header
        .and_then(|h| h.pointer("/title/runs"))
        .map(|r| runs_text_of_array(r))
        .or_else(|| {
            data.pointer("/header/musicDetailHeaderRenderer/title/runs")
                .map(|r| runs_text_of_array(r))
        })
        .unwrap_or_default();
    let subtitle = resp_header
        .and_then(|h| h.pointer("/subtitle/runs"))
        .map(|r| runs_text_of_array(r))
        .unwrap_or_default();
    let description = resp_header
        .and_then(|h| {
            h.pointer("/description/musicDescriptionShelfRenderer/description/runs")
        })
        .map(|r| runs_text_of_array(r));
    let thumbs = format_thumbnails(
        resp_header.and_then(|h| {
            h.pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails")
        }),
        None,
        base_url,
    );

    let sec_contents = two_col
        .and_then(|tc| {
            tc.pointer("/secondaryContents/sectionListRenderer/contents")
        })
        .and_then(|c| c.as_array())
        .cloned()
        .unwrap_or_default();

    let shelf_contents = sec_contents
        .first()
        .and_then(|c| c.get("musicShelfRenderer"))
        .or_else(|| sec_contents.first().and_then(|c| c.get("musicPlaylistShelfRenderer")))
        .and_then(|sh| sh.get("contents"))
        .and_then(|c| c.as_array())
        .cloned()
        .unwrap_or_default();

    let mut tracks: Vec<Value> = Vec::new();
    for item in &shelf_contents {
        let Some(r) = item.get("musicResponsiveListItemRenderer") else {
            continue;
        };
        let video_id = r
            .pointer("/playlistItemData/videoId")
            .and_then(|v| v.as_str())
            .or_else(|| {
                r.pointer("/doubleTapCommand/watchEndpoint/videoId")
                    .and_then(|v| v.as_str())
            });
        let Some(video_id) = video_id else { continue };

        let track_title = col_text_of_flex(r, 0);
        let col2: Vec<String> = flex_col_runs(r, 1);
        let mut artist_name = subtitle
            .split('•')
            .next()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "Unknown Artist".to_string());
        let mut album_name = title.clone();
        let mut duration = String::new();
        if let Some(a) = col2.first() {
            if !a.is_empty() {
                artist_name = a.clone();
            }
        }
        if col2.len() >= 3 {
            album_name = col2[2].clone();
        }
        if col2.len() >= 5 {
            duration = col2[4].clone();
        }
        let item_thumbs = format_thumbnails(
            r.pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails"),
            Some(video_id),
            base_url,
        );
        let final_thumbs = if !item_thumbs.is_empty() {
            item_thumbs
        } else {
            thumbs.clone()
        };

        tracks.push(json!({
            "videoId": video_id,
            "title": track_title,
            "artists": [{ "id": Value::Null, "name": artist_name }],
            "album": if album_name.is_empty() {
                Value::Null
            } else {
                json!({ "id": "", "name": album_name })
            },
            "duration": duration,
            "durationSeconds": parse_duration_to_seconds(Some(&duration)),
            "thumbnails": final_thumbs,
            "isExplicit": false,
            "isAvailable": true,
            "likeStatus": "INDIFFERENT",
            "category": "Song",
            "resultType": "Song",
            "videoType": Value::Null,
            "feedbackTokens": Value::Null,
            "year": Value::Null,
            "views": Value::Null,
        }));
    }

    let is_album = browse_id.starts_with("MPREb_");
    json!({
        "type": if is_album { "album" } else { "playlist" },
        "id": browse_id,
        "title": title,
        "description": description,
        "subtitle": subtitle,
        "thumbnails": thumbs,
        "trackCount": tracks.len(),
        "tracks": tracks,
    })
}

fn runs_text_of_array(runs: &Value) -> String {
    runs_text_of(runs)
}

fn col_text_of_flex(r: &Value, col: usize) -> String {
    r.pointer(&format!("/flexColumns/{}/musicResponsiveListItemFlexColumnRenderer/text/runs/0/text", col))
        .and_then(|t| t.as_str())
        .unwrap_or("")
        .to_string()
}

fn flex_col_runs(r: &Value, col: usize) -> Vec<String> {
    r.pointer(&format!(
        "/flexColumns/{}/musicResponsiveListItemFlexColumnRenderer/text/runs",
        col
    ))
    .and_then(|runs| runs.as_array())
    .map(|list| {
        list.iter()
            .filter_map(|run| run.get("text").and_then(|t| t.as_str()))
            .map(String::from)
            .collect()
    })
    .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn duration_parsing() {
        assert_eq!(parse_duration_to_seconds(Some("4:05")), 245);
        assert_eq!(parse_duration_to_seconds(Some("1:02:03")), 3723);
        assert_eq!(parse_duration_to_seconds(Some("")), 0);
        assert_eq!(parse_duration_to_seconds(None), 0);
        assert_eq!(parse_duration_to_seconds(Some("nonsense")), 0);
    }

    #[test]
    fn thumbnails_proxied_and_fallback_appended() {
        let raw = json!([
            { "url": "//lh3.googleusercontent.com/x=s60", "width": 60, "height": 60 },
            { "url": "https://i.ytimg.com/vi/abc/sdefault.jpg", "width": 120, "height": 90 }
        ]);
        let out = format_thumbnails(Some(&raw), Some("abc"), "");
        assert_eq!(out.len(), 3);
        assert_eq!(out[0]["url"], "/api/yt/thumb?url=https%3A%2F%2Flh3.googleusercontent.com%2Fx%3Ds60");
        assert_eq!(out[1]["url"], "https://i.ytimg.com/vi/abc/sdefault.jpg");
        assert_eq!(out[2]["url"], "https://i.ytimg.com/vi/abc/hqdefault.jpg");
        assert_eq!(out[2]["width"], 480);
    }

    #[test]
    fn maps_search_results_shape() {
        let data = json!({
            "contents": {
                "tabbedSearchResultsRenderer": {
                    "tabs": [
                        {
                            "tabRenderer": {
                                "content": {
                                    "sectionListRenderer": {
                                        "contents": [
                                            {
                                                "musicShelfRenderer": {
                                                    "contents": [
                                                        {
                                                            "musicResponsiveListItemRenderer": {
                                                                "playlistItemData": { "videoId": "H3Kzh6RrnMc" },
                                                                "flexColumns": [
                                                                    {
                                                                        "musicResponsiveListItemFlexColumnRenderer": {
                                                                            "text": { "runs": [ { "text": "Yellow" } ] }
                                                                        }
                                                                    },
                                                                    {
                                                                        "musicResponsiveListItemFlexColumnRenderer": {
                                                                            "text": {
                                                                                "runs": [
                                                                                    { "text": "Coldplay" },
                                                                                    { "text": " • " },
                                                                                    { "text": "Parachutes" },
                                                                                    { "text": " • " },
                                                                                    { "text": "4:29" }
                                                                                ]
                                                                            }
                                                                        }
                                                                    }
                                                                ],
                                                                "thumbnail": {
                                                                    "musicThumbnailRenderer": {
                                                                        "thumbnail": {
                                                                            "thumbnails": [
                                                                                { "url": "https://i.ytimg.com/vi/H3Kzh6RrnMc/sdefault.jpg", "width": 120, "height": 90 }
                                                                            ]
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    ]
                                                }
                                            }
                                        ]
                                    }
                                }
                            }
                        }
                    ]
                }
            }
        });
        let out = map_search_results(&data, "");
        let arr = out.as_array().unwrap();
        assert_eq!(arr.len(), 1);
        let track = &arr[0];
        assert_eq!(track["videoId"], "H3Kzh6RrnMc");
        assert_eq!(track["title"], "Yellow");
        assert_eq!(track["artists"][0]["name"], "Coldplay");
        assert_eq!(track["album"]["name"], "Parachutes");
        assert_eq!(track["duration"], "4:29");
        assert_eq!(track["durationSeconds"], 269);
        assert_eq!(track["category"], "Song");
        assert_eq!(track["year"], "");
        assert!(track["thumbnails"].as_array().unwrap().len() >= 2);
    }

    #[test]
    fn maps_next_queue_shape() {
        let data = json!({
            "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                    "tabbedRenderer": {
                        "watchNextTabbedResultsRenderer": {
                            "tabs": [
                                {
                                    "tabRenderer": {
                                        "content": {
                                            "musicQueueRenderer": {
                                                "content": {
                                                    "playlistPanelRenderer": {
                                                        "contents": [
                                                            {
                                                                "playlistPanelVideoRenderer": {
                                                                    "videoId": "dQw4w9WgXcQ",
                                                                    "title": { "runs": [ { "text": "Never Gonna Give You Up" } ] },
                                                                    "longBylineText": {
                                                                        "runs": [
                                                                            {
                                                                                "text": "Rick Astley",
                                                                                "navigationEndpoint": {
                                                                                    "browseEndpoint": {
                                                                                        "browseId": "UCuAXFkgcl1yUgX2",
                                                                                        "browseEndpointContextSupportedConfigs": {
                                                                                            "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                                                                                        }
                                                                                    }
                                                                                }
                                                                            },
                                                                            { "text": " • " },
                                                                            {
                                                                                "text": "Whenever You Need Somebody",
                                                                                "navigationEndpoint": {
                                                                                    "browseEndpoint": {
                                                                                        "browseId": "MPREb_XYZ",
                                                                                        "browseEndpointContextSupportedConfigs": {
                                                                                            "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" }
                                                                                        }
                                                                                    }
                                                                                }
                                                                            },
                                                                            { "text": " • " },
                                                                            { "text": "1987" }
                                                                        ]
                                                                    },
                                                                    "lengthText": { "runs": [ { "text": "3:33" } ] },
                                                                    "thumbnail": {
                                                                        "thumbnails": [
                                                                            { "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/sdefault.jpg", "width": 120, "height": 90 }
                                                                        ]
                                                                    }
                                                                }
                                                            }
                                                        ],
                                                        "continuations": [
                                                            { "nextRadioContinuationData": { "continuation": "cont-token-1" } }
                                                        ]
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            ]
                        }
                    }
                }
            }
        });
        let out = map_next_queue(&data, false, "");
        assert_eq!(out["continuation"], "cont-token-1");
        let tracks = out["tracks"].as_array().unwrap();
        assert_eq!(tracks.len(), 1);
        let t = &tracks[0];
        assert_eq!(t["videoId"], "dQw4w9WgXcQ");
        assert_eq!(t["artists"][0]["id"], "UCuAXFkgcl1yUgX2");
        assert_eq!(t["album"]["id"], "MPREb_XYZ");
        assert_eq!(t["year"], "1987");
        assert_eq!(t["durationSeconds"], 213);
    }

    #[test]
    fn maps_album_browse_shape() {
        let data = json!({
            "contents": {
                "twoColumnBrowseResultsRenderer": {
                    "tabs": [
                        {
                            "tabRenderer": {
                                "content": {
                                    "sectionListRenderer": {
                                        "contents": [
                                            {
                                                "musicResponsiveHeaderRenderer": {
                                                    "title": { "runs": [ { "text": "Parachutes" } ] },
                                                    "subtitle": {
                                                        "runs": [
                                                            { "text": "Coldplay" },
                                                            { "text": " • " },
                                                            { "text": "2000" }
                                                        ]
                                                    },
                                                    "thumbnail": {
                                                        "musicThumbnailRenderer": {
                                                            "thumbnail": {
                                                                "thumbnails": [
                                                                    { "url": "https://lh3.googleusercontent.com/cover=s544", "width": 544, "height": 544 }
                                                                ]
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        ]
                                    }
                                }
                            }
                        }
                    ],
                    "secondaryContents": {
                        "sectionListRenderer": {
                            "contents": [
                                {
                                    "musicShelfRenderer": {
                                        "contents": [
                                            {
                                                "musicResponsiveListItemRenderer": {
                                                    "playlistItemData": { "videoId": "yKNxeF4KMsY" },
                                                    "flexColumns": [
                                                        {
                                                            "musicResponsiveListItemFlexColumnRenderer": {
                                                                "text": { "runs": [ { "text": "Yellow" } ] }
                                                            }
                                                        },
                                                        {
                                                            "musicResponsiveListItemFlexColumnRenderer": {
                                                                "text": {
                                                                    "runs": [
                                                                        { "text": "Coldplay" },
                                                                        { "text": " • " },
                                                                        { "text": "Parachutes" },
                                                                        { "text": " • " },
                                                                        { "text": "4:29" }
                                                                    ]
                                                                }
                                                            }
                                                        }
                                                    ],
                                                    "thumbnail": {
                                                        "musicThumbnailRenderer": {
                                                            "thumbnail": {
                                                                "thumbnails": [
                                                                    { "url": "https://i.ytimg.com/vi/yKNxeF4KMsY/sdefault.jpg", "width": 120, "height": 90 }
                                                                ]
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        ]
                                    }
                                }
                            ]
                        }
                    }
                }
            }
        });
        let out = map_browse_result(&data, "MPREb_PvMNqFUp1oW", "");
        assert_eq!(out["type"], "album");
        assert_eq!(out["title"], "Parachutes");
        assert_eq!(out["id"], "MPREb_PvMNqFUp1oW");
        assert_eq!(out["trackCount"], 1);
        assert_eq!(out["tracks"][0]["videoId"], "yKNxeF4KMsY");
        assert_eq!(out["tracks"][0]["durationSeconds"], 269);
    }

    #[test]
    fn maps_artist_browse_shape() {
        let data = json!({
            "header": {
                "musicImmersiveHeaderRenderer": {
                    "title": { "runs": [ { "text": "Coldplay" } ] },
                    "subscriptionButton": {
                        "subscribeButtonRenderer": {
                            "subscriberCountText": { "runs": [ { "text": "45.5M subscribers" } ] }
                        }
                    },
                    "thumbnail": {
                        "musicThumbnailRenderer": {
                            "thumbnail": {
                                "thumbnails": [
                                    { "url": "https://lh3.googleusercontent.com/a/coldplay", "width": 232, "height": 232 }
                                ]
                            }
                        }
                    }
                }
            },
            "contents": {
                "singleColumnBrowseResultsRenderer": {
                    "tabs": [
                        {
                            "tabRenderer": {
                                "content": {
                                    "sectionListRenderer": {
                                        "contents": [
                                            {
                                                "musicShelfRenderer": {
                                                    "contents": [
                                                        {
                                                            "musicResponsiveListItemRenderer": {
                                                                "playlistItemData": { "videoId": "yKNxeF4KMsY" },
                                                                "flexColumns": [
                                                                    {
                                                                        "musicResponsiveListItemFlexColumnRenderer": {
                                                                            "text": { "runs": [ { "text": "Yellow" } ] }
                                                                        }
                                                                    },
                                                                    {
                                                                        "musicResponsiveListItemFlexColumnRenderer": {
                                                                            "text": {
                                                                                "runs": [
                                                                                    { "text": "Coldplay" },
                                                                                    { "text": " • " },
                                                                                    { "text": "Parachutes" },
                                                                                    { "text": " • " },
                                                                                    { "text": "4:29" }
                                                                                ]
                                                                            }
                                                                        }
                                                                    }
                                                                ],
                                                                "thumbnail": {
                                                                    "musicThumbnailRenderer": {
                                                                        "thumbnail": {
                                                                            "thumbnails": [
                                                                                { "url": "https://i.ytimg.com/vi/yKNxeF4KMsY/sdefault.jpg", "width": 120, "height": 90 }
                                                                            ]
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    ]
                                                }
                                            }
                                        ]
                                    }
                                }
                            }
                        }
                    ]
                }
            }
        });
        let out = map_browse_result(&data, "UCPMqWv", "");
        assert_eq!(out["type"], "artist");
        assert_eq!(out["name"], "Coldplay");
        assert_eq!(out["subscribers"], "45.5M subscribers");
        assert_eq!(out["songs"].as_array().unwrap().len(), 1);
        assert_eq!(out["songs"][0]["title"], "Yellow");
    }

    #[test]
    fn maps_home_sections_and_pins_quick_picks() {
        let data = json!({
            "contents": {
                "singleColumnBrowseResultsRenderer": {
                    "tabs": [
                        {
                            "tabRenderer": {
                                "content": {
                                    "sectionListRenderer": {
                                        "contents": [
                                            {
                                                "musicCarouselShelfRenderer": {
                                                    "header": {
                                                        "musicCarouselShelfBasicHeaderRenderer": {
                                                            "title": { "runs": [ { "text": "Forgotten favourites" } ] }
                                                        }
                                                    },
                                                    "contents": [
                                                        {
                                                            "musicTwoRowItemRenderer": {
                                                                "title": { "runs": [ { "text": "Some album" } ] },
                                                                "subtitle": { "runs": [ { "text": "Some artist" } ] },
                                                                "navigationEndpoint": {
                                                                    "browseEndpoint": { "browseId": "MPREb_abc" }
                                                                },
                                                                "thumbnailRenderer": {
                                                                    "musicThumbnailRenderer": {
                                                                        "thumbnail": {
                                                                            "thumbnails": [
                                                                                { "url": "https://lh3.googleusercontent.com/x=s60", "width": 60, "height": 60 }
                                                                            ]
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    ]
                                                }
                                            },
                                            {
                                                "musicCarouselShelfRenderer": {
                                                    "header": {
                                                        "musicCarouselShelfBasicHeaderRenderer": {
                                                            "title": { "runs": [ { "text": "Quick picks" } ] }
                                                        }
                                                    },
                                                    "numItemsPerColumn": "4",
                                                    "contents": [
                                                        {
                                                            "musicResponsiveListItemRenderer": {
                                                                "playlistItemData": { "videoId": "vid0" },
                                                                "flexColumns": [
                                                                    {
                                                                        "musicResponsiveListItemFlexColumnRenderer": {
                                                                            "text": { "runs": [ { "text": "First song" } ] }
                                                                        }
                                                                    },
                                                                    {
                                                                        "musicResponsiveListItemFlexColumnRenderer": {
                                                                            "text": {
                                                                                "runs": [
                                                                                    { "text": "Artist A" },
                                                                                    { "text": " • " },
                                                                                    { "text": "3:20" }
                                                                                ]
                                                                            }
                                                                        }
                                                                    }
                                                                ],
                                                                "thumbnail": {
                                                                    "musicThumbnailRenderer": {
                                                                        "thumbnail": {
                                                                            "thumbnails": [
                                                                                { "url": "https://i.ytimg.com/vi/vid0/sdefault.jpg", "width": 120, "height": 90 }
                                                                            ]
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    ]
                                                }
                                            }
                                        ]
                                    }
                                }
                            }
                        }
                    ]
                }
            }
        });
        let out = map_home_sections(&data, "");
        let items = out["items"].as_array().unwrap();
        assert_eq!(items.len(), 2);
        // Quick picks must be pinned at index 0.
        assert_eq!(items[0]["title"], "Quick picks");
        assert_eq!(items[0]["itemsPerColumn"], 4);
        let contents = items[0]["contents"].as_array().unwrap();
        assert_eq!(contents[0]["videoId"], "vid0");
        assert_eq!(contents[0]["title"], "First song");
        // Node parity: the mapper uses the full subtitle run as the
        // artist name (artists: [{ id: null, name: itemSubtitle }]).
        assert_eq!(contents[0]["artists"][0]["name"], "Artist A • 3:20");
        assert_eq!(out["continuation"], Value::Null);
    }
}
