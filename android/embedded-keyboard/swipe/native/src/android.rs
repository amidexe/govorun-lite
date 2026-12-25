// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Dmitrii Kiselev (Говорун / Govorun)

use crate::{decode, indexes, score, Dictionary, Scoring};
use jni::objects::{JByteBuffer, JClass, JFloatArray, JIntArray, JString};
use jni::sys::{jboolean, jdouble, jdoubleArray, jint, jintArray, jlong};
use jni::JNIEnv;
use std::collections::HashMap;
use std::fs::File;
use std::io::BufReader;
use std::ptr::null_mut;
use std::sync::{Arc, LazyLock, Mutex};

type NativeResult<T> = Result<T, Box<dyn std::error::Error>>;

#[derive(Default)]
struct Dictionaries {
    next_handle: jlong,
    entries: HashMap<jlong, Arc<Dictionary>>,
}

static DICTIONARIES: LazyLock<Mutex<Dictionaries>> = LazyLock::new(Mutex::default);

fn get_dictionary(handle: jlong) -> NativeResult<Arc<Dictionary>> {
    DICTIONARIES
        .lock()
        .map_err(|_| "Dictionary store unavailable")?
        .entries
        .get(&handle)
        .cloned()
        .ok_or_else(|| "Decoder is closed".into())
}

fn handle_result<T: Default>(env: &mut JNIEnv<'_>, result: NativeResult<T>) -> T {
    match result {
        Ok(value) => value,
        Err(error) => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalArgumentException", error.to_string());
            }
            T::default()
        }
    }
}

fn doubles(env: &JNIEnv<'_>, values: &[f64]) -> jni::errors::Result<jdoubleArray> {
    let array = env.new_double_array(values.len() as i32)?;
    env.set_double_array_region(&array, 0, values)?;
    Ok(array.into_raw())
}

fn integers(env: &JNIEnv<'_>, array: &JIntArray<'_>, maximum: i32) -> NativeResult<Vec<i32>> {
    let size = env.get_array_length(array)?;
    if size > maximum {
        return Err("Too many decoder arguments".into());
    }
    let mut values = vec![0; size as usize];
    env.get_int_array_region(array, 0, &mut values)?;
    Ok(values)
}

