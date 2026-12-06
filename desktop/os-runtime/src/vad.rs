//! Streaming Silero speech detection through the pinned sherpa-onnx C API.
use std::{
    error::Error,
    ffi::{c_char, c_void, CString},
    path::Path,
};

#[repr(C)]
#[derive(Default)]
struct Silero {
    model: *const c_char,
    threshold: f32,
    min_silence: f32,
    min_speech: f32,
    window: i32,
    max_speech: f32,
}
#[repr(C)]
struct Config {
    silero: Silero,
    sample_rate: i32,
    threads: i32,
    provider: *const c_char,
    debug: i32,
    ten_vad: Silero,
}
#[repr(C)]
struct Segment {
    start: i32,
    samples: *const f32,
    count: i32,
}

type Create = unsafe extern "C" fn(*const Config, f32) -> *const c_void;
type Destroy = unsafe extern "C" fn(*const c_void);
type Accept = unsafe extern "C" fn(*const c_void, *const f32, i32);
type Empty = unsafe extern "C" fn(*const c_void) -> i32;
type Front = unsafe extern "C" fn(*const c_void) -> *const Segment;
type DestroySegment = unsafe extern "C" fn(*const Segment);

#[cfg(target_os = "macos")]
extern "C" {
    fn SherpaOnnxCreateVoiceActivityDetector(config: *const Config, seconds: f32) -> *const c_void;
    fn SherpaOnnxDestroyVoiceActivityDetector(detector: *const c_void);
    fn SherpaOnnxVoiceActivityDetectorAcceptWaveform(
        detector: *const c_void,
        samples: *const f32,
        count: i32,
    );
    fn SherpaOnnxVoiceActivityDetectorEmpty(detector: *const c_void) -> i32;
    fn SherpaOnnxVoiceActivityDetectorFront(detector: *const c_void) -> *const Segment;
    fn SherpaOnnxVoiceActivityDetectorPop(detector: *const c_void);
    fn SherpaOnnxVoiceActivityDetectorFlush(detector: *const c_void);
    fn SherpaOnnxVoiceActivityDetectorDetected(detector: *const c_void) -> i32;
    fn SherpaOnnxDestroySpeechSegment(segment: *const Segment);
}

struct Api {
    create: Create,
    destroy: Destroy,
    accept: Accept,
    empty: Empty,
    front: Front,
    pop: Destroy,
    flush: Destroy,
    detected: Empty,
    destroy_segment: DestroySegment,
    #[cfg(any(windows, target_os = "linux"))]
    _library: libloading::Library,
}
impl Api {
    #[cfg(target_os = "macos")]
    fn load(_: &Path) -> Result<Self, Box<dyn Error>> {
        Ok(Self {
            create: SherpaOnnxCreateVoiceActivityDetector,
            destroy: SherpaOnnxDestroyVoiceActivityDetector,
            accept: SherpaOnnxVoiceActivityDetectorAcceptWaveform,
            empty: SherpaOnnxVoiceActivityDetectorEmpty,
            front: SherpaOnnxVoiceActivityDetectorFront,
            pop: SherpaOnnxVoiceActivityDetectorPop,
            flush: SherpaOnnxVoiceActivityDetectorFlush,
            detected: SherpaOnnxVoiceActivityDetectorDetected,
            destroy_segment: SherpaOnnxDestroySpeechSegment,
        })
    }
    #[cfg(any(windows, target_os = "linux"))]
    fn load(path: &Path) -> Result<Self, Box<dyn Error>> {
        #[cfg(windows)]
        let library: libloading::Library = {
            // Resolve dependencies next to this verified DLL, ahead of Windows'
            // own onnxruntime.dll. PATH alone allows the incompatible system ORT.
            use libloading::os::windows::{
                Library, LOAD_LIBRARY_SEARCH_DEFAULT_DIRS, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR,
            };
            unsafe {
                Library::load_with_flags(
                    path.join("sherpa-onnx-c-api.dll"),
                    LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS,
                )?
                .into()
            }
        };
        #[cfg(target_os = "linux")]
        let library = unsafe { libloading::Library::new(path.join("libsherpa-onnx-c-api.so"))? };
        unsafe {
            Ok(Self {
                create: *library.get(b"SherpaOnnxCreateVoiceActivityDetector\0")?,
                destroy: *library.get(b"SherpaOnnxDestroyVoiceActivityDetector\0")?,
                accept: *library.get(b"SherpaOnnxVoiceActivityDetectorAcceptWaveform\0")?,
                empty: *library.get(b"SherpaOnnxVoiceActivityDetectorEmpty\0")?,
                front: *library.get(b"SherpaOnnxVoiceActivityDetectorFront\0")?,
                pop: *library.get(b"SherpaOnnxVoiceActivityDetectorPop\0")?,
                flush: *library.get(b"SherpaOnnxVoiceActivityDetectorFlush\0")?,
                detected: *library.get(b"SherpaOnnxVoiceActivityDetectorDetected\0")?,
                destroy_segment: *library.get(b"SherpaOnnxDestroySpeechSegment\0")?,
                _library: library,
            })
        }
    }
}

