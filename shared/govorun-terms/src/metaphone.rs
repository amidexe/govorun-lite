// SPDX-License-Identifier: Apache-2.0
// Adapted from Apache Commons Codec 1.18.0 DoubleMetaphone (see NOTICE).
// The matcher supplies ASCII letters only. Both codes are computed in one pass.

mod letter_c;
use letter_c::handle_c;

pub(super) struct Code {
    bytes: [u8; 48],
    len: usize,
}

impl Default for Code {
    fn default() -> Self {
        Self {
            bytes: [0; 48],
            len: 0,
        }
    }
}

impl Code {
    pub(super) fn bytes(&self) -> &[u8] {
        &self.bytes[..self.len]
    }

    fn append(&mut self, text: &[u8]) {
        let count = text.len().min(self.bytes.len() - self.len);
        self.bytes[self.len..self.len + count].copy_from_slice(&text[..count]);
        self.len += count;
    }
}

#[derive(Default)]
pub(super) struct Codes {
    pub(super) primary: Code,
    pub(super) alternate: Code,
}

impl Codes {
    fn both(&mut self, value: &[u8]) {
        self.split(value, value);
    }
    fn split(&mut self, primary: &[u8], alternate: &[u8]) {
        self.primary.append(primary);
        self.alternate.append(alternate);
    }
}

type Word<'a> = &'a [u8];

fn at(word: Word<'_>, i: isize) -> u8 {
    word.get(i as usize).map_or(0, u8::to_ascii_uppercase)
}

fn has(word: Word<'_>, i: isize, length: usize, choices: &[&[u8]]) -> bool {
    let Ok(start) = usize::try_from(i) else {
        return false;
    };
    word.get(start..start + length)
        .is_some_and(|part| choices.iter().any(|s| part.eq_ignore_ascii_case(s)))
}

fn vowel(c: u8) -> bool {
    b"AEIOUY".contains(&c)
}

pub(super) fn encode(word: &[u8]) -> Codes {
    debug_assert!(word.iter().all(u8::is_ascii_lowercase));
    let slavic =
        word.contains(&b'w') || word.contains(&b'k') || word.windows(2).any(|s| s == b"cz");
    let mut i = isize::from(has(word, 0, 2, &[b"GN", b"KN", b"PN", b"WR", b"PS"]));
    let mut keys = Codes::default();
    while (i as usize) < word.len() && (keys.primary.len < 48 || keys.alternate.len < 48) {
        let c = at(word, i);
        i = match c {
            b'A' | b'E' | b'I' | b'O' | b'U' | b'Y' => {
                if i == 0 {
                    keys.both(b"A");
                }
                i + 1
            }
            b'B' | b'F' | b'K' | b'N' | b'Q' | b'V' => {
                let key = match c {
                    b'B' => b'P',
                    b'Q' => b'K',
                    b'V' => b'F',
                    other => other,
                };
                keys.both(&[key]);
                i + 1 + isize::from(at(word, i + 1) == c)
            }
            b'M' => {
                keys.both(b"M");
                i + 1 + isize::from(condition_m0(word, i))
            }
            b'C' => handle_c(word, &mut keys, i),
            b'D' => handle_d(word, &mut keys, i),
            b'G' => handle_g(word, &mut keys, i, slavic),
            b'H' => handle_h(word, &mut keys, i),
            b'J' => handle_j(word, &mut keys, i, slavic),
            b'L' => handle_l(word, &mut keys, i),
            b'P' => handle_p(word, &mut keys, i),
            b'R' => handle_r(word, &mut keys, i, slavic),
            b'S' => handle_s(word, &mut keys, i, slavic),
            b'T' => handle_t(word, &mut keys, i),
            b'W' => handle_w(word, &mut keys, i),
            b'X' => handle_x(word, &mut keys, i),
            b'Z' => handle_z(word, &mut keys, i, slavic),
            _ => i + 1,
        };
    }
    keys
}

