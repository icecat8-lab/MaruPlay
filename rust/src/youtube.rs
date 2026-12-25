//! YouTube search and stream resolution (RustyPipe) plus stream selection.
//!
//! RustyPipe models are read through `serde_json::Value`, so the JSON handed to
//! Kotlin stays small and stable whatever RustyPipe adds to its structs.

use crate::net::{http, runtime};
use crate::store;
use rustypipe::client::{ClientType, RustyPipe};
use rustypipe::model::VideoItem;
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::{Duration, Instant};
use tokio::time::timeout;

/// Player clients to try, in order, by their serde name in `ClientType`. `android_vr` serves
/// plain files without a PO token; iOS serves an HLS manifest without one. A name this
/// library version does not know is skipped, and the stream probe drops clients whose
/// streams YouTube rejects.
const CLIENT_ORDER: [&str; 4] = ["android_vr", "ios", "tv", "vision_os"];
// Generous: the first call of a session also downloads and prepares YouTube's player script.
const CLIENT_TIMEOUT: Duration = Duration::from_secs(20);
const SEARCH_TIMEOUT: Duration = Duration::from_secs(15);
const RELATED_TIMEOUT: Duration = Duration::from_secs(15);
/// Stream links stay valid for hours; reusing a fresh one makes re-opening a video instant.
const STREAM_TTL: Duration = Duration::from_secs(20 * 60);
/// Recommendations are built from this many of the most-watched videos...
const RECOMMENDATION_SEEDS: usize = 3;
/// ...and from this many of the most frequent searches.
const RECOMMENDATION_QUERIES: usize = 2;
const RECOMMENDATIONS_FILE: &str = "recommendations.json";

const FIREFOX_UA: &str = "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0";
const ANDROID_UA: &str = "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip";
const IOS_UA: &str = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
const VR_UA: &str = "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
const TV_UA: &str = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version";

fn client() -> &'static RustyPipe {
    static RP: OnceLock<RustyPipe> = OnceLock::new();
    RP.get_or_init(|| {
        // Enter (not block on) the runtime: this can run inside async code too.
        let _guard = runtime().enter();
        RustyPipe::new()
    })
}

// ------------------------------------------------------------------ helpers

fn text<'a>(v: &'a Value, key: &str) -> &'a str {
    v.get(key).and_then(Value::as_str).unwrap_or("")
}

fn int(v: &Value, key: &str, default: i64) -> i64 {
    v.get(key).and_then(Value::as_i64).unwrap_or(default)
}

fn watch_url(id: &str) -> String {
    format!("https://www.youtube.com/watch?v={id}")
}

fn best_thumb(thumbs: Option<&Value>) -> String {
    thumbs
        .and_then(Value::as_array)
        .and_then(|a| a.iter().max_by_key(|t| int(t, "width", 0)))
        .map(|t| text(t, "url").to_string())
        .unwrap_or_default()
}

/// Extracts the 11-character video id from a URL (or a bare id).
pub fn video_id(input: &str) -> Option<String> {
    let is_id = |t: &str| {
        t.len() == 11 && t.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
    };
    let s = input.trim();
    if is_id(s) {
        return Some(s.to_string());
    }
    let url = s.split('#').next().unwrap_or(s);
    if let Some(query) = url.split('?').nth(1) {
        for pair in query.split('&') {
            if let Some(v) = pair.strip_prefix("v=") {
                let id: String = v.chars().take(11).collect();
                if is_id(&id) {
                    return Some(id);
                }
            }
        }
    }
    ["youtu.be/", "/shorts/", "/embed/", "/live/"].iter().find_map(|marker| {
        let rest = url.split(marker).nth(1)?;
        let id: String = rest.chars().take(11).collect();
        is_id(&id).then_some(id)
    })
}

// ------------------------------------------------------------------ search

fn search_item(v: &Value) -> Option<Value> {
    let id = v.get("id")?.as_str().filter(|s| !s.is_empty())?;
    let channel = v.get("channel");
    let mut thumb = best_thumb(v.get("thumbnail"));
    if thumb.is_empty() {
        thumb = format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg");
    }
    Some(json!({
        "url": watch_url(id),
        "title": text(v, "name"),
        "uploader": channel.map_or("", |c| text(c, "name")),
        "duration": int(v, "duration", 0),
        "views": int(v, "view_count", -1),
        "thumb": thumb,
        "avatar": best_thumb(channel.and_then(|c| c.get("avatar"))),
        "date": text(v, "publish_date_txt"),
    }))
}

