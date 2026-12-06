use super::Choice;
use gio::prelude::*;
use std::collections::BTreeMap;

pub fn discover(saved: &[Choice]) -> Vec<Choice> {
    let mut names = BTreeMap::new();
    let valid = |value: &str| {
        !value.is_empty() && value.len() <= 512 && !value.chars().any(char::is_control)
    };
    for choice in saved
        .iter()
        .filter(|choice| valid(&choice.id) && valid(&choice.name))
    {
        names.insert(choice.id.clone(), choice.name.clone());
    }
    for app in gio::AppInfo::all()
        .into_iter()
        .filter(AppInfoExt::should_show)
    {
        let Some(id) = app.id() else { continue };
        let name = app.display_name();
        if valid(&id) && valid(&name) {
            names.insert(id.into(), name.into());
        }
    }
    let mut result: Vec<_> = names
        .into_iter()
        .map(|(id, name)| Choice { id, name })
        .collect();
    result.sort_by_cached_key(|choice| choice.name.to_lowercase());
    result.truncate(4096);
    result
}
