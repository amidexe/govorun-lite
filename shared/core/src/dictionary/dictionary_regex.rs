use fancy_regex::{Expander, Regex, RegexBuilder};
use std::{
    collections::HashSet,
    io::{self, Write},
    ops::Range,
    time::{Duration, Instant},
};

const PREFIX: &str = "#@regex ";
const MAX_RULES: usize = 32;
const MAX_FIELD_BYTES: usize = 1024;
const MAX_INPUT_BYTES: usize = 64 * 1024;
const MAX_OUTPUT_BYTES: usize = 128 * 1024;
const MAX_MATCHES: usize = 4096;
const TIME_BUDGET: Duration = Duration::from_millis(40);

// Old clients treat these lines as comments and preserve the portable text. The
// legacy entries projection and phonetic index contain literal rules only.
pub(crate) fn rules(raw: &str) -> Vec<Rule> {
    lines(raw)
        .take(MAX_RULES)
        .filter_map(Rule::compile)
        .collect()
}

fn lines(raw: &str) -> impl Iterator<Item = &str> {
    raw.split(['\r', '\n']).filter_map(payload)
}

fn payload(line: &str) -> Option<&str> {
    line.trim_start().strip_prefix(PREFIX)
}

fn fields(payload: &str) -> Option<(&str, &str)> {
    // Keep the original delimiter authoritative for rules with a literal ASCII arrow.
    let (pattern, replacement) = payload
        .split_once(" →")
        .or_else(|| payload.split_once(" ->"))?;
    Some((
        pattern,
        replacement.strip_prefix(' ').unwrap_or(replacement),
    ))
}

pub(crate) fn search_pattern(line: &str) -> Option<&str> {
    let (pattern, _) = fields(payload(line)?)?;
    (!pattern.is_empty()).then_some(pattern)
}

pub(crate) fn validate_edit(before: &str, after: &str) -> crate::Result<()> {
    if after.len() > crate::dictionary_document::MAX_BYTES {
        return Err(crate::Error::ResponseTooLarge);
    }
    let active: Vec<_> = lines(after).collect();
    let existing: Vec<_> = lines(before).collect();
    if active.len() > MAX_RULES && active.len() > existing.len() {
        return Err(crate::Error::InvalidRequest);
    }
    let existing: HashSet<_> = existing.into_iter().collect();
    for line in active {
        if !existing.contains(line) && Rule::compile(line).is_none() {
            return Err(crate::Error::InvalidRequest);
        }
    }
    Ok(())
}

pub(crate) fn deadline() -> Instant {
    Instant::now() + TIME_BUDGET
}

pub(crate) struct Rule {
    pattern: Regex,
    replacement: Vec<Replacement>,
}

pub(crate) struct Change {
    pub input: Range<usize>,
    pub output: Range<usize>,
}

struct Output(Vec<u8>);

