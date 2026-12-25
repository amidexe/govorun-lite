//! Keep stable's closed day DTO readable. Optional counters live in
//! the existing opaque projection; old writers may discard unsupported metrics.
use crate::statistics_sync::MAX_TOTAL;
use serde_json::{json, Map, Value};

const STYLE_COUNTERS: [&str; 3] = ["styleAttempts", "styleFailures", "styleSlow"];
const DICTATION_COUNTERS: [&str; 2] = ["keyboardDictations", "birdDictations"];
// Do not extend the fixed-size styleCounters tuple read by older versions.
const IMPROVEMENT_COUNTERS: [&str; 2] = ["dictationImprovements", "textImprovements"];

fn take_days<const N: usize>(value: &mut Value, keys: &[&str; N]) -> Option<Value> {
    let mut quality = Map::new();
    for (date, day) in value.as_object_mut()? {
        let Some(fields) = day.as_object_mut() else { continue };
        let counts: [i64; N] = std::array::from_fn(|index| {
            fields.remove(keys[index]).and_then(|value| value.as_i64()).unwrap_or(0)
        });
        if counts.iter().any(|&count| count > 0) { quality.insert(date.clone(), json!(&counts[..])); }
    }
    (!quality.is_empty()).then_some(Value::Object(quality))
}
fn restore_days<const N: usize>(value: &mut Value, quality: &Value, keys: &[&str; N]) {
    let Some(days) = value.as_object_mut() else { return };
    for (date, day) in days {
        let Some(values) = quality[date].as_array().filter(|v| v.len() == keys.len()) else { continue; };
        let counts: [i64; N] = std::array::from_fn(|index| values[index].as_i64().unwrap_or(-1));
        if !counts.iter().all(|count| (0..=MAX_TOTAL).contains(count)) { continue; }
        if keys.as_slice() == STYLE_COUNTERS && (counts[1] > counts[0] || counts[2] > counts[0] - counts[1]) { continue; }
        if keys.as_slice() == IMPROVEMENT_COUNTERS {
            let successes = day.get("styleAttempts").and_then(Value::as_i64).unwrap_or(0)
                .saturating_sub(day.get("styleFailures").and_then(Value::as_i64).unwrap_or(0));
            if counts[0] + counts[1] > successes { continue; }
        }
        if let Some(fields) = day.as_object_mut() {
            for (key, count) in keys.iter().zip(counts) { fields.insert((*key).into(), json!(count)); }
        }
    }
}
fn restore_counters<const N: usize>(state: &mut Value, quality: &Value, keys: &[&str; N]) {
    if state["epoch"].as_i64().is_none() || state["epoch"] != quality["epoch"] { return; }
    restore_days(&mut state["days"], &quality["days"], keys);
    if let Some(accounts) = state["accounts"].as_object_mut() {
        for (id, account) in accounts {
            for field in ["acknowledgedDays", "carriedDays"] {
                restore_days(&mut account[field], &quality["accounts"][id][field], keys);
            }
        }
    }
}
pub(crate) fn restore(mut state: Value, projection: &Value) -> Value {
    restore_counters(&mut state, &projection["styleCounters"], &STYLE_COUNTERS);
    restore_counters(&mut state, &projection["dictationCounters"], &DICTATION_COUNTERS);
    restore_counters(&mut state, &projection["improvementCounters"], &IMPROVEMENT_COUNTERS);
    state
}
pub(super) fn decode(value: Value) -> Value {
    if value.get("state").is_some() && value.get("projection").is_some()
        && value.get("schemaVersion").is_none_or(|version| version == 1) {
        restore(value["state"].clone(), &value["projection"])
    } else { value }
}
fn take_counters<const N: usize>(state: &mut Value, keys: &[&str; N]) -> Option<Value> {
    let mut quality = json!({"epoch":state["epoch"]});
    if let Some(days) = take_days(&mut state["days"], keys) { quality["days"] = days; }
    if let Some(accounts) = state["accounts"].as_object_mut() {
        for (id, account) in accounts {
            for field in ["acknowledgedDays", "carriedDays"] {
                if let Some(days) = take_days(&mut account[field], keys) { quality["accounts"][id][field] = days; }
            }
        }
    }
    quality.as_object().is_some_and(|v| v.len() > 1).then_some(quality)
}
pub(super) fn encode(state: &mut Value, projection: &mut Value) {
    if let Some(quality) = take_counters(state, &STYLE_COUNTERS) { projection["styleCounters"] = quality; }
    if let Some(counts) = take_counters(state, &DICTATION_COUNTERS) { projection["dictationCounters"] = counts; }
    if let Some(counts) = take_counters(state, &IMPROVEMENT_COUNTERS) { projection["improvementCounters"] = counts; }
}
