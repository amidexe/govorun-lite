// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

use crate::{log_add, Dictionary};

const BEAM_WIDTH: usize = 100;
const MISSING: usize = usize::MAX;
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
    depth: usize,
    last: Option<usize>,
    blank: f64,
    nonblank: f64,
    pruning_score: f64,
}

impl Prefix {
    fn total(self) -> f64 {
        log_add(self.blank, self.nonblank)
    }
}

struct Frame {
    slots: Vec<usize>,
    prefixes: Vec<Prefix>,
}

impl Frame {
    fn merge(&mut self, prefix: Prefix) {
        let key = (u64::from(prefix.rank) << 16) | prefix.depth as u64;
        let mask = self.slots.len() - 1;
        let mut slot = (key ^ (key >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9) as usize & mask;
        while self.slots[slot] != MISSING {
            let existing = &mut self.prefixes[self.slots[slot]];
            if existing.rank == prefix.rank && existing.depth == prefix.depth {
                existing.blank = log_add(existing.blank, prefix.blank);
                existing.nonblank = log_add(existing.nonblank, prefix.nonblank);
                return;
            }
            slot = (slot + 1) & mask;
        }
        self.slots[slot] = self.prefixes.len();
        self.prefixes.push(prefix);
    }
}

/// Decode 32 frames of log emissions for one completed gesture.
pub fn decode(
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
        slots: vec![MISSING; (2 * maximum).next_power_of_two()],
        prefixes: Vec::with_capacity(maximum),
    };
    let pruning_divisor: [f64; 33] =
        std::array::from_fn(|depth| (depth.max(1) as f64).powf(scoring.pruning_power));
    current.push(Prefix {
        node: dictionary.root,
        rank: 0,
        depth: 0,
        last: None,
        blank: 0.0,
        nonblank: NEGATIVE,
        pruning_score: NEGATIVE,
    });
    for row in emissions.chunks_exact(classes) {
        next.slots.fill(MISSING);
        next.prefixes.clear();
        for &prefix in &current {
            let total = prefix.total();
            next.merge(Prefix {
                blank: total + f64::from(row[dictionary.letters]),
                nonblank: prefix
                    .last
                    .map_or(NEGATIVE, |letter| prefix.nonblank + f64::from(row[letter])),
                ..prefix
            });
            let mut rank = prefix.rank + dictionary.terminals[prefix.node];
            let start = dictionary.offsets[prefix.node] as usize;
            let end = dictionary.offsets[prefix.node + 1] as usize;
            for edge in start..end {
                let letter = dictionary.labels[edge] as usize;
                let node = dictionary.targets[edge] as usize;
                let source = if prefix.last == Some(letter) {
                    prefix.blank
                } else {
                    total
                };
                if source.is_finite() {
                    next.merge(Prefix {
                        node,
                        rank,
                        depth: prefix.depth + 1,
                        last: Some(letter),
                        blank: NEGATIVE,
                        nonblank: source + f64::from(row[letter]),
                        pruning_score: NEGATIVE,
                    });
                }
                rank += dictionary.subtree_words[node];
            }
        }
        if next.prefixes.len() > BEAM_WIDTH {
            for prefix in &mut next.prefixes {
                prefix.pruning_score = prefix.total() / pruning_divisor[prefix.depth]
                    + scoring.pruning_bonus * prefix.depth as f64;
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
            score: prefix.total() / (prefix.depth.max(1) as f64).powf(scoring.length_power)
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
