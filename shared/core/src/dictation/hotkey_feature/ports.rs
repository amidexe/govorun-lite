use super::{Hotkeys, State};
use crate::agent::{Cancellation, Capability, Request};
use govorun_core::{hotkeys::{settings, workflow::Assignment}, DocumentStore, StoreError};
use serde_json::{json, Value};
use std::{sync::Arc, time::Duration};

pub(super) fn storage_error(error: StoreError) -> &'static str {
    match error {
        StoreError::Invalid => "hotkeys_storage_invalid",
        StoreError::Conflict => "hotkeys_storage_conflict",
        StoreError::Unavailable => "hotkeys_storage_unavailable",
    }
}
impl Hotkeys {
    /// Windows hotkey facts show the push-to-talk mode, which belongs to recording:
    /// since 2.1.110 each document has its own copy of settings.json, so the mode is
    /// read from its owner. Unreadable recording settings keep the hotkeys' own copy.
    pub(super) async fn facts_storage(&self, storage: &Value) -> Value {
        if storage["source"] != "windows" {
            return storage.clone();
        }
        let Ok(Some(recording)) = self.store.read_document("recording.document".into()).await else {
            return storage.clone();
        };
        let mode = recording.value["values"].as_str()
            .and_then(|raw| serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')).ok())
            .and_then(|values| values.as_object()?.iter()
                .find(|(key, _)| key.eq_ignore_ascii_case("pushToTalk")).map(|(_, value)| value.clone()));
        let Some(mut values) = storage["values"].as_str()
            .and_then(|raw| serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')).ok())
            .filter(Value::is_object) else {
            return storage.clone();
        };
        let fields = values.as_object_mut().expect("object");
        fields.retain(|key, _| !key.eq_ignore_ascii_case("pushToTalk"));
        if let Some(mode) = mode {
            fields.insert("pushToTalk".into(), mode);
        }
        json!({"source":"windows","values":values.to_string()})
    }
    pub(super) async fn call(&self, method: &str, params: Value) -> Result<Value, &'static str> {
        let physical = self.physical.read().map_err(|_| "hotkeys_unavailable")?.clone();
        if let Some(ports) = physical { return ports.invoke(method, params).await; }
        self.agent.call(Request { capability: Capability::named(method)?, params }, Duration::from_secs(20), &Cancellation::default()).await
    }
    pub(super) async fn read_facts(&self, value: &Value) -> Result<govorun_core::hotkeys::Facts, &'static str> {
        let facts = serde_json::from_value::<govorun_core::hotkeys::Facts>(
            self.call("hotkeys.localFacts", json!({"storage":self.facts_storage(value).await})).await?,
        ).map_err(|_| "hotkeys_invalid_facts")?.normalized();
        if !facts.checked() { return Err("hotkeys_invalid_facts"); }
        Ok(facts)
    }
    pub(super) async fn effect(&self, params: Value) -> Result<(), &'static str> {
        let reply = self.call("hotkeys.localEffect", params).await?;
        if reply == json!({"accepted":true}) { Ok(()) } else { Err("hotkeys_effect_failed") }
    }
    pub(super) async fn configure(&self, state: &State) -> Result<(), &'static str> {
        self.configure_facts(&state.facts).await
    }
    async fn configure_facts(&self, facts: &govorun_core::hotkeys::Facts) -> Result<(), &'static str> {
        self.effect(json!({"action":"configure","dictation":facts.dictation.raw,
            "plain":facts.effective_plain().map(|g|g.raw.clone()),"cancel":facts.cancel.raw})).await
    }
    pub(super) async fn save(&self, state: &mut State, change: Assignment) -> Result<(), &'static str> {
        let old_id = state.flow.capture().map(|v|v.id.clone());
        let result = async {
            if let Some(id) = &old_id { self.effect(json!({"action":"stop","captureID":id})).await?; }
            let next = if change.reset { settings::reset(&state.document.value, change.target, change.gesture.as_ref())? }
                else { settings::assign(&state.document.value, change.target, change.gesture.as_ref())? };
            // X11 may reject a chord already owned by another application.
            // Reserve the new binding before making the document permanent.
            let reserved = if self.registration == super::RegistrationOrder::BeforeSave {
                let facts = self.read_facts(&next).await?;
                self.configure_facts(&facts).await?;
                Some(facts)
            } else { None };
            let written = if next == state.document.value { Ok(state.document.clone()) } else {
                self.store.write_document(settings::KEY.into(), Some(state.document.revision.clone()), next.clone()).await.map_err(storage_error)
            };
            let written = match written {
                Ok(written) if written.value == next => written,
                failed => {
                    if reserved.is_some() { self.configure(state).await?; }
                    return Err(failed.err().unwrap_or("hotkeys_storage_invalid"));
                }
            };
            let already_configured = reserved.is_some();
            let facts = match reserved {
                Some(facts) => facts,
                None => self.read_facts(&written.value).await?,
            };
            state.document = written; state.facts = facts;
            if already_configured { Ok(()) } else { self.configure(state).await }
        }.await;
        state.flow.saved(result.is_ok());
        result
    }
    pub(super) fn schedule_expiry(self: &Arc<Self>, id: String, deadline: u64) {
        let owner = Arc::downgrade(self);
        let deadline = self.started + Duration::from_millis(deadline);
        tokio::spawn(async move {
            tokio::time::sleep_until(deadline).await;
            let Some(owner) = owner.upgrade() else { return; };
            let mut state = owner.serial.lock().await;
            let Some(state) = state.as_mut() else { return; };
            if state.flow.expire(&id, owner.now()) {
                let _ = owner.effect(json!({"action":"stop","captureID":id})).await;
                owner.publish(state);
            }
        });
    }
}
