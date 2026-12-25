// SPDX-License-Identifier: GPL-3.0-only
// A second, geometric search when the path model's CTC evidence is weak.
// Never sees the editor, previous gesture or prompt.
use crate::Dictionary;
use std::cmp::Ordering;
use std::collections::BinaryHeap;

mod alignment;
mod recovery;
pub(super) use alignment::{reconsider, Review};
pub(super) use recovery::review_pool;

const LETTERS: usize = 31;
const SAMPLES: usize = 32;
// Full traces from the keyboard and the higher-rate game, in (x, y, ms).
pub(crate) const MAX_INPUT: usize = 8193;
pub(crate) const INLINE_POINTS: usize = 480;
const SHORTLIST: usize = 14;
const INDEX: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/routes.bin"));

#[derive(Clone, Copy, Default)]
struct Point(f32, f32);

impl Point {
    fn dist2(self, b: Self) -> f32 {
        (self.0 - b.0).powi(2) + (self.1 - b.1).powi(2)
    }
    fn blend(self, b: Self, t: f32) -> Self {
        Self(self.0 + (b.0 - self.0) * t, self.1 + (b.1 - self.1) * t)
    }
    fn direction(self, b: Self) -> Self {
        let scale = self.dist2(b).max(1e-6).sqrt().recip();
        Self((b.0 - self.0) * scale, (b.1 - self.1) * scale)
    }
}

type Keys = [Point; LETTERS];
struct Trace {
    points: [Point; SAMPLES],
    tangents: [Point; SAMPLES],
    length: f32,
}

fn distances(points: &[Point], distance: &mut [f32]) -> f32 {
    let mut total = 0.;
    for (j, pair) in points.windows(2).enumerate() {
        total += pair[0].dist2(pair[1]).sqrt();
        distance[j + 1] = total;
    }
    total
}

// Distance handles changes in speed, a small time component keeps dwell
// and close or repeated letters from collapsing into a single sample.
fn sample<const N: usize>(
    points: &[Point],
    distance: &[f32],
    times: &[f32],
    length: f32,
    start: usize,
    stride: usize,
) -> [Point; N] {
    let last = points.len() - 1;
    let scale = 0.77 * (SAMPLES - 1) as f32 / length.max(1e-6);
    let elapsed = if times.is_empty() {
        last as f32
    } else {
        times[last] - times[0]
    };
    let clock = 0.23 * (SAMPLES - 1) as f32 / elapsed.max(1e-6);
    let mut out = [points[last]; N];
    let mut k = 0;
    let mut prev = 0.;
    for i in 1..=last {
        let t = if times.is_empty() {
            i as f32
        } else {
            times[i] - times[0]
        };
        let now = distance[i] * scale + t * clock;
        while k < N && (start + k * stride) as f32 <= now {
            let frac = ((start + k * stride) as f32 - prev) / (now - prev).max(1e-6);
            out[k] = points[i - 1].blend(points[i], frac);
            k += 1;
        }
        prev = now;
    }
    out
}

impl Trace {
    fn new(points: &[Point], distances: &[f32], times: &[f32], length: f32) -> Self {
        let p = sample::<SAMPLES>(points, distances, times, length, 0, 1);
        let tangents =
            std::array::from_fn(|i| p[i.saturating_sub(1)].direction(p[(i + 1).min(SAMPLES - 1)]));
        Self {
            points: p,
            tangents,
            length,
        }
    }

    fn length_error(&self, length: f32) -> f32 {
        ((self.length + 4.) / (length + 4.)).ln().abs()
    }

    // Banded dynamic time warping, with a penalty for changing direction
    // and for waiting at a single point on one path. Only two rows are live.
    fn cost(&self, other: &Self) -> f32 {
        let mut last = [f32::INFINITY; SAMPLES + 1];
        let mut next = last;
        last[0] = 0.;
        for i in 0..SAMPLES {
            let lo = i.saturating_sub(5);
            let hi = (i + 5).min(SAMPLES - 1);
            next[lo] = f32::INFINITY;
            if hi + 2 <= SAMPLES {
                next[hi + 2] = f32::INFINITY;
            }
            let a = self.tangents[i];
            for j in lo..=hi {
                let b = other.tangents[j];
                let turn = 1. - (a.0 * b.0 + a.1 * b.1);
                let error = self.points[i].dist2(other.points[j]).min(12.);
                let step = last[j].min(last[j + 1].min(next[j]) + 0.12);
                next[j + 1] = step + error + 0.38 * turn;
            }
            std::mem::swap(&mut last, &mut next);
        }
        let ends = self.points[0].dist2(other.points[0])
            + self.points[SAMPLES - 1].dist2(other.points[SAMPLES - 1]);
        last[SAMPLES] / SAMPLES as f32 + 0.075 * ends + 0.45 * self.length_error(other.length)
    }

    fn word_cost(&self, keys: &Keys, labels: &[u8]) -> f32 {
        let mut p = [Point::default(); 24];
        let mut d = [0.; 24];
        for (pt, &id) in p.iter_mut().zip(labels) {
            *pt = keys[id as usize];
        }
        let p = &p[..labels.len()];
        let length = distances(p, &mut d);
        self.cost(&Self::new(p, &d, &[], length))
    }
}

