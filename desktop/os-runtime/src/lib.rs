//! Local device and inference adapters. No account, product workflow, HTTP,
//! renderer, or durable user storage belongs to this crate.
// OS-only marker: our paste must not activate a user binding on Command/Ctrl.
#[cfg(any(feature = "keyboard", feature = "insertion"))]
pub(crate) const PASTE_EVENT_TAG: usize = 0x4756_5041;
pub mod capture;
pub mod insertion;
#[cfg(feature = "keyboard")]
pub mod keyboard;
#[cfg(any(feature = "inference", feature = "gigaam-v4"))]
pub mod inference;
#[cfg(any(feature = "inference", feature = "gigaam-v4"))]
pub mod inference_model;
#[cfg(any(feature = "inference", feature = "gigaam-v4"))]
#[cfg_attr(feature = "gigaam-v4", path = "gigaam_v4.rs")]
mod pinned_asr;
pub mod recognition;
pub mod model_cache;
pub mod backend_retry;
#[cfg(all(feature = "capture", feature = "keyboard"))]
pub mod setup;
#[cfg(all(feature = "capture", feature = "keyboard"))]
pub mod media;
#[cfg(any(feature = "inference", feature = "gigaam-v4"))]
pub mod vad;

#[cfg(feature = "network")]
pub mod network;

#[cfg(feature = "applications")]
pub mod applications;

#[cfg(feature="clipboard")]
pub mod clipboard;

#[cfg(all(feature = "benchmark-tools", any(feature = "inference", feature = "gigaam-v4")))]
pub mod benchmark;

#[cfg(all(feature = "benchmark-tools", any(feature = "inference", feature = "gigaam-v4")))]
pub mod benchmark_system;
