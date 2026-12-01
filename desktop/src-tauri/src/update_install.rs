use crate::update_cancel::Cancellation;
use std::sync::Arc;
use tauri::{AppHandle, Manager};
use tauri_plugin_updater::Update;

pub struct Candidate {
    pub update: Update, pub bytes: Vec<u8>, pub model_free: bool, pub preserve_coreml: bool
}

pub async fn retain_model(app: &AppHandle, preserve_coreml: bool) -> bool {
    let paths = (|| {
        crate::model_store::application_paths(&app.path().resource_dir().ok()?,
            &app.path().local_data_dir().ok()?, &app.config().identifier).ok()
    })();
    let Some((bundled, root)) = paths else { return false; };
    tauri::async_runtime::spawn_blocking(move || {
        let Ok(models) = crate::model_store::PRODUCTION.retain(&bundled, &root) else { return false; };
        if preserve_coreml {
            #[cfg(all(target_os = "macos", feature = "gigaam-v4"))]
            return bundled.parent().is_some_and(|resources| crate::model_store::retain_coreml(resources, &models).is_ok());
            #[cfg(not(all(target_os = "macos", feature = "gigaam-v4")))]
            return false;
        }
        let _ = models;
        true
    }).await.unwrap_or(false)
}

pub fn public_key(identifier: &str) -> Result<String, &'static str> {
    let keys: serde_json::Value = serde_json::from_str(include_str!("../update-public-keys.json"))
        .map_err(|_| "updates_unavailable")?;
    let profile = if identifier == "com.govorun.app.testbackend" { "test" } else { "ordinary" };
    keys[profile].as_str().map(str::to_string).ok_or("updates_unavailable")
}


pub async fn prepare(app: &AppHandle, mut update: Update, cancel: Arc<Cancellation>, progress: impl Fn(u64, u64)) -> Result<Candidate, &'static str> {
    let mut model_free = update.raw_json.get("modelFreeDefault").and_then(serde_json::Value::as_bool).unwrap_or(false);
    let mut preserve_coreml = false;
    if update.raw_json.get("modelRevision").is_some() {
        let platform = format!("{}-{}", update.target, std::env::consts::ARCH);
        let specific = crate::update_asset::platform_compact(&update.raw_json, &platform);
        let expected = specific.map_or(&update.raw_json["modelRevision"], |item| &item["revision"]);
        let base = crate::model_store::PRODUCTION.identity();
        #[cfg(all(target_os = "macos", feature = "gigaam-v4"))]
        let revision = if specific.is_some() { crate::model_store::compact_mac_revision(&base) } else { base };
        #[cfg(not(all(target_os = "macos", feature = "gigaam-v4")))]
        let revision = base;
        let retained = expected.as_str() == Some(revision.as_str())
            && update.raw_json["forceFull"].as_bool() != Some(true)
            && retain_model(app, specific.is_some()).await;
        if cancel.requested() { return Err("updates_cancelled"); }
        if let Some(asset) = crate::update_asset::select(&update.raw_json, &platform,
                &revision, retained)? {
            update.download_url = asset.url; update.signature = asset.signature; model_free = asset.model_free;
            preserve_coreml = model_free && specific.is_some();
        }
    }
    let mut downloaded = 0u64;
    let download = update.download(|chunk, total| {
        downloaded = downloaded.saturating_add(chunk as u64);
        if let Some(total) = total.filter(|total| *total > 0) { progress(downloaded, total); }
    }, || {});
    let bytes = tokio::select! {
        biased;
        _ = cancel.wait() => return Err("updates_cancelled"),
        result = download => result.map_err(|_| "updates_download_failed")?,
    };
    Ok(Candidate { update, bytes, model_free, preserve_coreml })
}
