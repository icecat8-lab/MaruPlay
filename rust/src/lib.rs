//! MaruPlay core. Everything that is not UI or platform glue lives here:
//! YouTube search/streams, stream selection, SponsorBlock, watch history and ranking.
//! Exposed to Kotlin through JNI (class `com.maru.play.Core`); every call is blocking,
//! so Kotlin invokes them from a background dispatcher.

mod net;
mod sponsorblock;
mod store;
mod youtube;

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use serde_json::{json, Value};
use std::any::Any;
use std::panic::{catch_unwind, AssertUnwindSafe};

// ------------------------------------------------------------------ JNI helpers

fn guard<T>(default: T, f: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or(default)
}

fn read(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(String::from).unwrap_or_default()
}

fn reply(env: &mut JNIEnv, s: String) -> jstring {
    env.new_string(s)
        .map(|j| j.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// `{"ok": value}` or `{"error": message}`.
fn envelope(result: Result<Value, String>) -> String {
    match result {
        Ok(v) => json!({ "ok": v }),
        Err(e) => json!({ "error": e }),
    }
    .to_string()
}

fn panic_message(payload: &(dyn Any + Send)) -> String {
    payload
        .downcast_ref::<&str>()
        .map(|s| s.to_string())
        .or_else(|| payload.downcast_ref::<String>().cloned())
        .unwrap_or_else(|| "unknown".to_string())
}

/// Runs `f`; a panic becomes `{"error": "internal error: <message>"}` instead of crashing the app.
fn guarded_envelope(f: impl FnOnce() -> Result<Value, String>) -> String {
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(result) => envelope(result),
        Err(payload) => envelope(Err(format!("internal error: {}", panic_message(&*payload)))),
    }
}

fn entries_json(entries: Vec<store::Entry>) -> String {
    serde_json::to_string(&entries).unwrap_or_else(|_| "[]".to_string())
}

// ------------------------------------------------------------------ app / history

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeInit(
    mut env: JNIEnv,
    _this: JObject,
    dir: JString,
) {
    let dir = read(&mut env, &dir);
    guard((), || {
        // RustyPipe keeps its cache in the working directory.
        let _ = std::env::set_current_dir(&dir);
        store::init(&format!("{dir}/history.json"));
    });
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeRecordPlay(
    mut env: JNIEnv,
    _this: JObject,
    entry_json: JString,
    now_ms: jlong,
) {
    let json = read(&mut env, &entry_json);
    guard((), || {
        if let Ok(entry) = serde_json::from_str::<store::Entry>(&json) {
            store::record_play(entry, now_ms);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeAddWatch(
    mut env: JNIEnv,
    _this: JObject,
    url: JString,
    delta_ms: jlong,
    now_ms: jlong,
) {
    let url = read(&mut env, &url);
    guard((), || store::add_watch(&url, delta_ms, now_ms));
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeRemove(
    mut env: JNIEnv,
    _this: JObject,
    url: JString,
) {
    let url = read(&mut env, &url);
    guard((), || store::remove(&url));
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeRecordSearch(
    mut env: JNIEnv,
    _this: JObject,
    query: JString,
    now_ms: jlong,
) {
    let query = read(&mut env, &query);
    guard((), || store::record_search(&query, now_ms));
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeSearches(
    mut env: JNIEnv,
    _this: JObject,
    limit: jint,
) -> jstring {
    let out = guard("[]".to_string(), || {
        serde_json::to_string(&store::recent_searches(limit.max(0) as usize))
            .unwrap_or_else(|_| "[]".to_string())
    });
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeRemoveSearch(
    mut env: JNIEnv,
    _this: JObject,
    query: JString,
) {
    let query = read(&mut env, &query);
    guard((), || store::remove_search(&query));
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeTop(
    mut env: JNIEnv,
    _this: JObject,
    limit: jint,
    now_ms: jlong,
) -> jstring {
    let out = guard("[]".to_string(), || {
        entries_json(store::top(limit.max(0) as usize, now_ms))
    });
    reply(&mut env, out)
}

// ------------------------------------------------------------------ YouTube

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeSearch(
    mut env: JNIEnv,
    _this: JObject,
    query: JString,
) -> jstring {
    let query = read(&mut env, &query);
    let out = guarded_envelope(|| youtube::search(&query));
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeResolve(
    mut env: JNIEnv,
    _this: JObject,
    input: JString,
    skip: jint,
    fresh: jboolean,
) -> jstring {
    let input = read(&mut env, &input);
    let out = guarded_envelope(|| youtube::resolve(&input, skip.max(0) as usize, fresh != 0));
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeRecommend(
    mut env: JNIEnv,
    _this: JObject,
    limit: jint,
    now_ms: jlong,
) -> jstring {
    let out = guarded_envelope(|| youtube::recommend(limit.max(0) as usize, now_ms));
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeCachedRecommendations(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    let out = guard("[]".to_string(), youtube::cached_recommendations);
    reply(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeWarmUp(
    _env: JNIEnv,
    _this: JObject,
    now_ms: jlong,
) {
    guard((), || youtube::warm_up(now_ms));
}

// ------------------------------------------------------------------ SponsorBlock

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeLoadSegments(
    mut env: JNIEnv,
    _this: JObject,
    video_id: JString,
) {
    let id = read(&mut env, &video_id);
    guard((), || sponsorblock::load(&id));
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeClearSegments(_env: JNIEnv, _this: JObject) {
    guard((), sponsorblock::clear);
}

#[no_mangle]
pub extern "system" fn Java_com_maru_play_Core_nativeSkipTarget(
    _env: JNIEnv,
    _this: JObject,
    pos_ms: jlong,
) -> jlong {
    guard(-1, || sponsorblock::skip_target(pos_ms))
}
