// SPDX-License-Identifier: GPL-3.0-only
//! Compare the actual turns to whole spellings. Reuse this gesture's CTC
//! frames, including for a spelling lost during prefix pruning.
use super::{observe, Keys, Trace, LETTERS, SAMPLES};
use crate::Dictionary;

const BEAM_LIMIT: usize = 16;
const CONTEXT_LIMIT: usize = 4;
const MAX_LEN: usize = 20;

mod review;
pub(crate) use review::Review;

fn support(pairs: &[i32], id: i32) -> f64 {
    pairs
        .as_chunks::<2>()
        .0
        .iter()
        .find(|pair| pair[0] == id)
        .map_or(0., |p| f64::from(p[1]) / 127.)
}

struct Stroke<'a> {
    dictionary: &'a Dictionary,
    keys: Keys,
    trace: Trace,
    frames: &'a [f32],
}

#[derive(Clone, Copy)]
struct Choice {
    id: i32,
    len: usize,
    log_freq: f64,
    fit: f32,
    cost: f64,
    score: f64,
}

impl Stroke<'_> {
    fn choice(&self, id: i32, word: &[u8], score: f64) -> Option<Choice> {
        let fit = self.trace.word_cost(&self.keys, word);
        let log_freq = self.dictionary.frequency(id)?.ln_1p();
        let cost = f64::from(fit) - 0.05 * log_freq;
        Some(Choice {
            id,
            len: word.len(),
            log_freq,
            fit,
            cost,
            score,
        })
    }

    /// Same scoring units as the Russian beam. Only run full alignment for
    /// words outside its first positions and for comparing a context pair.
    fn exact(&self, id: i32, word: &[u8]) -> Option<f64> {
        let mut path = [0; MAX_LEN];
        for (out, &letter) in path.iter_mut().zip(word) {
            *out = i32::from(letter);
        }
        let n = word.len();
        let logp = crate::ctc::score_word(self.frames, LETTERS + 1, &path[..n]);
        let value = logp / (n as f64).powf(0.1)
            + 2.1745 * n as f64
            + 0.5 * self.dictionary.frequency(id)?.ln_1p();
        value.is_finite().then_some(value)
    }

    // Only the IDs and quantized boosts of existing dictionary entries
    // reach this code. A frequent phrase alone cannot overrule the path.
    // The fallback admits a rounded first turn or a wider initial miss,
    // but requires the proposed word to win on independent evidence.
    fn continuation(
        &self,
        mut first: Choice,
        original: &[u8],
        pairs: &[i32],
        rounded: bool,
    ) -> Option<i32> {
        if pairs.is_empty()
            || if rounded {
                first.fit < 0.18
            } else {
                first.cost < 0.15
            }
        {
            return None;
        }
        let (min_len, max_gap, start_limit, total_limit, weight) = if rounded {
            first = self.rounded(first, original);
            (4, 7, 4., 6., 0.12)
        } else {
            (5, 5, 1., 5., 0.1)
        };
        let mut best = Vec::<(Choice, f64)>::with_capacity(CONTEXT_LIMIT);
        let mut labels = [0; MAX_LEN];
        for &[id, strength] in pairs.as_chunks::<2>().0 {
            if id < 0 || id == first.id || !(127..=254).contains(&strength) {
                continue;
            }
            let Some(len) = self.dictionary.spelling(id as u32, &mut labels) else {
                continue;
            };
            if len < min_len || len.abs_diff(first.len) > max_gap {
                continue;
            }
            let word = &labels[..len];
            let start = self.trace.points[0].dist2(self.keys[word[0] as usize]);
            let end = self.trace.points[SAMPLES - 1].dist2(self.keys[word[len - 1] as usize]);
            if start > start_limit || start + end > total_limit {
                continue;
            }
            let mut item = self.choice(id, word, 0.)?;
            if rounded {
                item = self.rounded(item, word);
            }
            let boost = f64::from(strength) / 127.;
            let place = best
                .partition_point(|(other, b)| other.cost - weight * b < item.cost - weight * boost);
            if place < CONTEXT_LIMIT {
                if best.len() == CONTEXT_LIMIT {
                    best.pop();
                }
                best.insert(place, (item, boost));
            }
        }
        // Avoid all exact alignments if no member could ever win.
        if !best.iter().any(|(item, _)| {
            if rounded {
                item.fit <= 1.6 && item.cost <= first.cost + 0.1
            } else {
                item.cost <= first.cost
            }
        }) {
            return None;
        }
        let mut scores = Ranking::default();
        for (mut item, boost) in best {
            self.dictionary.spelling(item.id as u32, &mut labels)?;
            let Some(raw) = self.exact(item.id, &labels[..item.len]) else {
                continue;
            };
            item.score = if rounded {
                raw + 4. * (first.cost - item.cost + boost)
            } else {
                raw + 2.5 * boost + 3. * (first.cost - item.cost)
            };
            scores.add(item);
        }
        let pick = scores.winner(1.)?;
        if !rounded {
            return (pick.cost <= first.cost
                && pick.cost <= 1.6
                && pick.score > self.exact(first.id, original)?)
            .then_some(pick.id);
        }
        if pick.fit > 1.6 || pick.cost > first.cost + 0.1 {
            return None;
        }
        let leader = self.exact(first.id, original)?;
        if pick.score <= leader + 1. {
            return None;
        }
        if first.fit - pick.fit < 0.35 {
            self.dictionary.spelling(pick.id as u32, &mut labels)?;
            if self.exact(pick.id, &labels[..pick.len])? < leader {
                return None;
            }
        }
        Some(pick.id)
    }

    // At a turn a finger can leave a letter before reaching its centre.
    // Also try a single smoothed template, keeping both ends fixed. Limit the
    // displacement to less than one key even on a full-width reversal.
    fn rounded(&self, mut item: Choice, word: &[u8]) -> Choice {
        if item.fit >= 1. || word.len() < 3 {
            return item;
        }
        let mut points = [super::Point::default(); MAX_LEN];
        let points = &mut points[..word.len()];
        for (i, &letter) in word.iter().enumerate() {
            let key = self.keys[letter as usize];
            points[i] = if i == 0 || i + 1 == word.len() {
                key
            } else {
                let prev = self.keys[word[i - 1] as usize];
                let next = self.keys[word[i + 1] as usize];
                let mid = prev.blend(next, 0.5);
                key.blend(mid, 0.25f32.min(0.72 / key.dist2(mid).max(1e-6).sqrt()))
            };
        }
        let mut distances = [0.; MAX_LEN];
        let length = super::distances(points, &mut distances);
        let curve = Trace::new(points, &distances, &[], length);
        let fit = self.trace.cost(&curve) + 0.05;
        if fit < item.fit {
            item.cost -= f64::from(item.fit - fit);
            item.fit = fit;
        }
        item
    }

    fn motion(
        &self,
        first: Choice,
        original: &[u8],
        beam: &[[f64; 2]],
        pairs: &[i32],
        review: &mut Review,
    ) -> Option<i32> {
        let ctc = first.score - 2.1745 * first.len as f64 - 0.5 * first.log_freq;
        let close = first.score - beam[1][1] < 3.;
        let weak = (0.4..=6.).contains(&first.fit) && ctc <= -6.;
        let normal =
            close && first.len >= 5 && self.trace.length >= 8. && (0.2..4.).contains(&first.fit);
        let recover = close && weak && (first.len >= 5 || !pairs.is_empty());
        let context = review.enabled && (weak || close && (0.2..=6.).contains(&first.fit));
        if !(normal || recover || context) {
            return None;
        }
        let expand = normal && self.trace.length >= 10. && first.fit > 0.25 && ctc < -7.;
        let first = self.rounded(first, original);
        let uncommon = context && first.log_freq < 101f64.ln();
        if context {
            review.protect_length = first.fit < 0.5 && first.score - beam[1][1] >= 1.;
            review.consider(first, first, false, pairs);
        }
        let end = self.trace.points[SAMPLES - 1];
        let miss = end.dist2(self.keys[*original.last()? as usize]);
        let ending = (normal || recover) && miss >= 1.5 * 1.5;
        let mut endings = Ranking::default();
        let finish_score = |mut item: Choice| {
            item.score += 0.25 * item.log_freq - 10. * f64::from(item.fit);
            item
        };
        if ending {
            endings.add(finish_score(first));
        }
        let mut scores = Ranking::default();
        scores.add(first);
        let mut labels = [0; MAX_LEN];
        for &[id, raw] in &beam[1..] {
            let Some(n) = self.dictionary.spelling(id as u32, &mut labels) else {
                continue;
            };
            if n < 2 {
                continue;
            }
            let mut item = self.rounded(self.choice(id as i32, &labels[..n], raw)?, &labels[..n]);
            if context {
                review.consider(first, item, false, pairs);
            }
            if ending {
                endings.add(finish_score(item));
            }
            item.score += 6. * (first.cost - item.cost);
            scores.add(item);
        }
        // A release beyond the adjacent key centre is useful only
        // if the whole trace and the last key both favour the same rival.
        // The original repairs below have priority over this fallback.
        if let Some(pick) = endings.winner(0.25) {
            let raw = pick.score + 10. * f64::from(pick.fit) - 0.25 * pick.log_freq;
            if pick.id != first.id
                && pick.len >= 4
                && pick.fit <= 1.
                && first.fit - pick.fit >= 0.25
                && pick.log_freq >= first.log_freq
                && raw + 5. >= first.score
            {
                let n = self.dictionary.spelling(pick.id as u32, &mut labels)?;
                let dist = end.dist2(self.keys[labels[n - 1] as usize]);
                if dist <= 0.75 * 0.75 && miss.sqrt() - dist.sqrt() >= 1. / 3. {
                    review.endpoint = Some(pick.id);
                }
            }
        }
        let mut retry = scores;
        // The broad search reuses the curve, beam and index walk. At most
        // one exact alignment per missing spelling, even with both tests on.
        let mut check = |short: bool, primary: &mut Ranking, secondary: &mut Ranking| {
            for spelling in super::ranked_routes(&self.trace, &self.keys, 2.5, short) {
                let word = &spelling.labels[..spelling.len];
                let ids = spelling.labels.map(i32::from);
                let Some(id) = self.dictionary.word_id(&ids[..word.len()]) else {
                    continue;
                };
                if beam.iter().any(|c| c[0] == f64::from(id)) {
                    continue;
                }
                let Some(item) = self.choice(id as i32, word, 0.) else {
                    continue;
                };
                let mut item = self.rounded(item, word);
                let ordinary = !short
                    && expand
                    && item.fit <= 1.
                    && first.cost - item.cost >= 0.2
                    && item.len + 2 >= first.len;
                let retry_bucket = if short {
                    first.len <= 13
                } else {
                    self.trace.length >= 8. || expand
                };
                let another =
                    recover && retry_bucket && item.fit <= 1.4 && item.cost <= first.cost + 0.3;
                let contextual = context
                    && (uncommon || !short && expand || recover && retry_bucket)
                    && Review::near(first, item);
                if !(ordinary || another || contextual) {
                    continue;
                }
                let Some(raw) = self.exact(item.id, word) else {
                    continue;
                };
                if contextual {
                    item.score = raw;
                    review.consider(first, item, true, pairs);
                }
                item.score = raw + 6. * (first.cost - item.cost);
                if ordinary {
                    primary.add(item);
                }
                if another {
                    item.score += support(pairs, item.id);
                    secondary.add(item);
                }
            }
        };
        if expand || recover && self.trace.length >= 8. || uncommon {
            check(false, &mut scores, &mut retry);
        }
        if normal {
            if let Some(pick) = scores.winner(0.5) {
                if pick.id != first.id
                    && pick.len >= 5
                    && pick.len + 2 >= first.len
                    && pick.fit <= 1.
                    && first.cost - pick.cost >= 0.2
                    && pick.score > first.score + 1.
                    && pick.score - 6. * (first.cost - pick.cost) >= first.score - 5.
                {
                    return Some(pick.id);
                }
            }
        }
        if uncommon || recover && first.len <= 13 {
            check(true, &mut scores, &mut retry);
        }
        if !recover {
            return None;
        }
        let pick = retry.winner(1.7)?;
        let evidence = pick.score - first.score - 6. * (first.cost - pick.cost);
        if pick.id == first.id
            || pick.len < 4
            || pick.fit > 1.4
            || pick.cost + 0.1 > first.cost
            || evidence < -5.
        {
            return None;
        }
        // A frequency bonus is not evidence that the trace skipped a turn.
        // Protect rare leaders unless geometry clearly improves or an omitted
        // spelling wins a full comparison with the unpruned leader.
        if self.dictionary.frequency(first.id)? < 30.
            && first.fit - pick.fit < 0.35
            && (beam.iter().any(|c| c[0] == f64::from(pick.id))
                || first.score + evidence < self.exact(first.id, original)? + 2.)
        {
            return None;
        }
        Some(pick.id)
    }
}