async fn search_items(query: &str) -> Result<Vec<Value>, String> {
    let rp = client();
    // `timeout` must be created inside the runtime, hence the async fn.
    let result = timeout(SEARCH_TIMEOUT, rp.query().search::<VideoItem, _>(query))
        .await
        .map_err(|_| "ค้นหาช้าเกินไป ลองใหม่อีกครั้ง".to_string())?
        .map_err(|e| e.to_string())?;
    Ok(result
        .items
        .items
        .iter()
        .filter_map(|item| serde_json::to_value(item).ok())
        .filter_map(|v| search_item(&v))
        .collect())
}

pub fn search(query: &str) -> Result<Value, String> {
    runtime().block_on(search_items(query)).map(Value::Array)
}

// ------------------------------------------------------------------ stream selection

fn bitrate(s: &Value) -> i64 {
    s.get("average_bitrate")
        .and_then(Value::as_i64)
        .filter(|b| *b > 0)
        .unwrap_or_else(|| int(s, "bitrate", 0))
}

/// DRM-protected streams carry a URL but cannot be played.
fn is_drm(s: &Value) -> bool {
    s.get("drm_track_type").is_some_and(|v| !v.is_null())
        || s.get("drm_systems").and_then(Value::as_array).is_some_and(|a| !a.is_empty())
}

/// Lower is better: H.264 plays everywhere, VP9 mostly, AV1 only on newer hardware.
fn video_rank(s: &Value) -> u8 {
    let mime = format!("{} {}", text(s, "mime"), text(s, "codec")).to_lowercase();
    if mime.contains("avc1") {
        0
    } else if mime.contains("vp9") || mime.contains("vp09") {
        1
    } else if mime.contains("av01") {
        2
    } else {
        3
    }
}

/// One URL per resolution (best codec, then highest bitrate), ascending by height.
fn per_height(streams: Option<&Value>) -> Vec<(i64, String)> {
    let mut best: BTreeMap<i64, (u8, i64, String)> = BTreeMap::new();
    for s in streams.and_then(Value::as_array).into_iter().flatten() {
        let (url, height) = (text(s, "url"), int(s, "height", 0));
        if url.is_empty() || height <= 0 || is_drm(s) {
            continue;
        }
        let (rank, rate) = (video_rank(s), bitrate(s));
        let better = best
            .get(&height)
            .map_or(true, |(r, b, _)| rank < *r || (rank == *r && rate > *b));
        if better {
            best.insert(height, (rank, rate, url.to_string()));
        }
    }
    best.into_iter().map(|(h, (_, _, url))| (h, url)).collect()
}

/// Best audio of the original (non-dubbed) track; AAC first, then highest bitrate.
fn best_audio(streams: Option<&Value>) -> Option<String> {
    let all: Vec<&Value> = streams
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter(|s| !text(s, "url").is_empty() && !is_drm(s))
        .collect();
    let original = |s: &&Value| match s.get("track") {
        Some(t) if t.is_object() => {
            t.get("is_default").and_then(Value::as_bool).unwrap_or(false)
                || text(t, "track_type").eq_ignore_ascii_case("original")
        }
        _ => true,
    };
    let originals: Vec<&Value> = all.iter().copied().filter(original).collect();
    let pool = if originals.is_empty() { &all } else { &originals };
    pool.iter()
        .min_by_key(|s| (!text(s, "mime").contains("mp4a") as u8, -bitrate(s)))
        .map(|s| text(s, "url").to_string())
}

fn query_param<'a>(url: &'a str, key: &str) -> Option<&'a str> {
    url.split(['?', '&'])
        .find_map(|kv| kv.split_once('=').filter(|(k, _)| *k == key).map(|(_, v)| v))
}

/// For error messages: which client minted a stream URL and whether it carries a PO token.
fn url_info(url: &str) -> String {
    let pot = if query_param(url, "pot").is_some() { "yes" } else { "no" };
    format!("c={} pot={pot}", query_param(url, "c").unwrap_or("?"))
}

/// Stream URLs carry the client that minted them (`c=IOS`, `c=ANDROID`, ...) and are only
/// served to that client's own User-Agent. The URL is the most reliable source of that client.
fn user_agent(stream_url: &str, client_type: &str) -> &'static str {
    let c = query_param(stream_url, "c").unwrap_or(client_type).to_lowercase();
    if c.contains("vr") {
        VR_UA
    } else if c.contains("ios") {
        IOS_UA
    } else if c.contains("android") {
        ANDROID_UA
    } else if c.starts_with("tv") {
        TV_UA
    } else {
        FIREFOX_UA
    }
}

