//! Recorded, hash-pinned benchmark measurements. No microphone, product
//! workflow, journal, UI projection or private text is owned by this adapter.
pub use crate::pinned_asr::Device;
use crate::{
    pinned_asr::Session,
    recognition::{Cancellation, Failure},
};
use govorun_core::benchmark_protocol::{median_ms, LONG, PASSES, SHORT};
use sha2::{Digest, Sha256};
use std::{path::Path, time::Instant};
#[cfg(all(target_os = "linux", feature = "gigaam-v4"))]
pub fn linux_runtimes(cpu: &Path) -> Vec<(Device, std::path::PathBuf)> {
    std::iter::once((Session::cpu_device(), cpu.to_owned()))
        .chain(crate::pinned_asr::installed_runtimes(cpu))
        .collect()
}
pub const SHORT_SHA: &str = SHORT.sha256;
pub const LONG_SHA: &str = LONG.sha256;
#[derive(serde::Serialize, serde::Deserialize)]
pub struct Timing {
    pub load_ms: f64,
    pub cold_ms: f64,
    pub warm_ms: f64,
    pub long_ms: f64,
    pub short_audio_ms: f64,
    pub long_audio_ms: f64,
    pub backend: String,
}
pub fn discover(runtime: &Path) -> Result<Vec<Device>, &'static str> {
    Session::devices(runtime).map_err(classify_runtime)
}
pub fn discover_with_model(runtime: &Path, _model: &Path) -> Result<Vec<Device>, &'static str> {
    #[cfg(feature = "gigaam-v4")]
    { Session::devices_with_model(runtime, Some(_model)).map_err(classify_runtime) }
    #[cfg(not(feature = "gigaam-v4"))]
    { discover(runtime) }
}
fn classify_runtime(code: &'static str) -> &'static str {
    if matches!(
        code,
        "recognition_runtime_unavailable"
            | "recognition_runtime_invalid"
            | "recognition_runtime_version_mismatch"
            | "recognition_runtime_abi_mismatch"
    ) {
        "runtime_incompatible"
    } else {
        // The core keeps closed engine reasons and classifies the rest by stage.
        code
    }
}
pub fn fixture(bytes: &[u8], expected: &str) -> Result<Vec<f32>, &'static str> {
    if bytes.len() <= 44
        || bytes.len() > 8 * 1024 * 1024
        || bytes.len() % 2 != 0
        || format!("{:x}", Sha256::digest(bytes)) != expected
    {
        return Err("samples_unavailable");
    }
    // The packaged Android fixtures have the same fixed PCM16 mono/16kHz header.
    if &bytes[0..4] != b"RIFF"
        || &bytes[8..16] != b"WAVEfmt "
        || bytes[20..24] != [1, 0, 1, 0]
        || bytes[24..28] != 16000u32.to_le_bytes()
        || bytes[34..36] != [16, 0]
        || &bytes[36..40] != b"data"
    {
        return Err("samples_unavailable");
    }
    Ok(bytes[44..]
        .chunks_exact(2)
        .map(|b| i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.0)
        .collect())
}
pub fn run(
    model: &Path,
    runtime: &Path,
    fixtures: &Path,
    device: &Device,
    cancel: &Cancellation,
    mut progress: impl FnMut(&'static str),
) -> Result<Timing, &'static str> {
    let check = || {
        if cancel.is_cancelled() {
            Err("recording_cancelled")
        } else {
            Ok(())
        }
    };
    check()?;
    progress("fixtures");
    let read = |name: &str, hash: &str| {
        let bytes = std::fs::read(fixtures.join(name)).map_err(|_| "samples_unavailable")?;
        fixture(&bytes, hash)
    };
    let short = read(SHORT.name, SHORT_SHA)?;
    let long = read(LONG.name, LONG_SHA)?;
    let short = SHORT.split(&short).ok_or("samples_unavailable")?;
    let long = LONG.split(&long).ok_or("samples_unavailable")?;
    check()?;
    if !model.is_file() {
        return Err("model_missing");
    }
    progress("model");
    let start = Instant::now();
    let mut session = Session::load_selected(model, runtime, device).map_err(classify_runtime)?;
    let load_ms = start.elapsed().as_secs_f64() * 1000.0;
    check()?;
    let measure = |session: &mut Session, parts: &[&[f32]]| {
        let start = Instant::now();
        let mut recognized_speech = false;
        for pcm in parts {
            check()?;
            let text = session.decode_selected(pcm, cancel).map_err(|failure| {
                if failure == Failure::Cancelled {
                    "recording_cancelled"
                } else {
                    "recognition_failed"
                }
            })?;
            recognized_speech |= !text.trim().is_empty();
        }
        check()?;
        if !recognized_speech {
            return Err("recognition_failed");
        }
        Ok(start.elapsed().as_secs_f64() * 1000.0)
    };
    let repeat = |session: &mut Session, parts: &[&[f32]]| {
        let mut runs = [0.0; PASSES];
        for elapsed in &mut runs {
            *elapsed = measure(session, parts)?;
        }
        median_ms(runs).ok_or("recognition_failed")
    };
    progress("cold");
    let cold_ms = load_ms + measure(&mut session, &short)?;
    progress("warm");
    measure(&mut session, &long)?;
    let warm_ms = repeat(&mut session, &short)?;
    progress("long");
    let long_ms = repeat(&mut session, &long)?;
    check()?;
    if session.backend.to_ascii_lowercase() != device.backend {
        return Err("recognition_failed");
    }
    Ok(Timing {
        load_ms,
        cold_ms,
        warm_ms,
        long_ms,
        short_audio_ms: SHORT.audio_ms(),
        long_audio_ms: LONG.audio_ms(),
        backend: device.backend.clone(),
    })
}

#[cfg(all(target_os = "linux", feature = "gigaam-v4"))]
pub fn verify_linux_gpu(
    model: &Path,
    runtime: &Path,
    fixtures: &Path,
    device: &Device,
) -> Result<usize, &'static str> {
    let bytes = std::fs::read(fixtures.join(SHORT.name)).map_err(|_| "samples_unavailable")?;
    let samples = fixture(&bytes, SHORT_SHA)?;
    Session::verify_linux_gpu(model, runtime, &samples, device)
}
