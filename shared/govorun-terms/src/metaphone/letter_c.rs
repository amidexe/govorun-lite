// SPDX-License-Identifier: Apache-2.0
// Adapted from Apache Commons Codec 1.18.0 DoubleMetaphone (see NOTICE).
// The matcher supplies ASCII letters only. Both codes are computed in one pass.

use super::{at, has, vowel, Codes, Word};

fn condition_c0(word: Word<'_>, i: isize) -> bool {
    if has(word, i, 4, &[b"CHIA"]) {
        return true;
    }
    if i <= 1 {
        return false;
    }
    if vowel(at(word, i - 2)) {
        return false;
    }
    if !has(word, i - 1, 3, &[b"ACH"]) {
        return false;
    }
    let c = at(word, i + 2);
    c != b'I' && c != b'E' || has(word, i - 2, 6, &[b"BACHER", b"MACHER"])
}

fn condition_ch0(word: Word<'_>, i: isize) -> bool {
    if i != 0 {
        return false;
    }
    if !has(word, i + 1, 5, &[b"HARAC", b"HARIS"])
        && !has(word, i + 1, 3, &[b"HOR", b"HYM", b"HIA", b"HEM"])
    {
        return false;
    }
    !has(word, 0, 5, &[b"CHORE"])
}

fn condition_ch1(word: Word<'_>, i: isize) -> bool {
    has(word, 0, 4, &[b"VAN ", b"VON "])
        || has(word, 0, 3, &[b"SCH"])
        || has(word, i - 2, 6, &[b"ORCHES", b"ARCHIT", b"ORCHID"])
        || has(word, i + 2, 1, &[b"T", b"S"])
        || (has(word, i - 1, 1, &[b"A", b"O", b"U", b"E"]) || i == 0)
            && (has(
                word,
                i + 2,
                1,
                &[b"L", b"R", b"N", b"M", b"B", b"H", b"F", b"V", b"W", b" "],
            ) || i + 1 == (word.len() as isize) - 1)
}

pub(super) fn handle_c(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if condition_c0(word, i) {
        keys.both(b"K");
        i += 2;
    } else if i == 0 && has(word, i, 6, &[b"CAESAR"]) {
        keys.both(b"S");
        i += 2;
    } else if has(word, i, 2, &[b"CH"]) {
        i = handle_ch(word, keys, i);
    } else if has(word, i, 2, &[b"CZ"]) && !has(word, i - 2, 4, &[b"WICZ"]) {
        keys.split(b"S", b"X");
        i += 2;
    } else if has(word, i + 1, 3, &[b"CIA"]) {
        keys.both(b"X");
        i += 3;
    } else if has(word, i, 2, &[b"CC"]) && !(i == 1 && at(word, 0) == b'M') {
        return handle_cc(word, keys, i);
    } else if has(word, i, 2, &[b"CK", b"CG", b"CQ"]) {
        keys.both(b"K");
        i += 2;
    } else if has(word, i, 2, &[b"CI", b"CE", b"CY"]) {
        if has(word, i, 3, &[b"CIO", b"CIE", b"CIA"]) {
            keys.split(b"S", b"X");
        } else {
            keys.both(b"S");
        }
        i += 2;
    } else {
        keys.both(b"K");
        if has(word, i + 1, 2, &[b" C", b" Q", b" G"]) {
            i += 3;
        } else if has(word, i + 1, 1, &[b"C", b"K", b"Q"]) && !has(word, i + 1, 2, &[b"CE", b"CI"])
        {
            i += 2;
        } else {
            i += 1;
        }
    }
    i
}

fn handle_cc(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if has(word, i + 2, 1, &[b"I", b"E", b"H"]) && !has(word, i + 2, 2, &[b"HU"]) {
        if i == 1 && at(word, i - 1) == b'A' || has(word, i - 1, 5, &[b"UCCEE", b"UCCES"]) {
            keys.both(b"KS");
        } else {
            keys.both(b"X");
        }
        i += 3;
    } else {
        keys.both(b"K");
        i += 2;
    }
    i
}

fn handle_ch(word: Word<'_>, keys: &mut Codes, i: isize) -> isize {
    if i > 0 && has(word, i, 4, &[b"CHAE"]) {
        keys.split(b"K", b"X");
        return i + 2;
    }
    if condition_ch0(word, i) {
        keys.both(b"K");
        return i + 2;
    }
    if condition_ch1(word, i) {
        keys.both(b"K");
        return i + 2;
    }
    if i > 0 {
        if has(word, 0, 2, &[b"MC"]) {
            keys.both(b"K");
        } else {
            keys.split(b"X", b"K");
        }
    } else {
        keys.both(b"X");
    }
    i + 2
}
