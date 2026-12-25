// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

use crate::{log_add, Dictionary};

const BEAM_WIDTH: usize = 100;
// A frame has at most one carried prefix and one extension per letter for
// each surviving prefix. Dictionary validation limits both alphabets to 31
// distinct outgoing letters per node. Reserve the largest index for empty.
type Slot = u16;
const MISSING: Slot = Slot::MAX;
const _: () = assert!(BEAM_WIDTH * (31 + 1) <= MISSING as usize);
const NO_LETTER: u8 = u8::MAX;
const NEGATIVE: f64 = f64::NEG_INFINITY;

pub struct Scoring {
    pub length_power: f64,
    pub length_bonus: f64,
    pub frequency_weight: f64,
    pub pruning_power: f64,
    pub pruning_bonus: f64,
}

#[derive(Debug)]
pub struct Candidate {
    pub id: u32,
    pub score: f64,
}

#[derive(Clone, Copy)]
struct Prefix {
    node: usize,
    rank: u32,
    // Each of 32 frames appends at most one label. Validated labels
    // are 0..=30, so the root sentinel is never a real letter.
    depth: u8,
    last: u8,
    blank: f64,
    nonblank: f64,
    pruning_score: f64,
    cached_total: f64,
}

impl Prefix {
    fn total(self) -> f64 {
        log_add(self.blank, self.nonblank)
    }
}

struct Frame {
    slots: Vec<Slot>,
    prefixes: Vec<Prefix>,
}

// Each of the 32 frames can extend the prefix by at most one letter.
// Use the high product bits for a power-of-two table. Using the low bits
// clusters siblings of equal depth even when their dictionary ranks differ.
fn prefix_slot(rank: u32, depth: usize, mask: usize) -> usize {
    let key = (u64::from(rank) << 6) | depth as u64;
    let shift = (mask as u64).leading_zeros();
    (key.wrapping_mul(0x9e37_79b9_7f4a_7c15) >> shift) as usize
}

const CARRIED_SLOTS: usize = 2048;
const _: () = assert!(BEAM_WIDTH <= u8::MAX as usize && BEAM_WIDTH < CARRIED_SLOTS);

impl Prefix {
    fn carry(self, dictionary: &Dictionary, row: &[f32]) -> Self {
        Self {
            blank: self.cached_total + f64::from(row[dictionary.letters]),
            nonblank: if self.last == NO_LETTER {
                NEGATIVE
            } else {
                self.nonblank + f64::from(row[usize::from(self.last)])
            },
            ..self
        }
    }
}

impl Frame {
    // At a fixed depth, nonempty subtrees occupy disjoint rank intervals.
    // Two extensions can never match: an extended string has a unique parent
    // and outgoing labels are unique. Only a carried prefix can match it.
    fn advance<const UNIQUE: bool>(
        &mut self,
        current: &[Prefix],
        dictionary: &Dictionary,
        row: &[f32],
    ) {
        self.prefixes.clear();
        let mut carried = [0u8; CARRIED_SLOTS];
        let mask = CARRIED_SLOTS - 1;
        if UNIQUE {
            for &prefix in current {
                let mut pos = prefix_slot(prefix.rank, usize::from(prefix.depth), mask);
                while carried[pos] != 0 {
                    pos = (pos + 1) & mask;
                }
                carried[pos] = (self.prefixes.len() + 1) as u8;
                self.prefixes.push(prefix.carry(dictionary, row));
            }
        } else {
            self.slots.fill(MISSING);
        }

        for &prefix in current {
            if !UNIQUE {
                self.merge(prefix.carry(dictionary, row));
            }
            let mut rank = prefix.rank + dictionary.terminals[prefix.node];
            let start = dictionary.offsets[prefix.node] as usize;
            let end = dictionary.offsets[prefix.node + 1] as usize;
            for edge in start..end {
                let letter = dictionary.labels[edge] as u8;
                let node = dictionary.targets[edge] as usize;
                let source = if prefix.last == letter {
                    prefix.blank
                } else {
                    prefix.cached_total
                };
                if source.is_finite() {
                    let nonblank = source + f64::from(row[usize::from(letter)]);
                    let depth = prefix.depth + 1;
                    let child = Prefix {
                        node,
                        rank,
                        depth,
                        last: letter,
                        blank: NEGATIVE,
                        nonblank,
                        pruning_score: NEGATIVE,
                        cached_total: nonblank,
                    };
                    if UNIQUE {
                        let mut pos = prefix_slot(rank, usize::from(depth), mask);
                        loop {
                            let found = carried[pos];
                            if found == 0 {
                                self.prefixes.push(child);
                                break;
                            }
                            let existing = &mut self.prefixes[usize::from(found) - 1];
                            if existing.rank == rank && existing.depth == depth {
                                existing.nonblank = log_add(existing.nonblank, nonblank);
                                break;
                            }
                            pos = (pos + 1) & mask;
                        }
                    } else {
                        self.merge(child);
                    }
                }
                rank += dictionary.subtree_words[node];
            }
        }
        // A fresh extension has no blank path. Cache totals after all merges
        // so that pruning and the next frame share one log addition.
        let merged = if UNIQUE {
            current.len()
        } else {
            self.prefixes.len()
        };
        for p in &mut self.prefixes[..merged] {
            p.cached_total = p.total();
        }
    }
}

