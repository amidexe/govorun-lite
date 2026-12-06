//! Translate focused GTK keyboard events into the existing assignment format.
use super::{assignment, keycodes, Binding, Platform};
use handy_keys::{KeyEvent, Modifiers};

mod right_alt;
pub use right_alt::{right_alt_keycode, RightAlt};

pub const RIGHT_ALT: u16 = 0xa5;

pub fn is_right_alt(binding: Binding) -> bool {
    binding.side == Some(Modifiers::OPT_RIGHT) && binding.modifiers == Modifiers::OPT_RIGHT
}

pub fn logical(symbol: u32) -> Option<u16> {
    let symbol = if (0x41..=0x5a).contains(&symbol) {
        symbol + 32
    } else {
        symbol
    };
    (0..=0xfe).find(|&code| keysym(code) == Some(symbol))
}

pub fn capture(
    assignment: &mut assignment::Capture,
    code: u16,
    mask: u8,
    down: bool,
) -> assignment::Packet {
    let mut modifiers = super::groups(mask).expect("known GTK modifier mask");
    let changed_modifier = keycodes::modifier(Platform::Windows, code);
    if let Some(side) = changed_modifier {
        modifiers.set(side, down);
    }
    assignment.process(
        code,
        KeyEvent {
            modifiers,
            key: keycodes::key(Platform::Windows, code),
            is_key_down: down,
            changed_modifier,
        },
        true,
    )
}

// X11 keysyms map here to the same logical codes as the settings format.
fn keysym(code: u16) -> Option<u32> {
    let value = match code {
        0x41..=0x5a => u32::from(code + 32),
        0x30..=0x39 | 0x20 => u32::from(code),
        0x70..=0x87 => 0xffbe + u32::from(code - 0x70),
        0x60..=0x69 => 0xffb0 + u32::from(code - 0x60),
        0x08 => 0xff08,
        0x09 => 0xff09,
        0x0d => 0xff0d,
        0x13 => 0xff13,
        0x14 => 0xffe5,
        0x1b => 0xff1b,
        0x21 => 0xff55,
        0x22 => 0xff56,
        0x23 => 0xff57,
        0x24 => 0xff50,
        0x25..=0x28 => 0xff51 + u32::from(code - 0x25),
        0x2c => 0xff61,
        0x2d => 0xff63,
        0x2e => 0xffff,
        0x5d => 0xff67,
        0x5b => 0xffeb,
        0x5c => 0xffec,
        0x6a => 0xffaa,
        0x6b => 0xffab,
        0x6d => 0xffad,
        0x6e => 0xffae,
        0x6f => 0xffaf,
        0x90 => 0xff7f,
        0x91 => 0xff14,
        0xa0..=0xa3 => 0xffe1 + u32::from(code - 0xa0),
        0xa4 => 0xffe9,
        RIGHT_ALT => 0xffea,
        0xb0 => 0x1008ff17,
        0xb1 => 0x1008ff16,
        0xb2 => 0x1008ff15,
        0xb3 => 0x1008ff14,
        0xba => u32::from(b';'),
        0xbb => u32::from(b'='),
        0xbc => u32::from(b','),
        0xbd => u32::from(b'-'),
        0xbe => u32::from(b'.'),
        0xbf => u32::from(b'/'),
        0xc0 => u32::from(b'`'),
        0xdb => u32::from(b'['),
        0xdc => u32::from(b'\\'),
        0xdd => u32::from(b']'),
        0xde => u32::from(b'\''),
        0xe2 => 0x00a7,
        _ => return None,
    };
    Some(value)
}