#[derive(Clone, Copy)]
struct Entry {
    labels: [u8; 16],
    len: usize,
    log_freq: f32,
    cost: f32,
}
impl Ord for Entry {
    fn cmp(&self, other: &Self) -> Ordering {
        self.cost
            .total_cmp(&other.cost)
            .then_with(|| self.labels.cmp(&other.labels))
            .then_with(|| self.len.cmp(&other.len))
    }
}
impl PartialOrd for Entry {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}
impl Eq for Entry {}
impl PartialEq for Entry {
    fn eq(&self, other: &Self) -> bool {
        self.cmp(other) == Ordering::Equal
    }
}
fn offset(i: usize) -> usize {
    u32::from_le_bytes(INDEX[4 * i..4 * i + 4].try_into().unwrap()) as usize
}
fn bucket(first: usize, last: usize, short: bool) -> impl Iterator<Item = Entry> {
    let i = (usize::from(short) * LETTERS + first) * LETTERS + last;
    let mut data = &INDEX[offset(i)..offset(i + 1)];
    std::iter::from_fn(move || {
        let len = *data.first()? as usize;
        let log_freq = data[1] as f32 / 16.;
        let mut labels = [0u8; 16];
        labels[0] = first as u8;
        labels[len - 1] = last as u8;
        let bytes = ((len - 2) * 5).div_ceil(8);
        let mut packed = [0u8; 16];
        packed[..bytes].copy_from_slice(&data[2..2 + bytes]);
        let mut bits = u128::from_le_bytes(packed);
        for b in &mut labels[1..len - 1] {
            *b = (bits & 31) as u8;
            bits >>= 5;
        }
        data = &data[2 + bytes..];
        Some(Entry {
            labels,
            len,
            log_freq,
            cost: 0.,
        })
    })
}

fn shortlist(observed: &Trace, keys: &Keys, endpoint_budget: f32) -> BinaryHeap<Entry> {
    ranked_routes(observed, keys, endpoint_budget, false)
}

fn ranked_routes(
    observed: &Trace,
    keys: &Keys,
    endpoint_budget: f32,
    short: bool,
) -> BinaryHeap<Entry> {
    let mut best = BinaryHeap::<Entry>::with_capacity(SHORTLIST);
    let start = keys.map(|k| observed.points[0].dist2(k));
    let end = keys.map(|k| observed.points[SAMPLES - 1].dist2(k));
    // Reject whole buckets before unpacking or measuring any word.
    for (a, &s) in start
        .iter()
        .enumerate()
        .filter(|(_, s)| **s < endpoint_budget)
    {
        for (b, &e) in end
            .iter()
            .enumerate()
            .filter(|(_, e)| s + **e < endpoint_budget)
        {
            'entry: for mut item in bucket(a, b, short) {
                let mut word = [Point::default(); 16];
                for (p, &id) in word.iter_mut().zip(&item.labels[..item.len]) {
                    *p = keys[id as usize];
                }
                let word = &word[..item.len];
                let mut d = [0.; 16];
                let length = distances(word, &mut d);
                if length > observed.length * 1.95 + 3. || observed.length > length * 1.8 + 3. {
                    continue;
                }
                let coarse = sample::<8>(word, &d, &[], length, 2, 4);
                let mut cost =
                    0.08 * (s + e) + 0.7 * observed.length_error(length) - 0.05 * item.log_freq;
                let ceiling = if best.len() == SHORTLIST {
                    best.peek().unwrap().cost
                } else {
                    f32::INFINITY
                };
                for (j, &pt) in coarse.iter().enumerate() {
                    let k = 2 + 4 * j;
                    let p = &observed.points;
                    let shifted = pt
                        .dist2(p[k - 2])
                        .min(pt.dist2(p[(k + 2).min(SAMPLES - 1)]))
                        + 0.2;
                    cost += pt.dist2(p[k]).min(shifted) / 8.;
                    // The remaining distances are non-negative.
                    if cost > ceiling {
                        continue 'entry;
                    }
                }
                item.cost = cost;
                if best.len() < SHORTLIST {
                    best.push(item);
                } else if item < *best.peek().unwrap() {
                    *best.peek_mut().unwrap() = item;
                }
            }
        }
    }
    best
}

// Inputs are already in the current layout's key units, with the original
// elapsed time. Only consider promotions for weak, close non-personal results.
pub(super) enum Decision {
    Prefer(u32),
    Sharpen,
}

pub(super) fn alternative(
    dictionary: &Dictionary,
    leader: i32,
    labels: &[i32],
    unweighted: f64,
    layout: &[f32],
    input: &[f32],
    retry: Option<(&[i32], f64)>,
) -> Option<Decision> {
    if dictionary.alphabet_size() != LETTERS
        || leader < 0
        || !(5..=24).contains(&labels.len())
        || dictionary.word_id(labels)? != leader as u32
        || !unweighted.is_finite()
        || unweighted - 0.5 * dictionary.frequency(leader)?.ln_1p() >= -7.
    {
        return None;
    }
    let (keys, observed) = observe(layout, input)?;
    if observed.length < 10. {
        return None;
    }
    decide(
        dictionary, leader, labels, unweighted, &keys, &observed, retry,
    )
}

