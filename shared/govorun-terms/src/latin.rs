use std::collections::HashMap;

// With one edited letter at least one of the two disjoint ends stays intact.
// Bucket by word count too, so a neighbouring word can never become part of a typo.
#[derive(Default)]
pub(super) struct Spellings {
    entries: Vec<(Box<str>, usize)>,
    buckets: HashMap<(usize, bool, [u8; 3]), Vec<usize>>,
}

fn anchors(text: &str, words: usize) -> [(usize, bool, [u8; 3]); 2] {
    let bytes = text.as_bytes();
    [
        (words, false, bytes[..3].try_into().unwrap()),
        (words, true, bytes[bytes.len() - 3..].try_into().unwrap()),
    ]
}

fn similar(a: &[u8], b: &[u8]) -> bool {
    if a.len() == b.len() {
        return a.iter().zip(b).filter(|(x, y)| x != y).take(2).count() <= 1;
    }
    let (short, long) = if a.len() < b.len() { (a, b) } else { (b, a) };
    if long.len() != short.len() + 1 {
        return false;
    }
    // Prefix or suffix completion alone could change a whole word or its plural.
    let first = short.iter().zip(long).position(|(x, y)| x != y);
    first.is_some_and(|i| i > 0 && short[i..] == long[i + 1..])
}

impl Spellings {
    pub(super) fn add(&mut self, source: &str, id: usize) {
        let parts: Vec<_> = source.split(super::joiner).filter(|p| !p.is_empty()).map(super::roman).collect();
        if parts.len() > 4 || parts.iter().any(|p| p.is_empty() || !p.bytes().all(|b| b.is_ascii_lowercase()))
            || parts.iter().map(String::len).sum::<usize>() < 7 {
            return;
        }
        let text = parts.join(" ");
        let index = self.entries.len();
        for anchor in anchors(&text, parts.len()) {
            self.buckets.entry(anchor).or_default().push(index);
        }
        self.entries.push((text.into_boxed_str(), id));
    }

    pub(super) fn closest(&self, words: &[super::Word<'_>], key: &str) -> Option<usize> {
        if key.len() < 7 || !words.iter().all(|w| w.text.bytes().all(|b| b.is_ascii_alphabetic())) {
            return None;
        }
        let mut joined = String::new();
        let text = if words.len() == 1 { key } else {
            for word in words {
                if !joined.is_empty() { joined.push(' '); }
                joined.push_str(&word.roman);
            }
            &joined
        };
        let mut found = None;
        for anchor in anchors(text, words.len()) {
            for &index in self.buckets.get(&anchor).into_iter().flatten() {
                let (variant, id) = &self.entries[index];
                if found == Some(*id) || !similar(text.as_bytes(), variant.as_bytes()) {
                    continue;
                }
                if found.is_some() { return None; }
                found = Some(*id);
            }
        }
        found
    }
}
