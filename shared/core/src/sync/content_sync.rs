use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use crate::style_definition::Style;

pub(crate) const MAX_CUSTOM_STYLES: usize = crate::style_definition::MAX_PRESETS;

/// Portable content only. No account identity, credentials, IO or migration.
#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Document {
    schema_version: u32,
    dictionary: Dictionary,
    selected_custom_style_id: String,
    custom_styles: Vec<Style>,
}

impl Default for Document {
    fn default() -> Self {
        Self { schema_version: 1, dictionary: Dictionary { enabled: false, text: String::new() },
            selected_custom_style_id: String::new(), custom_styles: Vec::new() }
    }
}

impl Document {
    /// Enrollment asks only whether local data exists. The upload limits belong to
    /// the content stage, so an old over-limit style never holds the sign-in.
    pub(crate) fn meaningful(&self) -> bool {
        !self.dictionary.text.trim().is_empty() || !self.custom_styles.is_empty()
    }
}

#[derive(Clone, Deserialize, Serialize, PartialEq)]
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[serde(deny_unknown_fields)]
struct Dictionary { enabled: bool, text: String }

#[derive(Deserialize)]
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[serde(tag = "kind", rename_all = "camelCase", deny_unknown_fields)]
pub(crate) enum Command {
    ReadResponse { status: u16, body: String, etag: Option<String>, fallback: String },
    Validate { document: Document },
    Merge { base: Document, local: Document, remote: Document },
}

pub(crate) fn evaluate(command: Command) -> Result<Value> {
    if let Command::ReadResponse { status,body,etag,fallback }=&command {
        let etag=etag.clone().unwrap_or_else(||fallback.clone());
        if *status==304 {return Ok(json!({"configured":false,"etag":etag,"notModified":true,"document":Document::default()}))}
        let value:Value=serde_json::from_str(body).map_err(|_|Error::InvalidResponse)?;
        if value["schemaVersion"]!=1 || !value["configured"].is_boolean() {return Err(Error::InvalidResponse)}
        let document:Document=serde_json::from_value(value["document"].clone()).map_err(|_|Error::InvalidResponse)?;
        validate(&document).map_err(|_|Error::InvalidResponse)?;
        return Ok(json!({"configured":value["configured"],"etag":etag,"notModified":false,"document":document}))
    }
    let document = match command {
        Command::ReadResponse { .. }=>unreachable!(),
        Command::Validate { mut document } => {
            // The upload copy follows the editor's spacing rule before the limits.
            document.custom_styles.iter_mut().for_each(Style::normalize);
            validate(&document)?;
            document
        }
        Command::Merge { base, local, remote } => {
            for document in [&base, &local, &remote] { validate(document)?; }
            let merged = merge(base, local, remote);
            validate(&merged)?;
            merged
        }
    };
    Ok(json!({"document":document}))
}

pub(crate) fn validate(document: &Document) -> Result<()> {
    crate::dictionary_document::parse(&document.dictionary.text)?;
    let mut ids = HashSet::new();
    let valid = document.schema_version == 1
        && document.dictionary.text.len() <= 240 * 1024
        && document.custom_styles.len() <= MAX_CUSTOM_STYLES
        && document.custom_styles.iter().all(|style| {
            ids.insert(&style.id) && style.valid()
        })
        && (document.selected_custom_style_id.is_empty() || ids.contains(&document.selected_custom_style_id));
    if !valid || serde_json::to_vec(document).map_err(|_| Error::InvalidRequest)?.len() > 256 * 1024 {
        return Err(Error::InvalidRequest);
    }
    Ok(())
}

fn value<T: PartialEq>(base: &T, local: T, remote: T) -> T {
    if &local == base { remote } else { local }
}

pub(crate) fn merge(base: Document, local: Document, remote: Document) -> Document {
    let custom_styles = styles(&base.custom_styles, &local.custom_styles, &remote.custom_styles);
    let selected = value(&base.selected_custom_style_id, local.selected_custom_style_id, remote.selected_custom_style_id);
    Document {
        schema_version: 1,
        dictionary: Dictionary {
            enabled: value(&base.dictionary.enabled, local.dictionary.enabled, remote.dictionary.enabled),
            text: dictionary(&base.dictionary.text, &local.dictionary.text, &remote.dictionary.text),
        },
        selected_custom_style_id: if custom_styles.iter().any(|s| s.id == selected) { selected } else { String::new() },
        custom_styles,
    }
}

fn styles(base: &[Style], local: &[Style], remote: &[Style]) -> Vec<Style> {
    let index = |items: &[Style]| items.iter().cloned().map(|s| (s.id.clone(), s)).collect::<HashMap<_, _>>();
    let originals = index(base);
    let left = index(local);
    let right = index(remote);
    let mut seen = HashSet::new();
    remote.iter().chain(local).filter(|s| seen.insert(&s.id)).filter_map(|s| {
        let original = originals.get(&s.id);
        let a = left.get(&s.id);
        let b = right.get(&s.id);
        if (a.is_none() && b == original) || (b.is_none() && a == original) { return None; }
        match (original, a, b) {
            (Some(o), Some(a), Some(b)) => {
                let emoji_mode = value(&o.emoji_mode, a.emoji_mode.clone(), b.emoji_mode.clone());
                Some(Style {
                    id: a.id.clone(),
                    name: value(&o.name, a.name.clone(), b.name.clone()),
                    instruction: value(&o.instruction, a.instruction.clone(), b.instruction.clone()),
                    punctuation_mode: value(&o.punctuation_mode, a.punctuation_mode.clone(), b.punctuation_mode.clone()),
                    emoji_enabled: emoji_mode != "off",
                    emoji_mode,
                    profanity_filter_enabled: value(&o.profanity_filter_enabled, a.profanity_filter_enabled, b.profanity_filter_enabled),
                })
            }
            (_, Some(a), _) => Some(a.clone()),
            (_, _, b) => b.cloned(),
        }
    }).take(MAX_CUSTOM_STYLES).collect()
}

