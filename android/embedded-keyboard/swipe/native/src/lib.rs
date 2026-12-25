// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

// Keep the decoder's license with the native library when distributed on its own.
#[no_mangle]
pub static GOVORUN_SWIPE_DECODER_LICENSE: [u8; include_bytes!("../LICENSE").len()] =
    *include_bytes!("../LICENSE");

mod beam;
mod ctc;
mod dictionary;
#[cfg(feature = "android-jni")]
mod routes;

#[cfg(feature = "android-jni")]
mod android;
#[cfg(feature = "android-jni")]
mod indexes;

pub use beam::{decode, Candidate, Scoring};
pub use ctc::score;
pub use dictionary::Dictionary;

fn log_add(left: f64, right: f64) -> f64 {
    if left == f64::NEG_INFINITY {
        return right;
    }
    if right == f64::NEG_INFINITY {
        return left;
    }
    left.max(right) + (left.min(right) - left.max(right)).exp().ln_1p()
}
