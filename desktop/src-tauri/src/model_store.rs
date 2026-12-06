use sha2::{Digest, Sha256};
use std::{fs::{self, File, OpenOptions}, io::{Read, Write}, path::{Component, Path, PathBuf},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH}};

#[derive(Clone, Copy, serde::Deserialize, serde::Serialize)]
pub struct ModelFile { pub name: &'static str, pub bytes: u64, pub sha256: &'static str }
pub struct Specification { pub revision: &'static str, pub files: &'static [ModelFile] }

// Model identity is independent of the application version. Updating the UI does
// not invalidate these files. Each revision is verified before it can be used.
const GIGAAM_V3: Specification = Specification {
    revision: "gigaam-v3-q8-78d63b47-silero4-9e2449e1",
    files: &[
        ModelFile { name: "gigaam-v3-e2e-rnnt-Q8_0.gguf", bytes: 273_724_832,
            sha256: "78d63b47723b7f8d78c6113a6ef983b5a86e2a86f6c273e1f5cb6967b1c4467a" },
        ModelFile { name: "silero_vad.onnx", bytes: 643_854,
            sha256: "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6" },
    ],
};

#[cfg(not(feature = "gigaam-v4"))]
pub const PRODUCTION: Specification = GIGAAM_V3;

#[cfg(feature = "gigaam-v4")]
pub const PRODUCTION: Specification = Specification {
    revision: "gigaam-v4-rnnt-int8-1af20471-blank-tail-e92cd311-silero63-59892301",
    files: &[
        ModelFile { name: "encoder.int8.onnx", bytes: 242_986_632,
            sha256: "1af20471da2556a18af2438b0729c62a020475f72b2f4fce5e01b6fc8f4357c3" },
        ModelFile { name: "decoder.onnx", bytes: 6_423_427,
            sha256: "e92cd311b5a941d2f2e7cc1864548faa8318dc4d87613c262cedb5094afaad4b" },
        ModelFile { name: "tokens.txt", bytes: 5_961,
            sha256: "612c6364586d5f263bff74576767e4282729f1bc7ff89d112ac2300cead6f0d9" },
        ModelFile { name: "silero_vad.onnx", bytes: 1_250_932,
            sha256: "59892301a48e373121ff29ef512598b4e5ff7ebba1a461e05d490fb3c21b354b" },
    ],
};

#[cfg(all(target_os = "macos", feature = "gigaam-v4"))]
fn coreml() -> Specification {
    static FILES: std::sync::OnceLock<Vec<ModelFile>> = std::sync::OnceLock::new();
    let files = FILES.get_or_init(|| {
        serde_json::from_str(include_str!("../../resources/gigaam-v4/coreml-manifest.json"))
            .expect("reviewed Core ML resources")
    });
    Specification { revision: "GigaAM-GPU", files }
}

#[cfg(all(target_os = "macos", feature = "gigaam-v4"))]
pub fn compact_mac_revision(base: &str) -> String {
    format!("{:x}", Sha256::digest(format!("{base}:{}", coreml().identity())))
}

#[cfg(all(target_os = "macos", feature = "gigaam-v4"))]
pub fn retain_coreml(resources: &Path, models: &Path) -> Result<(), &'static str> {
    coreml().retain(&resources.join("GigaAM-GPU"), models).map(|_| ())
}

pub fn recognizer_model(directory: &Path) -> PathBuf {
    directory.join(PRODUCTION.files[0].name)
}

pub fn recognizer_runtime(directory: &Path) -> PathBuf {
    #[cfg(all(target_os = "macos", not(feature = "gigaam-v4")))]
    let name = "CTranscribe.framework/CTranscribe";
    #[cfg(all(target_os = "macos", feature = "gigaam-v4"))]
    let name = "libonnxruntime.1.24.4.dylib";
    #[cfg(all(target_os = "windows", not(feature = "gigaam-v4")))]
    let name = "transcribe.dll";
    #[cfg(all(target_os = "windows", feature = "gigaam-v4"))]
    let name = if directory.join("runtimes/win-x64/native/onnxruntime.dll").is_file() {
        "runtimes/win-x64/native/onnxruntime.dll"
    } else { "onnxruntime.dll" };
    #[cfg(target_os = "linux")]
    let name = "libonnxruntime.so.1.24.4";
    directory.join(name)
}

