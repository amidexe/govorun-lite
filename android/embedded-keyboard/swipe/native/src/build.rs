// SPDX-License-Identifier: GPL-3.0-only
// Build a small read-only set of common long spellings from the very same
// lexicon as the beam. No additional dictionary or runtime indexing pass.
use std::{env, fs, path::PathBuf};

const LETTERS: usize = 31;
fn u32_at(src: &[u8], offset: usize) -> usize {
    u32::from_le_bytes(src[offset..offset + 4].try_into().unwrap()) as usize
}
fn letter(c: u8) -> u8 {
    // ISO-8859-5, with the same folding as WordIndex and GestureInput.
    match c {
        0xa1 | 0xf1 => 5,
        0xb0..=0xef => match (c - 0xb0) % 32 {
            26 => 27,
            x if x > 26 => x - 1,
            x => x,
        },
        _ => panic!("Bad Russian word index"),
    }
}

fn main() {
    const WORDS: &str = "../data/swipe-ru/words.dat";
    const BEAM: &str = "../data/swipe-ru/beam.dat";
    println!("cargo:rerun-if-changed={WORDS}");
    println!("cargo:rerun-if-changed={BEAM}");
    let w = fs::read(WORDS).unwrap();
    let b = fs::read(BEAM).unwrap();
    assert_eq!((u32_at(&w, 0), u32_at(&w, 4)), (0x32535753, 2));
    let n = u32_at(&w, 8);
    assert_eq!(
        (u32_at(&b, 0), u32_at(&b, 4), u32_at(&b, 16), u32_at(&b, 24)),
        (0x31505753, 1, n, LETTERS)
    );
    let base = 16 + (n + 1) * 4;
    assert_eq!(base + u32_at(&w, 12), w.len());
    context_routes(&w, &b, n, base);
    // Keep the common 4–7 letter words separate. The original turn search
    // only visits the long-word buckets and retains its exact shortlist.
    let mut groups = vec![Vec::<u8>::new(); 2 * LETTERS * LETTERS];
    for (id, freq) in b[b.len() - 8 * n..].as_chunks::<8>().0.iter().enumerate() {
        let f = f64::from_le_bytes(*freq);
        if f < 30.0 {
            continue;
        }
        let start = base + u32_at(&w, 16 + 4 * id);
        let end = base + u32_at(&w, 20 + 4 * id);
        let word = &w[start..end];
        let len = word.len();
        if !(4..=16).contains(&len) || (len < 8 && f < 100.) {
            continue;
        }
        let group = &mut groups[(usize::from(len < 8) * LETTERS + letter(word[0]) as usize)
            * LETTERS
            + letter(word[len - 1]) as usize];
        // Endpoints are implicit. Two bytes of metadata, then five bits
        // per interior letter. The exact word ID is looked up only on success.
        group.push(len as u8);
        group.push((f.ln_1p() * 16.).round() as u8);
        let packed = word[1..len - 1]
            .iter()
            .rev()
            .fold(0u128, |v, &c| (v << 5) | letter(c) as u128);
        group.extend_from_slice(&packed.to_le_bytes()[..((len - 2) * 5).div_ceil(8)]);
    }
    let mut out = Vec::new();
    let mut offset = (groups.len() + 1) * 4;
    for group in &groups {
        out.extend_from_slice(&u32::try_from(offset).unwrap().to_le_bytes());
        offset += group.len();
    }
    out.extend_from_slice(&u32::try_from(offset).unwrap().to_le_bytes());
    for group in groups {
        out.extend_from_slice(&group);
    }
    fs::write(
        PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("routes.bin"),
        out,
    )
    .unwrap();
}

// The text model's words are a subset of the installed swipe vocabulary.
// Index only their spellings. End keys select buckets. No learned gestures.
fn context_routes(words: &[u8], beam: &[u8], n: usize, base: usize) {
    const NEURAL: &str = "../data/swipe-ru/context-neural.dat";
    println!("cargo:rerun-if-changed={NEURAL}");
    let file = fs::read(NEURAL).unwrap();
    let count = u32_at(&file, 4);
    let width = u32_at(&file, 8);
    let hidden = u32_at(&file, 12);
    assert_eq!((u32_at(&file, 0), width, hidden), (0x32434e47, 64, 128));
    assert!((3..=32770).contains(&count));
    let mut at = 16 + count * (width + 4) + 4 * (hidden * width * 4 + hidden + width);
    let mut bins = vec![Vec::<u8>::new(); LETTERS * LETTERS];
    let mut total = 0;
    for key in 2..count {
        let bytes = u16::from_le_bytes(file[at..at + 2].try_into().unwrap()) as usize;
        at += 2;
        let text = std::str::from_utf8(&file[at..at + bytes]).unwrap();
        at += bytes;
        let Some(seq) = text
            .chars()
            .map(|c| {
                "абвгдежзийклмнопрстуфхцчшщыьэюя"
                    .chars()
                    .position(|v| v == c)
                    .map(|p| p as u8)
            })
            .collect::<Option<Vec<_>>>()
        else {
            continue;
        };
        let m = seq.len();
        if !(3..=16).contains(&m) {
            continue;
        }
        let lookup = |j| {
            let from = base + u32_at(words, 16 + 4 * j);
            let to = base + u32_at(words, 20 + 4 * j);
            words[from..to].iter().copied().map(letter)
        };
        let (mut lo, mut hi) = (0, n);
        while lo < hi {
            let mid = (lo + hi) / 2;
            if lookup(mid).cmp(seq.iter().copied()).is_lt() {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        if lo == n || !lookup(lo).eq(seq.iter().copied()) {
            continue;
        }
        let freq_start = beam.len() - 8 * (n - lo);
        let freq = f64::from_le_bytes(beam[freq_start..freq_start + 8].try_into().unwrap());
        let target = &mut bins[seq[0] as usize * LETTERS + seq[m - 1] as usize];
        target.extend_from_slice(&(key as u16).to_le_bytes());
        target.push(m as u8);
        target.push((freq.ln_1p() * 16.).round() as u8);
        let packed = seq[1..m - 1]
            .iter()
            .rev()
            .fold(0u128, |v, &p| (v << 5) | u128::from(p));
        target.extend_from_slice(&packed.to_le_bytes()[..((m - 2) * 5).div_ceil(8)]);
        total += 1;
    }
    assert!(at == file.len() && total > 0);
    let mut table = Vec::new();
    let mut pos = (bins.len() + 1) * 4;
    for bin in &bins {
        table.extend_from_slice(&u32::try_from(pos).unwrap().to_le_bytes());
        pos += bin.len();
    }
    table.extend_from_slice(&u32::try_from(pos).unwrap().to_le_bytes());
    for bin in bins {
        table.extend(bin)
    }
    fs::write(
        PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("common.bin"),
        table,
    )
    .unwrap();
}
