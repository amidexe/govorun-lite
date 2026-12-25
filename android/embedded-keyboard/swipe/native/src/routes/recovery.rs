// SPDX-License-Identifier: GPL-3.0-only
//! Reconsider likely spellings using both endpoints, the actual path and the original frames.
use super::{
    distances, observe, ranked_routes, Dictionary, Entry, Keys, Point, Trace, LETTERS, SAMPLES,
};
use std::collections::BinaryHeap;

fn review_path(
    d: &Dictionary,
    id: i32,
    keys: &Keys,
    observed: &Trace,
) -> Option<([u8; 20], usize, [f32; 4])> {
    let mut labels = [0u8; 20];
    let len = d.spelling(u32::try_from(id).ok()?, &mut labels)?;
    if len < 2 {
        return None;
    }
    let item = &labels[..len];
    let mut raw = [Point::default(); 20];
    for (idx, &lid) in item.iter().enumerate() {
        raw[idx] = keys[lid as usize];
    }
    let mut d0 = [0.; 20];
    let len0 = distances(&raw[..len], &mut d0);
    let straight = Trace::new(&raw[..len], &d0, &[], len0);
    let mut rounded = raw;
    for x in 1..len - 1 {
        let mid = raw[x - 1].blend(raw[x + 1], 0.5);
        rounded[x] = raw[x].blend(mid, 0.25f32.min(0.72 / raw[x].dist2(mid).max(1e-6).sqrt()));
    }
    let len1 = distances(&rounded[..len], &mut d0);
    let curve = Trace::new(&rounded[..len], &d0, &[], len1);
    let mut maxerr = 0f32;
    for p in &raw[1..len - 1] {
        let best = observed
            .points
            .iter()
            .map(|&x| x.dist2(*p))
            .fold(f32::INFINITY, f32::min);
        maxerr = maxerr.max(best);
    }
    let features = [
        observed.cost(&straight).min(observed.cost(&curve) + 0.05),
        observed.points[0].dist2(raw[0]).sqrt(),
        observed.points[SAMPLES - 1].dist2(raw[len - 1]).sqrt(),
        maxerr.sqrt(),
    ];
    Some((labels, len, features))
}
// Cheap retrieval for imprecise endpoints. Independent of CTC pruning.
// Re-rank only the survivors with full time alignment and unmodified CTC.
pub(super) const COMMON: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/common.bin"));
const EXTRA: usize = 24;
pub(super) fn common_routes(
    observed: &Trace,
    keys: &Keys,
    context: &[f32; 64],
    bank: &[u8],
) -> BinaryHeap<Entry> {
    let mut best = BinaryHeap::<Entry>::with_capacity(EXTRA);
    let count = bank.len() / 68;
    if !(3..=32770).contains(&count)
        || bank.len() != count * 68
        || !context.iter().all(|v| v.is_finite())
    {
        return best;
    }
    let boundary =
        |i: usize| u32::from_le_bytes(COMMON[4 * i..4 * i + 4].try_into().unwrap()) as usize;
    let contextual = context.iter().any(|&v| v != 0.);
    let start = keys.map(|k| observed.points[0].dist2(k));
    let end = keys.map(|k| observed.points[SAMPLES - 1].dist2(k));
    for (a, &s) in start.iter().enumerate().filter(|(_, s)| **s < 5.) {
        for (b, _) in end.iter().enumerate().filter(|(_, e)| s + **e < 5.) {
            let slot = a * LETTERS + b;
            let mut rows = &COMMON[boundary(slot)..boundary(slot + 1)];
            while !rows.is_empty() {
                let key = u16::from_le_bytes([rows[0], rows[1]]) as usize;
                let len = rows[2] as usize;
                let log_freq = rows[3] as f32 / 16.;
                let n = ((len - 2) * 5).div_ceil(8);
                let mut packed = [0u8; 16];
                packed[..n].copy_from_slice(&rows[4..4 + n]);
                let mut bits = u128::from_le_bytes(packed);
                rows = &rows[4 + n..];
                if key >= count {
                    continue;
                }
                let mut labels = [0u8; 16];
                labels[0] = a as u8;
                labels[len - 1] = b as u8;
                let mut raw = [Point::default(); 16];
                raw[0] = keys[a];
                raw[len - 1] = keys[b];
                for j in 1..len - 1 {
                    let id = (bits & 31) as usize;
                    bits >>= 5;
                    labels[j] = id as u8;
                    raw[j] = keys[id];
                }
                let mut rounded = raw;
                for j in 1..len - 1 {
                    let mid = raw[j - 1].blend(raw[j + 1], 0.5);
                    rounded[j] =
                        raw[j].blend(mid, 0.25f32.min(0.72 / raw[j].dist2(mid).max(1e-6).sqrt()));
                }
                let mut arc = [0f32; 16];
                let length = distances(&rounded[..len], &mut arc);
                if length >= observed.length * 2. + 3. || observed.length >= length * 2. + 3. {
                    continue;
                }
                let mut cost = 0.;
                let mut mean = Point::default();
                let mut u = 1;
                // Uniform arc length, preserving the original endpoints even for repeated letters.
                for (j, &k) in [0usize, 3, 6, 8, 11, 14, 17, 20, 23, 25, 28, 31]
                    .iter()
                    .enumerate()
                {
                    let at = length * (j as f32 / 11.);
                    while u + 1 < len && arc[u] < at {
                        u += 1
                    }
                    let alpha = ((at - arc[u - 1]) / (arc[u] - arc[u - 1]).max(1e-3)).clamp(0., 1.);
                    let p = rounded[u - 1].blend(rounded[u], alpha);
                    let q = observed.points[k];
                    cost += p.dist2(q).min(4.);
                    mean.0 += p.0 - q.0;
                    mean.1 += p.1 - q.1;
                }
                cost = cost / 12. - 0.45 * (mean.dist2(Point::default()) / 144.).min(0.75)
                    + 0.45 * ((length + 3.) / (observed.length + 3.)).ln().powi(2)
                    - 0.02 * log_freq;
                if contextual {
                    let pos = count * 64 + 4 * key;
                    let scale = f32::from_le_bytes(bank[pos..pos + 4].try_into().unwrap());
                    let row = &bank[64 * key..64 * key + 64];
                    let mut sum = [0f32; 4];
                    for j in (0..64).step_by(4) {
                        for i in 0..4 {
                            sum[i] += f32::from(row[j + i] as i8) * context[j + i];
                        }
                    }
                    cost -= 0.18 * scale * sum.iter().sum::<f32>();
                }
                if !cost.is_finite() {
                    continue;
                }
                let item = Entry {
                    labels,
                    len,
                    log_freq,
                    cost,
                };
                if best.len() < EXTRA {
                    best.push(item)
                } else if item < *best.peek().unwrap() {
                    *best.peek_mut().unwrap() = item
                }
            }
        }
    }
    best
}

