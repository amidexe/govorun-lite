// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

use crate::log_add;

const NEGATIVE: f64 = f64::NEG_INFINITY;
const MAX_WORD_LENGTH: usize = 32;
const SHARED_PREFIX_MIN_WORDS: usize = 1024;

/// Sum the probabilities of all CTC alignments for each supplied word.
pub fn score(emissions: &[f32], labels: &[i32], offsets: &[i32]) -> Result<Vec<f64>, &'static str> {
    let classes = match emissions.len() {
        864 => 27,
        1024 => 32,
        _ => return Err("Invalid CTC matrix"),
    };
    let blank = classes - 1;
    if offsets.is_empty()
        || offsets.len() > 4097
        || labels.len() > 131072
        || offsets.first() != Some(&0)
        || offsets.last() != Some(&(labels.len() as i32))
        || offsets.windows(2).any(|pair| {
            pair[0] < 0 || pair[1] < pair[0] || pair[1] - pair[0] > MAX_WORD_LENGTH as i32
        })
        || labels
            .iter()
            .any(|&label| label < 0 || label as usize >= blank)
        || emissions
            .iter()
            .any(|value| value.is_nan() || *value == f32::INFINITY)
    {
        return Err("Invalid CTC targets or emissions");
    }

    let targets: Vec<_> = offsets
        .windows(2)
        .map(|pair| &labels[pair[0] as usize..pair[1] as usize])
        .collect();
    if targets.len() >= SHARED_PREFIX_MIN_WORDS {
        Ok(score_shared(emissions, classes, &targets))
    } else {
        Ok(targets
            .iter()
            .map(|word| score_word(emissions, classes, word))
            .collect())
    }
}

fn score_word(emissions: &[f32], classes: usize, word: &[i32]) -> f64 {
    let frames = emissions.len() / classes;
    let minimum = word.len() + word.windows(2).filter(|pair| pair[0] == pair[1]).count();
    if minimum > frames {
        return NEGATIVE;
    }
    let blank = classes - 1;
    let states = 2 * word.len() + 1;
    let mut symbols = [blank; 65];
    let mut skip = [false; 65];
    let mut arrival = [0; 65];
    let mut remaining = [0; 65];
    for (index, &letter) in word.iter().enumerate() {
        symbols[2 * index + 1] = letter as usize;
    }
    for state in 1..states {
        skip[state] = state >= 2 && symbols[state] != blank && symbols[state] != symbols[state - 2];
        arrival[state] = 1 + arrival[state - if skip[state] { 2 } else { 1 }];
    }
    for state in (0..states.saturating_sub(2)).rev() {
        remaining[state] = 1 + remaining[state + if skip[state + 2] { 2 } else { 1 }];
    }

    let mut current = [NEGATIVE; 65];
    let mut next = [NEGATIVE; 65];
    current[0] = 0.0;
    let mut first = 0;
    let mut last = 0;
    for (frame, row) in emissions.chunks_exact(classes).enumerate() {
        while last + 1 < states && arrival[last + 1] <= frame + 1 {
            last += 1;
        }
        while first < last && remaining[first] > frames - frame - 1 {
            first += 1;
        }
        next.fill(NEGATIVE);
        for state in first..=last {
            let mut total = current[state];
            if state != 0 {
                total = log_add(total, current[state - 1]);
            }
            if skip[state] {
                total = log_add(total, current[state - 2]);
            }
            next[state] = total + f64::from(row[symbols[state]]);
        }
        std::mem::swap(&mut current, &mut next);
    }
    if word.is_empty() {
        current[0]
    } else {
        log_add(current[states - 1], current[states - 2])
    }
}

struct Prefix {
    parent: usize,
    letter: usize,
    arrival: usize,
    skip_blank: bool,
}

#[derive(Clone, Copy)]
struct State {
    emit: f64,
    blank: f64,
}

fn score_shared(emissions: &[f32], classes: usize, targets: &[&[i32]]) -> Vec<f64> {
    let blank = classes - 1;
    let mut order: Vec<_> = (0..targets.len()).collect();
    order.sort_unstable_by_key(|&index| targets[index]);
    let mut terminals = vec![0; targets.len()];
    let mut prefixes = vec![Prefix {
        parent: 0,
        letter: blank,
        arrival: 0,
        skip_blank: false,
    }];
    let mut stack = [0; MAX_WORD_LENGTH + 1];
    let mut previous: &[i32] = &[];
    for index in order {
        let word = targets[index];
        let shared = previous
            .iter()
            .zip(word)
            .take_while(|(left, right)| left == right)
            .count();
        for (depth, &letter) in word.iter().enumerate().skip(shared) {
            let parent = stack[depth];
            let letter = letter as usize;
            let repeats = prefixes[parent].letter == letter;
            stack[depth + 1] = prefixes.len();
            prefixes.push(Prefix {
                parent,
                letter,
                arrival: prefixes[parent].arrival + 1 + usize::from(repeats),
                skip_blank: parent != 0 && !repeats,
            });
        }
        terminals[index] = stack[word.len()];
        previous = word;
    }

    let mut current = vec![
        State {
            emit: NEGATIVE,
            blank: NEGATIVE
        };
        prefixes.len()
    ];
    let mut next = current.clone();
    current[0].blank = 0.0;
    for (frame, row) in emissions.chunks_exact(classes).enumerate() {
        next[0].blank = current[0].blank + f64::from(row[blank]);
        for (index, prefix) in prefixes.iter().enumerate().skip(1) {
            if prefix.arrival > frame + 1 {
                continue;
            }
            let parent = current[prefix.parent];
            let state = current[index];
            let mut total = log_add(state.emit, parent.blank);
            if prefix.skip_blank {
                total = log_add(total, parent.emit);
            }
            next[index].emit = total + f64::from(row[prefix.letter]);
            next[index].blank = log_add(state.blank, state.emit) + f64::from(row[blank]);
        }
        std::mem::swap(&mut current, &mut next);
    }
    terminals
        .into_iter()
        .map(|index| {
            let state = current[index];
            log_add(state.blank, state.emit)
        })
        .collect()
}