fn handle_d(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if has(word, i, 2, &[b"DG"]) {
        if has(word, i + 2, 1, &[b"I", b"E", b"Y"]) {
            keys.both(b"J");
            i += 3;
        } else {
            keys.both(b"TK");
            i += 2;
        }
    } else if has(word, i, 2, &[b"DT", b"DD"]) {
        keys.both(b"T");
        i += 2;
    } else {
        keys.both(b"T");
        i += 1;
    }
    i
}

fn handle_g(word: Word<'_>, keys: &mut Codes, mut i: isize, slavic: bool) -> isize {
    if at(word, i + 1) == b'H' {
        i = handle_gh(word, keys, i);
    } else if at(word, i + 1) == b'N' {
        if i == 1 && vowel(at(word, 0)) && !slavic {
            keys.split(b"KN", b"N");
        } else if !has(word, i + 2, 2, &[b"EY"]) && at(word, i + 1) != b'Y' && !slavic {
            keys.split(b"N", b"KN");
        } else {
            keys.both(b"KN");
        }
        i += 2;
    } else if has(word, i + 1, 2, &[b"LI"]) && !slavic {
        keys.split(b"KL", b"L");
        i += 2;
    } else if (i == 0
        && (at(word, i + 1) == b'Y'
            || has(
                word,
                i + 1,
                2,
                &[
                    b"ES", b"EP", b"EB", b"EL", b"EY", b"IB", b"IL", b"IN", b"IE", b"EI", b"ER",
                ],
            )))
        || ((has(word, i + 1, 2, &[b"ER"]) || at(word, i + 1) == b'Y')
            && !has(word, 0, 6, &[b"DANGER", b"RANGER", b"MANGER"])
            && !has(word, i - 1, 1, &[b"E", b"I"])
            && !has(word, i - 1, 3, &[b"RGY", b"OGY"]))
    {
        keys.split(b"K", b"J");
        i += 2;
    } else if has(word, i + 1, 1, &[b"E", b"I", b"Y"]) || has(word, i - 1, 4, &[b"AGGI", b"OGGI"]) {
        if has(word, 0, 4, &[b"VAN ", b"VON "])
            || has(word, 0, 3, &[b"SCH"])
            || has(word, i + 1, 2, &[b"ET"])
        {
            keys.both(b"K");
        } else if has(word, i + 1, 3, &[b"IER"]) {
            keys.both(b"J");
        } else {
            keys.split(b"J", b"K");
        }
        i += 2;
    } else {
        if at(word, i + 1) == b'G' {
            i += 2;
        } else {
            i += 1;
        }
        keys.both(b"K");
    }
    i
}

fn handle_gh(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if i > 0 && !vowel(at(word, i - 1)) {
        keys.both(b"K");
        i += 2;
    } else if i == 0 {
        if at(word, i + 2) == b'I' {
            keys.both(b"J");
        } else {
            keys.both(b"K");
        }
        i += 2;
    } else if i > 1 && has(word, i - 2, 1, &[b"B", b"H", b"D"])
        || i > 2 && has(word, i - 3, 1, &[b"B", b"H", b"D"])
        || i > 3 && has(word, i - 4, 1, &[b"B", b"H"])
    {
        i += 2;
    } else {
        if i > 2 && at(word, i - 1) == b'U' && has(word, i - 3, 1, &[b"C", b"G", b"L", b"R", b"T"])
        {
            keys.both(b"F");
        } else if i > 0 && at(word, i - 1) != b'I' {
            keys.both(b"K");
        }
        i += 2;
    }
    i
}

fn handle_h(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if (i == 0 || vowel(at(word, i - 1))) && vowel(at(word, i + 1)) {
        keys.both(b"H");
        i += 2;
    } else {
        i += 1;
    }
    i
}

