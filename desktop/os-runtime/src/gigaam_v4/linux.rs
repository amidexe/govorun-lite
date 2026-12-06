use super::{cpu_graph, Device, Graph};
use crate::recognition::Failure;
use libloading::Library;
use ort::ep::{ExecutionProvider, ExecutionProviderDispatch, OpenVINO, CUDA};
use ort::value::{DynValue, TensorRef};
use serde_json::Value;
use std::{
    ffi::{c_char, c_int, c_uint, c_void, CStr},
    fs,
    path::{Path, PathBuf},
    ptr,
};

fn cuda_device() -> Option<Device> {
    // The CUDA driver resolves ordinal zero in the same visibility scope used
    // by the provider. PCI inventory alone cannot identify that device.
    unsafe {
        let driver = Library::new("libcuda.so.1").ok()?;
        let init = driver.get::<unsafe extern "C" fn(c_uint) -> c_int>(b"cuInit").ok()?;
        let get = driver.get::<unsafe extern "C" fn(*mut c_int, c_int) -> c_int>(b"cuDeviceGet").ok()?;
        let name = driver.get::<unsafe extern "C" fn(*mut c_char, c_int, c_int) -> c_int>(b"cuDeviceGetName").ok()?;
        let mut device = 0;
        let mut buffer = [0; 128];
        if init(0) != 0 || get(&mut device, 0) != 0
            || name(buffer.as_mut_ptr(), buffer.len() as c_int, device) != 0
        {
            return None;
        }
        buffer[127] = 0;
        Some(Device {
            id: "cuda".into(),
            name: device_name(CStr::from_ptr(buffer.as_ptr()))?,
            backend: "cuda".into(),
            linux_device: None,
        })
    }
}

#[repr(C)]
struct AvailableDevices {
    devices: *mut *mut c_char,
    size: usize,
}

fn intel_device(runtime: &Path) -> Option<Device> {
    unsafe {
        let library = Library::new(runtime.parent()?.join("libopenvino_c.so.2541")).ok()?;
        let create = library.get::<unsafe extern "C" fn(*mut *mut c_void) -> c_int>(b"ov_core_create").ok()?;
        let destroy = library.get::<unsafe extern "C" fn(*mut c_void)>(b"ov_core_free").ok()?;
        let free = library.get::<unsafe extern "C" fn(*const c_char)>(b"ov_free").ok()?;
        let list = library.get::<unsafe extern "C" fn(*const c_void, *mut AvailableDevices) -> c_int>(
            b"ov_core_get_available_devices",
        ).ok()?;
        let free_list = library.get::<unsafe extern "C" fn(*mut AvailableDevices)>(
            b"ov_available_devices_free",
        ).ok()?;
        let property = library.get::<unsafe extern "C" fn(
            *const c_void, *const c_char, *const c_char, *mut *mut c_char,
        ) -> c_int>(b"ov_core_get_property").ok()?;
        let mut core = ptr::null_mut();
        if create(&mut core) != 0 || core.is_null() {
            return None;
        }
        let mut available = AvailableDevices { devices: ptr::null_mut(), size: 0 };
        let status = list(core, &mut available);
        let mut result = None;
        if status == 0 && !available.devices.is_null() && available.size <= 64 {
            let devices = std::slice::from_raw_parts(available.devices, available.size);
            result = devices.iter().find_map(|&id| {
                if id.is_null() { return None; }
                let id = CStr::from_ptr(id);
                let label = id.to_str().ok()?;
                if label != "GPU" && !label.starts_with("GPU.") { return None; }
                let mut value = ptr::null_mut();
                let status = property(core, id.as_ptr(), c"FULL_DEVICE_NAME".as_ptr(), &mut value);
                if value.is_null() { return None; }
                let name = device_name(CStr::from_ptr(value));
                free(value);
                if status != 0 { return None; }
                let name = name.filter(|name| name.to_ascii_lowercase().contains("intel"))?;
                Some(Device {
                    id: "openvino-gpu".into(),
                    name,
                    backend: "openvino".into(),
                    linux_device: Some(label.into()),
                })
            });
        }
        if !available.devices.is_null() { free_list(&mut available); }
        destroy(core);
        result
    }
}

fn device_name(value: &CStr) -> Option<String> {
    let value = value.to_str().ok()?.trim();
    (!value.is_empty() && value.len() <= 150 && !value.chars().any(char::is_control))
        .then(|| value.to_owned())
}

pub(super) fn devices(runtime: &Path) -> Vec<Device> {
    let mut result = Vec::new();
    if CUDA::default().is_available().unwrap_or(false) {
        result.extend(cuda_device());
    }
    if OpenVINO::default().is_available().unwrap_or(false) {
        result.extend(intel_device(runtime));
    }
    result
}

pub(crate) fn installed_runtimes(cpu: &Path) -> Vec<(Device, PathBuf)> {
    let Some(directory) = cpu.parent() else { return Vec::new(); };
    let providers = directory.join("providers");
    let candidates: [(&str, &str, fn(&Path) -> Option<Device>); 2] = [
        ("cuda", "libonnxruntime.so.1.24.4", |_| cuda_device()),
        ("openvino", "libonnxruntime.so.1.24.1", intel_device),
    ];
    candidates.into_iter().filter_map(|(backend, library, device)| {
        let path = providers.join(backend).join(library);
        if !path.is_file() { return None; }
        Some((device(&path)?, path))
    }).collect()
}