// Never follow directory links into another profile during migration/cleanup.
pub fn plain_path(path: &Path) -> Result<(), &'static str> {
    if !path.is_absolute() { return Err("model_invalid_path"); }
    let mut current = PathBuf::new();
    for part in path.components() {
        if matches!(part, Component::ParentDir | Component::CurDir) { return Err("model_invalid_path"); }
        current.push(part);
        // A Windows volume prefix such as \\?\C: is not itself a filesystem
        // entry. Inspect it only once its root separator has been appended.
        if matches!(part, Component::Prefix(_)) { continue; }
        match fs::symlink_metadata(&current) {
            Ok(info) => {
                #[cfg(windows)]
                { use std::os::windows::fs::MetadataExt;
                  if info.file_attributes() & 0x400 != 0 { return Err("model_linked_path"); } }
                if info.file_type().is_symlink() { return Err("model_linked_path"); }
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(_) => return Err("model_storage_unavailable"),
        }
    }
    Ok(())
}

impl ModelFile {
    fn matches(&self, directory: &Path) -> bool {
        let path = directory.join(self.name);
        if self.name.contains('/') && plain_path(&path).is_err() { return false; }
        let Ok(info) = fs::symlink_metadata(&path) else { return false; };
        if !info.is_file() || info.len() != self.bytes { return false; }
        #[cfg(windows)]
        { use std::os::windows::fs::MetadataExt;
          if info.file_attributes() & 0x400 != 0 { return false; } }
        let Ok(mut file) = File::open(&path) else { return false; };
        let mut hash = Sha256::new();
        let mut buffer = [0u8; 65_536];
        loop {
            match file.read(&mut buffer) {
                Ok(0) => break,
                Ok(count) => hash.update(&buffer[..count]),
                Err(_) => return false,
            }
        }
        format!("{:x}", hash.finalize()) == self.sha256
    }
}

impl Specification {
    pub fn bytes(&self) -> u64 { self.files.iter().map(|file| file.bytes).sum() }

    pub fn identity(&self) -> String {
        let mut files: Vec<_> = self.files.iter().collect();
        files.sort_by_key(|file| file.name);
        let bytes = serde_json::to_vec(&files).expect("static model metadata");
        format!("{:x}", Sha256::digest(bytes))
    }

    pub fn verified(&self, directory: &Path) -> bool {
        if plain_path(directory).is_err() { return false; }
        self.files.iter().all(|file| file.matches(directory))
    }

