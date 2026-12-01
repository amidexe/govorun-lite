use super::{cpu_graph, Device};
use crate::recognition::Failure;
use ort::{
    ep::{DirectML, ExecutionProvider},
    session::Session,
    value::{DynValue, TensorRef},
};
use std::{
    collections::HashSet,
    fs,
    io::{self, Write},
    path::{Path, PathBuf},
};
use windows::Wdk::Graphics::Direct3D::{
    D3DKMTCloseAdapter, D3DKMTOpenAdapterFromLuid, D3DKMTQueryAdapterInfo, D3DKMT_ADAPTERTYPE,
    D3DKMT_CLOSEADAPTER, D3DKMT_OPENADAPTERFROMLUID, D3DKMT_QUERYADAPTERINFO,
    KMTQAITYPE_ADAPTERTYPE,
};
use windows::Win32::Foundation::LUID;
use windows::Win32::Graphics::Dxgi::{
    CreateDXGIFactory1, IDXGIAdapter1, IDXGIFactory1, DXGI_ADAPTER_FLAG_SOFTWARE,
};
use windows::Win32::Graphics::{
    Direct3D::D3D_FEATURE_LEVEL_11_0,
    Direct3D12::{
        D3D12CreateDevice, ID3D12Device, D3D12_FEATURE_ARCHITECTURE,
        D3D12_FEATURE_DATA_ARCHITECTURE,
    },
};

fn asset_directory(runtime: &Path) -> Option<PathBuf> {
    let native = runtime.parent()?;
    let models = native.join("Models");
    (native.join("DirectML.dll").is_file()
        && ["frontend.onnx", "encoder-1200.onnx", "encoder-3001.onnx"]
            .iter()
            .all(|name| models.join(name).is_file()))
    .then_some(models)
}

// A small updater carries the graph, while the verified weights can live in
// the user's retained model directory. ORT resolves external_data beside its graph.
fn graph_for_model(model: &Path, source: &Path) -> io::Result<PathBuf> {
    let directory = model.parent().ok_or(io::ErrorKind::InvalidInput)?;
    if source.parent() == Some(directory) {
        return Ok(source.to_owned());
    }
    let target = directory.join(source.file_name().ok_or(io::ErrorKind::InvalidInput)?);
    let data = fs::read(source)?;
    if fs::read(&target).is_ok_and(|stored| stored == data) {
        return Ok(target);
    }
    let mut pending = tempfile::NamedTempFile::new_in(directory)?;
    pending.write_all(&data)?;
    pending.persist(&target)?;
    Ok(target)
}

// Indirect displays can advertise the physical GPU's name and pass D3D12CreateDevice.
fn supports_rendering(luid: LUID) -> Option<bool> {
    let mut open = D3DKMT_OPENADAPTERFROMLUID {
        AdapterLuid: luid,
        ..Default::default()
    };
    unsafe { D3DKMTOpenAdapterFromLuid(&mut open) }.ok().ok()?;
    let mut kind = D3DKMT_ADAPTERTYPE::default();
    let mut query = D3DKMT_QUERYADAPTERINFO {
        hAdapter: open.hAdapter,
        Type: KMTQAITYPE_ADAPTERTYPE,
        pPrivateDriverData: std::ptr::from_mut(&mut kind).cast(),
        PrivateDriverDataSize: std::mem::size_of_val(&kind) as u32,
    };
    let status = unsafe { D3DKMTQueryAdapterInfo(&mut query) };
    unsafe {
        D3DKMTCloseAdapter(&D3DKMT_CLOSEADAPTER {
            hAdapter: open.hAdapter,
        })
    }
    .ok()
    .ok()?;
    status.ok().ok()?;
    // RenderSupported is bit zero in the Windows SDK's D3DKMT_ADAPTERTYPE.
    Some(unsafe { kind.Anonymous.Value } & 1 != 0)
}

