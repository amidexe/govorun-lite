use super::Port;
use std::{
    io::Write,
    process::{Command, Stdio},
};

const UNAVAILABLE: &str = "media_output_unavailable";

fn pactl(args: &[&str]) -> Result<String, &'static str> {
    let result = Command::new("pactl")
        .args(args)
        .env("LC_ALL", "C")
        .stderr(Stdio::null())
        .output()
        .map_err(|_| UNAVAILABLE)?;
    if !result.status.success() {
        return Err(UNAVAILABLE);
    }
    String::from_utf8(result.stdout).map_err(|_| UNAVAILABLE)
}

pub struct Output;
impl Output {
    pub fn new() -> Result<Self, &'static str> {
        Ok(Self)
    }
}
impl Port for Output {
    type Device = String;
    fn device(&mut self) -> Result<Self::Device, &'static str> {
        let sink = pactl(&["get-default-sink"])?;
        let sink = sink.trim();
        if sink.is_empty() || sink.starts_with('@') || sink.starts_with('-') || sink.len() > 256 {
            return Err(UNAVAILABLE);
        }
        Ok(sink.into())
    }
    fn exists(&self, device: &Self::Device) -> bool {
        // If PulseAudio cannot be queried, let the mute owner retain its restore lease.
        pactl(&["list", "short", "sinks"]).map_or(true, |sinks| {
            sinks
                .lines()
                .any(|line| line.split_whitespace().nth(1) == Some(device))
        })
    }
    fn muted(&self, device: &Self::Device) -> Result<bool, &'static str> {
        match pactl(&["get-sink-mute", device])?.trim() {
            "Mute: yes" => Ok(true),
            "Mute: no" => Ok(false),
            _ => Err(UNAVAILABLE),
        }
    }
    fn set(&self, device: &Self::Device, muted: bool) -> Result<(), &'static str> {
        pactl(&["set-sink-mute", device, if muted { "1" } else { "0" }]).map(|_| ())
    }
}

pub struct Cue;
impl Cue {
    pub fn new() -> Self {
        Self
    }

    pub fn play(&mut self, starting: bool) -> Result<(), &'static str> {
        const ERROR: &str = "sound_cue_unavailable";
        let wave = if starting {
            super::START_WAVE
        } else {
            super::STOP_WAVE
        };
        let mut player = Command::new("paplay")
            .args(["--file-format=wav", "/dev/stdin"])
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|_| ERROR)?;
        let written = player.stdin.take().ok_or(ERROR)?.write_all(wave);
        let status = player.wait().map_err(|_| ERROR)?;
        if written.is_err() || !status.success() {
            return Err(ERROR);
        }
        Ok(())
    }
}