fn handle_j(word: Word<'_>, keys: &mut Codes, mut i: isize, slavic: bool) -> isize {
    if has(word, i, 4, &[b"JOSE"]) || has(word, 0, 4, &[b"SAN "]) {
        if i == 0 && at(word, i + 4) == b' '
            || (word.len() as isize) == 4
            || has(word, 0, 4, &[b"SAN "])
        {
            keys.both(b"H");
        } else {
            keys.split(b"J", b"H");
        }
        i += 1;
    } else {
        if i == 0 && !has(word, i, 4, &[b"JOSE"]) {
            keys.split(b"J", b"A");
        } else if vowel(at(word, i - 1))
            && !slavic
            && (at(word, i + 1) == b'A' || at(word, i + 1) == b'O')
        {
            keys.split(b"J", b"H");
        } else if i == (word.len() as isize) - 1 {
            keys.split(b"J", b" ");
        } else if !has(
            word,
            i + 1,
            1,
            &[b"L", b"T", b"K", b"S", b"N", b"M", b"B", b"Z"],
        ) && !has(word, i - 1, 1, &[b"S", b"K", b"L"])
        {
            keys.both(b"J");
        }
        if at(word, i + 1) == b'J' {
            i += 2;
        } else {
            i += 1;
        }
    }
    i
}

fn condition_l0(word: Word<'_>, i: isize) -> bool {
    if i == (word.len() as isize) - 3 && has(word, i - 1, 4, &[b"ILLO", b"ILLA", b"ALLE"]) {
        return true;
    }
    (has(word, (word.len() as isize) - 2, 2, &[b"AS", b"OS"])
        || has(word, (word.len() as isize) - 1, 1, &[b"A", b"O"]))
        && has(word, i - 1, 4, &[b"ALLE"])
}

fn condition_m0(word: Word<'_>, i: isize) -> bool {
    if at(word, i + 1) == b'M' {
        return true;
    }
    has(word, i - 1, 3, &[b"UMB"])
        && (i + 1 == (word.len() as isize) - 1 || has(word, i + 2, 2, &[b"ER"]))
}

fn handle_l(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if at(word, i + 1) == b'L' {
        if condition_l0(word, i) {
            keys.primary.append(b"L");
        } else {
            keys.both(b"L");
        }
        i += 2;
    } else {
        i += 1;
        keys.both(b"L");
    }
    i
}

fn handle_p(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if at(word, i + 1) == b'H' {
        keys.both(b"F");
        i += 2;
    } else {
        keys.both(b"P");
        i = i + 1 + isize::from(has(word, i + 1, 1, &[b"P", b"B"]));
    }
    i
}

fn handle_r(word: Word<'_>, keys: &mut Codes, i: isize, slavic: bool) -> isize {
    if i == (word.len() as isize) - 1
        && !slavic
        && has(word, i - 2, 2, &[b"IE"])
        && !has(word, i - 4, 2, &[b"ME", b"MA"])
    {
        keys.alternate.append(b"R");
    } else {
        keys.both(b"R");
    }
    i + 1 + isize::from(at(word, i + 1) == b'R')
}

fn handle_s(word: Word<'_>, keys: &mut Codes, mut i: isize, slavic: bool) -> isize {
    if has(word, i - 1, 3, &[b"ISL", b"YSL"]) {
        i += 1;
    } else if i == 0 && has(word, i, 5, &[b"SUGAR"]) {
        keys.split(b"X", b"S");
        i += 1;
    } else if has(word, i, 2, &[b"SH"]) {
        if has(word, i + 1, 4, &[b"HEIM", b"HOEK", b"HOLM", b"HOLZ"]) {
            keys.both(b"S");
        } else {
            keys.both(b"X");
        }
        i += 2;
    } else if has(word, i, 3, &[b"SIO", b"SIA"]) || has(word, i, 4, &[b"SIAN"]) {
        if slavic {
            keys.both(b"S");
        } else {
            keys.split(b"S", b"X");
        }
        i += 3;
    } else if i == 0 && has(word, i + 1, 1, &[b"M", b"N", b"L", b"W"])
        || has(word, i + 1, 1, &[b"Z"])
    {
        keys.split(b"S", b"X");
        i = i + 1 + isize::from(has(word, i + 1, 1, &[b"Z"]));
    } else if has(word, i, 2, &[b"SC"]) {
        i = handle_sc(word, keys, i);
    } else {
        if i == (word.len() as isize) - 1 && has(word, i - 2, 2, &[b"AI", b"OI"]) {
            keys.alternate.append(b"S");
        } else {
            keys.both(b"S");
        }
        i = i + 1 + isize::from(has(word, i + 1, 1, &[b"S", b"Z"]));
    }
    i
}