fn uses_shared_memory(adapter: &IDXGIAdapter1) -> Option<bool> {
    let mut gpu: Option<ID3D12Device> = None;
    unsafe { D3D12CreateDevice(adapter, D3D_FEATURE_LEVEL_11_0, &mut gpu) }.ok()?;
    let gpu = gpu?;
    let mut arch = D3D12_FEATURE_DATA_ARCHITECTURE::default();
    unsafe {
        gpu.CheckFeatureSupport(
            D3D12_FEATURE_ARCHITECTURE,
            std::ptr::from_mut(&mut arch).cast(),
            std::mem::size_of_val(&arch) as u32,
        )
        .ok()?;
    }
    Some(arch.UMA.as_bool())
}

fn discover(runtime: &Path, automatic: bool) -> Vec<Device> {
    if asset_directory(runtime).is_none() || !DirectML::default().is_available().unwrap_or(false) {
        return Vec::new();
    }
    let Ok(factory) = (unsafe { CreateDXGIFactory1::<IDXGIFactory1>() }) else {
        return Vec::new();
    };
    let mut devices = Vec::new();
    let mut integrated = Vec::new();
    let mut seen = HashSet::new();
    for index in 0.. {
        let Ok(adapter) = (unsafe { factory.EnumAdapters1(index) }) else {
            break;
        };
        let Ok(desc) = (unsafe { adapter.GetDesc1() }) else {
            continue;
        };
        if desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE.0 as u32 != 0
            || supports_rendering(desc.AdapterLuid) == Some(false)
        {
            continue;
        }
        let Some(shared) = uses_shared_memory(&adapter) else {
            continue;
        };
        if (automatic && shared)
            || !seen.insert((desc.AdapterLuid.HighPart, desc.AdapterLuid.LowPart))
        {
            continue;
        }
        let end = desc
            .Description
            .iter()
            .position(|v| *v == 0)
            .unwrap_or(desc.Description.len());
        let list = if shared {
            &mut integrated
        } else {
            &mut devices
        };
        list.push(Device {
            id: format!("gpu-{}", index + 1),
            name: String::from_utf16_lossy(&desc.Description[..end]),
            backend: "directml".into(),
            adapter: Some(index as i32),
            discrete: !shared,
        });
    }
    devices.extend(integrated);
    devices
}

pub(super) fn devices(runtime: &Path) -> Vec<Device> {
    discover(runtime, false)
}

pub(super) fn automatic_devices(runtime: &Path) -> Vec<Device> {
    discover(runtime, true)
}

fn open_graph(model: &Path, runtime: &Path, adapter: i32) -> Result<Session, &'static str> {
    // ORT loads DirectML lazily. Pin this load to the runtime directory even
    // when the application starts outside it or Windows also supplies DirectML.
    use libloading::os::windows::{
        Library, LOAD_LIBRARY_SEARCH_DEFAULT_DIRS, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR,
    };
    let library = runtime.with_file_name("DirectML.dll");
    let _directml = unsafe {
        Library::load_with_flags(
            library,
            LOAD_LIBRARY_SEARCH_DEFAULT_DIRS | LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR,
        )
    }
    .map_err(|_| "recognition_compute_backend_unavailable")?;
    Session::builder()
        .map_err(|_| "recognition_runtime_invalid")?
        .with_intra_threads(4)
        .map_err(|_| "recognition_runtime_invalid")?
        .with_config_entry("session.intra_op.allow_spinning", "0")
        .map_err(|_| "recognition_runtime_invalid")?
        .with_parallel_execution(false)
        .map_err(|_| "recognition_runtime_invalid")?
        .with_memory_pattern(false)
        .map_err(|_| "recognition_runtime_invalid")?
        .with_execution_providers([DirectML::default()
            .with_device_id(adapter)
            .build()
            .error_on_failure()])
        .map_err(|_| "recognition_compute_backend_unavailable")?
        .commit_from_file(model)
        .map_err(|_| "recognition_model_unavailable")
}

