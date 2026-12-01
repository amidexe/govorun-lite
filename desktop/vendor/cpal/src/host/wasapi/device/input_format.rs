//! Shared-input-only fixes. Other backends and output retain upstream behavior.
use super::*;

pub(super) unsafe fn matching_mix_format(
    client: &Audio::IAudioClient,
    config: &StreamConfig,
    sample_format: SampleFormat,
) -> Result<Option<WaveFormatExPtr>, BuildStreamError> {
    let mix = client
        .GetMixFormat()
        .map(WaveFormatExPtr)
        .map_err(windows_err_to_cpal_err::<BuildStreamError>)?;
    let matches = format_from_waveformatex_ptr(mix.0, client).is_some_and(|native| {
        native.channels() == config.channels
            && native.sample_rate() == config.sample_rate
            && native.sample_format() == sample_format
    });
    Ok(matches.then_some(mix))
}

pub(super) unsafe fn require_supported_input_format(
    client: &Audio::IAudioClient,
    format: *const Audio::WAVEFORMATEX,
) -> Result<(), BuildStreamError> {
    let mut closest = ptr::null_mut();
    let result = client.IsFormatSupported(
        Audio::AUDCLNT_SHAREMODE_SHARED,
        format,
        Some(&mut closest),
    );
    if !closest.is_null() {
        Com::CoTaskMemFree(Some(closest.cast()));
    }
    if result.is_err() {
        // Retain the numeric backend failure, without driver or device text.
        return Err(BackendSpecificError {
            description: format!("IsFormatSupported HRESULT=0x{:08X}", result.0 as u32),
        }
        .into());
    }
    if result == Foundation::S_FALSE {
        return Err(BuildStreamError::StreamConfigNotSupported);
    }
    Ok(())
}
