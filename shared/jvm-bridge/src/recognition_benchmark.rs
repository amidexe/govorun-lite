use govorun_core::benchmark_protocol::{median_ms, speed, Fixture, LONG, PASSES, PROTOCOL, SHORT};
use jni::{
    objects::{JDoubleArray, JObject},
    sys::{jdoubleArray, jstring},
    JNIEnv,
};
use serde_json::json;
use std::ptr;

#[no_mangle]
pub extern "system" fn Java_com_govorun_lite_shared_SharedRecognitionBenchmark_protocolNative(
    env: JNIEnv,
    _receiver: JObject,
) -> jstring {
    let fixture = |item: Fixture| json!({"name": item.name, "sha256": item.sha256, "segments": item.segments});
    env.new_string(
        json!({
            "method": PROTOCOL, "passes": PASSES, "short": fixture(SHORT), "long": fixture(LONG)
        })
        .to_string(),
    )
    .map_or(ptr::null_mut(), |value| value.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_com_govorun_lite_shared_SharedRecognitionBenchmark_summarizeNative(
    env: JNIEnv,
    _receiver: JObject,
    short: JDoubleArray,
    long: JDoubleArray,
) -> jdoubleArray {
    let median = |times: JDoubleArray| {
        if env.get_array_length(&times).ok()? as usize != PASSES {
            return None;
        }
        let mut values = [0.0; PASSES];
        env.get_double_array_region(&times, 0, &mut values).ok()?;
        median_ms(values)
    };
    let Some((short_ms, long_ms)) = median(short).zip(median(long)) else {
        return ptr::null_mut();
    };
    let factor = speed(short_ms, long_ms);
    let output = (|| {
        let values = env.new_double_array(3)?;
        env.set_double_array_region(&values, 0, &[short_ms, long_ms, factor])?;
        Ok::<_, jni::errors::Error>(values.into_raw())
    })();
    output.unwrap_or(ptr::null_mut())
}
