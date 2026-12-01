/// CF_UNICODETEXT stores CRLF line endings and a terminating UTF-16 NUL.
pub(super) fn encode_unicode_text(text: &str) -> Vec<u8> {
    const CR: u16 = b'\r' as u16;
    const LF: u16 = b'\n' as u16;
    let mut bytes = Vec::new();
    let mut previous = 0;
    for unit in text.encode_utf16() {
        if unit == LF && previous != CR {
            bytes.extend_from_slice(&CR.to_le_bytes());
        }
        bytes.extend_from_slice(&unit.to_le_bytes());
        previous = unit;
    }
    bytes.extend_from_slice(&0u16.to_le_bytes());
    bytes
}