/// sherpa-onnx 1.13.1 checks the model file through a narrow string and rejects a
/// UTF-8 path with non-ASCII letters, e.g. a Cyrillic Windows user name. Pass the
/// ASCII short (8.3) name, or the system code page when short names are disabled.
#[cfg(windows)]
fn model_path(model: &Path) -> Result<CString, Box<dyn Error>> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::{
        Globalization::{WideCharToMultiByte, CP_ACP, WC_NO_BEST_FIT_CHARS},
        Storage::FileSystem::GetShortPathNameW,
    };
    let text = model.to_str().ok_or("non-UTF8 model path")?;
    if text.is_ascii() {
        return Ok(CString::new(text)?);
    }
    let wide: Vec<u16> = model.as_os_str().encode_wide().chain([0]).collect();
    let mut short = vec![0u16; 32_768];
    let count = unsafe { GetShortPathNameW(wide.as_ptr(), short.as_mut_ptr(), short.len() as u32) } as usize;
    if count > 0 && count < short.len() {
        let short = String::from_utf16(&short[..count])?;
        if short.is_ascii() {
            return Ok(CString::new(short)?);
        }
    }
    let mut lossy = 0;
    let size = unsafe {
        WideCharToMultiByte(CP_ACP, WC_NO_BEST_FIT_CHARS, wide.as_ptr(), -1, std::ptr::null_mut(), 0,
            std::ptr::null(), &mut lossy)
    };
    if size > 1 && lossy == 0 {
        let mut narrow = vec![0u8; size as usize];
        unsafe {
            WideCharToMultiByte(CP_ACP, WC_NO_BEST_FIT_CHARS, wide.as_ptr(), -1, narrow.as_mut_ptr(), size,
                std::ptr::null(), std::ptr::null_mut());
        }
        narrow.pop();
        return Ok(CString::new(narrow)?);
    }
    Err("model path cannot be passed to the VAD runtime".into())
}
#[cfg(not(windows))]
fn model_path(model: &Path) -> Result<CString, Box<dyn Error>> {
    Ok(CString::new(model.to_str().ok_or("non-UTF8 model path")?)?)
}

/// Silero starts a phrase a little after its first sound; a later fragment gets up to
/// this much input before its native start (Handy keeps the same 450 ms).
const PREROLL: usize = 16_000 * 450 / 1000;
/// Recent input that can still hold a later fragment's start (native fragments stay near 30 s).
const HISTORY: usize = 16_000 * 32;
/// The first fragment keeps up to six seconds of input before its native start.
const BEGINNING_MAX: usize = 16_000 * 6;

pub struct Vad {
    api: Api,
    detector: *const c_void,
    beginning: Vec<f32>,
    first_pending: bool,
    history: Vec<f32>,
    history_start: usize,
    last_end: usize,
}
impl Vad {
    pub fn new(model: &Path, runtime: &Path, pause: f32) -> Result<Self, Box<dyn Error>> {
        Self::with_detection(model, runtime, pause, 0.25, 0.3)
    }

    fn with_detection(
        model: &Path, runtime: &Path, pause: f32, min_speech: f32, threshold: f32,
    ) -> Result<Self, Box<dyn Error>> {
        let path = model_path(model)?;
        let provider = CString::new("cpu")?;
        let config = Config {
            silero: Silero {
                model: path.as_ptr(),
                threshold,
                // «Пауза после речи», 2 s unless chosen otherwise: shorter cuts split
                // sentences and lost boundary words on the dictation-pauses corpus (24 Oct 2026).
                min_silence: pause,
                min_speech,
                window: 512,
                // V4 can keep a complete phrase for 30 s. Forcing an earlier cut can
                // turn the quiet ending of a sentence into an independent ASR input.
                max_speech: if cfg!(feature = "gigaam-v4") { 30.0 } else { 15.0 },
            },
            sample_rate: 16000,
            threads: 1,
            provider: provider.as_ptr(),
            debug: 0,
            ten_vad: Silero::default(),
        };
        let api = Api::load(runtime)?;
        let detector = unsafe { (api.create)(&config, 60.0) };
        if detector.is_null() {
            return Err("pinned Silero initialization failed".into());
        }
        Ok(Self {
            api,
            detector,
            beginning: Vec::new(),
            first_pending: true,
            history: Vec::new(),
            history_start: 0,
            last_end: 0,
        })
    }
    /// A word cut short at release may never have triggered the live 250 ms minimum.
    /// Look only at the outstanding PCM; detector padding is excluded from decoder input.
    pub fn short_final_words(
        model: &Path, runtime: &Path, pause: f32, pcm: &[f32],
    ) -> Result<Vec<Vec<f32>>, Box<dyn Error>> {
        if !pcm.iter().any(|s| s.abs() >= 16.0 / 32768.0) {
            return Ok(Vec::new());
        }
        // Rechecking just 100 ms needs stronger speech evidence to reject key clicks.
        let mut vad = Self::with_detection(model, runtime, pause, 0.1, 0.7)?;
        vad.first_pending = false;
        let mut result = Vec::new();
        let mut frames = pcm.chunks_exact(512);
        for window in &mut frames {
            result.extend(vad.accept(window)?);
        }
        result.extend(vad.finish_input(frames.remainder(), 5)?);
        Ok(result)
    }

