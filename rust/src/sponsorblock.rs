//! SponsorBlock: fetch segments for the current video and tell the player where to skip.

use crate::net::{http, runtime};
use serde_json::Value;
use std::sync::{Mutex, MutexGuard};

struct State {
    enabled: bool,
    current: String,
    segments: Vec<(i64, i64)>, // ms
}

static STATE: Mutex<State> =
    Mutex::new(State { enabled: true, current: String::new(), segments: Vec::new() });

fn lock() -> MutexGuard<'static, State> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

fn parse(v: &Value) -> Vec<(i64, i64)> {
    v.as_array()
        .into_iter()
        .flatten()
        .filter_map(|o| {
            let seg = o.get("segment")?.as_array()?;
            let start = seg.first()?.as_f64()?;
            let end = seg.get(1)?.as_f64()?;
            Some(((start * 1000.0) as i64, (end * 1000.0) as i64))
        })
        .collect()
}

async fn fetch(video_id: &str) -> Result<Vec<(i64, i64)>, reqwest::Error> {
    let resp = http()
        .get("https://sponsor.ajay.app/api/skipSegments")
        .query(&[
            ("videoID", video_id),
            ("categories", r#"["sponsor","selfpromo","interaction"]"#),
        ])
        .send()
        .await?;
    if !resp.status().is_success() {
        return Ok(Vec::new()); // 404 = no segments
    }
    Ok(parse(&resp.json::<Value>().await?))
}

/// Blocking: fetches the segments of `video_id` (call from a background thread).
/// The result is dropped if another video was selected meanwhile.
pub fn load(video_id: &str) {
    {
        let mut st = lock();
        st.current = video_id.to_string();
        st.segments.clear();
    }
    let segments = runtime().block_on(fetch(video_id)).unwrap_or_default();
    let mut st = lock();
    if st.current == video_id {
        st.segments = segments;
    }
}

pub fn clear() {
    let mut st = lock();
    st.current.clear();
    st.segments.clear();
}

pub fn set_enabled(enabled: bool) {
    lock().enabled = enabled;
}

/// End of the segment containing `pos_ms`, or -1 when playback should continue.
pub fn skip_target(pos_ms: i64) -> i64 {
    let st = lock();
    if !st.enabled {
        return -1;
    }
    st.segments
        .iter()
        .find(|(s, e)| pos_ms >= *s && pos_ms < *e - 400)
        .map_or(-1, |(_, e)| *e)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn skips_inside_segment_only() {
        let segs = parse(&serde_json::json!([{"segment": [10.0, 20.0], "category": "sponsor"}]));
        assert_eq!(segs, vec![(10_000, 20_000)]);
        let mut st = lock();
        st.enabled = true;
        st.segments = segs;
        drop(st);
        assert_eq!(skip_target(12_000), 20_000);
        assert_eq!(skip_target(5_000), -1);
    }
}
