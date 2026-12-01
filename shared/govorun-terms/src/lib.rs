// SPDX-License-Identifier: MIT
//! Offline correction of registered personal terms in finalized dictation.
#![forbid(unsafe_code)]

mod compact_index;
pub use compact_index::CompactWordIndex;
mod initial;
mod latin;
mod metaphone;
mod word_index;
pub use word_index::{InvalidWordIndex, WordIndex};

use std::borrow::Cow;
use std::collections::{BTreeMap, HashMap};
use std::ops::Range;

type Index = HashMap<Box<str>, Option<usize>>;
type Sounds = HashMap<Box<[u8]>, Option<usize>>;

/// Controls whether explicitly supplied spellings also contribute sound keys.
#[derive(Clone, Copy, Eq, PartialEq)]
pub enum VariantMatching {
    Exact,
    Phonetic,
}

/// Immutable, owned index. Share it across dictations and rebuild after dictionary edits.
#[derive(Default)]
pub struct Matcher {
    names: Vec<Box<str>>,
    written: Index,
    confirmed: Index,
    phonetic_variants: bool,
    sounds: Sounds,
    phrase_sounds: Sounds,
    initials: initial::Initials,
    latin: latin::Spellings,
    verbatim: HashMap<char, Vec<usize>>,
}

fn register<K: Eq + std::hash::Hash>(index: &mut HashMap<K, Option<usize>>, key: K, id: usize) {
    index
        .entry(key)
        .and_modify(|slot| {
            if *slot != Some(id) {
                *slot = None;
            }
        })
        .or_insert(Some(id));
}

fn horizontal_space(c: char) -> bool {
    matches!(
        c,
        ' ' | '\u{a0}' | '\u{1680}' | '\u{2000}'
            ..='\u{200a}' | '\u{202f}' | '\u{205f}' | '\u{3000}'
    )
}

fn joiner(c: char) -> bool {
    horizontal_space(c) || matches!(c, '-' | '‑')
}

fn spoken(s: &str) -> bool {
    s.starts_with(char::is_alphanumeric)
        && s.ends_with(char::is_alphanumeric)
        && s.chars().all(|c| c.is_alphanumeric() || joiner(c))
}

fn surface(s: &str) -> String {
    s.split(joiner)
        .filter(|w| !w.is_empty())
        .map(str::to_lowercase)
        .collect::<Vec<_>>()
        .join(" ")
}

fn roman(text: &str) -> String {
    const CYR: [&str; 32] = [
        "a", "b", "v", "g", "d", "e", "zh", "z", "i", "i", "k", "l", "m", "n", "o", "p", "r", "s",
        "t", "u", "f", "h", "ts", "ch", "sh", "sch", "", "i", "", "e", "yu", "ya",
    ];
    let mut out = String::with_capacity(text.len());
    for c in text.chars().flat_map(char::to_lowercase) {
        match c {
            'а'..='я' => out.push_str(CYR[c as usize - 'а' as usize]),
            'ё' => out.push('e'),
            c if c.is_alphanumeric() => out.push(c),
            _ => {}
        }
    }
    out
}

fn can_sound(key: &str) -> bool {
    key.len() >= 4 && key.bytes().all(|b| b.is_ascii_lowercase())
}

fn phrase_sound_key<'a>(words: impl ExactSizeIterator<Item = &'a str>) -> Option<Vec<u8>> {
    if !(2..=4).contains(&words.len()) {
        return None;
    }
    let mut key = Vec::new();
    for word in words {
        if !can_sound(word) {
            return None;
        }
        let codes = metaphone::encode(word.as_bytes());
        let code = codes.primary.bytes();
        if code.is_empty() {
            return None;
        }
        key.extend_from_slice(code);
        key.push(0);
    }
    Some(key)
}

#[derive(Clone)]
struct Word<'a> {
    start: usize,
    end: usize,
    text: &'a str,
    roman: String,
    known: Option<bool>,
}

