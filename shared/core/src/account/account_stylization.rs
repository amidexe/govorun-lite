//! Private native callers share the same restored account and protected vault.
//! Renderer commands cannot invoke this path or receive a pass/raw-text reply.
use super::AccountHost;
use crate::{
    agent::{storage::AgentStore, AgentClient},
    features::stylization::Stylization,
};
use govorun_core::{
    style_pass_vault::{format::Format, Repository, VaultStore},
    stylization::Gateway,
    Error,
};
use std::sync::Arc;

impl AccountHost {
    pub(super) fn initialize_stylization(&self, agent: AgentClient) -> Result<(), &'static str> {
        let network = self.network.get().ok_or("account_invalid_configuration")?;
        let gateway = (network.gateway)()?;
        self.initialize_stylization_with_ports(
            Arc::new(AgentStore::new(agent)),
            network.format,
            gateway,
            Arc::new(|| {
                std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .unwrap_or_default()
                    .as_millis() as u64
            }),
        )
    }
    pub fn initialize_stylization_with_ports(
        &self,
        store: Arc<dyn VaultStore>,
        format: Format,
        gateway: Arc<dyn Gateway>,
        clock: crate::features::stylization::Clock,
    ) -> Result<(), &'static str> {
        let core = self
            .core
            .get()
            .ok_or("account_storage_unavailable")?
            .clone();
        let owner = Stylization::new(
            core.clone(),
            Arc::new(Repository::new(Arc::new(crate::style_pass_vault::SessionStore::new(store, format)), format)),
            gateway,
            clock,
        );
        let documents=Arc::downgrade(&self.documents_owner()?);
        let ports=Arc::downgrade(self.document_ports.get().ok_or("documents_unavailable")?);
        owner.attach_statistics(Arc::new(move |epoch,failed,slow,source| {
            let core=core.clone(); let documents=documents.clone(); let ports=ports.clone();
            Box::pin(async move {
                let profile=core.profile();
                if core.current(epoch).is_err() {return;}
                let Some(profile)=profile else {return;};
                if let Some(documents)=documents.upgrade() {
                    if let Err(code)=documents.record_style_processing(profile.id().to_owned(),failed,slow,source).await {
                        if let Some(ports)=ports.upgrade() {(ports.diagnostics())("stats_sync_failed",code.into());}
                    }
                }
            })
        })).map_err(|error| error.code())?;
        self.stylization
            .set(owner.clone())
            .map_err(|_| "stylization_already_initialized")?;
        self.billing
            .get()
            .ok_or("billing_unavailable")?
            .attach_stylization(owner.clone())?;
        self.document_ports
            .get()
            .ok_or("documents_unavailable")?
            .attach_stylization(owner)
            .map_err(|error| error.code())
    }
    pub async fn start_stylization(self: &Arc<Self>) -> Result<(), &'static str> {
        let ports = self.document_ports.get().ok_or("documents_unavailable")?;
        let owner = self.stylization.get().ok_or("styles_unavailable")?;
        // Read the durable selection first; unknown configuration suspends work.
        let _ = ports.stylization_enabled().await;
        let initially_online = ports.network_available().await.unwrap_or(false);
        let weak = Arc::downgrade(ports);
        let enabled = Arc::new(move || {
            let weak = weak.clone();
            Box::pin(async move {
                let ports = weak.upgrade().ok_or(Error::SessionChanged)?;
                if !ports.network_available().await? {
                    return Ok(false);
                }
                ports.stylization_enabled().await
            })
                as govorun_core::Future<'static, govorun_core::Result<bool>>
        });
        let weak = Arc::downgrade(ports);
        let online = Arc::new(move || {
            let weak = weak.clone();
            Box::pin(async move {
                let Some(ports) = weak.upgrade() else {
                    return false;
                };
                let _ = ports.stylization_enabled().await;
                ports.network_available().await.unwrap_or(false)
            }) as govorun_core::Future<'static, bool>
        });
        let weak = Arc::downgrade(self);
        let changed = Arc::new(move |_| {
            let weak = weak.clone();
            tokio::spawn(async move {
                if let Some(host) = weak.upgrade() {
                    host.publish_documents(false).await;
                }
            });
        });
        owner
            .start_background(enabled, online, initially_online, changed)
            .map_err(|error| error.code())
    }
}
