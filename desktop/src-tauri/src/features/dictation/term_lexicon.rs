use govorun_core::features::dictionary::WordIndex;
use std::sync::OnceLock;

pub(crate) fn lexicon() -> Option<&'static WordIndex<'static>> {
    static DATA: OnceLock<Option<Vec<u8>>> = OnceLock::new();
    static INDEX: OnceLock<Option<WordIndex<'static>>> = OnceLock::new();
    INDEX
        .get_or_init(|| {
            let data = DATA
                .get_or_init(|| {
                    miniz_oxide::inflate::decompress_to_vec_zlib_with_limit(
                        include_bytes!("terms_data/words.sws1.zlib"),
                        40 * 1024 * 1024,
                    )
                    .ok()
                })
                .as_ref()?;
            WordIndex::open(data).ok()
        })
        .as_ref()
}