#[derive(Default, Clone, Copy)]
struct Ranking {
    first: Option<Choice>,
    next: Option<f64>,
}

impl Ranking {
    fn add(&mut self, choice: Choice) {
        let Some(top) = self.first else {
            self.first = Some(choice);
            return;
        };
        if choice.score > top.score {
            self.next = Some(top.score);
            self.first = Some(choice);
        } else if self.next.is_none_or(|score| choice.score > score) {
            self.next = Some(choice.score);
        }
    }

    fn winner(&self, margin: f64) -> Option<Choice> {
        self.first
            .filter(|pick| self.next.is_none_or(|score| pick.score >= score + margin))
    }
}

pub(crate) fn reconsider(
    dictionary: &Dictionary,
    layout: &[f32],
    points: &[f32],
    frames: &[f32],
    ranked: &[f64],
    pairs: &[i32],
    review: &mut Review,
) -> Option<i32> {
    let (beam, tail) = ranked.as_chunks::<2>();
    if dictionary.alphabet_size() != LETTERS
        || frames.len() != 1024
        || frames.iter().any(|x| x.is_nan() || *x == f32::INFINITY)
        || !tail.is_empty()
        || !(2..=BEAM_LIMIT).contains(&beam.len())
        || !pairs.len().is_multiple_of(2)
        || pairs.len() > 2048
        || beam.iter().any(|&[id, s]| {
            id < 0.
                || id.fract() != 0.
                || id >= dictionary.frequencies.len() as f64
                || !s.is_finite()
        })
    {
        return None;
    }
    let id = beam[0][0] as i32;
    let mut labels = [0; MAX_LEN];
    let len = dictionary.spelling(id as u32, &mut labels)?;
    if len < 4
        || (!review.enabled && pairs.is_empty() && (len < 5 || beam[0][1] - beam[1][1] >= 3.))
    {
        return None;
    }
    let (keys, trace) = observe(layout, points)?;
    if trace.length < 6. {
        return None;
    }
    let stroke = Stroke {
        dictionary,
        keys,
        trace,
        frames,
    };
    let original = &labels[..len];
    let first = stroke.choice(id, original, beam[0][1])?;
    stroke
        .continuation(first, original, pairs, false)
        .or_else(|| stroke.motion(first, original, beam, pairs, review))
        .or_else(|| stroke.continuation(first, original, pairs, true))
        .or(review.endpoint)
}