// DirectML compiles a graph for each input shape. Keep at most two in a
// dictation session. The explicit acoustic length masks the padding.
pub(super) struct Encoder {
    frontend: Session,
    graphs: [Option<Session>; 2],
    assets: PathBuf,
    weights: PathBuf,
    runtime: PathBuf,
    adapter: i32,
    discrete: bool,
    unused_short_graph: bool,
}

impl Encoder {
    pub(super) fn open(weights: &Path, runtime: &Path, adapter: i32) -> Result<Self, &'static str> {
        let assets = asset_directory(runtime).ok_or("recognition_model_unavailable")?;
        let device = devices(runtime)
            .into_iter()
            .find(|device| device.adapter == Some(adapter))
            .ok_or("recognition_devices_unavailable")?;
        Ok(Self {
            frontend: cpu_graph(&assets.join("frontend.onnx"))?,
            graphs: [None, None],
            assets,
            weights: weights.to_owned(),
            runtime: runtime.to_owned(),
            adapter,
            discrete: device.discrete,
            unused_short_graph: false,
        })
    }

    pub(super) fn needs_short_graph(&self) -> bool {
        self.discrete && self.graphs.iter().all(Option::is_none)
    }

    pub(super) fn prepare_short_graph(&mut self) {
        if self.needs_short_graph() {
            self.unused_short_graph = self.graph(0, 1200).is_ok();
        }
    }

    fn graph(&mut self, index: usize, width: usize) -> Result<&mut Session, Failure> {
        let slot = &mut self.graphs[index];
        if slot.is_none() {
            let path = graph_for_model(
                &self.weights,
                &self.assets.join(format!("encoder-{width}.onnx")),
            )
            .map_err(|_| Failure::Backend)?;
            *slot =
                Some(open_graph(&path, &self.runtime, self.adapter).map_err(|_| Failure::Backend)?);
        }
        slot.as_mut().ok_or(Failure::Backend)
    }

    pub(super) fn encode(&mut self, samples: &[f32]) -> Result<(DynValue, DynValue), Failure> {
        let wave = TensorRef::from_array_view(([1, 1, samples.len()], samples))
            .map_err(|_| Failure::Decode)?;
        let features = self
            .frontend
            .run(ort::inputs!["pcm" => wave])
            .map_err(|_| Failure::Backend)?;
        let (shape, mel) = features
            .get("audio_signal")
            .ok_or(Failure::Decode)?
            .try_extract_tensor::<f32>()
            .map_err(|_| Failure::Decode)?;
        if shape.len() != 3 || shape[0] != 1 || shape[1] != 64 || !(1..=3001).contains(&shape[2]) {
            return Err(Failure::Backend);
        }
        let frames = shape[2] as usize;
        let (index, width) = if frames <= 1200 { (0, 1200) } else { (1, 3001) };
        // Release the speculative short graph before allocating a long first fragment's graph.
        if self.unused_short_graph && index != 0 {
            self.graphs[0] = None;
        }
        self.unused_short_graph = false;
        let mut padded = vec![0f32; 64 * width];
        for (src, dst) in mel.chunks_exact(frames).zip(padded.chunks_exact_mut(width)) {
            dst[..frames].copy_from_slice(src);
        }
        drop(features);
        let signal = TensorRef::from_array_view(([1, 64, width], padded.as_slice()))
            .map_err(|_| Failure::Decode)?;
        let length = [frames as i64];
        let length =
            TensorRef::from_array_view(([1], length.as_slice())).map_err(|_| Failure::Decode)?;
        let mut output = self
            .graph(index, width)?
            .run(ort::inputs!["audio_signal" => signal, "length" => length])
            .map_err(|_| Failure::Backend)?;
        Ok((
            output.remove("head_outputs").ok_or(Failure::Decode)?,
            output.remove("encoded_len").ok_or(Failure::Decode)?,
        ))
    }
}
