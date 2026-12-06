use crate::{dictionary_document as document, Result};
use serde::Deserialize;
use serde_json::{json, Value};

#[derive(Deserialize)]
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[serde(
    tag = "kind",
    rename_all = "camelCase",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
pub(crate) enum Command {
    Parse {
        raw: String,
    },
    ValidateEdit {
        before: String,
        raw: String,
    },
    ReadStorage {
        stored: Value,
    },
    WriteStorage {
        raw: String,
        enabled: bool,
    },
    ImportStable {
        entries: Value,
        portable: Option<Value>,
        enabled: bool,
    },
    Edit {
        raw: String,
        entries: Vec<document::Entry>,
    },
    Apply {
        raw: String,
        text: String,
        enabled: bool,
        #[serde(default, rename = "regexEnabled")]
        regex_enabled: bool,
    },
    Normalize {
        text: String,
    },
    Variants {
        text: String,
    },
    AppendVariants {
        existing: Vec<String>,
        recognized: String,
        correct: String,
    },
    VoiceMappings {
        raw: String,
        correct: String,
        captured: Vec<String>,
    },
    AddEntry {
        raw: String,
        input: String,
        term_section: String,
    },
    TextMapping {
        raw: String,
        recognized: String,
        replacement: String,
    },
}

pub(crate) fn evaluate(command: Command) -> Result<Value> {
    use crate::{dictionary_replacement as replacement, dictionary_voice as voice};
    Ok(match command {
        Command::Parse { raw } => json!({"entries": document::parse(&raw)?}),
        Command::ValidateEdit { before, raw } => {
            document::parse(&raw)?;
            crate::dictionary_regex::validate_edit(&before, &raw)?;
            json!({})
        }
        Command::ReadStorage { stored } => crate::dictionary_storage::read(stored)?,
        Command::WriteStorage { raw, enabled } => crate::dictionary_storage::write(raw, enabled)?,
        Command::ImportStable {
            entries,
            portable,
            enabled,
        } => crate::dictionary_storage::read_split(entries, portable, enabled)?,
        Command::Edit { raw, entries } => json!({"raw": document::edit(&raw, entries)?}),
        Command::Apply { raw, text, enabled, regex_enabled } => {
            json!({"text": replacement::apply(&raw, &text, enabled, regex_enabled)?})
        }
        Command::Normalize { text } => json!({"text": voice::normalize(&text)}),
        Command::Variants { text } => json!({"variants": voice::variants(&text)}),
        Command::AppendVariants {
            existing,
            recognized,
            correct,
        } => json!({"variants": voice::append(existing, &recognized, &correct)}),
        Command::VoiceMappings {
            raw,
            correct,
            captured,
        } => {
            document::parse(&raw)?;
            let next = voice::mappings(&raw, &correct, captured);
            document::no_new_unusable(&raw, &next)?;
            json!({"raw":next})
        }
        Command::AddEntry {
            raw,
            input,
            term_section,
        } => document::add_entry(&raw, &input, &term_section),
        Command::TextMapping {
            raw,
            recognized,
            replacement,
        } => {
            document::parse(&raw)?;
            let next = voice::text_mapping(&raw, &recognized, &replacement);
            document::no_new_unusable(&raw, &next)?;
            json!({"raw":next})
        }
    })
}
