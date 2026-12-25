// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

fn little_i32(bytes: &[u8]) -> i32 {
    i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
}

fn valid_entry_end(end: i32, prior: i32, bytes: i32) -> bool {
    end > prior && end <= bytes && end - prior <= 256
}

pub(crate) fn word_offsets(offsets: &[u8], bytes: i32) -> bool {
    if offsets.len() < 8 || !offsets.len().is_multiple_of(4) || little_i32(offsets) != 0 {
        return false;
    }
    let mut prior = 0;
    for offset in offsets[4..].as_chunks::<4>().0 {
        let end = little_i32(offset);
        if !valid_entry_end(end, prior, bytes) {
            return false;
        }
        prior = end;
    }
    prior == bytes
}

pub(crate) fn spellings(entries: &[u8], word_count: i32, bytes: i32) -> bool {
    if entries.is_empty() || !entries.len().is_multiple_of(8) {
        return false;
    }
    let mut prior_id = -1;
    let mut prior_end = 0;
    for entry in entries.as_chunks::<8>().0 {
        let id = little_i32(entry);
        let end = little_i32(&entry[4..]);
        if id <= prior_id || id >= word_count || !valid_entry_end(end, prior_end, bytes) {
            return false;
        }
        prior_id = id;
        prior_end = end;
    }
    prior_end == bytes
}

pub(crate) fn context_rows(entries: &[u8], rows: i32, key_bytes: i32, word_count: i32) -> bool {
    if rows < 1 || key_bytes < rows || word_count < 1 {
        return false;
    }
    let Some(offset_bytes) = (rows as usize + 1).checked_mul(4) else {
        return false;
    };
    let Some((key_ends, rest)) = entries.split_at_checked(offset_bytes) else {
        return false;
    };
    let Some((pair_ends, rest)) = rest.split_at_checked(offset_bytes) else {
        return false;
    };
    let Some((keys, pairs)) = rest.split_at_checked(key_bytes as usize) else {
        return false;
    };
    if !pairs.len().is_multiple_of(5) || little_i32(key_ends) != 0 || little_i32(pair_ends) != 0 {
        return false;
    }
    let mut key_start = 0;
    let mut pair_start = 0;
    let mut previous_key: &[u8] = &[];
    for (key_end_bytes, pair_end_bytes) in key_ends[4..]
        .as_chunks::<4>()
        .0
        .iter()
        .zip(pair_ends[4..].as_chunks::<4>().0)
    {
        let key_end = little_i32(key_end_bytes) as usize;
        let Some(pair_end) = (little_i32(pair_end_bytes) as usize).checked_mul(5) else {
            return false;
        };
        let (Some(key), Some(row_pairs)) = (
            keys.get(key_start..key_end),
            pairs.get(pair_start..pair_end),
        ) else {
            return false;
        };
        if key <= previous_key || row_pairs.is_empty() {
            return false;
        }
        let mut previous_id = -1;
        for pair in row_pairs.as_chunks::<5>().0 {
            let id = little_i32(pair);
            if id <= previous_id || id >= word_count || !(1..=254).contains(&pair[4]) {
                return false;
            }
            previous_id = id;
        }
        previous_key = key;
        key_start = key_end;
        pair_start = pair_end;
    }
    key_start == keys.len() && pair_start == pairs.len()
}
