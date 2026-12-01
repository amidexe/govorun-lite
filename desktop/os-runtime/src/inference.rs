//! Pinned GigaAM/Silero inference. Capture feeds normalized PCM here; product
//! modes, delivery, statistics and network access stay in the shared owner.
use crate::pinned_asr::Session;
use crate::{
    recognition::{Cancellation, Failure, Queue, Recognition},
    vad::Vad,
};
use std::{
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
};
#[cfg(feature = "inference")]
use transcribe_cpp::Backend;
#[cfg(not(feature = "inference"))]
use crate::model_cache::Compute as Backend;

#[derive(Clone)]
pub struct Recognizer {
    session: Arc<Mutex<Session>>,
}
impl Recognizer {
    /// Load the packaged recognizer on a blocking executor. The runtime path
    /// points to ONNX Runtime for v4 or to the transcribe.cpp library for v3.
    pub fn load(path: &Path, runtime: &Path, backend: Backend) -> Result<Self, &'static str> {
        #[cfg(all(feature = "inference", feature = "gigaam-v4"))]
        let backend = match backend {
            Backend::Auto => crate::model_cache::Compute::Automatic,
            Backend::Cpu => crate::model_cache::Compute::Cpu,
            _ => crate::model_cache::Compute::Gpu,
        };
        let session = Session::load(path, runtime, backend)?;
        Ok(Self {
            session: Arc::new(Mutex::new(session)),
        })
    }
    pub fn backend(&self) -> String {
        self.session
            .lock()
            .map(|session| session.backend.clone())
            .unwrap_or_else(|_| "unavailable".into())
    }
    fn queue(&self) -> Queue {
        let session = self.session.clone();
        Queue::new(Cancellation::default(), move |pcm, token| {
            if token.is_cancelled() {
                return Err(Failure::Cancelled);
            }
            let mut session = session.lock().map_err(|_| Failure::Decode)?;
            session.decode(pcm, token)
        })
    }

    #[cfg(all(target_os = "windows", feature = "gigaam-v4"))]
    fn pending_gpu_prepare(&self) -> Option<Box<dyn FnOnce() + Send>> {
        if !self.session.try_lock().ok()?.needs_short_graph() {
            return None;
        }
        let session = self.session.clone();
        Some(Box::new(move || {
            if let Ok(mut session) = session.try_lock() {
                session.prepare_short_graph();
            }
        }))
    }
}

pub struct Recording {
    vad: Vad,
    vad_model: PathBuf,
    vad_runtime: PathBuf,
    pause: f32,
    queue: Queue,
    #[cfg(all(target_os = "windows", feature = "gigaam-v4"))]
    gpu_prepare: Option<Box<dyn FnOnce() + Send>>,
    window: Vec<f32>,
    /// Every sample since the last finished fragment, still unread by VAD included.
    tail: Vec<f32>,
}
/// About a minute of input; continuous speech without a pause is cut earlier.
const TAIL_MAX: usize = 16_000 * 60;
/// A finished capture can leave its VAD on the owning thread and enqueue only
/// the decoder queue. No unsafe transfer of a native VAD pointer is required.
pub struct Job {
    queue: Queue,
}
impl Job {
    pub fn cancellation(&self) -> Cancellation {
        self.queue.cancellation()
    }
    pub fn cancel(&self) {
        self.queue.cancellation().cancel();
    }
    /// Run on a blocking executor after the preceding insertion has finished.
    pub fn finish(self) -> Result<Recognition, &'static str> {
        self.queue.complete().map_err(|error| match error {
            Failure::Cancelled => "recording_cancelled",
            _ => "recognition_worker_failed",
        })
    }
}
impl Recording {
    pub fn begin(
        recognizer: &Recognizer,
        model: &Path,
        runtime: &Path,
        pause: f32,
    ) -> Result<Self, &'static str> {
        let vad = Vad::new(model, runtime, pause).map_err(|_| "recognition_vad_unavailable")?;
        Ok(Self {
            vad,
            vad_model: model.to_owned(),
            vad_runtime: runtime.to_owned(),
            pause,
            queue: recognizer.queue(),
            #[cfg(all(target_os = "windows", feature = "gigaam-v4"))]
            gpu_prepare: recognizer.pending_gpu_prepare(),
            window: Vec::new(),
            tail: Vec::new(),
        })
    }
    pub fn cancellation(&self) -> Cancellation {
        self.queue.cancellation()
    }

    pub fn accept(&mut self, pcm: &[f32]) -> Result<(), &'static str> {
        if self.queue.cancellation().is_cancelled() {
            return Err("recording_cancelled");
        }
        if pcm.iter().any(|sample| !sample.is_finite()) {
            return Err("recording_invalid_pcm");
        }
        self.tail.extend_from_slice(pcm);
        let excess = self.tail.len().saturating_sub(TAIL_MAX);
        self.tail.drain(..excess);
        self.window.extend_from_slice(pcm);
        let mut offset = 0;
        while self.window.len() - offset >= 512 {
            let segments = self
                .vad
                .accept(&self.window[offset..offset + 512])
                .map_err(|_| "recognition_vad_failed")?;
            // Confirmed speech lets the existing decoder worker build its first
            // GPU graph while audio capture continues.
            #[cfg(all(target_os = "windows", feature = "gigaam-v4"))]
            if self.gpu_prepare.is_some() && self.vad.speech_detected() {
                if let Some(prepare) = self.gpu_prepare.take() {
                    self.queue.prepare(prepare);
                }
            }
            if !segments.is_empty() {
                self.tail.clear();
                self.tail.extend_from_slice(&self.window[offset + 512..]);
            }
            self.enqueue(segments)?;
            offset += 512;
        }
        self.window.drain(..offset);
        Ok(())
    }

    pub fn finish(self) -> Result<Recognition, &'static str> {
        self.stop()?.finish()
    }

    pub fn stop(mut self) -> Result<Job, &'static str> {
        if !cfg!(feature = "gigaam-v4") {
            let tail = std::mem::take(&mut self.tail);
            self.enqueue(vec![tail])?;
            return Ok(Job { queue: self.queue });
        }
        let mut confirmed = self.vad.finish_input(&self.window, 0)
            .map_err(|_| "recognition_vad_failed")?;
        if confirmed.is_empty() {
            confirmed = Vad::short_final_words(&self.vad_model, &self.vad_runtime, self.pause, &self.tail)
                .map_err(|_| "recognition_vad_failed")?;
        }
        self.enqueue(confirmed)?;
        Ok(Job { queue: self.queue })
    }

    fn enqueue(&self, segments: Vec<Vec<f32>>) -> Result<(), &'static str> {
        for segment in segments {
            // A tenth of a second or less carries no word.
            if segment.len() > 1600 {
                self.queue
                    .enqueue(segment)
                    .map_err(|_| "recognition_queue_closed")?;
            }
        }
        Ok(())
    }
}

impl crate::capture::executor::Speech for Recording {
    type Job = Job;
    fn cancellation(&self) -> Arc<dyn Fn() + Send + Sync> {
        let cancellation = self.cancellation();
        Arc::new(move || cancellation.cancel())
    }
    fn accept(&mut self, pcm: &[f32]) -> Result<(), &'static str> {
        self.accept(pcm)
    }
    fn stop(self) -> Result<Job, &'static str> {
        self.stop()
    }
}
