// SPDX-License-Identifier: MIT
use std::{error::Error, fmt};

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub struct InvalidWordIndex;
impl fmt::Display for InvalidWordIndex {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("invalid SWS1 word index")
    }
}
impl Error for InvalidWordIndex {}

/// Borrowed view of the keyboard's little-endian SWS1 words.dat, including a memory map.
pub struct WordIndex<'a> {
    offsets: &'a [u8],
    words: &'a str,
    count: usize,
}

fn integer(data: &[u8]) -> usize {
    u32::from_le_bytes(data[..4].try_into().expect("validated four-byte field")) as usize
}
fn fold(s: &str) -> String {
    s.to_lowercase().replace('ё', "е").replace('ъ', "ь")
}

impl<'a> WordIndex<'a> {
    pub fn open(data: &'a [u8]) -> Result<Self, InvalidWordIndex> {
        if !(20..=256 * 1024 * 1024).contains(&data.len())
            || &data[..4] != b"SWS1"
            || integer(&data[4..]) != 1
        {
            return Err(InvalidWordIndex);
        }
        let count = integer(&data[8..]);
        let size = integer(&data[12..]);
        if !(1..=5_000_000).contains(&count) {
            return Err(InvalidWordIndex);
        }
        let start = 16 + 4 * (count + 1);
        let payload = data
            .get(start..)
            .filter(|s| s.len() == size)
            .ok_or(InvalidWordIndex)?;
        let words = std::str::from_utf8(payload).map_err(|_| InvalidWordIndex)?;
        let offsets = &data[16..start];
        if integer(offsets) != 0 {
            return Err(InvalidWordIndex);
        }
        let mut previous = 0;
        for entry in offsets[4..].chunks_exact(4) {
            let off = integer(entry);
            if off <= previous || off - previous > 256 || !words.is_char_boundary(off) {
                return Err(InvalidWordIndex);
            }
            previous = off;
        }
        if previous != words.len() {
            return Err(InvalidWordIndex);
        }
        Ok(Self {
            offsets,
            words,
            count,
        })
    }

    /// The shipped keyboard index is sorted by lowercase UTF-16, folding ё/е and ъ/ь.
    pub fn contains(&self, word: &str) -> bool {
        let key = fold(word);
        let (mut lo, mut hi) = (0, self.count);
        while lo < hi {
            let mid = lo + (hi - lo) / 2;
            let pair = &self.offsets[4 * mid..];
            let entry = &self.words[integer(pair)..integer(&pair[4..])];
            match fold(entry).encode_utf16().cmp(key.encode_utf16()) {
                std::cmp::Ordering::Equal => return true,
                std::cmp::Ordering::Less => lo = mid + 1,
                std::cmp::Ordering::Greater => hi = mid,
            }
        }
        false
    }
}