fn observe(layout: &[f32], input: &[f32]) -> Option<(Keys, Trace)> {
    if layout.len() != LETTERS * 2
        || !(9..=MAX_INPUT * 3).contains(&input.len())
        || !input.len().is_multiple_of(3)
        || !layout
            .iter()
            .chain(input)
            .all(|v| v.is_finite() && v.abs() <= 32000.)
    {
        return None;
    }
    let keys = std::array::from_fn(|i| Point(layout[2 * i], layout[2 * i + 1]));
    let n = input.len() / 3;
    if n <= INLINE_POINTS {
        return observed(
            keys,
            input,
            &mut [Point::default(); INLINE_POINTS],
            &mut [0.; INLINE_POINTS],
            &mut [0.; INLINE_POINTS],
        );
    }
    // A dense trace is still bounded, but must not enlarge the stack frame
    // of every ordinary swipe. All samples participate in smoothing and timing.
    observed(
        keys,
        input,
        &mut vec![Point::default(); n],
        &mut vec![0.; n],
        &mut vec![0.; n],
    )
}

fn observed(
    keys: Keys,
    input: &[f32],
    points: &mut [Point],
    times: &mut [f32],
    dist: &mut [f32],
) -> Option<(Keys, Trace)> {
    let n = input.len() / 3;
    for (i, p) in input.as_chunks::<3>().0.iter().enumerate() {
        if i > 0 && times[i - 1] > p[2] {
            return None;
        }
        points[i] = Point(p[0], p[1]);
        times[i] = p[2];
    }
    if times[0] >= times[n - 1] {
        return None;
    }
    for i in 1..n - 1 {
        points[i] = points[i].blend(points[i - 1].blend(points[i + 1], 0.5), 0.34);
    }
    let points = &points[..n];
    let length = distances(points, dist);
    if length < 1e-6 {
        return None;
    }
    Some((keys, Trace::new(points, dist, times, length)))
}

fn decide(
    dictionary: &Dictionary,
    leader: i32,
    labels: &[i32],
    unweighted: f64,
    keys: &Keys,
    observed: &Trace,
    retry: Option<(&[i32], f64)>,
) -> Option<Decision> {
    let mut old = [0u8; 24];
    for (a, &b) in old.iter_mut().zip(labels) {
        *a = b as u8;
    }
    let old_fit = observed.word_cost(keys, &old[..labels.len()]);
    if !(0.05..4.).contains(&old_fit) {
        return None;
    }
    let ctc = unweighted - 0.5 * dictionary.frequency(leader)?.ln_1p();
    // Reserve the extra encoder pass for long, ambiguous strokes where
    // neither the original model nor the observed geometry fits the winner.
    let can_retry = observed.length >= 16. && ctc < -12. && labels.len() >= 8 && old_fit > 0.6;
    if let Some((new, scaled)) = retry {
        // The second pass must improve both CTC evidence and alignment
        // with the ORIGINAL path. Never let sharpening validate itself.
        if !can_retry || !(8..=24).contains(&new.len()) || !scaled.is_finite() {
            return None;
        }
        let id = dictionary.word_id(new)?;
        if id == leader as u32 || scaled - 0.5 * dictionary.frequency(id as i32)?.ln_1p() <= ctc {
            return None;
        }
        let mut proposed = [0u8; 24];
        for (a, &b) in proposed.iter_mut().zip(new) {
            *a = b as u8;
        }
        return (observed.word_cost(keys, &proposed[..new.len()]) < old_fit)
            .then_some(Decision::Prefer(id));
    }
    let mut best = None;
    let mut first = f32::INFINITY;
    let mut second = first;
    for item in shortlist(observed, keys, 1.5) {
        let fit = observed.word_cost(keys, &item.labels[..item.len]);
        let score = fit - 0.05 * item.log_freq;
        if score < first {
            second = first;
            first = score;
            best = Some((item, fit));
        } else if score < second {
            second = score;
        }
    }
    let (pick, fit) = best?;
    let gap = second - first;
    let gain = old_fit - 0.05 * dictionary.frequency(leader)?.ln_1p() as f32 - first;
    let ends = observed.points[0].dist2(keys[pick.labels[0] as usize])
        + observed.points[SAMPLES - 1].dist2(keys[pick.labels[pick.len - 1] as usize]);
    // Require either a decisive overall improvement, or evidence that two
    // or more letters were dropped with both endpoints very close.
    let clear = fit < 0.35 && gap > 0.05 && gain > 0.25;
    let longer = pick.len >= 9
        && pick.len >= labels.len() + 2
        && ends < 0.7
        && fit < 0.55
        && gap > 0.1
        && gain > 0.05;
    if clear || longer {
        let id = dictionary.word_id(&pick.labels.map(i32::from)[..pick.len])?;
        if id != leader as u32 {
            return Some(Decision::Prefer(id));
        }
    }
    can_retry.then_some(Decision::Sharpen)
}
