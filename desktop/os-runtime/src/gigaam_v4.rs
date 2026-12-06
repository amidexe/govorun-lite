//! GigaAM v4 RNN-T. Only the acoustic encoder changes with the compute device.
use crate::recognition::{Cancellation, Failure};
use ort::{
    session::Session as Graph,
    value::{DynValue, TensorRef},
};
use std::path::{Path, PathBuf};
use crate::model_cache::Compute;

#[cfg(target_os = "linux")]
#[path = "gigaam_v4/linux.rs"]
mod linux;
#[cfg(target_os = "linux")]
pub(crate) use linux::installed_runtimes;
#[cfg(target_os = "macos")]
#[path = "gigaam_v4/macos.rs"]
mod macos;
#[cfg(target_os = "windows")]
#[path = "gigaam_v4/windows.rs"]
mod windows;

pub(super) struct Session {
    encoder: Option<Encoder>,
    decoder: Graph,
    pieces: Vec<String>,
    pub backend: String,
    cpu_model: PathBuf,
    allow_fallback: bool,
}

#[derive(Clone, Debug)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub backend: String,
    #[cfg(target_os = "linux")]
    linux_device: Option<String>,
    #[cfg(target_os = "windows")]
    adapter: Option<i32>,
    #[cfg(target_os = "windows")]
    discrete: bool,
}

enum Encoder {
    Onnx(Graph),
    #[cfg(target_os = "linux")]
    OpenVino(linux::OpenVinoEncoder),
    #[cfg(target_os = "windows")]
    DirectMl(windows::Encoder),
    #[cfg(target_os = "macos")]
    CoreMl(macos::Encoder),
}

fn cpu_graph(path: &Path) -> Result<Graph, &'static str> {
    Graph::builder()
        .map_err(|_| "recognition_runtime_invalid")?
        .with_intra_threads(4)
        .map_err(|_| "recognition_runtime_invalid")?
        .with_config_entry("session.intra_op.allow_spinning", "0")
        .map_err(|_| "recognition_runtime_invalid")?
        .commit_from_file(path)
        .map_err(|_| "recognition_model_unavailable")
}

impl Encoder {
    fn open(model: &Path, _runtime: &Path, device: &Device) -> Result<Self, &'static str> {
        match device.backend.as_str() {
            "cpu" => cpu_graph(model).map(Self::Onnx),
            #[cfg(target_os = "linux")]
            "cuda" => linux::graph(model, device, None).map(Self::Onnx),
            #[cfg(target_os = "linux")]
            "openvino" => linux::OpenVinoEncoder::open(model, device, None).map(Self::OpenVino),
            #[cfg(target_os = "macos")]
            "coreml" => macos::Encoder::open(_runtime, model).map(Self::CoreMl),
            #[cfg(target_os = "windows")]
            "directml" => windows::Encoder::open(
                model,
                _runtime,
                device.adapter.ok_or("recognition_devices_unavailable")?,
            )
            .map(Self::DirectMl),
            _ => Err("recognition_compute_backend_unavailable"),
        }
    }

    fn encode(&mut self, samples: &[f32]) -> Result<(DynValue, DynValue), Failure> {
        let graph = match self {
            Self::Onnx(graph) => graph,
            #[cfg(target_os = "linux")]
            Self::OpenVino(encoder) => return encoder.encode(samples),
            #[cfg(target_os = "windows")]
            Self::DirectMl(encoder) => return encoder.encode(samples),
            #[cfg(target_os = "macos")]
            Self::CoreMl(encoder) => return encoder.encode(samples),
        };
        let waveform = TensorRef::from_array_view(([1, 1, samples.len()], samples))
            .map_err(|_| Failure::Decode)?;
        let mut result = graph
            .run(ort::inputs!["pcm" => waveform])
            .map_err(|_| Failure::Backend)?;
        let head = result.remove("head_outputs").ok_or(Failure::Decode)?;
        let length = result.remove("encoded_len").ok_or(Failure::Decode)?;
        Ok((head, length))
    }
}

impl Session {
    #[cfg(target_os = "windows")]
    pub(super) fn needs_short_graph(&self) -> bool {
        matches!(&self.encoder, Some(Encoder::DirectMl(encoder)) if encoder.needs_short_graph())
    }

    #[cfg(target_os = "windows")]
    pub(super) fn prepare_short_graph(&mut self) {
        if let Some(Encoder::DirectMl(encoder)) = &mut self.encoder {
            encoder.prepare_short_graph();
        }
    }