fn pairs(list: Vec<(i64, String)>) -> Value {
    Value::Array(list.into_iter().map(|(h, u)| json!([h, u])).collect())
}

/// Which streams of a `VideoPlayer` to hand to the app.
#[derive(Clone, Copy, PartialEq)]
enum Mode {
    /// Progressive files: best quality, but most clients need a PO token for them now.
    Progressive,
    /// The HLS manifest only: iOS-style HLS needs no PO token at this time.
    Hls,
}

/// Builds the JSON handed to Kotlin from a serialized `VideoPlayer`.
fn describe(v: &Value, id: &str, mode: Mode) -> Result<Value, String> {
    let (video_only, muxed, audio) = match mode {
        Mode::Progressive => (
            per_height(v.get("video_only_streams")),
            per_height(v.get("video_streams")),
            best_audio(v.get("audio_streams")),
        ),
        Mode::Hls => (Vec::new(), Vec::new(), None),
    };
    let hls = v
        .get("hls_manifest_url")
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty());
    if hls.is_none() && muxed.is_empty() && (video_only.is_empty() || audio.is_none()) {
        return Err("ไม่พบสตรีมที่เล่นได้".to_string());
    }

    let sample = audio
        .as_deref()
        .or_else(|| video_only.last().map(|(_, u)| u.as_str()))
        .or_else(|| muxed.last().map(|(_, u)| u.as_str()))
        .or(hls)
        .unwrap_or("");
    let agent = user_agent(sample, text(v, "client_type"));

    let details = v.get("details").unwrap_or(&Value::Null);
    let title = Some(text(details, "name"))
        .filter(|t| !t.is_empty())
        .unwrap_or_else(|| text(details, "title"));
    let mut out = Map::new();
    out.insert("id".into(), json!(id));
    out.insert("title".into(), json!(title));
    out.insert("uploader".into(), json!(text(details, "channel_name")));
    out.insert("duration".into(), json!(int(details, "duration", 0)));
    out.insert("thumb".into(), json!(format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg")));
    out.insert("userAgent".into(), json!(agent));
    out.insert("videoOnly".into(), pairs(video_only));
    out.insert("muxed".into(), pairs(muxed));
    if let Some(a) = audio {
        out.insert("audio".into(), json!(a));
    }
    if let Some(h) = hls {
        out.insert("hls".into(), json!(h));
    }
    Ok(Value::Object(out))
}

/// Requests the first bytes of a progressive stream, the way the player will.
async fn probe_stream(url: &str, user_agent: &str) -> Result<(), String> {
    let status = http()
        .get(url)
        .header("User-Agent", user_agent)
        .header("Range", "bytes=0-")
        .send()
        .await
        .map_err(|e| format!("เชื่อมต่อสตรีมไม่ได้ ({e})"))?
        .status();
    if status.is_success() {
        Ok(())
    } else {
        Err(format!("YouTube ปฏิเสธ ({status}; {})", url_info(url)))
    }
}

/// Fetches an HLS master playlist and checks that it really is one.
async fn probe_hls(url: &str, user_agent: &str) -> Result<(), String> {
    let resp = http()
        .get(url)
        .header("User-Agent", user_agent)
        .send()
        .await
        .map_err(|e| format!("เชื่อมต่อ HLS ไม่ได้ ({e})"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("YouTube ปฏิเสธ ({status})"));
    }
    let body = resp.text().await.map_err(|e| e.to_string())?;
    if body.trim_start().starts_with("#EXTM3U") {
        Ok(())
    } else {
        Err("รายการเล่น HLS ไม่ถูกต้อง".to_string())
    }
}

/// A client whose URLs YouTube rejects (403) is dropped here instead of leaving the player
/// stuck on a stream that never loads.
async fn probe(resolved: &Value) -> Result<(), String> {
    let agent = text(resolved, "userAgent");
    let progressive = resolved.get("audio").and_then(Value::as_str).or_else(|| {
        resolved
            .get("muxed")
            .and_then(Value::as_array)
            .and_then(|m| m.last())
            .and_then(|p| p.get(1))
            .and_then(Value::as_str)
    });
    match (progressive, resolved.get("hls").and_then(Value::as_str)) {
        (Some(url), _) => probe_stream(url, agent).await,
        (None, Some(hls)) => probe_hls(hls, agent).await,
        (None, None) => Ok(()),
    }
}

fn locked<T>(m: &'static Mutex<T>) -> MutexGuard<'static, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn stream_cache() -> &'static Mutex<HashMap<String, (Instant, Value)>> {
    static CACHE: OnceLock<Mutex<HashMap<String, (Instant, Value)>>> = OnceLock::new();
    CACHE.get_or_init(Default::default)
}

/// Clients whose progressive streams YouTube rejected: HLS is tried first for them next time.
fn hls_first_clients() -> &'static Mutex<HashSet<String>> {
    static CLIENTS: OnceLock<Mutex<HashSet<String>>> = OnceLock::new();
    CLIENTS.get_or_init(Default::default)
}