impl Write for Output {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        if data.len() > MAX_OUTPUT_BYTES - self.0.len() {
            return Err(io::Error::other("regex expansion exceeds output limit"));
        }
        self.0.extend_from_slice(data);
        Ok(data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

#[derive(Clone, Copy)]
enum Case {
    Copy,
    Lower,
    Upper,
}

enum Replacement {
    Text(String),
    Case(Case),
    NextCase(Case),
}

struct CasedOutput<'a> {
    output: &'a mut Output,
    case: Case,
    next: Option<Case>,
}

impl Write for CasedOutput<'_> {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        if self.next.is_none() && matches!(self.case, Case::Copy) {
            return self.output.write(data);
        }
        let text = std::str::from_utf8(data)
            .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error))?;
        for ch in text.chars() {
            match self.next.take().unwrap_or(self.case) {
                Case::Lower => {
                    for lower in ch.to_lowercase() {
                        write!(self.output, "{lower}")?;
                    }
                }
                Case::Upper => {
                    for upper in ch.to_uppercase() {
                        write!(self.output, "{upper}")?;
                    }
                }
                Case::Copy => write!(self.output, "{ch}")?,
            }
        }
        Ok(data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl Rule {
    fn compile(line: &str) -> Option<Self> {
        let (pattern, replacement) = fields(line)?;
        if pattern.is_empty()
            || pattern.len() > MAX_FIELD_BYTES
            || replacement.len() > MAX_FIELD_BYTES
        {
            return None;
        }
        let pattern = RegexBuilder::new(pattern)
            .multi_line(true)
            .crlf(true)
            .backtrack_limit(30_000)
            .max_prog_size(4_096)
            .delegate_size_limit(256 * 1024)
            .delegate_dfa_size_limit(256 * 1024)
            .build()
            .ok()?;
        let replacement = replacement_template(replacement)?;
        let expander = Expander::default();
        for item in &replacement {
            if let Replacement::Text(text) = item {
                expander.check(text, &pattern).ok()?;
            }
        }
        Some(Self {
            pattern,
            replacement,
        })
    }

    pub(crate) fn apply(&self, input: &str, deadline: Instant) -> Option<(String, Vec<Change>)> {
        if input.len() > MAX_INPUT_BYTES || Instant::now() >= deadline {
            return None;
        }
        let mut output = Output(Vec::new());
        let mut changes = Vec::new();
        let mut cursor = 0;
        let expander = Expander::default();
        for captures in self.pattern.captures_iter(input) {
            if changes.len() >= MAX_MATCHES || Instant::now() >= deadline {
                return None;
            }
            let captures = captures.ok()?;
            let range = captures.get(0)?.range();
            output
                .write_all(input.as_bytes().get(cursor..range.start)?)
                .ok()?;
            let start = output.0.len();
            let mut cased = CasedOutput {
                output: &mut output,
                case: Case::Copy,
                next: None,
            };
            for item in &self.replacement {
                match item {
                    Replacement::Text(template) => expander
                        .write_expansion(&mut cased, template, &captures)
                        .ok()?,
                    Replacement::Case(case) => {
                        cased.case = *case;
                        cased.next = None;
                    }
                    Replacement::NextCase(case) => cased.next = Some(*case),
                }
            }
            changes.push(Change {
                input: range.clone(),
                output: start..output.0.len(),
            });
            cursor = range.end;
        }
        if changes.is_empty() || Instant::now() >= deadline {
            return None;
        }
        output.write_all(&input.as_bytes()[cursor..]).ok()?;
        Some((String::from_utf8(output.0).ok()?, changes))
    }
}

fn replacement_template(input: &str) -> Option<Vec<Replacement>> {
    let mut parts = Vec::new();
    let mut output = String::new();
    let mut chars = input.chars();
    while let Some(c) = chars.next() {
        match (c, chars.clone().next()) {
            ('$', Some('$')) => {
                chars.next();
                output.push_str("$$");
            }
            ('$', Some('&')) => {
                chars.next();
                output.push_str("${0}");
            }
            ('$', Some('+')) if chars.as_str().starts_with("+{") => {
                chars.next();
                output.push('$');
            }
            ('\\', _) => match chars.next()? {
                'n' => output.push('\n'),
                'r' => output.push('\r'),
                't' => output.push('\t'),
                '\\' => output.push('\\'),
                '$' => output.push_str("$$"),
                modifier @ ('l' | 'L' | 'u' | 'U' | 'E') => {
                    if !output.is_empty() {
                        parts.push(Replacement::Text(std::mem::take(&mut output)));
                    }
                    parts.push(match modifier {
                        'l' => Replacement::NextCase(Case::Lower),
                        'u' => Replacement::NextCase(Case::Upper),
                        'L' => Replacement::Case(Case::Lower),
                        'U' => Replacement::Case(Case::Upper),
                        _ => Replacement::Case(Case::Copy),
                    });
                }
                digit @ '0'..='9' => {
                    output.push_str("${");
                    output.push(digit);
                    while chars
                        .as_str()
                        .starts_with(|next: char| next.is_ascii_digit())
                    {
                        output.push(chars.next()?);
                    }
                    output.push('}');
                }
                _ => return None,
            },
            _ => output.push(c),
        }
    }
    if !output.is_empty() {
        parts.push(Replacement::Text(output));
    }
    Some(parts)
}