    /// Retain the reviewed model outside the app before updating or removing it.
    /// No existing file is changed until both incoming files have been verified.
    pub fn retain(&self, bundled: &Path, root: &Path) -> Result<PathBuf, &'static str> {
        plain_path(root)?;
        let destination = root.join(self.revision);
        plain_path(&destination)?;
        if self.verified(&destination) { return Ok(destination); }
        plain_path(bundled)?;
        if !self.verified(bundled) { return Err("model_files_missing_or_damaged"); }
        fs::create_dir_all(root).map_err(|_| "model_storage_unavailable")?;
        let lock_path = root.join(".migration.lock");
        plain_path(&lock_path)?;
        let lock = OpenOptions::new().read(true).write(true).create(true).truncate(false)
            .open(lock_path).map_err(|_| "model_storage_unavailable")?;
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            if lock.try_lock().is_ok() { break; }
            if Instant::now() >= deadline { return Err("model_storage_busy"); }
            std::thread::sleep(Duration::from_millis(10));
        }
        // The OS releases this lock even after a crash. A waiting migration must
        // recheck the completed pair before touching the destination directory.
        if self.verified(&destination) { return Ok(destination); }
        let nonce = SystemTime::now().duration_since(UNIX_EPOCH).map_err(|_| "model_storage_unavailable")?.as_nanos();
        let incoming = root.join(format!(".incoming-{}-{nonce}", std::process::id()));
        fs::create_dir(&incoming).map_err(|_| "model_storage_unavailable")?;
        let result = (|| {
            for spec in self.files {
                let source = bundled.join(spec.name);
                let target = incoming.join(spec.name);
                if spec.name.contains('/') {
                    fs::create_dir_all(target.parent().ok_or("model_invalid_path")?)
                        .map_err(|_| "model_storage_unavailable")?;
                }
                // Immutable hard links avoid another model-sized disk allocation
                // on the same volume. Updates always replace files, never write
                // into a retained inode. Cross-volume installs use a checked copy.
                if fs::hard_link(&source, &target).is_err() {
                    let mut input = File::open(&source).map_err(|_| "model_storage_unavailable")?;
                    let mut output = File::create(&target).map_err(|_| "model_storage_unavailable")?;
                    std::io::copy(&mut input, &mut output).map_err(|_| "model_storage_unavailable")?;
                    output.flush().and_then(|_| output.sync_all()).map_err(|_| "model_storage_unavailable")?;
                }
            }
            if !self.verified(&incoming) { return Err("model_files_missing_or_damaged"); }
            // A concurrent, already completed migration wins without replacement.
            if self.verified(&destination) { return Ok(destination.clone()); }
            if destination.exists() {
                // Retain a damaged copy for recovery; never recursively remove a
                // caller-supplied path or partially overwrite the selected model.
                let damaged = root.join(format!(".damaged-{nonce}"));
                fs::rename(&destination, &damaged).map_err(|_| "model_storage_unavailable")?;
                if fs::rename(&incoming, &destination).is_err() {
                    let _ = fs::rename(damaged, &destination);
                    return Err("model_storage_unavailable");
                }
            } else {
                fs::rename(&incoming, &destination).map_err(|_| "model_storage_unavailable")?;
            }
            Ok(destination.clone())
        })();
        if incoming.exists() { let _ = fs::remove_dir_all(incoming); }
        result
    }

    #[cfg(feature = "gigaam-v4")]
    fn retire_v3(root: &Path, bundled: &Path) {
        let legacy = root.join(GIGAAM_V3.revision);
        // NSIS can leave a removed resource in the installation directory.
        // Only Windows installs store the reviewed model under native/Models.
        let obsolete_install = cfg!(windows) && bundled.ends_with(Path::new("native").join("Models"))
            && bundled.join(GIGAAM_V3.files[0].name).is_file();
        if !legacy.is_dir() && !obsolete_install { return; }
        let bundled = bundled.to_owned();
        // Hashing the previous model can take time on HDDs. Keep it off the
        // first dictation's startup path. A failed removal can retry next time.
        let lock_path = root.join(".migration.lock");
        let _ = std::thread::Builder::new().name("retire-gigaam-v3".into()).spawn(move || {
            if plain_path(&legacy).is_err() || plain_path(&lock_path).is_err() { return; }
            let Ok(lock) = OpenOptions::new().read(true).write(true).open(lock_path) else { return; };
            if lock.try_lock().is_err() { return; }
            if obsolete_install && plain_path(&bundled).is_ok() {
                let encoder = &GIGAAM_V3.files[0];
                if encoder.matches(&bundled) { let _ = fs::remove_file(bundled.join(encoder.name)); }
            }
            for file in GIGAAM_V3.files {
                // An in-place installer can rewrite a shared hard link, leaving
                // the new, verified VAD under its old revision's file name.
                if file.matches(&legacy) || PRODUCTION.files.iter().any(|current| {
                    current.name == file.name && current.matches(&legacy)
                }) {
                    let _ = fs::remove_file(legacy.join(file.name));
                }
            }
            // Only remove an empty directory. Unrecognized files belong to the user.
            let _ = fs::remove_dir(legacy);
        });
    }

    pub fn prepare(&self, bundled: &Path, root: &Path) -> Result<PathBuf, &'static str> {
        #[cfg(target_os = "linux")]
        if self.verified(bundled) {
            return Ok(bundled.to_owned());
        }
        match self.retain(bundled, root) {
            Ok(path) => {
                #[cfg(feature = "gigaam-v4")]
                if self.revision == PRODUCTION.revision { Self::retire_v3(root, bundled); }
                Ok(path)
            }
            // Failure to create a cache must not disable a complete offline app.
            // Maintenance will require retain() to succeed before removing it.
            Err(_) if plain_path(bundled).is_ok() && self.verified(bundled) => Ok(bundled.to_owned()),
            Err(error) => Err(error),
        }
    }
}

pub fn model_root(local_data: &Path, identifier: &str) -> Result<PathBuf, &'static str> {
    if identifier.is_empty() || identifier.len() > 120 || identifier.starts_with('.')
        || identifier.ends_with('.') || identifier.contains("..")
        || !identifier.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'.' || byte == b'-') {
        return Err("model_invalid_identity");
    }
    plain_path(local_data)?;
    Ok(local_data.join(format!("{identifier}.models")))
}

pub fn application_paths(resources: &Path, local_data: &Path, identifier: &str) -> Result<(PathBuf, PathBuf), &'static str> {
    let bundled = resources.join(if cfg!(target_os = "macos") { "Model" } else { "native/Models" });
    #[cfg(target_os = "linux")]
    let bundled = if option_env!("GOVORUN_LINUX_LIBDIR").is_some() {
        PathBuf::from("/usr/share/govorun/models").join(PRODUCTION.revision)
    } else {
        bundled
    };
    Ok((bundled, model_root(local_data, identifier)?))
}

#[cfg(target_os = "linux")]
pub fn linux_runtime_dir(resources: &Path) -> PathBuf {
    option_env!("GOVORUN_LINUX_LIBDIR").map_or_else(|| resources.join("native"), PathBuf::from)
}

#[cfg(target_os = "linux")]
pub fn linux_benchmark_dir(resources: &Path) -> PathBuf {
    if option_env!("GOVORUN_LINUX_LIBDIR").is_some() {
        PathBuf::from("/usr/share/govorun/benchmark")
    } else {
        resources.join("native/Benchmark")
    }
}