    fn initialize_onnx_runtime(runtime: &Path) -> Result<(), &'static str> {
        let runtime = runtime
            .canonicalize()
            .map_err(|_| "recognition_runtime_unavailable")?;
        ort::init_from(runtime)
            .map_err(|_| "recognition_runtime_invalid")?
            .commit();
        Ok(())
    }

    pub fn load(model: &Path, runtime: &Path, compute: Compute) -> Result<Self, &'static str> {
        #[cfg(target_os = "linux")]
        let selected = Self::linux_dictation_runtime(runtime)?;
        #[cfg(target_os = "linux")]
        let runtime = selected.as_path();
        #[cfg(not(target_os = "linux"))]
        Self::initialize_onnx_runtime(runtime)?;
        if compute != Compute::Cpu {
            #[cfg(target_os = "windows")]
            let devices = if compute == Compute::Automatic {
                windows::automatic_devices(runtime)
            } else {
                Self::accelerators(runtime, Some(model))
            };
            #[cfg(not(target_os = "windows"))]
            let devices = Self::accelerators(runtime, Some(model));
            for device in devices {
                if let Ok(encoder) = Encoder::open(model, runtime, &device) {
                    return Self::from_encoder(model, encoder, device.backend, true);
                }
            }
        }
        Self::from_encoder(model, Encoder::Onnx(cpu_graph(model)?), "cpu".into(), false)
    }

    #[cfg(target_os = "linux")]
    fn linux_dictation_runtime(cpu: &Path) -> Result<PathBuf, &'static str> {
        // ORT owns one API per process. Keep a compatible library for both
        // CPU and GPU settings and retry on the next admission after a failure.
        static RUNTIME: std::sync::Mutex<Option<PathBuf>> = std::sync::Mutex::new(None);
        let mut selected = RUNTIME.lock().map_err(|_| "recognition_runtime_invalid")?;
        if let Some(path) = selected.as_ref() {
            return Ok(path.clone());
        }
        let candidates = linux::installed_runtimes(cpu).into_iter().map(|(_, path)| path);
        for path in candidates.chain(std::iter::once(cpu.to_owned())) {
            if Self::initialize_onnx_runtime(&path).is_ok() {
                *selected = Some(path.clone());
                return Ok(path);
            }
        }
        Err("recognition_runtime_unavailable")
    }

    fn from_encoder(
        model: &Path,
        encoder: Encoder,
        backend: String,
        allow_fallback: bool,
    ) -> Result<Self, &'static str> {
        let folder = model.parent().ok_or("recognition_model_path_invalid")?;
        let pieces = std::fs::read_to_string(folder.join("tokens.txt"))
            .map_err(|_| "recognition_model_unavailable")?
            .lines()
            .map(str::to_owned)
            .collect();
        Ok(Self {
            encoder: Some(encoder),
            decoder: cpu_graph(&folder.join("decoder.onnx"))?,
            pieces,
            backend,
            cpu_model: model.into(),
            allow_fallback,
        })
    }

    fn active_encoder(&mut self) -> Result<&mut Encoder, Failure> {
        // A failed accelerator is dropped before allocating the CPU session.
        // If loading that session fails, a later fragment may try again.
        if self.encoder.is_none() {
            let graph = cpu_graph(&self.cpu_model).map_err(|_| Failure::Backend)?;
            self.encoder = Some(Encoder::Onnx(graph));
            self.backend = "cpu".into();
        }
        self.encoder.as_mut().ok_or(Failure::Backend)
    }

    fn fragment(&mut self, samples: &[f32], cancel: &Cancellation) -> Result<String, Failure> {
        if samples.len() < 320 || !samples.iter().any(|s| s.abs() >= 16.0 / 32768.0) {
            return Ok(String::new());
        }
        let (head, length) = match self.active_encoder()?.encode(samples) {
            Err(Failure::Backend) if self.allow_fallback && !cancel.is_cancelled() => {
                self.encoder = None;
                self.backend = "unavailable".into();
                self.allow_fallback = false;
                let cpu = self.active_encoder()?;
                if cancel.is_cancelled() {
                    return Err(Failure::Cancelled);
                }
                cpu.encode(samples)?
            }
            result => result?,
        };
        if cancel.is_cancelled() {
            return Err(Failure::Cancelled);
        }
        let result = self
            .decoder
            .run(ort::inputs!["projected" => head, "lengths" => length])
            .map_err(|_| Failure::Decode)?;
        let (_, ids) = result
            .get("tokens")
            .ok_or(Failure::Decode)?
            .try_extract_tensor::<i64>()
            .map_err(|_| Failure::Decode)?;
        let mut text = String::new();
        for &id in ids {
            text.push_str(self.pieces.get(id as usize).ok_or(Failure::Decode)?);
        }
        Ok(text.replace('▁', " ").trim().to_owned())
    }

    pub fn decode(
        &mut self,
        mut samples: &[f32],
        cancel: &Cancellation,
    ) -> Result<String, Failure> {
        const MAX: usize = 30 * 16_000;
        const WINDOW: usize = 320;
        let mut pieces = Vec::new();
        while !samples.is_empty() {
            if cancel.is_cancelled() {
                return Err(Failure::Cancelled);
            }
            let end = if samples.len() <= MAX {
                samples.len()
            } else {
                let from = MAX - 5 * 16_000;
                let best = samples[from..MAX]
                    .chunks_exact(WINDOW)
                    .enumerate()
                    .map(|(i, s)| (i, s.iter().map(|x| x.abs()).sum::<f32>()))
                    .min_by(|a, b| a.1.total_cmp(&b.1))
                    .ok_or(Failure::Decode)?
                    .0;
                from + best * WINDOW + WINDOW / 2
            };
            let text = self.fragment(&samples[..end], cancel)?;
            if !text.is_empty() {
                pieces.push(text);
            }
            samples = &samples[end..];
        }
        if cancel.is_cancelled() {
            return Err(Failure::Cancelled);
        }
        Ok(pieces.join(" "))
    }

    fn accelerators(_runtime: &Path, _model: Option<&Path>) -> Vec<Device> {
        #[cfg(target_os = "macos")]
        {
            macos::device(_runtime, _model).into_iter().collect()
        }
        #[cfg(target_os = "windows")]
        {
            windows::devices(_runtime)
        }
        #[cfg(target_os = "linux")]
        {
            linux::devices(_runtime)
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows", target_os = "linux")))]
        {
            Vec::new()
        }
    }

    pub fn devices(runtime: &Path) -> Result<Vec<Device>, &'static str> {
        Self::devices_with_model(runtime, None)
    }

    pub fn devices_with_model(runtime: &Path, model: Option<&Path>) -> Result<Vec<Device>, &'static str> {
        Self::initialize_onnx_runtime(runtime)?;
        let mut devices = vec![Self::cpu_device()];
        devices.extend(Self::accelerators(runtime, model));
        Ok(devices)
    }

    pub(crate) fn cpu_device() -> Device {
        Device {
            id: "cpu".into(),
            name: "CPU".into(),
            backend: "cpu".into(),
            #[cfg(target_os = "linux")]
            linux_device: None,
            #[cfg(target_os = "windows")]
            adapter: None,
            #[cfg(target_os = "windows")]
            discrete: false,
        }
    }

    pub fn load_selected(
        model: &Path,
        runtime: &Path,
        device: &Device,
    ) -> Result<Self, &'static str> {
        Self::initialize_onnx_runtime(runtime)?;
        Self::from_encoder(
            model,
            Encoder::open(model, runtime, device)?,
            device.backend.clone(),
            false,
        )
    }

    #[cfg(target_os = "linux")]
    pub(crate) fn verify_linux_gpu(
        model: &Path,
        runtime: &Path,
        samples: &[f32],
        device: &Device,
    ) -> Result<usize, &'static str> {
        Self::initialize_onnx_runtime(runtime)?;
        let folder = tempfile::tempdir().map_err(|_| "benchmark_profile_unavailable")?;
        let prefix = folder.path().join("encoder");
        let mut encoder = match device.backend.as_str() {
            "cuda" => Encoder::Onnx(linux::graph(model, device, Some(&prefix))?),
            "openvino" => Encoder::OpenVino(linux::OpenVinoEncoder::open(model, device, Some(prefix))?),
            _ => return Err("recognition_compute_backend_unavailable"),
        };
        encoder.encode(samples).map_err(|_| "recognition_failed")?;
        match &mut encoder {
            Encoder::Onnx(graph) => linux::finish_profile(graph, device),
            Encoder::OpenVino(encoder) => encoder.finish_profile(),
        }
    }

    pub fn decode_selected(
        &mut self,
        samples: &[f32],
        cancel: &Cancellation,
    ) -> Result<String, Failure> {
        self.decode(samples, cancel)
    }
}
