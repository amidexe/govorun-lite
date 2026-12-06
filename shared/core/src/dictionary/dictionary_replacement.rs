use crate::{dictionary_document, dictionary_regex, Error, Result};
use govorun_terms::{Matcher, VariantMatching};
use regex::{Regex, RegexBuilder, RegexSet, RegexSetBuilder};
use std::ops::Range;
use std::sync::{Arc, Mutex, OnceLock};

struct Rule {
    from: String,
    compiled: OnceLock<Regex>,
    to: String,
    yo: bool,
    layout: bool,
}

impl Rule {
    fn source(&self) -> String {
        let suffix = if self.layout { "[.,!?;:…]*" } else { "" };
        format!("{}{suffix}", regex::escape(&self.from))
    }

    fn pattern(&self) -> Result<&Regex> {
        if self.compiled.get().is_none() {
            let pattern = RegexBuilder::new(&self.source())
                .case_insensitive(true)
                .build()
                .map_err(|_| Error::InvalidRequest)?;
            let _ = self.compiled.set(pattern);
        }
        self.compiled.get().ok_or(Error::InvalidRequest)
    }
}

struct Compiled {
    raw: String,
    candidates: RegexSet,
    rules: Vec<Rule>,
    regex: OnceLock<Vec<dictionary_regex::Rule>>,
    phonetic: OnceLock<Option<Arc<Matcher>>>,
}

// One bounded dictionary cache. Never emitted, persisted or sent to an account.
static CACHE: Mutex<Option<Arc<Compiled>>> = Mutex::new(None);
const MAX_RESULT_BYTES: usize = 8 * 1024 * 1024;

fn compile(raw: &str) -> Result<Arc<Compiled>> {
    let mut cache = CACHE.lock().map_err(|_| Error::InvalidRequest)?;
    if let Some(cached) = cache.as_ref() {
        if cached.raw == raw {
            return Ok(cached.clone());
        }
    }
    let mut rules = Vec::new();
    for entry in dictionary_document::parse(raw)? {
        for from in entry
            .from
            .split(',')
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            let layout = layout_value(&entry.to);
            rules.push(Rule {
                from: from.to_owned(),
                compiled: OnceLock::new(),
                to: layout.clone().unwrap_or_else(|| entry.to.clone()),
                yo: from.to_lowercase() == "ё" && entry.to.to_lowercase() == "е",
                layout: layout.is_some(),
            });
        }
    }
    let candidates = RegexSetBuilder::new(rules.iter().map(Rule::source))
        .case_insensitive(true)
        .size_limit(16 * 1024 * 1024)
        .build()
        .map_err(|_| Error::InvalidRequest)?;
    let compiled = Arc::new(Compiled {
        raw: raw.to_owned(),
        candidates,
        rules,
        regex: OnceLock::new(),
        phonetic: OnceLock::new(),
    });
    *cache = Some(compiled.clone());
    Ok(compiled)
}

/// Index the same validated rules used for exact replacement. Layout commands,
/// deletions and prose expansions are not pronunciations of a term.
pub(crate) fn phonetic_matcher(raw: &str) -> Result<Option<Arc<Matcher>>> {
    let compiled = compile(raw)?;
    Ok(compiled.phonetic.get_or_init(|| {
        let mut names = Vec::new();
        let mut variants = Vec::new();
        for rule in &compiled.rules {
            let target = rule.to.as_str();
            if !target.bytes().any(|b| b.is_ascii_alphabetic())
                || !target.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, ' ' | '-' | '‑' | '+' | '#'))
                || target.split_whitespace().count() > 4
            {
                continue;
            }
            names.push(target);
            variants.push((rule.from.as_str(), target));
        }
        (!names.is_empty()).then(|| {
            Arc::new(Matcher::with_variants(&names, &variants, VariantMatching::Phonetic))
        })
    }).clone())
}

pub(crate) fn apply(raw: &str, text: &str, enabled: bool, regex_enabled: bool) -> Result<String> {
    apply_with(raw, text, enabled, regex_enabled, None).map(|(text, _)| text)
}

