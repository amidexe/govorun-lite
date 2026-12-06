#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    #[cfg(target_os = "macos")]
    if let Some(status) = govorun_os_runtime::insertion::run_helper(&std::env::args().collect::<Vec<_>>()) {
        std::process::exit(status);
    }
    // ggml's Metal residency keep-alive wakes every 5 ms for the whole session even
    // while nothing is recognized; recognition speed is the same without it, as on
    // macOS 14 where residency sets do not exist. Set before the engine loads.
    #[cfg(target_os = "macos")]
    std::env::set_var("GGML_METAL_NO_RESIDENCY", "1");
    #[cfg(target_os = "linux")]
    configure_webkit();
    govorun_desktop_host::run();
}

#[cfg(target_os = "linux")]
fn configure_webkit() {
    // Set before GTK spawns WebKit. This is separate from ASR acceleration.
    if std::env::var_os("WEBKIT_SKIA_ENABLE_CPU_RENDERING").is_none() {
        std::env::set_var("WEBKIT_SKIA_ENABLE_CPU_RENDERING", "1");
    }
    if std::env::var_os("WEBKIT_DISABLE_DMABUF_RENDERER").is_none()
        && std::env::var_os("WEBKIT_DMABUF_RENDERER_FORCE_SHM").is_none()
    {
        // These functions return the linked version without initializing GTK.
        let version = unsafe {
            (webkit2gtk_sys::webkit_get_major_version(), webkit2gtk_sys::webkit_get_minor_version())
        };
        let option = if version >= (2, 54) {
            "WEBKIT_DMABUF_RENDERER_FORCE_SHM"
        } else {
            "WEBKIT_DISABLE_DMABUF_RENDERER"
        };
        std::env::set_var(option, "1");
    }
}