#[derive(Clone, PartialEq, Eq, Hash)]
enum LineKind {
    Regex(String),
    Comment(String),
    Literal(String),
}

type LineKey = (LineKind, usize);
type Line<'a> = (LineKey, &'a str);

fn lines(text: &str) -> Vec<Line<'_>> {
    let mut occurrences = HashMap::new();
    text.split(['\r', '\n'])
        .filter_map(|raw| {
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                return None;
            }
            let (identity, line) =
                if let Some(pattern) = crate::dictionary_regex::search_pattern(raw) {
                    (LineKind::Regex(pattern.to_owned()), raw)
                } else if trimmed.starts_with('#') {
                    (LineKind::Comment(trimmed.to_owned()), trimmed)
                } else {
                    let source = trimmed.split('=').next().unwrap_or(trimmed);
                    (LineKind::Literal(source.trim().to_lowercase()), trimmed)
                };
            let occurrence = occurrences.entry(identity.clone()).or_insert(0);
            let key = (identity, *occurrence);
            *occurrence += 1;
            Some((key, line))
        })
        .collect()
}

fn is_regex((key, _): &Line<'_>) -> bool {
    matches!(key.0, LineKind::Regex(_))
}

fn regex_keys<'a>(lines: &'a [Line<'_>]) -> impl Iterator<Item = &'a LineKey> {
    lines
        .iter()
        .filter(|line| is_regex(line))
        .map(|(key, _)| key)
}

// Text edits to a Find expression can change its key. In an ordered gap between
// surviving rules, a balanced set of replacements still belongs to the old slots.
fn align_regex_keys(base: &[Line<'_>], edited: &mut [Line<'_>], shared: &HashSet<LineKey>) {
    let before: Vec<_> = base.iter().filter(|line| is_regex(line)).collect();
    let positions: HashMap<_, _> = before
        .iter()
        .enumerate()
        .map(|(index, line)| (&line.0, index))
        .collect();
    let mut after: Vec<_> = edited.iter_mut().filter(|line| is_regex(line)).collect();
    let anchors: Vec<_> = after
        .iter()
        .enumerate()
        .filter_map(|(index, line)| positions.get(&line.0).map(|before| (*before, index)))
        .collect();
    if anchors.windows(2).any(|pair| pair[0].0 >= pair[1].0) {
        return;
    }

    let (mut before_start, mut after_start) = (0, 0);
    for (before_end, after_end) in anchors.into_iter().chain([(before.len(), after.len())]) {
        let originals = &before[before_start..before_end];
        let replacements = &mut after[after_start..after_end];
        if originals.len() == replacements.len() {
            for (original, replacement) in originals.iter().zip(replacements) {
                // A search already present on both clients has a common key.
                if !shared.contains(&replacement.0) {
                    replacement.0.clone_from(&original.0);
                }
            }
        }
        before_start = before_end + 1;
        after_start = after_end + 1;
    }
}

fn regex_order<'a>(
    primary: &'a [Line<'_>],
    secondary: &'a [Line<'_>],
    kept: impl Fn(&LineKey) -> bool,
) -> impl Iterator<Item = &'a LineKey> {
    let order: Vec<_> = regex_keys(primary).filter(|id| kept(id)).collect();
    let anchors: HashSet<_> = order.iter().copied().collect();
    let mut before = HashMap::new();
    let mut pending = Vec::new();
    for id in regex_keys(secondary).filter(|id| kept(id)) {
        if anchors.contains(id) {
            if !pending.is_empty() {
                before.insert(id, std::mem::take(&mut pending));
            }
        } else {
            pending.push(id);
        }
    }
    order
        .into_iter()
        .flat_map(move |id| before.remove(id).into_iter().flatten().chain([id]))
        .chain(pending)
}

fn dictionary(base: &str, local: &str, remote: &str) -> String {
    if local == base {
        return remote.to_owned();
    }
    if remote == base || local == remote {
        return local.to_owned();
    }
    let base = lines(base);
    let mut a = lines(local);
    let mut b = lines(remote);
    let local_regex: HashSet<_> = regex_keys(&a).collect();
    let shared = regex_keys(&b)
        .filter(|id| local_regex.contains(id))
        .cloned()
        .collect();
    align_regex_keys(&base, &mut a, &shared);
    align_regex_keys(&base, &mut b, &shared);
    let originals: HashMap<_, _> = base.iter().cloned().collect();
    let left: HashMap<_, _> = a.iter().cloned().collect();
    let right: HashMap<_, _> = b.iter().cloned().collect();
    let mut seen = HashSet::new();
    let resolved = |id: &LineKey| value(&originals.get(id), left.get(id), right.get(id)).copied();
    let (primary, secondary) = if regex_keys(&a).eq(regex_keys(&base)) {
        (&b, &a)
    } else {
        (&a, &b)
    };
    let mut order =
        regex_order(primary, secondary, |id| resolved(id).is_some()).filter_map(resolved);
    a.iter()
        .chain(&b)
        .filter(|(id, _)| seen.insert(id))
        .filter_map(|line| {
            let value = resolved(&line.0)?;
            if is_regex(line) {
                order.next()
            } else {
                Some(value)
            }
        })
        .collect::<Vec<_>>()
        .join("\n")
}