    /// Finish the last partial frame. Any extra silence advances only the detector.
    pub fn finish_input(&mut self, partial: &[f32], silence_windows: usize) -> Result<Vec<Vec<f32>>, Box<dyn Error>> {
        let real_end = self.history_start + self.history.len() + partial.len();
        let mut result = Vec::new();
        if !partial.is_empty() {
            let mut window = [0.0; 512];
            window[..partial.len()].copy_from_slice(partial);
            result.extend(self.accept(&window)?);
        }
        for _ in 0..silence_windows {
            result.extend(self.accept(&[0.0; 512])?);
        }
        result.extend(self.flush()?);
        if let Some(last) = result.last_mut() {
            let padding = self.last_end.saturating_sub(real_end);
            last.truncate(last.len().saturating_sub(padding));
        }
        Ok(result)
    }

    pub fn segments(&self, pcm: &[f32]) -> Vec<usize> {
        let mut segments = Vec::new();
        for chunk in pcm.chunks(512) {
            unsafe {
                (self.api.accept)(self.detector, chunk.as_ptr(), chunk.len() as i32);
            }
            self.drain(&mut segments);
        }
        unsafe {
            (self.api.flush)(self.detector);
        }
        self.drain(&mut segments);
        segments
    }
    /// Called on the owning inference thread with exactly one model window.
    pub fn accept(&mut self, pcm: &[f32]) -> Result<Vec<Vec<f32>>, Box<dyn Error>> {
        if pcm.len() != 512 || pcm.iter().any(|sample| !sample.is_finite()) {
            return Err("canonical finite Silero window required".into());
        }
        if self.first_pending && self.beginning.len() < BEGINNING_MAX {
            let count = pcm
                .len()
                .min(BEGINNING_MAX - self.beginning.len());
            self.beginning.extend_from_slice(&pcm[..count]);
        }
        self.history.extend_from_slice(pcm);
        let excess = self.history.len().saturating_sub(HISTORY);
        self.history.drain(..excess);
        self.history_start += excess;
        unsafe {
            (self.api.accept)(self.detector, pcm.as_ptr(), pcm.len() as i32);
        }
        self.drain_samples()
    }
    pub fn speech_detected(&self) -> bool {
        unsafe { (self.api.detected)(self.detector) != 0 }
    }
    pub fn flush(&mut self) -> Result<Vec<Vec<f32>>, Box<dyn Error>> {
        unsafe {
            (self.api.flush)(self.detector);
        }
        self.drain_samples()
    }
    fn drain_samples(&mut self) -> Result<Vec<Vec<f32>>, Box<dyn Error>> {
        let mut output = Vec::new();
        unsafe {
            while (self.api.empty)(self.detector) == 0 {
                let segment = (self.api.front)(self.detector);
                if segment.is_null() {
                    return Err("Silero segment missing".into());
                }
                let count = (*segment).count;
                let samples = (*segment).samples;
                let valid = count > 0 && !samples.is_null();
                if valid {
                    let mut pcm = Vec::new();
                    let start = usize::try_from((*segment).start).ok();
                    if !self.first_pending {
                        // Never reach into the previous fragment or past retained input.
                        if let Some(start) = start {
                            let from = start
                                .saturating_sub(PREROLL)
                                .max(self.last_end)
                                .max(self.history_start);
                            if from < start && start <= self.history_start + self.history.len() {
                                pcm.extend_from_slice(
                                    &self.history[from - self.history_start..start - self.history_start],
                                );
                            }
                        }
                    }
                    if self.first_pending {
                        // Native segment.start is an absolute input offset.
                        // Restore only the missing prefix, never duplicate the
                        // detected speech or reassemble subsequent segments.
                        if let Ok(start) = usize::try_from((*segment).start) {
                            if start <= self.beginning.len() {
                                pcm.extend_from_slice(&self.beginning[..start]);
                            }
                        }
                        self.beginning.clear();
                        self.first_pending = false;
                    }
                    pcm.extend_from_slice(std::slice::from_raw_parts(samples, count as usize));
                    if let Some(start) = start {
                        self.last_end = start + count as usize;
                    }
                    output.push(pcm);
                }
                (self.api.destroy_segment)(segment);
                (self.api.pop)(self.detector);
                if !valid {
                    return Err("Silero segment invalid".into());
                }
            }
        }
        Ok(output)
    }
    fn drain(&self, lengths: &mut Vec<usize>) {
        unsafe {
            while (self.api.empty)(self.detector) == 0 {
                let segment = (self.api.front)(self.detector);
                if !segment.is_null() {
                    if (*segment).count > 0 {
                        lengths.push((*segment).count as usize);
                    }
                    (self.api.destroy_segment)(segment);
                }
                (self.api.pop)(self.detector);
            }
        }
    }
}
impl Drop for Vad {
    fn drop(&mut self) {
        unsafe {
            (self.api.destroy)(self.detector);
        }
    }
}
