//! Each Linux benchmark device gets the matching ONNX Runtime in a fresh process.
use govorun_os_runtime::{
    benchmark::{self, Device, Timing},
    recognition::Cancellation,
};
use serde::{Deserialize, Serialize};
use std::{
    io::{BufRead, BufReader, Read},
    path::Path,
    process::{Command, Stdio},
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

pub const ARGUMENT: &str = "--desktop-linux-benchmark";

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
enum Event {
    Stage(String),
    Done { timing: Timing, accelerated_encoder_events: Option<usize> },
    Failed(String),
}

pub fn worker(arguments: &[String]) -> i32 {
    let report = || {
        let [library, model, fixtures, id] = arguments else {
            return Err("initialization_failed");
        };
        let (library, model, fixtures) = (Path::new(library), Path::new(model), Path::new(fixtures));
        let device = benchmark::discover_with_model(library, model)?
            .into_iter()
            .find(|device| &device.id == id)
            .ok_or("recognition_devices_unavailable")?;
        let timing = benchmark::run(
            model, library, fixtures, &device, &Cancellation::default(),
            |stage| emit(&Event::Stage(stage.into())),
        )?;
        let accelerated_encoder_events = if device.backend == "cpu" {
            None
        } else {
            let count = benchmark::verify_linux_gpu(model, library, fixtures, &device)
                .map_err(|_| "recognition_engine_backend_failed")?;
            Some(count)
        };
        Ok(Event::Done { timing, accelerated_encoder_events })
    };
    match report() {
        Ok(result) => {
            emit(&result);
            0
        }
        Err(code) => {
            emit(&Event::Failed(code.into()));
            1
        }
    }
}

fn emit(event: &Event) {
    println!("{}", serde_json::to_string(event).expect("serializable benchmark result"));
}

pub fn measure(
    library: &Path,
    model: &Path,
    fixtures: &Path,
    device: &Device,
    cancel: &Cancellation,
    progress: &mut dyn FnMut(&str),
) -> Result<Timing, &'static str> {
    if cancel.is_cancelled() { return Err("recording_cancelled"); }
    let executable = std::env::current_exe().map_err(|_| "initialization_failed")?;
    let mut child = Command::new(executable)
        .arg(ARGUMENT).arg(library).arg(model).arg(fixtures).arg(&device.id)
        .stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null())
        .spawn().map_err(|_| "initialization_failed")?;
    let result = (|| {
        let stdout = child.stdout.take().ok_or("initialization_failed")?;
        let (output, events) = mpsc::channel();
        thread::Builder::new().name("Govorun benchmark output".into()).spawn(move || {
            for line in BufReader::new(stdout.take(16 * 1024)).lines().map_while(Result::ok) {
                let Ok(event) = serde_json::from_str::<Event>(&line) else { continue; };
                if output.send(event).is_err() { break; }
            }
        }).map_err(|_| "initialization_failed")?;
        let deadline = Instant::now() + Duration::from_secs(120);
        let check = || {
            if cancel.is_cancelled() { return Err("recording_cancelled"); }
            if Instant::now() >= deadline { return Err("recognition_failed"); }
            Ok(())
        };
        let timing = loop {
            check()?;
            match events.recv_timeout(Duration::from_millis(100)) {
                Ok(Event::Stage(stage)) => progress(&stage),
                Ok(Event::Done { timing, accelerated_encoder_events }) => {
                    if timing.backend != device.backend || (device.backend != "cpu"
                        && accelerated_encoder_events.is_none_or(|count| count == 0))
                    {
                        return Err("recognition_device_fallback");
                    }
                    break timing;
                }
                Ok(Event::Failed(code)) => return Err(match code.as_str() {
                    "samples_unavailable" => "samples_unavailable",
                    "model_missing" => "model_missing",
                    "runtime_incompatible" => "runtime_incompatible",
                    "recognition_devices_unavailable" => "recognition_devices_unavailable",
                    "recognition_engine_backend_failed" => "recognition_engine_backend_failed",
                    _ => "recognition_failed",
                }),
                Err(mpsc::RecvTimeoutError::Timeout) => continue,
                Err(mpsc::RecvTimeoutError::Disconnected) => return Err("recognition_failed"),
            }
        };
        loop {
            check()?;
            if let Some(status) = child.try_wait().map_err(|_| "recognition_failed")? {
                return if status.success() { Ok(timing) } else { Err("recognition_failed") };
            }
            thread::sleep(Duration::from_millis(10));
        }
    })();
    if result.is_err() {
        let _ = child.kill();
        let _ = child.wait();
    }
    result
}
