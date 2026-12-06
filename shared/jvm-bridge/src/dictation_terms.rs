// Android packages the same sorted Russian keyboard lexicon as macOS with
// one ISO-8859-5 byte per letter (SWS2). Borrow its read-only NDK asset buffer.
use jni::{
    objects::{GlobalRef, JObject, JString},
    sys::{jboolean, jobject, jstring},
    JNIEnv,
};
use std::{
    ffi::{c_char, c_int, c_void},
    panic::{catch_unwind, AssertUnwindSafe},
    ptr::NonNull,
    sync::OnceLock,
};

#[link(name = "android")]
extern "C" {
    fn AAssetManager_fromJava(env: *mut jni::sys::JNIEnv, object: jobject) -> *mut c_void;
    fn AAssetManager_open(manager: *mut c_void, name: *const c_char, mode: c_int) -> *mut c_void;
    fn AAsset_getLength64(asset: *mut c_void) -> i64;
    fn AAsset_getBuffer(asset: *mut c_void) -> *const u8;
    fn AAsset_close(asset: *mut c_void);
}
struct Asset(NonNull<c_void>);
impl Drop for Asset {
    fn drop(&mut self) {
        unsafe { AAsset_close(self.0.as_ptr()) }
    }
}
struct WordAsset {
    // The process-wide cache outlives all callers. No NDK operations on the handle
    // after construction. Both handles remain alive for every immutable lookup.
    _asset: Asset,
    _manager: GlobalRef,
    buffer: NonNull<u8>,
    length: usize,
}
unsafe impl Send for WordAsset {}
unsafe impl Sync for WordAsset {}

impl WordAsset {
    fn open(env: &JNIEnv, manager: &JObject) -> Option<Self> {
        let owner = env.new_global_ref(manager).ok()?;
        let manager = unsafe { AAssetManager_fromJava(env.get_raw(), manager.as_raw()) };
        if manager.is_null() {
            return None;
        }
        let asset = Asset(NonNull::new(unsafe {
            AAssetManager_open(manager, b"swipe-ru/words.dat\0".as_ptr().cast(), 3)
        })?);
        let length = usize::try_from(unsafe { AAsset_getLength64(asset.0.as_ptr()) }).ok()?;
        if !(20..=64 * 1024 * 1024).contains(&length) {
            return None;
        }
        let buffer = NonNull::new(unsafe { AAsset_getBuffer(asset.0.as_ptr()) } as *mut u8)?;
        Some(Self {
            _asset: asset,
            _manager: owner,
            buffer,
            length,
        })
    }

    fn bytes(&self) -> &[u8] {
        // AAsset_getBuffer is valid until the owning Asset closes.
        unsafe { std::slice::from_raw_parts(self.buffer.as_ptr(), self.length) }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_govorun_lite_shared_SharedDictionary_applySpokenNative(
    mut env: JNIEnv,
    _this: JObject,
    manager: JObject,
    rules: JString,
    text: JString,
    regex_enabled: jboolean,
) -> jstring {
    use govorun_core::dictionary_repository::CompactWordIndex;
    static ASSET: OnceLock<Option<WordAsset>> = OnceLock::new();
    static INDEX: OnceLock<Option<CompactWordIndex<'static>>> = OnceLock::new();
    catch_unwind(AssertUnwindSafe(|| {
        let raw: String = env.get_string(&rules).ok()?.into();
        let text: String = env.get_string(&text).ok()?.into();
        let open_lexicon = || {
            let index = INDEX.get_or_init(|| {
                let asset = ASSET.get_or_init(|| WordAsset::open(&env, &manager)).as_ref()?;
                CompactWordIndex::open(asset.bytes())
            }).as_ref()?;
            Some(move |word: &str| index.contains(word))
        };
        let output = govorun_core::dictionary_repository::apply_spoken_rules(&raw, &text, "ru", regex_enabled != 0, open_lexicon).ok()?;
        Some(env.new_string(output).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}
