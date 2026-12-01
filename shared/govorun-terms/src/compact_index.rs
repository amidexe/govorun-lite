// SPDX-License-Identifier: MIT
use std::cmp::Ordering;

/// Borrowed view of Android's SWS2 encoding of the shared Russian word list.
pub struct CompactWordIndex<'a> {
    bytes: &'a [u8],
    count: usize,
    payload: usize,
}

fn uint(bytes: &[u8], pos: usize) -> usize {
    u32::from_le_bytes(bytes[pos..pos + 4].try_into().unwrap()) as usize
}
impl<'a> CompactWordIndex<'a> {
    pub fn open(bytes: &'a [u8]) -> Option<Self> {
        let length = bytes.len();
        if !(20..=64 * 1024 * 1024).contains(&length) {
            return None;
        }
        let count = uint(bytes, 8);
        let payload = count.checked_mul(4)?.checked_add(20)?;
        if &bytes[..4] != b"SWS2"
            || uint(bytes, 4) != 2
            || count == 0
            || payload.checked_add(uint(bytes, 12))? != length
            || uint(bytes, 16) != 0
            || uint(bytes, payload - 4) != length - payload
        {
            return None;
        }
        let mut last = 0;
        for i in 1..=count {
            let end = uint(bytes, 16 + 4 * i);
            if end <= last || end - last > 256 || end > length - payload {
                return None;
            }
            last = end;
        }
        Some(Self {
            bytes,
            count,
            payload,
        })
    }
    pub fn contains(&self, query: &str) -> bool {
        let mut key = Vec::with_capacity(query.len());
        for ch in query.chars().flat_map(char::to_lowercase) {
            let ch = match ch {
                'ё' => 'е',
                'ъ' => 'ь',
                c => c,
            };
            if !('а'..='я').contains(&ch) {
                return false;
            }
            key.push((ch as u32 - 'а' as u32) as u8);
        }
        let bytes = self.bytes;
        let (mut lo, mut hi) = (0, self.count);
        while lo < hi {
            let i = lo + (hi - lo) / 2;
            let word = &bytes
                [self.payload + uint(bytes, 16 + i * 4)..self.payload + uint(bytes, 20 + i * 4)];
            // ISO-8859-5 А..я, with Ё/ё outside the contiguous alphabet.
            let folded = word.iter().map(|&b| match b {
                0xa1 | 0xf1 => 5,
                0xca | 0xea => 28,
                _ => b.wrapping_sub(0xb0) % 32,
            });
            match folded.cmp(key.iter().copied()) {
                Ordering::Equal => return true,
                Ordering::Less => lo = i + 1,
                Ordering::Greater => hi = i,
            }
        }
        false
    }
}
