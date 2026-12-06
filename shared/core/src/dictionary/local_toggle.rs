use super::code;
use crate::DocumentStore;
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::Arc;
use tokio::sync::Mutex;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Edit {
    enabled: bool,
    revision: Option<String>,
}

pub(super) struct LocalToggle {
    store: Arc<dyn DocumentStore>,
    key: &'static str,
    state: Mutex<Option<(bool, Option<String>)>>,
}

impl LocalToggle {
    pub(super) fn new(store: Arc<dyn DocumentStore>, key: &'static str) -> Self {
        Self { store, key, state: Mutex::new(None) }
    }

    async fn read(&self, refresh: bool) -> Result<(bool, Option<String>), &'static str> {
        let mut state = self.state.lock().await;
        if !refresh {
            if let Some(value) = &*state { return Ok(value.clone()); }
        }
        let doc = self.store.read_document(self.key.into()).await.map_err(|e| code(e.into()))?;
        let value = match doc {
            Some(doc) => (doc.value["enabled"].as_bool().ok_or("dictionary_storage_invalid")?, Some(doc.revision)),
            None => (false, None),
        };
        *state = Some(value.clone());
        Ok(value)
    }

    pub(super) async fn enabled(&self) -> bool {
        self.read(false).await.is_ok_and(|(enabled, _)| enabled)
    }

    pub(super) async fn snapshot(&self) -> Result<Value, &'static str> {
        let (enabled, revision) = self.read(true).await?;
        Ok(json!({ "enabled": enabled, "revision": revision }))
    }

    pub(super) async fn set(&self, params: Value) -> Result<Value, &'static str> {
        let edit: Edit = serde_json::from_value(params).map_err(|_| "dictionary_invalid_request")?;
        let mut state = self.state.lock().await;
        let doc = self.store.write_document(self.key.into(), edit.revision, json!({ "enabled": edit.enabled }))
            .await.map_err(|e| code(e.into()))?;
        *state = Some((edit.enabled, Some(doc.revision.clone())));
        Ok(json!({ "enabled": edit.enabled, "revision": doc.revision }))
    }
}
