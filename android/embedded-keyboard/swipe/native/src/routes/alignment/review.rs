// SPDX-License-Identifier: GPL-3.0-only
use super::{support, Choice};

// Five triples (id, path score, eligible). The first is the unmodified
// leader. A plausible but ineligible runner-up can still veto a change.
// Only dictionary ids travel over JNI, never text or history.
const ROWS: usize = 5;
pub(crate) struct Review {
    pub(super) enabled: bool,
    entries: [[f64; 3]; ROWS],
    rank: [f64; ROWS],
    pub(super) endpoint: Option<i32>,
    pub(super) protect_length: bool,
}

impl Review {
    pub(crate) fn new(enabled: bool) -> Self {
        Self {
            enabled,
            entries: [[-1., 0., 0.]; ROWS],
            rank: [f64::NEG_INFINITY; ROWS],
            endpoint: None,
            protect_length: false,
        }
    }

    pub(crate) fn output(&self) -> Option<&[f64]> {
        self.entries[1..]
            .iter()
            .any(|r| r[2] == 1.)
            .then_some(self.entries.as_flattened())
    }

    pub(super) fn near(first: Choice, item: Choice) -> bool {
        item.len >= 4 && item.fit <= 1.4 && item.fit <= first.fit + 0.5
    }

    pub(super) fn consider(&mut self, first: Choice, item: Choice, missing: bool, pairs: &[i32]) {
        let leader = item.id == first.id;
        if !leader && !Self::near(first, item) {
            return;
        }
        let score = item.score - 4. * f64::from(item.fit) + 0.25 * item.log_freq;
        if leader {
            self.entries[0] = [f64::from(item.id), score, 0.];
            return;
        }
        let rank = score + 0.25 * item.log_freq + support(pairs, item.id);
        let mut slot = ROWS;
        while slot > 1 && rank > self.rank[slot - 1] {
            slot -= 1;
        }
        if slot == ROWS {
            return;
        }
        let plausible = item.fit <= first.fit
            || (missing && item.log_freq - first.log_freq >= std::f64::consts::LN_10);
        // For a well-traced, clear winner, changing the length of the
        // spelling must buy at least the cost of rounding a corner.
        let shape_supports_length =
            !self.protect_length || item.len == first.len || item.fit + 0.05 <= first.fit;
        let allowed = plausible && shape_supports_length && item.score + 5. >= first.score;
        self.rank.copy_within(slot..ROWS - 1, slot + 1);
        self.entries.copy_within(slot..ROWS - 1, slot + 1);
        self.rank[slot] = rank;
        self.entries[slot] = [f64::from(item.id), score, f64::from(allowed)];
    }
}
