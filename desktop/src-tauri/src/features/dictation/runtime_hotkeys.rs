use super::{hook_registration, Command, Hook, Runtime};
#[cfg(target_os = "linux")]
use super::wayland;
use govorun_os_runtime::keyboard::{Binding, Target};
use std::sync::Arc;

impl Runtime {
    pub fn capture_keys(
        &self,
        id: String,
        focus: Arc<dyn Fn() -> bool + Send + Sync>,
        sink: Arc<dyn Fn(govorun_os_runtime::keyboard::assignment::CaptureEvent) + Send + Sync>,
    ) -> Result<(), &'static str> {
        if !govorun_os_runtime::keyboard::permission_ready() {
            return Err("hotkeys_permission_required");
        }
        if self.busy() {
            return Err("hotkeys_capture_unavailable");
        }
        self.hook
            .lock()
            .map_err(|_| "hotkeys_unavailable")?
            .hook
            .as_ref()
            .ok_or("hotkeys_unavailable")?
            .capture(
                id,
                focus,
                sink,
            )
    }
    pub fn stop_key_capture(&self, id: &str) -> Result<(), &'static str> {
        self.hook
            .lock()
            .map_err(|_| "hotkeys_unavailable")?
            .hook
            .as_ref()
            .ok_or("hotkeys_unavailable")?
            .stop_capture(id)
    }
    pub fn hook_ready(&self) -> bool {
        #[cfg(target_os = "linux")]
        if let Some(portal) = self.wayland.get() {
            return matches!(portal.status(), wayland::Status::Registered { .. });
        }
        self.hook
            .lock()
            .is_ok_and(|registration| {
                #[cfg(target_os = "linux")]
                { registration.hook.as_ref().is_some_and(Hook::registered) }
                #[cfg(not(target_os = "linux"))]
                { registration.hook.is_some() }
            })
            && govorun_os_runtime::keyboard::permission_ready()
    }

    #[cfg(target_os = "linux")]
    pub fn can_assign_hotkeys(&self) -> bool {
        self.hook.lock().is_ok_and(|registration| registration.hook.is_some())
            && govorun_os_runtime::keyboard::permission_ready()
    }

    #[cfg(target_os = "linux")]
    pub fn attach_wayland(&self, id: String, notify: Arc<dyn Fn() + Send + Sync>) {
        if wayland::session_is_wayland() {
            self.wayland.get_or_init(|| {
                let keys = self.send.clone();
                wayland::Portal::spawn(id, self.clock, Arc::new(move |event| {
                    let _ = keys.send(Command::Key(event));
                }), notify)
            });
        }
    }

    #[cfg(target_os = "linux")]
    pub fn wayland_shortcut(&self) -> Option<serde_json::Value> {
        self.wayland.get().and_then(|portal| serde_json::to_value(portal.status()).ok())
    }

    #[cfg(target_os = "linux")]
    pub fn enable_wayland_shortcut(&self) -> Result<(), &'static str> {
        self.wayland.get().ok_or("hotkeys_unavailable")?.request_shortcut()
    }
    fn register_bindings(
        &self,
        registration: &mut hook_registration::Registration<Vec<(Target, Binding)>, Hook>,
        bindings: Vec<(Target, Binding)>,
    ) -> Result<(), &'static str> {
        let keys = self.send.clone();
        let clock = self.clock;
        #[cfg(target_os = "linux")]
        let shortcut_app = self.app.clone();
        registration.configure(
            bindings,
            govorun_os_runtime::keyboard::permission_ready(),
            move |bindings| {
                Hook::start(
                    #[cfg(target_os = "linux")]
                    shortcut_app,
                    bindings.clone(),
                    clock,
                    Arc::new(move |event| {
                        let _ = keys.send(Command::Key(event));
                    }),
                )
            },
            |hook, bindings| hook.replace(bindings.clone()),
        )
    }
    pub fn refresh_hook(&self) -> Result<(), &'static str> {
        let mut registration = self.hook.lock().map_err(|_| "hotkeys_unavailable")?;
        let bindings = registration.bindings.clone();
        self.register_bindings(&mut registration, bindings)
    }
    pub fn configure_bindings(&self, bindings: Vec<(Target, Binding)>) -> Result<(), &'static str> {
        let mut registration = self.hook.lock().map_err(|_| "hotkeys_unavailable")?;
        self.register_bindings(&mut registration, bindings)
    }
}
