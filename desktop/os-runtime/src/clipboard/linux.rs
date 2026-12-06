use std::{
    env,
    io::Write,
    process::{Command, Stdio},
};

pub(super) fn copy(text: &str) -> Result<(), &'static str> {
    let mut command = if env::var_os("WAYLAND_DISPLAY").is_some() {
        let mut command = Command::new("wl-copy");
        command.args(["--type", "text/plain;charset=utf-8"]);
        command
    } else if env::var_os("DISPLAY").is_some() {
        let mut command = Command::new("xclip");
        command.args(["-selection", "clipboard", "-in"]);
        command
    } else {
        return Err("clipboard_unavailable");
    };
    let mut process = command
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| "clipboard_unavailable")?;
    let written = process
        .stdin
        .take()
        .ok_or("clipboard_write_failed")?
        .write_all(text.as_bytes());
    let status = process.wait().map_err(|_| "clipboard_write_failed")?;
    if written.is_err() || !status.success() {
        return Err("clipboard_write_failed");
    }
    Ok(())
}