impl Word<'_> {
    fn is_known(&mut self, known: &mut impl FnMut(&str) -> bool) -> bool {
        *self.known.get_or_insert_with(|| self.text.chars().nth(1).is_none() || known(self.text))
    }
}

#[derive(Clone)]
struct Edit {
    range: Range<usize>,
    rank: u8,
    id: Option<usize>,
}

impl Matcher {
    /// Register canonical spellings. Duplicate identical spellings share one entry.
    pub fn new(terms: &[&str]) -> Self {
        Self::with_variants(terms, &[], VariantMatching::Exact)
    }

    /// Add optional (confirmed spelling, canonical term) pairs for registered terms only.
    pub fn with_variants(terms: &[&str], variants: &[(&str, &str)], mode: VariantMatching) -> Self {
        let mut out = Self {
            phonetic_variants: mode == VariantMatching::Phonetic,
            ..Self::default()
        };
        let mut ids = HashMap::new();
        for &s in terms {
            let name = s.trim();
            if name.is_empty() || name.chars().any(char::is_control) || ids.contains_key(name) {
                continue;
            }
            let id = out.names.len();
            ids.insert(name, id);
            out.names.push(name.into());
            if name.contains(|c: char| !c.is_alphanumeric()) {
                // Preserve complete canonical phrases and symbolic names even when
                // a shorter fragment is also a registered variant.
                out.verbatim
                    .entry(name.chars().next().unwrap())
                    .or_default()
                    .push(id);
            }
            if spoken(name) {
                let key = roman(name);
                if !key.is_empty() {
                    out.latin.add(name, id);
                    if out.phonetic_variants {
                        out.initials.add(name, id);
                    }
                    out.register_sounds(&key, id);
                    register(&mut out.written, key.into_boxed_str(), id);
                }
            }
        }
        for &(from, to) in variants {
            let Some(&id) = ids.get(to.trim()) else {
                continue;
            };
            let from = from.trim();
            if !spoken(from) {
                continue;
            }
            let key = roman(from);
            if out
                .written
                .get(key.as_str())
                .is_some_and(|v| *v != Some(id))
            {
                continue;
            }
            register(&mut out.confirmed, surface(from).into_boxed_str(), id);
            if mode == VariantMatching::Phonetic {
                out.latin.add(from, id);
                out.register_sounds(&key, id);
                if from.is_ascii() {
                    let parts: Vec<_> = from
                        .split(joiner)
                        .filter(|p| !p.is_empty())
                        .map(str::to_ascii_lowercase)
                        .collect();
                    if let Some(key) = phrase_sound_key(parts.iter().map(String::as_str)) {
                        register(&mut out.phrase_sounds, key.into_boxed_slice(), id);
                    }
                }
            }
        }
        out
    }

    fn register_sounds(&mut self, key: &str, id: usize) {
        if !can_sound(key) {
            return;
        }
        let codes = metaphone::encode(key.as_bytes());
        for code in [codes.primary.bytes(), codes.alternate.bytes()] {
            if !code.is_empty() {
                register(&mut self.sounds, code.into(), id);
            }
        }
    }