impl Frame {
    fn merge(&mut self, prefix: Prefix) {
        let mask = self.slots.len() - 1;
        let mut slot = prefix_slot(prefix.rank, usize::from(prefix.depth), mask);
        while self.slots[slot] != MISSING {
            let existing = &mut self.prefixes[usize::from(self.slots[slot])];
            if existing.rank == prefix.rank && existing.depth == prefix.depth {
                existing.blank = log_add(existing.blank, prefix.blank);
                existing.nonblank = log_add(existing.nonblank, prefix.nonblank);
                return;
            }
            slot = (slot + 1) & mask;
        }
        debug_assert!(self.prefixes.len() < usize::from(MISSING));
        self.slots[slot] = self.prefixes.len() as Slot;
        self.prefixes.push(prefix);
    }
}

/// Decode 32 frames of log emissions for one completed gesture.
pub fn decode(
    dictionary: &Dictionary,
    emissions: &[f32],
    scoring: Scoring,
) -> Result<Vec<Candidate>, &'static str> {
    decode_with_prior::<false>(dictionary, emissions, scoring)
}

pub(crate) fn decode_with_prior<const AWARE: bool>(
    dictionary: &Dictionary,
    emissions: &[f32],
    scoring: Scoring,
) -> Result<Vec<Candidate>, &'static str> {
    let classes = dictionary.letters + 1;
    if emissions.len() != 32 * classes
        || emissions.iter().any(|value| !value.is_finite())
        || [
            scoring.length_power,
            scoring.length_bonus,
            scoring.frequency_weight,
            scoring.pruning_power,
            scoring.pruning_bonus,
        ]
        .iter()
        .any(|value| !value.is_finite())
    {
        return Err("Invalid decoder input");
    }
    let maximum = BEAM_WIDTH * (dictionary.letters + 2);
    let mut current = Vec::with_capacity(BEAM_WIDTH);
    let mut next = Frame {
        slots: if dictionary.unique_prefix_ranks {
            Vec::new()
        } else {
            vec![MISSING; (2 * maximum).next_power_of_two()]
        },
        prefixes: Vec::with_capacity(maximum),
    };
    let pruning_divisor: [f64; 33] =
        std::array::from_fn(|depth| (depth.max(1) as f64).powf(scoring.pruning_power));
    current.push(Prefix {
        node: dictionary.root,
        rank: 0,
        depth: 0,
        last: NO_LETTER,
        blank: 0.0,
        nonblank: NEGATIVE,
        pruning_score: NEGATIVE,
        cached_total: 0.0,
    });
    for (frame_number, row) in emissions.chunks_exact(classes).enumerate() {
        if dictionary.unique_prefix_ranks {
            next.advance::<true>(&current, dictionary, row);
        } else {
            next.advance::<false>(&current, dictionary, row);
        }
        if next.prefixes.len() > BEAM_WIDTH {
            for prefix in &mut next.prefixes {
                prefix.pruning_score = prefix.cached_total
                    / pruning_divisor[usize::from(prefix.depth)]
                    + scoring.pruning_bonus * prefix.depth as f64;
                // Keep plausible completions of an imprecise start. No unbounded scan:
                // wider subtrees receive the capped upper bound until they narrow.
                if AWARE && frame_number > 0 && prefix.depth > 0 {
                    let start = prefix.rank as usize;
                    let count = dictionary.subtree_words[prefix.node] as usize;
                    if count > 0 && start + count <= dictionary.frequencies.len() {
                        let best = if count <= 128 {
                            dictionary.frequencies[start..start + count]
                                .iter()
                                .copied()
                                .fold(0.0f64, f64::max)
                                .ln_1p()
                                .min(11.0)
                        } else {
                            11.0
                        };
                        prefix.pruning_score += 0.85 * best;
                    }
                }
            }
            next.prefixes
                .select_nth_unstable_by(BEAM_WIDTH, |left, right| {
                    right
                        .pruning_score
                        .total_cmp(&left.pruning_score)
                        .then_with(|| left.rank.cmp(&right.rank))
                        .then_with(|| left.depth.cmp(&right.depth))
                });
            next.prefixes.truncate(BEAM_WIDTH);
        }
        std::mem::swap(&mut current, &mut next.prefixes);
    }
    let mut candidates: Vec<_> = current
        .iter()
        .filter(|prefix| dictionary.terminals[prefix.node] != 0)
        .map(|prefix| Candidate {
            id: prefix.rank,
            score: prefix.cached_total / (prefix.depth.max(1) as f64).powf(scoring.length_power)
                + scoring.length_bonus * prefix.depth as f64
                + scoring.frequency_weight * dictionary.frequencies[prefix.rank as usize].ln_1p(),
        })
        .collect();
    candidates.sort_unstable_by(|left, right| {
        right
            .score
            .total_cmp(&left.score)
            .then_with(|| left.id.cmp(&right.id))
    });
    Ok(candidates)
}
