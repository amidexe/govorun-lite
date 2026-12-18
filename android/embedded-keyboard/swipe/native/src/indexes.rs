// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

fn little_i32(bytes: &[u8]) -> i32 {
    i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
}

fn valid_entry_end(end: i32, prior: i32, bytes: i32) -> bool {
    end > prior && end <= bytes && end - prior <= 256
}

pub(crate) fn word_offsets(offsets: &[u8], bytes: i32) -> bool {
    if offsets.len() < 8 || offsets.len() % 4 != 0 || little_i32(offsets) != 0 {
        return false;
    }
    let mut prior = 0;
    for offset in offsets[4..].chunks_exact(4) {
        let end = little_i32(offset);
        if !valid_entry_end(end, prior, bytes) {
            return false;
        }
        prior = end;
    }
    prior == bytes
}

pub(crate) fn spellings(entries: &[u8], word_count: i32, bytes: i32) -> bool {
    if entries.is_empty() || entries.len() % 8 != 0 {
        return false;
    }
    let mut prior_id = -1;
    let mut prior_end = 0;
    for entry in entries.chunks_exact(8) {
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
    if pairs.len() % 5 != 0 || little_i32(key_ends) != 0 || little_i32(pair_ends) != 0 {
        return false;
    }
    let mut key_start = 0;
    let mut pair_start = 0;
    let mut previous_key: &[u8] = &[];
    for (key_end_bytes, pair_end_bytes) in key_ends[4..]
        .chunks_exact(4)
        .zip(pair_ends[4..].chunks_exact(4))
    {
        let key_end = little_i32(key_end_bytes) as usize;
        let Some(pair_end) = (little_i32(pair_end_bytes) as usize).checked_mul(5) else {
            return false;
        };
        let (Some(key), Some(row_pairs)) = (keys.get(key_start..key_end), pairs.get(pair_start..pair_end)) else {
            return false;
        };
        if key <= previous_key || row_pairs.is_empty() {
            return false;
        }
        let mut previous_id = -1;
        for pair in row_pairs.chunks_exact(5) {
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

#[cfg(test)]
mod tests {
    use super::*;

    fn ints(values: &[i32]) -> Vec<u8> {
        values.iter().flat_map(|x| x.to_le_bytes()).collect()
    }

    #[test]
    fn offsets_with_nonempty_bounded_records() {
        assert!(word_offsets(&ints(&[0, 13, 30]), 30));
        assert!(!word_offsets(&ints(&[0, 13, 13, 30]), 30));
        assert!(!word_offsets(&ints(&[0, 257, 270]), 270));
    }

    #[test]
    fn spellings_with_unique_in_range_word_ids() {
        assert!(spellings(&ints(&[0, 13, 3, 30]), 4, 30));
        assert!(!spellings(&ints(&[1, 13, 1, 30]), 4, 30));
        assert!(!spellings(&ints(&[1, 13, 4, 30]), 4, 30));
    }

    #[test]
    fn context_with_sorted_keys_and_valid_pairs() {
        let mut table = ints(&[0, 1, 3, 0, 2, 3]);
        table.extend_from_slice(b"abb");
        table.extend_from_slice(&[0, 0, 0, 0, 5, 2, 0, 0, 0, 5, 0, 0, 0, 0, 5]);
        assert!(context_rows(&table, 2, 3, 3));
        let mut reversed = table.clone();
        reversed[24..27].copy_from_slice(b"baa");
        assert!(!context_rows(&reversed, 2, 3, 3));
        let mut duplicate = table.clone();
        duplicate[32] = 0;
        assert!(!context_rows(&duplicate, 2, 3, 3));
        let mut bad_boost = table.clone();
        bad_boost[36] = 255;
        assert!(!context_rows(&bad_boost, 2, 3, 3));
        let mut underflow = table.clone();
        underflow[4..8].copy_from_slice(&(-1i32).to_le_bytes());
        assert!(!context_rows(&underflow, 2, 3, 3));
        assert!(!context_rows(&table[..table.len() - 1], 2, 3, 3));
    }
}