    fn candidate(
        &self,
        words: &mut [Word<'_>],
        key: &str,
        original: &str,
        known: &mut impl FnMut(&str) -> bool,
    ) -> Option<Edit> {
        let width = words.len() as u8;
        let range = words[0].start..words.last()?.end;
        let edit = |rank, id| Edit {
            range: range.clone(),
            rank: rank + width,
            id,
        };
        if !self.confirmed.is_empty() {
            if let Some(&id) = self.confirmed.get(surface(original).as_str()) {
                return Some(edit(20, id));
            }
        }
        if let Some(&id) = self.written.get(key) {
            return Some(edit(12, id));
        }
        if self.sounds.is_empty() || !can_sound(key) {
            return None;
        }
        let codes = metaphone::encode(key.as_bytes());
        let a = self.sounds.get(codes.primary.bytes());
        let b = self.sounds.get(codes.alternate.bytes());
        let direct = initial::merge(a.copied(), b.copied());
        let initial = self.initials.candidate(words, key);
        let Some(id) = initial::merge(direct, initial) else {
            return self.latin.closest(words, key).map(|id| edit(0, Some(id)));
        };
        // A phonetic key can discard the vowels in an acronym suffix. The
        // spelling of both pieces must support extending the selected span.
        if let Some(id) = id {
            let name = self.names[id].as_ref();
            let stem = name.trim_end_matches(|c: char| c.is_ascii_uppercase());
            let initials = &name[stem.len()..];
            let stem = stem.trim_end_matches(joiner);
            if initials.len() >= 2 && !stem.is_empty() && words[0].roman.eq_ignore_ascii_case(stem) {
                if let [first, last] = words {
                    if first.text.is_ascii() && initials[1..].eq_ignore_ascii_case(last.text) {
                        return Some(edit(6, Some(id)));
                    }
                }
                return None;
            }
        }
        if words.iter_mut().any(|w| w.is_known(known)) {
            let id = id?;
            let split_initial = initial == Some(Some(id)) && self.initials.matches_split(words, original, id);
            let confirmed_phrase = self.phonetic_variants
                && words.len() > 1
                && !words.iter_mut().all(|w| w.is_known(known))
                && (self.matches_joined_variant(words, id) || self.matches_phrase_sound(words, id));
            if !split_initial && !confirmed_phrase {
                return None;
            }
        }
        Some(edit(0, id))
    }

    // A registered multiword source can include a common word when each
    // recognized word independently supports the same pronunciation.
    fn matches_phrase_sound(&self, words: &[Word<'_>], id: usize) -> bool {
        !self.phrase_sounds.is_empty()
            && phrase_sound_key(words.iter().map(|w| w.roman.as_str()))
                .is_some_and(|key| self.phrase_sounds.get(key.as_slice()) == Some(&Some(id)))
    }

    // A known word inside a split term requires a single-word pronunciation
    // supplied by the user as well as an unambiguous phonetic candidate.
    fn matches_joined_variant(&self, words: &[Word<'_>], id: usize) -> bool {
        if words.iter().any(|w| w.text.chars().nth(1).is_none()) {
            return false;
        }
        let mut joined = String::new();
        for ch in words.iter().flat_map(|w| w.text.chars()).flat_map(char::to_lowercase) {
            if !matches!(ch, 'а'..='я' | 'ё') {
                return false;
            }
            joined.push(ch);
        }
        if let Some(candidate) = self.confirmed.get(joined.as_str()) {
            return *candidate == Some(id);
        }
        // A word-final voiced obstruent can be transcribed as its unvoiced partner.
        let voiced = match joined.pop() {
            Some('п') => 'б',
            Some('ф') => 'в',
            Some('к') => 'г',
            Some('т') => 'д',
            Some('ш') => 'ж',
            Some('с') => 'з',
            _ => return false,
        };
        joined.push(voiced);
        self.confirmed.get(joined.as_str()) == Some(&Some(id))
    }

    /// Process one contiguous, editable portion of a final transcript.
    /// Pass the recognized segment's language tag (e.g. `ru-RU`). Other routes,
    /// including an unknown language, return the input without consulting either index.
    /// The predicate uses the application's Russian word index. Unchanged output borrows its input.
    pub fn correct<'a>(
        &self,
        language: &str,
        text: &'a str,
        known_russian: impl FnMut(&str) -> bool,
    ) -> Cow<'a, str> {
        self.correct_observed(language, text, known_russian, |_, _| {})
    }

    /// Receives only accepted changes, in source order, before the output is inserted.
    pub fn correct_observed<'a>(
        &self, language: &str, text: &'a str,
        mut known_russian: impl FnMut(&str) -> bool,
        mut changed: impl FnMut(&str, &str),
    ) -> Cow<'a, str> {
        let primary = language.split(['-', '_']).next().unwrap_or_default();
        if self.names.is_empty() || text.is_empty() || !primary.eq_ignore_ascii_case("ru") {
            return Cow::Borrowed(text);
        }
        let mut edits = Vec::new();
        if !self.verbatim.is_empty() {
            let mut left_boundary = true;
            for (p, c) in text.char_indices() {
                if left_boundary {
                    if let Some(ids) = self.verbatim.get(&c) {
                        for &id in ids {
                            let name = &self.names[id];
                            if let Some(rest) = text[p..].strip_prefix(name.as_ref()) {
                                if !rest.starts_with(char::is_alphanumeric) {
                                    edits.push(Edit {
                                        range: p..p + name.len(),
                                        rank: 30,
                                        id: None,
                                    });
                                }
                            }
                        }
                    }
                }
                left_boundary = !c.is_alphanumeric();
            }
        }
        let mut window = Vec::<Word<'_>>::with_capacity(4);
        let mut key = String::new();
        let mut last = 0;
        for part in text
            .split(|c: char| !c.is_alphanumeric())
            .filter(|w| !w.is_empty())
        {
            let start = part.as_ptr() as usize - text.as_ptr() as usize;
            let end = start + part.len();
            let gap = &text[last..start];
            if !matches!(gap, "-" | "‑") && !gap.chars().all(horizontal_space) {
                window.clear()
            }
            if window.len() == 4 {
                window.remove(0);
            }
            window.push(Word {
                start,
                end,
                text: part,
                roman: roman(part),
                known: None,
            });
            // Reuse the same buffer across all windows in the dictation.
            for i in 0..window.len() {
                key.clear();
                for word in &window[i..] {
                    key.push_str(&word.roman)
                }
                let source = &text[window[i].start..end];
                if let Some(e) = self.candidate(&mut window[i..], &key, source, &mut known_russian)
                {
                    edits.push(e)
                }
            }
            last = end;
        }
        self.render(text, edits, &mut changed)
    }

    fn render<'a>(&self, text: &'a str, mut edits: Vec<Edit>, changed: &mut impl FnMut(&str, &str)) -> Cow<'a, str> {
        // Resolve stronger evidence first. An equal-rank overlap with different
        // boundaries is ambiguous; reserve the disputed span and leave it intact.
        edits.sort_unstable_by_key(|e| (std::cmp::Reverse(e.rank), e.range.start, e.range.end));
        let mut selected = BTreeMap::<usize, Edit>::new();
        let mut batch: Option<Edit> = None;
        for e in edits {
            if batch.as_ref().is_some_and(|b| b.rank != e.rank) {
                let b = batch.take().unwrap();
                selected.insert(b.range.start, b);
            }
            if selected
                .range(..e.range.end)
                .next_back()
                .is_some_and(|(_, v)| v.range.end > e.range.start)
            {
                continue;
            }
            if let Some(b) = &mut batch {
                if b.range.end > e.range.start {
                    if b.range != e.range || b.id != e.id {
                        b.id = None;
                    }
                    b.range.end = b.range.end.max(e.range.end);
                    continue;
                }
            }
            if let Some(b) = batch.replace(e) {
                selected.insert(b.range.start, b);
            }
        }
        if let Some(b) = batch {
            selected.insert(b.range.start, b);
        }
        let mut output = String::new();
        let mut cursor = 0;
        for e in selected.values() {
            let Some(id) = e.id else { continue };
            let name = &self.names[id];
            if text[e.range.clone()] == **name {
                continue;
            }
            changed(&text[e.range.clone()], name);
            output.push_str(&text[cursor..e.range.start]);
            output.push_str(name);
            cursor = e.range.end;
        }
        if cursor == 0 {
            Cow::Borrowed(text)
        } else {
            output.push_str(&text[cursor..]);
            Cow::Owned(output)
        }
    }
}
