//! Watch history and the "most watched" ranking, persisted as JSON.

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::HashSet;
use std::sync::{Mutex, MutexGuard};

const MAX_ENTRIES: usize = 200;
const HALF_LIFE_DAYS: f64 = 14.0;
const DAY_MS: f64 = 86_400_000.0;
const SAVE_EVERY_MS: i64 = 30_000;

#[derive(Serialize, Deserialize, Clone, Default)]
pub struct Entry {
    pub url: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub uploader: String,
    #[serde(default)]
    pub duration: i64, // seconds
    #[serde(default)]
    pub views: i64,
    #[serde(default)]
    pub thumb: String,
    #[serde(default)]
    pub avatar: String,
    #[serde(default)]
    pub date: String,
    #[serde(default)]
    pub plays: u32,
    #[serde(default)]
    pub last_played: i64, // epoch ms
    #[serde(default)]
    pub watch_ms: i64,
}

struct Store {
    path: String,
    entries: Vec<Entry>,
    last_save: i64, // epoch ms; watch time is flushed to disk at most every SAVE_EVERY_MS
}

static STORE: Mutex<Store> =
    Mutex::new(Store { path: String::new(), entries: Vec::new(), last_save: 0 });

fn lock() -> MutexGuard<'static, Store> {
    STORE.lock().unwrap_or_else(|e| e.into_inner())
}

/// Higher = watched more. Play count plus watched fraction, decayed so the ranking
/// follows what the user watches lately (half-life: 14 days).
fn score(e: &Entry, now: i64) -> f64 {
    let dur_ms = (e.duration.max(0) * 1000).max(60_000) as f64;
    let fraction = (e.watch_ms.max(0) as f64 / dur_ms).min(e.plays as f64 * 1.5);
    let age_days = (now - e.last_played).max(0) as f64 / DAY_MS;
    (e.plays as f64 + fraction) * 0.5f64.powf(age_days / HALF_LIFE_DAYS)
}

fn save(st: &Store) {
    if st.path.is_empty() {
        return;
    }
    if let Ok(json) = serde_json::to_string(&st.entries) {
        let tmp = format!("{}.tmp", st.path);
        if std::fs::write(&tmp, json).is_ok() {
            let _ = std::fs::rename(&tmp, &st.path);
        }
    }
}

fn by_score_desc(a: &(f64, &Entry), b: &(f64, &Entry)) -> Ordering {
    b.0.partial_cmp(&a.0)
        .unwrap_or(Ordering::Equal)
        .then(b.1.last_played.cmp(&a.1.last_played))
}

pub fn init(path: &str) {
    let mut st = lock();
    st.entries = std::fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default();
    st.path = path.to_string();
}

pub fn record_play(mut incoming: Entry, now: i64) {
    if incoming.url.is_empty() {
        return;
    }
    let mut st = lock();
    if let Some(i) = st.entries.iter().position(|e| e.url == incoming.url) {
        let e = &mut st.entries[i];
        let keep = |new: String, old: &mut String| if !new.is_empty() { *old = new };
        keep(incoming.title, &mut e.title);
        keep(incoming.uploader, &mut e.uploader);
        keep(incoming.thumb, &mut e.thumb);
        keep(incoming.avatar, &mut e.avatar);
        keep(incoming.date, &mut e.date);
        if incoming.duration > 0 {
            e.duration = incoming.duration;
        }
        if incoming.views >= 0 {
            e.views = incoming.views;
        }
        e.plays += 1;
        e.last_played = now;
    } else {
        incoming.plays = 1;
        incoming.last_played = now;
        incoming.watch_ms = 0;
        st.entries.push(incoming);
    }
    if st.entries.len() > MAX_ENTRIES {
        let mut ranked: Vec<(f64, Entry)> =
            st.entries.drain(..).map(|e| (score(&e, now), e)).collect();
        ranked.sort_by(|a, b| b.0.partial_cmp(&a.0).unwrap_or(Ordering::Equal));
        ranked.truncate(MAX_ENTRIES);
        st.entries = ranked.into_iter().map(|(_, e)| e).collect();
    }
    st.last_save = now;
    save(&st);
}

pub fn add_watch(url: &str, delta_ms: i64, now: i64) {
    let mut st = lock();
    if let Some(i) = st.entries.iter().position(|e| e.url == url) {
        let e = &mut st.entries[i];
        e.watch_ms += delta_ms.max(0);
        e.last_played = now;
        if now - st.last_save >= SAVE_EVERY_MS {
            st.last_save = now;
            save(&st);
        }
    }
}

pub fn top(limit: usize, now: i64) -> Vec<Entry> {
    let st = lock();
    let mut ranked: Vec<(f64, &Entry)> = st
        .entries
        .iter()
        .filter(|e| e.plays > 0)
        .map(|e| (score(e, now), e))
        .collect();
    ranked.sort_by(by_score_desc);
    ranked.into_iter().take(limit).map(|(_, e)| e.clone()).collect()
}

pub fn recent(limit: usize) -> Vec<Entry> {
    let mut v = lock().entries.clone();
    v.sort_by(|a, b| b.last_played.cmp(&a.last_played));
    v.truncate(limit);
    v
}

pub fn remove(url: &str) {
    let mut st = lock();
    let before = st.entries.len();
    st.entries.retain(|e| e.url != url);
    if st.entries.len() != before {
        save(&st);
    }
}

/// The `n` most-watched videos: what the recommendations are built from.
pub fn top_urls(n: usize, now: i64) -> Vec<String> {
    top(n, now).into_iter().map(|e| e.url).collect()
}

/// Everything ever watched (recommendations only suggest new videos).
pub fn known_urls() -> HashSet<String> {
    lock().entries.iter().map(|e| e.url.clone()).collect()
}

/// A file next to the history file, in the app's private directory.
pub fn data_path(name: &str) -> Option<std::path::PathBuf> {
    let st = lock();
    std::path::Path::new(&st.path).parent().map(|dir| dir.join(name))
}

pub fn clear() {
    let mut st = lock();
    st.entries.clear();
    save(&st);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(url: &str) -> Entry {
        Entry { url: url.into(), title: url.into(), duration: 300, ..Default::default() }
    }

    #[test]
    fn most_watched_first() {
        let now = 1_000_000_000_000;
        clear();
        record_play(entry("a"), now);
        record_play(entry("b"), now);
        record_play(entry("b"), now);
        let t = top(10, now);
        assert_eq!(t[0].url, "b");
        assert_eq!(t[1].url, "a");
    }
}
