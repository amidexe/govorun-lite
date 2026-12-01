use super::{cpu_graph, Device};
use crate::recognition::Failure;
use ort::{
    session::Session as Graph,
    value::{DynValue, Tensor, TensorRef},
};
use sha2::{Digest, Sha256};
use std::{
    ffi::{c_char, c_void, CStr, CString},
    fs::{self, File},
    io,
    os::unix::ffi::OsStrExt,
    path::{Path, PathBuf},
    ptr::NonNull,
    sync::OnceLock,
};

extern "C" {
    fn govorun_coreml_device(name: *mut c_char, capacity: usize) -> bool;
    fn govorun_coreml_open(path: *const c_char) -> *mut c_void;
    fn govorun_coreml_close(handle: *mut c_void);
    fn govorun_coreml_encode(
        handle: *mut c_void,
        mel: *const f32,
        frames: i32,
        output: *mut f32,
        output_frames: i32,
    ) -> bool;
}

fn verified_retained(folder: &Path) -> Option<()> {
    static VERIFIED: OnceLock<PathBuf> = OnceLock::new();
    if VERIFIED.get().is_some_and(|known| known == folder) {
        return Some(());
    }
    let manifest: Vec<serde_json::Value> = serde_json::from_str(
        include_str!("../../../resources/gigaam-v4/coreml-manifest.json"),
    ).ok()?;
    for item in manifest {
        let file = folder.join(item["name"].as_str()?);
        for part in file.ancestors().take_while(|part| part.starts_with(folder)) {
            if fs::symlink_metadata(part).ok()?.is_symlink() { return None; }
        }
        let mut stream = File::open(file).ok()?;
        if stream.metadata().ok()?.len() != item["bytes"].as_u64()? { return None; }
        let mut digest = Sha256::new();
        io::copy(&mut stream, &mut digest).ok()?;
        if format!("{:x}", digest.finalize()) != item["sha256"].as_str()? { return None; }
    }
    let _ = VERIFIED.set(folder.to_owned());
    Some(())
}

fn assets(runtime: &Path, model: Option<&Path>) -> Option<PathBuf> {
    let bundled = runtime.parent()?.parent()?.join("Resources/GigaAM-GPU");
    if bundled.join("Encoder.mlmodelc/coremldata.bin").is_file()
        && bundled.join("frontend.onnx").is_file()
    {
        return Some(bundled);
    }
    let retained = model?.parent()?.join("GigaAM-GPU");
    verified_retained(&retained).map(|()| retained)
}

pub(super) fn device(runtime: &Path, model: Option<&Path>) -> Option<Device> {
    assets(runtime, model)?;
    let mut name = [0; 256];
    if !unsafe { govorun_coreml_device(name.as_mut_ptr(), name.len()) } {
        return None;
    }
    Some(Device {
        id: "gpu-1".into(),
        name: unsafe { CStr::from_ptr(name.as_ptr()) }
            .to_string_lossy()
            .into_owned(),
        backend: "coreml".into(),
    })
}

pub(super) struct Encoder {
    model: NonNull<c_void>,
    frontend: Graph,
}

// The retained MLModel and the frontend are used under the recognizer mutex.
// Core ML prediction and release do not have main-thread affinity.
unsafe impl Send for Encoder {}

impl Encoder {
    pub(super) fn open(runtime: &Path, model: &Path) -> Result<Self, &'static str> {
        let folder = assets(runtime, Some(model)).ok_or("recognition_devices_unavailable")?;
        let frontend = cpu_graph(&folder.join("frontend.onnx"))?;
        let path = CString::new(folder.join("Encoder.mlmodelc").as_os_str().as_bytes())
            .map_err(|_| "recognition_model_path_invalid")?;
        let model = NonNull::new(unsafe { govorun_coreml_open(path.as_ptr()) })
            .ok_or("recognition_engine_backend_failed")?;
        Ok(Self { model, frontend })
    }

    pub(super) fn encode(&mut self, samples: &[f32]) -> Result<(DynValue, DynValue), Failure> {
        let waveform = TensorRef::from_array_view(([1, 1, samples.len()], samples))
            .map_err(|_| Failure::Decode)?;
        let front = self
            .frontend
            .run(ort::inputs!["pcm" => waveform])
            .map_err(|_| Failure::Decode)?;
        let (shape, mel) = front["audio_signal"]
            .try_extract_tensor::<f32>()
            .map_err(|_| Failure::Decode)?;
        if shape.len() != 3 || shape[0] != 1 || shape[1] != 64 || !(1..=3000).contains(&shape[2]) {
            return Err(Failure::Decode);
        }
        let frames = shape[2] as i32;
        let output_frames = (frames + 3) / 4;
        let mut head = vec![0f32; output_frames as usize * 320];
        if !unsafe {
            govorun_coreml_encode(
                self.model.as_ptr(),
                mel.as_ptr(),
                frames,
                head.as_mut_ptr(),
                output_frames,
            )
        } {
            return Err(Failure::Backend);
        }
        let projected = Tensor::from_array(([1, 1, output_frames as usize, 320], head))
            .map_err(|_| Failure::Decode)?;
        let length = Tensor::from_array(([1], vec![i64::from(output_frames)]))
            .map_err(|_| Failure::Decode)?;
        Ok((projected.into_dyn(), length.into_dyn()))
    }
}

impl Drop for Encoder {
    fn drop(&mut self) {
        unsafe { govorun_coreml_close(self.model.as_ptr()) }
    }
}