fn is_hls_only(candidate: &Value) -> bool {
    candidate.get("audio").is_none()
        && candidate
            .get("muxed")
            .and_then(Value::as_array)
            .is_none_or(|m| m.is_empty())
}

async fn resolve_with(id: &str, client_name: &str) -> Result<Value, String> {
    let client_type: ClientType = serde_json::from_value(json!(client_name))
        .map_err(|_| "ไม่รองรับในเวอร์ชันนี้".to_string())?;
    let player = timeout(CLIENT_TIMEOUT, client().query().player_from_client(id, client_type))
        .await
        .map_err(|_| "หมดเวลา".to_string())?
        .map_err(|e| e.to_string())?;
    let value = serde_json::to_value(&player).map_err(|e| e.to_string())?;

    let hls_first = locked(hls_first_clients()).contains(client_name);
    let modes = if hls_first {
        [(Mode::Hls, "hls"), (Mode::Progressive, "mp4")]
    } else {
        [(Mode::Progressive, "mp4"), (Mode::Hls, "hls")]
    };
    let mut failures = Vec::new();
    let mut hls_probed = false;
    for (mode, label) in modes {
        if mode == Mode::Hls && hls_probed {
            continue; // the first candidate already was HLS-only
        }
        let candidate = match describe(&value, id, mode) {
            Ok(c) => c,
            Err(e) => {
                failures.push(format!("{label} {e}"));
                continue;
            }
        };
        hls_probed |= is_hls_only(&candidate);
        match probe(&candidate).await {
            Ok(()) => {
                if mode == Mode::Hls && !hls_first {
                    locked(hls_first_clients()).insert(client_name.to_string());
                }
                return Ok(candidate);
            }
            Err(e) => failures.push(format!("{label} {e}")),
        }
    }
    Err(failures.join("; "))
}

/// Tries the clients in order and returns the first one whose streams actually respond.
/// `skip` drops that many clients from the front (the player calls again with `skip + 1`
/// when YouTube rejects the streams of a client); `fresh` ignores the stream cache.
/// Every step has a timeout.
pub fn resolve(input: &str, skip: usize, fresh: bool) -> Result<Value, String> {
    let id = video_id(input).ok_or("ลิงก์ YouTube ไม่ถูกต้อง")?;
    if !fresh && skip == 0 {
        let hit = locked(stream_cache())
            .get(&id)
            .filter(|(at, _)| at.elapsed() < STREAM_TTL)
            .map(|(_, v)| v.clone());
        if let Some(v) = hit {
            return Ok(v);
        }
    }
    let mut errors = Vec::new();
    for name in CLIENT_ORDER.into_iter().skip(skip) {
        match runtime().block_on(resolve_with(&id, name)) {
            Ok(v) => {
                let mut cache = locked(stream_cache());
                cache.retain(|_, (at, _)| at.elapsed() < STREAM_TTL);
                cache.insert(id.clone(), (Instant::now(), v.clone()));
                return Ok(v);
            }
            Err(e) => errors.push(format!("{name}: {e}")),
        }
    }
    if errors.is_empty() {
        errors.push("YouTube ปฏิเสธสตรีมของทุกไคลเอนต์".to_string());
    }
    Err(errors.join(" | "))
}

/// Prepares the video the user most likely opens first (client, YouTube session, player
/// script, stream links) in the background, so it starts without waiting.
pub fn warm_up(now: i64) {
    if let Some(id) = store::top_urls(1, now).first().and_then(|u| video_id(u)) {
        let _ = resolve(&id, 0, false);
    }
}

// ------------------------------------------------------------------ recommendations