pub(super) fn graph(
    model: &Path,
    device: &Device,
    profile: Option<&Path>,
) -> Result<Graph, &'static str> {
    let provider: ExecutionProviderDispatch = match device.backend.as_str() {
        "cuda" => CUDA::default().with_device_id(0).into(),
        "openvino" => OpenVINO::default()
            .with_device_type(device.linux_device.as_deref().ok_or("recognition_devices_unavailable")?)
            .into(),
        _ => return Err("recognition_compute_backend_unavailable"),
    };
    let mut builder = Graph::builder()
        .map_err(|_| "recognition_runtime_invalid")?
        .with_intra_threads(4)
        .map_err(|_| "recognition_runtime_invalid")?
        .with_execution_providers([provider.error_on_failure()])
        .map_err(|_| "recognition_compute_backend_unavailable")?;
    if let Some(profile) = profile {
        builder = builder
            .with_profiling(profile)
            .map_err(|_| "benchmark_profile_unavailable")?;
    }
    builder
        .commit_from_file(model)
        .map_err(|_| "recognition_model_unavailable")
}

pub(super) fn finish_profile(graph: &mut Graph, device: &Device) -> Result<usize, &'static str> {
    let profile = graph
        .end_profiling()
        .map_err(|_| "benchmark_profile_unavailable")?;
    verified_compute_nodes(Path::new(&profile), device)
}

fn verified_compute_nodes(path: &Path, device: &Device) -> Result<usize, &'static str> {
    let provider = match device.backend.as_str() {
        "cuda" => "CUDAExecutionProvider",
        "openvino" => "OpenVINOExecutionProvider",
        _ => return Err("recognition_compute_backend_unavailable"),
    };
    let file = fs::File::open(path).map_err(|_| "benchmark_profile_unavailable")?;
    let events: Vec<Value> =
        serde_json::from_reader(file).map_err(|_| "benchmark_profile_unavailable")?;
    let count = events
        .iter()
        .filter(|event| {
            let args = &event["args"];
            let operation = args["op_name"].as_str().unwrap_or_default();
            event["cat"] == "Node"
                && args["provider"] == provider
                && (operation.contains("Conv")
                    || operation.contains("MatMul")
                    || operation.contains("Gemm")
                    || operation.starts_with("OpenVINO"))
        })
        .count();
    if count == 0 {
        return Err("benchmark_gpu_compute_unconfirmed");
    }
    Ok(count)
}

// Keep the waveform frontend on CPU and use the same fixed-width acoustic
// encoder graphs as the DirectML package. This avoids dynamic STFT partitions.
pub(super) struct OpenVinoEncoder {
    frontend: Graph,
    graphs: [Option<Graph>; 2],
    model_dir: PathBuf,
    device: Device,
    profile: Option<PathBuf>,
}

impl OpenVinoEncoder {
    pub(super) fn open(
        model: &Path,
        device: &Device,
        profile: Option<PathBuf>,
    ) -> Result<Self, &'static str> {
        let model_dir = model.parent().ok_or("recognition_model_path_invalid")?;
        Ok(Self {
            frontend: cpu_graph(&model_dir.join("frontend.onnx"))?,
            graphs: [None, None],
            model_dir: model_dir.to_owned(),
            device: device.clone(),
            profile,
        })
    }

    pub(super) fn encode(&mut self, pcm: &[f32]) -> Result<(DynValue, DynValue), Failure> {
        let wave =
            TensorRef::from_array_view(([1, 1, pcm.len()], pcm)).map_err(|_| Failure::Decode)?;
        let result = self
            .frontend
            .run(ort::inputs!["pcm" => wave])
            .map_err(|_| Failure::Backend)?;
        let (shape, mel) = result
            .get("audio_signal")
            .ok_or(Failure::Decode)?
            .try_extract_tensor::<f32>()
            .map_err(|_| Failure::Decode)?;
        if shape.len() != 3 || shape[0] != 1 || shape[1] != 64 || !(1..=3001).contains(&shape[2]) {
            return Err(Failure::Decode);
        }
        let frames = shape[2] as usize;
        let (index, width) = if frames <= 1200 { (0, 1200) } else { (1, 3001) };
        let mut padded = vec![0f32; 64 * width];
        for (src, dst) in mel.chunks_exact(frames).zip(padded.chunks_exact_mut(width)) {
            dst[..frames].copy_from_slice(src);
        }
        let input = TensorRef::from_array_view(([1, 64, width], padded.as_slice()))
            .map_err(|_| Failure::Decode)?;
        let length = [frames as i64];
        let length =
            TensorRef::from_array_view(([1], length.as_slice())).map_err(|_| Failure::Decode)?;
        let slot = &mut self.graphs[index];
        if slot.is_none() {
            let encoder = self.model_dir.join(format!("encoder-{width}.onnx"));
            *slot = Some(
                graph(&encoder, &self.device, self.profile.as_deref())
                    .map_err(|_| Failure::Backend)?,
            );
        }
        let mut output = slot
            .as_mut()
            .ok_or(Failure::Backend)?
            .run(ort::inputs!["audio_signal" => input, "length" => length])
            .map_err(|_| Failure::Backend)?;
        Ok((
            output.remove("head_outputs").ok_or(Failure::Decode)?,
            output.remove("encoded_len").ok_or(Failure::Decode)?,
        ))
    }

    pub(super) fn finish_profile(&mut self) -> Result<usize, &'static str> {
        let session = self
            .graphs
            .iter_mut()
            .flatten()
            .next()
            .ok_or("benchmark_profile_unavailable")?;
        finish_profile(session, &self.device)
    }
}
