//! Watch history, search history and their rankings, persisted as JSON in the app's
//! private directory.

use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, MutexGuard};

const MAX_ENTRIES: usize = 200;
const MAX_QUERIES: usize = 100;
const HALF_LIFE_DAYS: f64 = 14.0;
const DAY_MS: f64 = 86_400_000.0;
const SAVE_EVERY_MS: i64 = 30_000;
const QUERIES_FILE: &str = "searches.json";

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

#[derive(Serialize, Deserialize, Clone, Default)]
pub struct Query {
    pub text: String,
    #[serde(default)]
    pub count: u32,
    #[serde(default)]
    pub last: i64, // epoch ms
}

struct Store {
    path: String,
    queries_path: String,
    entries: Vec<Entry>,
    queries: Vec<Query>,
    last_save: i64, // epoch ms; watch time is flushed to disk at most every SAVE_EVERY_MS
}

static STORE: Mutex<Store> = Mutex::new(Store {
    path: String::new(),
    queries_path: String::new(),
    entries: Vec::new(),
    queries: Vec::new(),
    last_save: 0,
});

fn lock() -> MutexGuard<'static, Store> {
    STORE.lock().unwrap_or_else(|e| e.into_inner())
}

// ------------------------------------------------------------------ persistence

fn read_json<T: serde::de::DeserializeOwned>(path: &str) -> Vec<T> {
    std::fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn write_json<T: Serialize>(path: &str, items: &[T]) {
    if path.is_empty() {
        return;
    }
    if let Ok(json) = serde_json::to_string(items) {
        let tmp = format!("{path}.tmp");
        if std::fs::write(&tmp, json).is_ok() {
            let _ = std::fs::rename(&tmp, path);
        }
    }
}

fn save(st: &Store) {
    write_json(&st.path, &st.entries);
}

fn save_queries(st: &Store) {
    write_json(&st.queries_path, &st.queries);
}

pub fn init(path: &str) {
    let queries_path = Path::new(path)
        .with_file_name(QUERIES_FILE)
        .to_string_lossy()
        .into_owned();
    let mut st = lock();
    st.entries = read_json(path);
    st.queries = read_json(&queries_path);
    st.path = path.to_string();
    st.queries_path = queries_path;
}

/// A file next to the history file, in the app's private directory.
pub fn data_path(name: &str) -> Option<PathBuf> {
    let st = lock();
    Path::new(&st.path).parent().map(|dir| dir.join(name))
}

// ------------------------------------------------------------------ ranking

fn decay(last: i64, now: i64) -> f64 {
    let age_days = (now - last).max(0) as f64 / DAY_MS;
    0.5f64.powf(age_days / HALF_LIFE_DAYS)
}

/// Higher = watched more. Play count plus watched fraction, decayed so the ranking follows
/// what the user watches lately (half-life: 14 days).
fn score(e: &Entry, now: i64) -> f64 {
    let dur_ms = (e.duration.max(0) * 1000).max(60_000) as f64;
    let fraction = (e.watch_ms.max(0) as f64 / dur_ms).min(e.plays as f64 * 1.5);
    (e.plays as f64 + fraction) * decay(e.last_played, now)
}

fn by_score_desc(a: &(f64, &Entry), b: &(f64, &Entry)) -> Ordering {
    b.0.partial_cmp(&a.0)
        .unwrap_or(Ordering::Equal)
        .then(b.1.last_played.cmp(&a.1.last_played))
}

// ------------------------------------------------------------------ watch history

pub fn record_play(mut incoming: Entry, now: i64) {
    if incoming.url.is_empty() {
        return;
    }
    let mut st = lock();
    if let Some(i) = st.entries.iter().position(|e| e.url == incoming.url) {
        let e = &mut st.entries[i];
        let keep = |new: String, old: &mut String| {
            if !new.is_empty() {
                *old = new
            }
        };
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

pub fn remove(url: &str) {
    let mut st = lock();
    let before = st.entries.len();
    st.entries.retain(|e| e.url != url);
    if st.entries.len() != before {
        save(&st);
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

/// The `n` most-watched videos: what the recommendations are built from.
pub fn top_urls(n: usize, now: i64) -> Vec<String> {
    top(n, now).into_iter().map(|e| e.url).collect()
}

/// Everything ever watched (recommendations only suggest new videos).
pub fn known_urls() -> HashSet<String> {
    lock().entries.iter().map(|e| e.url.clone()).collect()
}

// ------------------------------------------------------------------ search history

fn bump(queries: &mut Vec<Query>, text: &str, now: i64) {
    let text = text.trim();
    if text.is_empty() {
        return;
    }
    let key = text.to_lowercase();
    if let Some(i) = queries.iter().position(|q| q.text.to_lowercase() == key) {
        let q = &mut queries[i];
        q.text = text.to_string();
        q.count += 1;
        q.last = now;
    } else {
        queries.push(Query { text: text.to_string(), count: 1, last: now });
    }
    if queries.len() > MAX_QUERIES {
        queries.sort_by(|a, b| b.last.cmp(&a.last));
        queries.truncate(MAX_QUERIES);
    }
}

fn latest(queries: &[Query], n: usize) -> Vec<String> {
    let mut v: Vec<&Query> = queries.iter().collect();
    v.sort_by(|a, b| b.last.cmp(&a.last));
    v.into_iter().take(n).map(|q| q.text.clone()).collect()
}

fn most_searched(queries: &[Query], n: usize, now: i64) -> Vec<String> {
    let mut v: Vec<(f64, &Query)> = queries
        .iter()
        .map(|q| (q.count as f64 * decay(q.last, now), q))
        .collect();
    v.sort_by(|a, b| b.0.partial_cmp(&a.0).unwrap_or(Ordering::Equal));
    v.into_iter().take(n).map(|(_, q)| q.text.clone()).collect()
}

pub fn record_search(text: &str, now: i64) {
    let mut st = lock();
    bump(&mut st.queries, text, now);
    save_queries(&st);
}

/// Most recent searches first.
pub fn recent_searches(limit: usize) -> Vec<String> {
    latest(&lock().queries, limit)
}

/// The searches done most often (and lately): what the recommendations are built from.
pub fn top_searches(n: usize, now: i64) -> Vec<String> {
    most_searched(&lock().queries, n, now)
}

pub fn remove_search(text: &str) {
    let mut st = lock();
    let key = text.trim().to_lowercase();
    st.queries.retain(|q| q.text.to_lowercase() != key);
    save_queries(&st);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn most_watched_first() {
        let now = 1_000_000_000_000;
        let entry = |url: &str| Entry {
            url: url.into(),
            title: url.into(),
            duration: 300,
            ..Default::default()
        };
        record_play(entry("a"), now);
        record_play(entry("b"), now);
        record_play(entry("b"), now);
        let t = top(10, now);
        assert_eq!(t[0].url, "b");
        assert_eq!(t[1].url, "a");
    }

    #[test]
    fn searches_are_counted_and_ranked() {
        let now = 1_000_000_000_000;
        let mut q = Vec::new();
        bump(&mut q, "เพลงใหม่", now);
        bump(&mut q, "  ข่าว ", now + 1);
        bump(&mut q, "เพลงใหม่", now + 2);
        bump(&mut q, "", now + 3);
        assert_eq!(q.len(), 2);
        assert_eq!(most_searched(&q, 1, now + 3), vec!["เพลงใหม่"]);
        assert_eq!(latest(&q, 2), vec!["เพลงใหม่", "ข่าว"]);
    }
}