/// Keep the exact-replacement result for comparison. A term can only cover a continuous
/// slice left untouched by every explicit rule, including a zero-length deletion.
pub(crate) fn apply_with(
    raw: &str, text: &str, enabled: bool, regex_enabled: bool, terms: Option<&mut dyn FnMut(&str) -> String>,
) -> Result<(String, Option<String>)> {
    if !enabled || raw.trim().is_empty() || text.trim().is_empty() {
        let updated = terms.map(|apply| apply(text)).filter(|s| s != text);
        return Ok((text.to_owned(), updated));
    }
    let compiled = compile(raw)?;
    let mut result = text.to_owned();
    let mut layout = false;
    let mut open = terms.as_ref().map(|_| vec![0..text.len()]);
    let mut candidates = compiled.candidates.matches(&result);
    for (index, rule) in compiled.rules.iter().enumerate() {
        if !candidates.matched(index) { continue; }
        let mut out = String::new();
        let mut cursor = 0;
        let mut next_open = Vec::new();
        let copy = |start: usize, end: usize, out: &mut String, next: &mut Vec<Range<usize>>| {
            if let Some(open) = &open {
                move_open(open, start..end, out.len(), next);
            }
            out.push_str(&result[start..end]);
        };
        let mut push = |start: usize, end: usize, value: &str| -> Result<()> {
            if out.len() + start - cursor + value.len() > MAX_RESULT_BYTES {
                return Err(Error::ResponseTooLarge);
            }
            copy(cursor, start, &mut out, &mut next_open);
            out.push_str(value);
            cursor = end;
            Ok(())
        };
        if rule.yo {
            for (start,ch) in result.match_indices(['ё', 'Ё']) {
                push(start, start + ch.len(), if ch == "ё" { "е" } else { "Е" })?;
            }
        } else {
            let mut after_last = 0;
            for found in rule.pattern()?.find_iter(&result) {
                let (mut start, mut end) = (found.start(), found.end());
                if result[..start].chars().next_back().is_some_and(char::is_alphanumeric)
                    || result[end..].chars().next().is_some_and(char::is_alphanumeric) { continue; }
                if rule.layout {
                    start = after_last + result[after_last..start].trim_end_matches(horizontal_space).len();
                    end = result.len() - result[end..].trim_start_matches(horizontal_space).len();
                }
                push(start, end, &rule.to)?;
                after_last = end;
            }
        }
        if cursor == 0 { continue; }
        if out.len() + result.len() - cursor > MAX_RESULT_BYTES { return Err(Error::ResponseTooLarge); }
        copy(cursor, result.len(), &mut out, &mut next_open);
        if open.is_some() { open = Some(next_open); }
        if out != result {
            layout |= rule.layout;
            result = out;
            candidates = compiled.candidates.matches(&result);
        }
    }
    if regex_enabled {
        let rules = compiled.regex.get_or_init(|| dictionary_regex::rules(raw));
        let deadline = dictionary_regex::deadline();
        for rule in rules {
            let Some((updated, changes)) = rule.apply(&result, deadline) else { continue; };
            if let Some(open) = open.as_mut() {
                let mut next = Vec::new();
                let (mut input, mut output) = (0, 0);
                for change in &changes {
                    move_open(open, input..change.input.start, output, &mut next);
                    input = change.input.end;
                    output = change.output.end;
                }
                move_open(open, input..result.len(), output, &mut next);
                *open = next;
            }
            layout |= changes.iter().any(|change| updated[change.output.clone()].contains(['\n', '\t']));
            result = updated;
        }
    }
    let mut corrected = None;
    if let (Some(apply), Some(ranges)) = (terms, open) {
        let mut output = String::new();
        let mut last = 0;
        for mut range in ranges {
            // A character-level explicit rule can split a token. Only complete words may match.
            if result[..range.start].ends_with(char::is_alphanumeric) {
                let fragment = &result[range.clone()];
                range.start += fragment.len() - fragment.trim_start_matches(char::is_alphanumeric).len();
            }
            if result[range.end..].starts_with(char::is_alphanumeric) {
                range.end = range.start + result[range.clone()].trim_end_matches(char::is_alphanumeric).len();
            }
            if range.is_empty() { continue; }
            let raw = &result[range.clone()];
            let term = apply(raw);
            if raw != term {
                output.push_str(&result[last..range.start]);
                output.push_str(&term);
                last = range.end;
            }
        }
        if last > 0 {
            output.push_str(&result[last..]);
            corrected = Some(tidy(&output, layout));
        }
    }
    let plain = tidy(&result, layout);
    let changed = corrected.filter(|v| v != &plain);
    Ok((plain, changed))
}

fn move_open(open: &[Range<usize>], source: Range<usize>, output: usize, next: &mut Vec<Range<usize>>) {
    for range in &open[open.partition_point(|r| r.end <= source.start)..] {
        if range.start >= source.end { break; }
        let left = source.start.max(range.start);
        let right = source.end.min(range.end);
        if left < right { next.push(output + (left - source.start)..output + (right - source.start)); }
    }
}

fn tidy(text: &str, layout: bool) -> String {
    let mut space = false;
    text.trim_matches(|c: char| c.is_whitespace() && !(layout && matches!(c, '\n' | '\t')))
        .chars().filter(|c| {
            let keep = *c != ' ' || !space;
            space = *c == ' ';
            keep
        }).collect()
}

fn horizontal_space(c: char) -> bool { c.is_whitespace() && !matches!(c, '\r' | '\n') }

// Decode only a whole formatting replacement. Existing paths and arbitrary text
// containing backslashes retain their literal meaning and stored representation.
fn layout_value(value: &str) -> Option<String> {
    let mut result = String::new();
    let mut chars = value.chars();
    while let Some(c) = chars.next() {
        if c != '\\' { return None; }
        result.push(match chars.next()? { 'n' => '\n', 't' => '\t', _ => return None });
    }
    (!result.is_empty()).then_some(result)
}

pub(crate) fn is_layout(text: &str) -> bool {
    !text.is_empty() && text.chars().all(|c| matches!(c, '\n' | '\t'))
}