fn handle_sc(word: Word<'_>, keys: &mut Codes, i: isize) -> isize {
    if at(word, i + 2) == b'H' {
        if has(word, i + 3, 2, &[b"OO", b"ER", b"EN", b"UY", b"ED", b"EM"]) {
            if has(word, i + 3, 2, &[b"ER", b"EN"]) {
                keys.split(b"X", b"SK");
            } else {
                keys.both(b"SK");
            }
        } else if i == 0 && !vowel(at(word, 3)) && at(word, 3) != b'W' {
            keys.split(b"X", b"S");
        } else {
            keys.both(b"X");
        }
    } else if has(word, i + 2, 1, &[b"I", b"E", b"Y"]) {
        keys.both(b"S");
    } else {
        keys.both(b"SK");
    }
    i + 3
}

fn handle_t(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if has(word, i, 4, &[b"TION"]) || has(word, i, 3, &[b"TIA", b"TCH"]) {
        keys.both(b"X");
        i += 3;
    } else if has(word, i, 2, &[b"TH"]) || has(word, i, 3, &[b"TTH"]) {
        if has(word, i + 2, 2, &[b"OM", b"AM"])
            || has(word, 0, 4, &[b"VAN ", b"VON "])
            || has(word, 0, 3, &[b"SCH"])
        {
            keys.both(b"T");
        } else {
            keys.split(b"0", b"T");
        }
        i += 2;
    } else {
        keys.both(b"T");
        i = i + 1 + isize::from(has(word, i + 1, 1, &[b"T", b"D"]));
    }
    i
}

fn handle_w(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if has(word, i, 2, &[b"WR"]) {
        keys.both(b"R");
        i += 2;
    } else if i == 0 && (vowel(at(word, i + 1)) || has(word, i, 2, &[b"WH"])) {
        if vowel(at(word, i + 1)) {
            keys.split(b"A", b"F");
        } else {
            keys.both(b"A");
        }
        i += 1;
    } else if i == (word.len() as isize) - 1 && vowel(at(word, i - 1))
        || has(word, i - 1, 5, &[b"EWSKI", b"EWSKY", b"OWSKI", b"OWSKY"])
        || has(word, 0, 3, &[b"SCH"])
    {
        keys.alternate.append(b"F");
        i += 1;
    } else if has(word, i, 4, &[b"WICZ", b"WITZ"]) {
        keys.split(b"TS", b"FX");
        i += 4;
    } else {
        i += 1;
    }
    i
}

fn handle_x(word: Word<'_>, keys: &mut Codes, mut i: isize) -> isize {
    if i == 0 {
        keys.both(b"S");
        i += 1;
    } else {
        if !(i == (word.len() as isize) - 1
            && (has(word, i - 3, 3, &[b"IAU", b"EAU"]) || has(word, i - 2, 2, &[b"AU", b"OU"])))
        {
            keys.both(b"KS");
        }
        i = i + 1 + isize::from(has(word, i + 1, 1, &[b"C", b"X"]));
    }
    i
}

fn handle_z(word: Word<'_>, keys: &mut Codes, mut i: isize, slavic: bool) -> isize {
    if at(word, i + 1) == b'H' {
        keys.both(b"J");
        i += 2;
    } else {
        if has(word, i + 1, 2, &[b"ZO", b"ZI", b"ZA"]) || slavic && i > 0 && at(word, i - 1) != b'T'
        {
            keys.split(b"S", b"TS");
        } else {
            keys.both(b"S");
        }
        i = i + 1 + isize::from(at(word, i + 1) == b'Z');
    }
    i
}
