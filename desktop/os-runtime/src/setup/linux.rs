use super::{access::Microphone, login::Login};
use std::{
    fs,
    path::{Path, PathBuf},
};

pub fn microphone() -> Microphone {
    // Native Linux inputs use the user's audio session. Enumeration does not open a stream.
    if crate::capture::device::inputs().is_ok_and(|inputs| !inputs.is_empty()) {
        Microphone::Authorized
    } else {
        Microphone::Unknown
    }
}

fn path(identity: &str) -> Option<PathBuf> {
    if !matches!(
        identity,
        "com.govorun.app" | "com.govorun.app.testbackend" | "com.govorun.app.development"
    ) {
        return None;
    }
    let directory = std::env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .or_else(|| {
            std::env::var_os("HOME")
                .map(PathBuf::from)
                .filter(|path| path.is_absolute())
                .map(|home| home.join(".config"))
        })?;
    Some(
        directory
            .join("autostart")
            .join(format!("{identity}.desktop")),
    )
}

fn contents(executable: &Path) -> Option<String> {
    let path = executable.to_str()?;
    if !executable.is_absolute() || path.chars().any(char::is_control) {
        return None;
    }
    // Desktop entry value escaping is applied before command-line quoting.
    let command = path
        .replace('\\', "\\\\")
        .replace('"', "\\\"")
        .replace('`', "\\`")
        .replace('$', "\\$")
        .replace('%', "%%");
    let command = command.replace('\\', "\\\\");
    Some(format!(
        "[Desktop Entry]\nType=Application\nName={}\nExec=\"{command}\" --background\n",
        govorun_core::PRODUCT_NAME
    ))
}

pub fn login_status(identity: &str, executable: &Path) -> Login {
    let Some((path, expected)) = path(identity).zip(contents(executable)) else {
        return Login::Unavailable;
    };
    match fs::read_to_string(path) {
        Ok(text) if text == expected => Login::Enabled,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Login::Disabled,
        _ => Login::Unavailable,
    }
}

pub fn set_login(identity: &str, executable: &Path, enabled: bool) -> Result<(), &'static str> {
    use std::io::Write;
    const ERROR: &str = "login_registration_unavailable";
    let (path, expected) = path(identity).zip(contents(executable)).ok_or(ERROR)?;
    match fs::read_to_string(&path) {
        Ok(text) if text == expected => {
            return if enabled {
                Ok(())
            } else {
                fs::remove_file(path).map_err(|_| ERROR)
            };
        }
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
        _ => return Err(ERROR),
    }
    if !enabled {
        return Ok(());
    }
    let parent = path.parent().ok_or(ERROR)?;
    fs::create_dir_all(parent).map_err(|_| ERROR)?;
    let mut file = tempfile::NamedTempFile::new_in(parent).map_err(|_| ERROR)?;
    file.write_all(expected.as_bytes()).map_err(|_| ERROR)?;
    file.persist_noclobber(path).map_err(|_| ERROR)?;
    Ok(())
}