/// Videos YouTube shows next to `id`: same topic and style.
async fn related(id: &str) -> Result<Vec<Value>, String> {
    let details = timeout(RELATED_TIMEOUT, client().query().video_details(id))
        .await
        .map_err(|_| "หมดเวลา".to_string())?
        .map_err(|e| e.to_string())?;
    let value = serde_json::to_value(&details).map_err(|e| e.to_string())?;
    Ok(value
        .get("recommended")
        .and_then(|r| r.get("items"))
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(search_item)
        .collect())
}

/// New videos in the style of what the user watches and searches most: videos related to the
/// most-watched ones plus results of the most frequent searches, so someone who mostly listens
/// to music is offered more music. Saved to disk so the home page can show them before the
/// network answers.
pub fn recommend(limit: usize, now: i64) -> Result<Value, String> {
    let seeds: Vec<String> = store::top_urls(RECOMMENDATION_SEEDS, now)
        .iter()
        .filter_map(|u| video_id(u))
        .collect();
    let queries = store::top_searches(RECOMMENDATION_QUERIES, now);
    if seeds.is_empty() && queries.is_empty() {
        return Ok(Value::Array(Vec::new()));
    }

    // One failing source must not hide the others.
    let mut lists = Vec::new();
    for id in &seeds {
        if let Ok(items) = runtime().block_on(related(id)) {
            lists.push(items);
        }
    }
    for query in &queries {
        if let Ok(items) = runtime().block_on(search_items(query)) {
            lists.push(items);
        }
    }
    if lists.is_empty() {
        return Err("โหลดคำแนะนำไม่ได้".to_string());
    }

    // Take turns between the sources so every kind of video the user likes is represented.
    let mut seen = store::known_urls();
    let mut out = Vec::new();
    let longest = lists.iter().map(Vec::len).max().unwrap_or(0);
    'fill: for i in 0..longest {
        for list in &lists {
            let Some(item) = list.get(i) else { continue };
            if seen.insert(text(item, "url").to_string()) {
                out.push(item.clone());
                if out.len() >= limit {
                    break 'fill;
                }
            }
        }
    }
    let value = Value::Array(out);
    if let Some(path) = store::data_path(RECOMMENDATIONS_FILE) {
        let _ = std::fs::write(path, value.to_string());
    }
    Ok(value)
}

pub fn cached_recommendations() -> String {
    store::data_path(RECOMMENDATIONS_FILE)
        .and_then(|path| std::fs::read_to_string(path).ok())
        .unwrap_or_else(|| "[]".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_ids() {
        let id = "dQw4w9WgXcQ";
        assert_eq!(video_id(id).as_deref(), Some(id));
        assert_eq!(video_id("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=5").as_deref(), Some(id));
        assert_eq!(video_id("https://youtu.be/dQw4w9WgXcQ?si=x").as_deref(), Some(id));
        assert_eq!(video_id("https://www.youtube.com/shorts/dQw4w9WgXcQ").as_deref(), Some(id));
        assert_eq!(video_id("https://example.com/"), None);
    }

    #[test]
    fn user_agent_follows_the_stream_client() {
        assert_eq!(user_agent("https://a.googlevideo.com/videoplayback?id=1&c=IOS&n=2", ""), IOS_UA);
        assert_eq!(user_agent("https://a.googlevideo.com/videoplayback?c=ANDROID_VR", ""), VR_UA);
        assert_eq!(user_agent("https://a.googlevideo.com/videoplayback?c=WEB", "ios"), FIREFOX_UA);
        assert_eq!(user_agent("https://a.googlevideo.com/videoplayback?id=1", "ios"), IOS_UA);
    }

    #[test]
    fn reads_query_params() {
        let url = "https://a.googlevideo.com/videoplayback?id=1&c=IOS&pot=abc";
        assert_eq!(query_param(url, "c"), Some("IOS"));
        assert_eq!(query_param(url, "p"), None);
        assert_eq!(url_info(url), "c=IOS pot=yes");
    }

    #[test]
    fn prefers_h264_per_height() {
        let streams = json!([
            {"url": "vp9", "height": 720, "mime": "video/webm; codecs=\"vp9\"", "average_bitrate": 900},
            {"url": "avc", "height": 720, "mime": "video/mp4; codecs=\"avc1.4d401f\"", "average_bitrate": 600},
            {"url": "low", "height": 360, "mime": "video/mp4; codecs=\"avc1.4d401e\"", "average_bitrate": 300}
        ]);
        let picked = per_height(Some(&streams));
        assert_eq!(picked, vec![(360, "low".to_string()), (720, "avc".to_string())]);
    }
}