fn validate_mapped_index(
    env: &JNIEnv<'_>,
    buffer: &JByteBuffer<'_>,
    validate: impl FnOnce(&[u8]) -> bool,
) -> jboolean {
    let (Ok(address), Ok(size)) = (
        env.get_direct_buffer_address(buffer),
        env.get_direct_buffer_capacity(buffer),
    ) else {
        return 0;
    };
    if !(1..=256 * 1024 * 1024).contains(&size) {
        return 0;
    }
    // The JNI argument owns this read-only mapped slice for the duration of validation.
    let bytes = unsafe { std::slice::from_raw_parts(address, size) };
    jboolean::from(validate(bytes))
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_SwipeIndexValidation_wordOffsets(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    buffer: JByteBuffer<'_>,
    bytes: jint,
) -> jboolean {
    validate_mapped_index(&env, &buffer, |table| indexes::word_offsets(table, bytes))
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_SwipeIndexValidation_spellings(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    buffer: JByteBuffer<'_>,
    word_count: jint,
    bytes: jint,
) -> jboolean {
    validate_mapped_index(&env, &buffer, |table| {
        indexes::spellings(table, word_count, bytes)
    })
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_SwipeIndexValidation_contextRows(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    buffer: JByteBuffer<'_>,
    rows: jint,
    key_bytes: jint,
    word_count: jint,
) -> jboolean {
    validate_mapped_index(&env, &buffer, |table| {
        indexes::context_rows(table, rows, key_bytes, word_count)
    })
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_create(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    path: JString<'_>,
) -> jlong {
    let result = (|| {
        let path: String = env.get_string(&path)?.into();
        let file = File::open(path)?;
        let size = file.metadata()?.len();
        let dictionary = Dictionary::read(BufReader::new(file), size)?;
        let mut state = DICTIONARIES
            .lock()
            .map_err(|_| "Dictionary store unavailable")?;
        let handle = state
            .next_handle
            .checked_add(1)
            .ok_or("Too many decoder handles")?;
        state.next_handle = handle;
        state.entries.insert(handle, Arc::new(dictionary));
        Ok(handle)
    })();
    handle_result(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_destroy(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    if let Ok(mut state) = DICTIONARIES.lock() {
        state.entries.remove(&handle);
    }
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_decode(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    emissions: JFloatArray<'_>,
    length_power: jdouble,
    length_bonus: jdouble,
    frequency_weight: jdouble,
    pruning_power: jdouble,
    pruning_bonus: jdouble,
) -> jdoubleArray {
    let result = (|| {
        let dictionary = get_dictionary(handle)?;
        let expected = 32 * (dictionary.alphabet_size() + 1);
        if env.get_array_length(&emissions)? as usize != expected {
            return Err("Invalid decoder input".into());
        }
        let mut values = [0.0; 1024];
        env.get_float_array_region(&emissions, 0, &mut values[..expected])?;
        let candidates = decode(
            &dictionary,
            &values[..expected],
            Scoring {
                length_power,
                length_bonus,
                frequency_weight,
                pruning_power,
                pruning_bonus,
            },
        )?;
        let output: Vec<_> = candidates
            .iter()
            .flat_map(|candidate| [f64::from(candidate.id), candidate.score])
            .collect();
        Ok(Some(doubles(&env, &output)?))
    })();
    handle_result(&mut env, result).unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_findRoute(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    leader: jint,
    labels: JIntArray<'_>,
    unweighted: jdouble,
    layout: JFloatArray<'_>,
    points: JFloatArray<'_>,
    other: JIntArray<'_>,
    other_score: jdouble,
) -> jint {
    let result = (|| {
        let dictionary = get_dictionary(handle)?;
        let letters = integers(&env, &labels, 24)?;
        let n = env.get_array_length(&points)? as usize;
        if env.get_array_length(&layout)? != 62
            || !(9..=crate::routes::MAX_INPUT * 3).contains(&n)
            || !n.is_multiple_of(3)
        {
            return Err("Invalid route dimensions".into());
        }
        let mut keys = [0f32; 62];
        let mut trace = vec![0f32; n];
        env.get_float_array_region(&layout, 0, &mut keys)?;
        env.get_float_array_region(&points, 0, &mut trace)?;
        let proposed = integers(&env, &other, 24)?;
        let retry = (!proposed.is_empty()).then_some((proposed.as_slice(), other_score));
        Ok(
            match crate::routes::alternative(
                &dictionary,
                leader,
                &letters,
                unweighted,
                &keys,
                &trace,
                retry,
            ) {
                Some(crate::routes::Decision::Prefer(id)) => id as jint,
                Some(crate::routes::Decision::Sharpen) => -2,
                None => -1,
            },
        )
    })();
    handle_result(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_reconsider(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    layout: JFloatArray<'_>,
    points: JFloatArray<'_>,
    emissions: JFloatArray<'_>,
    ranked: jni::objects::JDoubleArray<'_>,
    context: JIntArray<'_>,
    options: jni::objects::JDoubleArray<'_>,
) -> jint {
    let result = (|| {
        let dictionary = get_dictionary(handle)?;
        let n = env.get_array_length(&points)? as usize;
        let m = env.get_array_length(&ranked)? as usize;
        if env.get_array_length(&layout)? != 62
            || env.get_array_length(&emissions)? != 1024
            || !(9..=crate::routes::MAX_INPUT * 3).contains(&n)
            || !n.is_multiple_of(3)
            || !(4..=200).contains(&m)
            || !m.is_multiple_of(2)
        {
            return Err("Invalid alignment dimensions".into());
        }
        let mut keys = [0f32; 62];
        let mut normal = [0f32; crate::routes::INLINE_POINTS * 3];
        let mut dense;
        let trace = if n <= normal.len() {
            &mut normal[..n]
        } else {
            dense = vec![0f32; n];
            &mut dense[..]
        };
        let mut frames = [0f32; 1024];
        let mut beam = [0f64; 32];
        let beam = &mut beam[..m.min(32)];
        env.get_float_array_region(&layout, 0, &mut keys)?;
        env.get_float_array_region(&points, 0, trace)?;
        env.get_float_array_region(&emissions, 0, &mut frames)?;
        env.get_double_array_region(&ranked, 0, beam)?;
        let pairs = integers(&env, &context, 2048)?;
        let mut review = crate::routes::Review::new(!options.is_null());
        let choice = crate::routes::reconsider(
            &dictionary,
            &keys,
            trace,
            &frames,
            beam,
            &pairs,
            &mut review,
        );
        if choice.is_none() {
            if let Some(output) = review.output() {
                if env.get_array_length(&options)? as usize != output.len() {
                    return Err("Invalid review dimensions".into());
                }
                env.set_double_array_region(&options, 0, output)?;
            }
        }
        Ok(choice.unwrap_or(-1))
    })();
    handle_result(&mut env, result)
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_findWordIds(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    keys: JIntArray<'_>,
) -> jintArray {
    let result = (|| {
        let dictionary = get_dictionary(handle)?;
        let keys = integers(&env, &keys, 2048 * 33)?;
        let words = keys
            .strip_suffix(&[-1])
            .ok_or("Missing final word boundary")?;
        let ids: Vec<_> = words
            .split(|&label| label == -1)
            .map(|word| dictionary.word_id(word).map_or(-1, |id| id as i32))
            .collect();
        let array = env.new_int_array(ids.len() as i32)?;
        env.set_int_array_region(&array, 0, &ids)?;
        Ok(Some(array.into_raw()))
    })();
    handle_result(&mut env, result).unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_frequencies(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    ids: JIntArray<'_>,
) -> jdoubleArray {
    let result = (|| {
        let dictionary = get_dictionary(handle)?;
        let output: Option<Vec<_>> = integers(&env, &ids, 4096)?
            .into_iter()
            .map(|id| dictionary.frequency(id))
            .collect();
        Ok(Some(doubles(&env, &output.ok_or("Invalid word ID")?)?))
    })();
    handle_result(&mut env, result).unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_ExactCtc_score(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    emissions: JFloatArray<'_>,
    labels: JIntArray<'_>,
    offsets: JIntArray<'_>,
) -> jdoubleArray {
    let result = (|| {
        let size = env.get_array_length(&emissions)? as usize;
        if !matches!(size, 864 | 1024) {
            return Err("Invalid CTC matrix".into());
        }
        let mut values = [0.0; 1024];
        env.get_float_array_region(&emissions, 0, &mut values[..size])?;
        let labels = integers(&env, &labels, 131072)?;
        let offsets = integers(&env, &offsets, 4097)?;
        let output = score(&values[..size], &labels, &offsets)?;
        Ok(Some(doubles(&env, &output)?))
    })();
    handle_result(&mut env, result).unwrap_or(null_mut())
}

// Score alternative spellings against the same frames and the observed trajectory.
#[no_mangle]
pub extern "system" fn Java_ru_govorun_swipecore_BeamDecoder_rescue(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
    first: jint,
    layout: JFloatArray<'_>,
    points: JFloatArray<'_>,
    emissions: JFloatArray<'_>,
    ranked: jni::objects::JDoubleArray<'_>,
    query: JFloatArray<'_>,
    buffer: JByteBuffer<'_>,
) -> jdoubleArray {
    let result = (|| {
        let dictionary = get_dictionary(handle)?;
        let n = env.get_array_length(&points)? as usize;
        let m = env.get_array_length(&ranked)? as usize;
        if dictionary.alphabet_size() != 31
            || first < 0
            || dictionary.frequency(first).is_none()
            || env.get_array_length(&layout)? != 62
            || env.get_array_length(&emissions)? != 1024
            || !(9..=crate::routes::MAX_INPUT * 3).contains(&n)
            || !n.is_multiple_of(3)
            || !(4..=200).contains(&m)
            || !m.is_multiple_of(2)
        {
            return Err("Invalid candidate input".into());
        }
        let mut keys = [0f32; 62];
        let mut normal = [0f32; crate::routes::INLINE_POINTS * 3];
        let mut dense;
        let trace = if n <= normal.len() {
            &mut normal[..n]
        } else {
            dense = vec![0f32; n];
            &mut dense[..]
        };
        let mut frames = [0f32; 1024];
        let mut beam = [0f64; 64];
        let beam = &mut beam[..m.min(64)];
        env.get_float_array_region(&layout, 0, &mut keys)?;
        env.get_float_array_region(&points, 0, trace)?;
        env.get_float_array_region(&emissions, 0, &mut frames)?;
        env.get_double_array_region(&ranked, 0, beam)?;
        if !frames.iter().all(|v| v.is_finite())
            || !beam.iter().all(|v| v.is_finite())
            || !beam.chunks_exact(2).all(|p| {
                p[0] >= 0. && p[0].fract() == 0. && dictionary.frequency(p[0] as i32).is_some()
            })
        {
            return Err("Invalid candidate scores".into());
        }
        let mut delta = [0f32; 64];
        let history = match env.get_array_length(&query)? {
            0 => None,
            64 => {
                env.get_float_array_region(&query, 0, &mut delta)?;
                Some(&delta)
            }
            _ => return Err("Invalid history projection".into()),
        };
        let size = env.get_direct_buffer_capacity(&buffer)?;
        if !(68 * 3..=68 * 32770).contains(&size)
            || !size.is_multiple_of(68)
            || !delta.iter().all(|v| v.is_finite())
        {
            return Err("Invalid context vectors".into());
        }
        let address = env.get_direct_buffer_address(&buffer)?;
        // Kotlin retains an immutable direct buffer during this JNI call. Never cache its address.
        let bank = unsafe { std::slice::from_raw_parts(address, size) };
        let output = crate::routes::review_pool(
            &dictionary,
            first,
            &keys,
            trace,
            &frames,
            beam,
            history,
            bank,
        )?;
        Ok(Some(doubles(&env, &output)?))
    })();
    handle_result(&mut env, result).unwrap_or(null_mut())
}