// Only the additional beam uses prefix frequencies when pruning. Compare the original and new paths at full CTC precision.
pub(crate) fn review_pool(
    d: &Dictionary,
    first: i32,
    layout: &[f32],
    points: &[f32],
    frames: &[f32],
    beam: &[f64],
    history: Option<&[f32; 64]>,
    bank: &[u8],
) -> Result<Vec<f64>, &'static str> {
    let Some((keys, observed)) = observe(layout, points) else {
        return Ok(Vec::new());
    };
    let mut ids = Vec::with_capacity(61 + EXTRA);
    let mut letters = Vec::with_capacity((61 + EXTRA) * 10);
    let mut offsets = Vec::with_capacity(62 + EXTRA);
    offsets.push(0i32);
    let mut measurements = Vec::with_capacity((61 + EXTRA) * 4);
    let Some((labels, len, g)) = review_path(d, first, &keys, &observed) else {
        return Ok(Vec::new());
    };
    let first_fit = g[0];
    // Even a precise stroke can match several spellings. Keep only the
    // existing beam in that case, and only if a prefix can distinguish them.
    let precise = first_fit < 0.24;
    if !(3..=16).contains(&len) || !first_fit.is_finite() || (precise && history.is_none()) {
        return Ok(Vec::new());
    }
    ids.push(first);
    letters.extend(labels[..len].iter().map(|&x| x as i32));
    offsets.push(letters.len() as i32);
    measurements.extend(g);
    let mut add = |id: i32| {
        if ids.contains(&id) {
            return;
        }
        let Some((labels, len, g)) = review_path(d, id, &keys, &observed) else {
            return;
        };
        ids.push(id);
        letters.extend(labels[..len].iter().map(|&x| x as i32));
        offsets.push(letters.len() as i32);
        measurements.extend(g);
    };
    // Precise input never runs the second search below. Use more of the
    // existing beam in that case, without increasing the language model batch.
    for p in beam.chunks_exact(2).take(if precise { 32 } else { 16 }) {
        add(p[0] as i32)
    }
    if !precise {
        let expanded = crate::beam::decode_with_prior::<true>(
            d,
            frames,
            crate::Scoring {
                length_power: 0.1,
                length_bonus: 2.1745,
                frequency_weight: 0.5,
                pruning_power: 0.1902,
                pruning_bonus: 1.0382,
            },
        )?;
        for entry in expanded.iter().take(16) {
            add(entry.id as i32)
        }
        for short in [false, true] {
            for item in ranked_routes(&observed, &keys, 2.5, short).into_sorted_vec() {
                let keys = item.labels.map(i32::from);
                if let Some(id) = d.word_id(&keys[..item.len]) {
                    add(id as i32)
                }
            }
        }
        let query = history.unwrap_or(&[0.; 64]);
        for item in common_routes(&observed, &keys, query, bank).into_sorted_vec() {
            let keys = item.labels.map(i32::from);
            if let Some(id) = d.word_id(&keys[..item.len]) {
                add(id as i32)
            }
        }
    }
    let raw = crate::ctc::score_routes(frames, &letters, &offsets)?;
    let mut result = Vec::with_capacity(ids.len() * 8);
    for j in 0..ids.len() {
        let id = ids[j];
        let m = &measurements[j * 4..][..4];
        let n = f64::from(offsets[j + 1] - offsets[j]);
        let freq = d.frequency(id).ok_or("Unknown candidate")?.ln_1p();
        let ctc = raw[j] / n.powf(0.1) + 2.1745 * n + 0.5 * freq;
        // Match NeuralContext's fixed-width records. Distances are in key widths.
        result.extend([id as f64, n, freq, ctc.clamp(-28., 40.)]);
        result.extend([m[0].min(4.), m[1].min(2.5), m[2].min(2.5), m[3].min(3.)].map(f64::from));
    }
    if !result.iter().all(|v| v.is_finite()) {
        return Ok(Vec::new());
    }
    Ok(result)
}
