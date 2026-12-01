//! Explicit, session-only additions at the OS insertion boundary. The published
//! transcript, last-dictation card, improvement provider and logs only see normal text.
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::Mutex;

#[derive(Clone, Copy, Default, Serialize, Deserialize, PartialEq)]
#[serde(deny_unknown_fields)]
struct Options {
    terms: bool,
    improvement: bool,
    timing: bool,
}
struct State {
    generation: u64,
    options: Options,
}
static STATE: Mutex<State> = Mutex::new(State {
    generation: 0,
    options: Options {
        terms: false,
        improvement: false,
        timing: false,
    },
});

pub fn invoke(method: &str, params: &Value) -> Result<Value, &'static str> {
    let mut state = STATE.lock().map_err(|_| "diagnostics_unavailable")?;
    match method {
        "dictationDebug.snapshot" if params == &json!({}) => (),
        "dictationDebug.configure" => {
            let options: Options =
                serde_json::from_value(params.clone()).map_err(|_| "invalid_parameters")?;
            if options != state.options {
                state.generation = state.generation.wrapping_add(1);
                state.options = options;
            }
        }
        _ => return Err("invalid_command"),
    }
    Ok(json!(state.options))
}

pub struct Capture {
    generation: u64,
    options: Options,
    changes: Vec<(String, String)>,
    improvement: Option<(String, String)>,
    timing: Option<[u64; 3]>,
}
pub fn begin() -> Capture {
    let (generation, options) = STATE
        .lock()
        .map(|s| (s.generation, s.options))
        .unwrap_or_default();
    Capture {
        generation,
        options,
        changes: Vec::new(),
        improvement: None,
        timing: None,
    }
}
impl Capture {
    pub fn timing(&mut self, ms: [u64; 3]) {
        if self.options.timing {
            self.timing = Some(ms);
        }
    }
    pub fn terms(&self) -> bool {
        self.options.terms
    }
    pub fn replaced(&mut self, changes: Vec<(String, String)>) {
        if self.options.terms {
            self.changes = changes;
        }
    }
    pub fn improved(&mut self, before: &str, after: &str) {
        if self.options.improvement && before != after {
            self.improvement = Some((before.into(), after.into()));
        }
    }
    pub fn insertion(&self, text: String) -> String {
        if self.changes.is_empty() && self.improvement.is_none() && self.timing.is_none() {
            return text;
        }
        if !STATE
            .lock()
            .is_ok_and(|state| state.generation == self.generation)
        {
            return text;
        }
        let mut output = text.strip_suffix(' ').unwrap_or(&text).to_owned();
        if !self.changes.is_empty() {
            output.push_str(include_str!("debug_labels/terms.txt").trim_end());
            for (from, to) in &self.changes {
                output.push('\n');
                output.push_str(from);
                output.push_str(" → ");
                output.push_str(to);
            }
        }
        if let Some((before, after)) = &self.improvement {
            output.push_str(include_str!("debug_labels/before.txt").trim_end());
            output.push('\n');
            output.push_str(before);
            output.push_str(include_str!("debug_labels/after.txt").trim_end());
            output.push('\n');
            output.push_str(after);
        }
        if let Some(ms) = self.timing {
            let labels = include_str!("debug_labels/timing.txt");
            output.push_str("\n\n");
            for (i, (label, value)) in labels.lines().zip(ms).enumerate() {
                if i > 0 {
                    output.push_str(" · ");
                }
                output.push_str(label);
                output.push(' ');
                output.push_str(&value.to_string());
                output.push_str(" ms");
            }
        }
        output
    }
}
