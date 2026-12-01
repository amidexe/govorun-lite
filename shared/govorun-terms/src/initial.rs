// SPDX-License-Identifier: MIT
use super::{metaphone, register, roman, Index, Sounds, Word};
use std::collections::HashMap;

// Names of English letters as pronounced in Russian. The remainder of the term
// must independently agree in sound, including its first vowel.
const NAMES: [&[&str]; 26] = [
    &["эй"],
    &["би"],
    &["си"],
    &["ди"],
    &["и"],
    &["эф"],
    &["джи"],
    &["эйч"],
    &["ай"],
    &["джей"],
    &["кей"],
    &["эл", "эль"],
    &["эм"],
    &["эн"],
    &["оу"],
    &["пи"],
    &["кью"],
    &["ар"],
    &["эс"],
    &["ти"],
    &["ю"],
    &["ви"],
    &["даблъю", "дабл ю"],
    &["икс"],
    &["уай", "вай"],
    &["зед", "зи"],
];

type Tails = HashMap<u8, Sounds>;

#[derive(Default)]
pub(super) struct Initials {
    sounds: HashMap<String, Tails>,
    spellings: HashMap<String, Index>,
}

// A protected word in a split name needs more evidence than a consonant sound
// code. Preserve the full stem except for vowel digraphs and final devoicing.
fn spelling(tail: &str) -> String {
    let mut out = String::with_capacity(tail.len());
    let mut previous_vowel = false;
    for c in tail.bytes() {
        let is_vowel = b"aeiouy".contains(&c);
        if !(is_vowel && previous_vowel) {
            out.push(c as char);
        }
        previous_vowel = is_vowel;
    }
    if let Some(last) = out.pop() {
        out.push(match last {
            'b' => 'p',
            'd' => 't',
            'g' => 'k',
            'v' => 'f',
            'z' => 's',
            c => c,
        });
    }
    out
}

fn vowel(key: &str) -> Option<u8> {
    key.bytes().find(|c| b"aeiouy".contains(c))
}

pub(super) fn merge(a: Option<Option<usize>>, b: Option<Option<usize>>) -> Option<Option<usize>> {
    match (a, b) {
        (Some(x), Some(y)) if x != y => Some(None),
        (Some(x), _) | (_, Some(x)) => Some(x),
        _ => None,
    }
}

impl Initials {
    pub(super) fn add(&mut self, name: &str, id: usize) {
        let Some(first) = name.bytes().next().filter(u8::is_ascii_uppercase) else {
            return;
        };
        let tail = name[1..].trim_start_matches(super::joiner);
        if tail.len() < 3
            || !tail.bytes().all(|c| c.is_ascii_alphabetic())
            || !tail.bytes().any(|c| c.is_ascii_lowercase())
        {
            return;
        }
        let key = tail.to_ascii_lowercase();
        let Some(v) = vowel(&key) else { return };
        if b"aeiouy".contains(&key.as_bytes()[0]) {
            return;
        }
        let codes = metaphone::encode(key.as_bytes());
        for name in NAMES[(first - b'A') as usize] {
            let reading = roman(name);
            // Russian transcriptions can omit the stop in an initial affricate.
            for prefix in std::iter::once(reading.as_str()).chain(
                reading
                    .strip_prefix('d')
                    .filter(|suffix| suffix.starts_with("zh")),
            ) {
                let tails = self
                    .sounds
                    .entry(prefix.to_owned())
                    .or_default()
                    .entry(v)
                    .or_default();
                for code in [codes.primary.bytes(), codes.alternate.bytes()] {
                    if code.len() >= 2 {
                        register(tails, code.into(), id);
                    }
                }
                let stems = self.spellings.entry(prefix.to_owned()).or_default();
                register(stems, spelling(&key).into_boxed_str(), id);
            }
        }
    }

    pub(super) fn matches_split(&self, words: &[Word<'_>], original: &str, id: usize) -> bool {
        let [first, last] = words else { return false };
        // Short syllables are common words and musical notes in normal prose.
        // Only an explicit joining hyphen can bind those to a protected word.
        let gap = &original[first.end - first.start..last.start - first.start];
        let min_letters = if matches!(gap, "-" | "‑") { 2 } else { 3 };
        if first.text.chars().count() < min_letters {
            return false;
        }
        self.spellings
            .get(&first.roman)
            .and_then(|stems| stems.get(spelling(&last.roman).as_str()))
            == Some(&Some(id))
    }

    pub(super) fn candidate(&self, words: &[Word<'_>], key: &str) -> Option<Option<usize>> {
        if self.sounds.is_empty()
            || words.len() > 2
            || !words
                .iter()
                .all(|w| w.text.chars().all(|c| matches!(c, 'А'..='я' | 'ё' | 'Ё')))
        {
            return None;
        }
        let mut candidate = None;
        for end in 1..=9.min(key.len().saturating_sub(3)) {
            if words.len() == 2 && end != words[0].roman.len() {
                continue;
            }
            let Some(tails) = self.sounds.get(&key[..end]) else {
                continue;
            };
            let tail = &key[end..];
            let Some(v) = vowel(tail) else { continue };
            let Some(sounds) = tails.get(&v) else {
                continue;
            };
            let codes = metaphone::encode(tail.as_bytes());
            for code in [codes.primary.bytes(), codes.alternate.bytes()] {
                candidate = merge(candidate, sounds.get(code).copied());
            }
        }
        candidate
    }
}
