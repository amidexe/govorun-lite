use super::{Handler, State};
use gio::{glib, prelude::*};
use std::sync::{Arc, Mutex};

pub struct PathMonitor {
    state: Arc<State>,
    signal: Arc<Mutex<Option<glib::SignalHandlerId>>>,
}

impl PathMonitor {
    pub fn new() -> Result<Self, &'static str> {
        let state = Arc::new(State::default());
        let signal = Arc::new(Mutex::new(None));
        let observed = Arc::downgrade(&state);
        let slot = signal.clone();
        glib::MainContext::default().invoke(move || {
            let Some(state) = observed.upgrade() else {
                return;
            };
            let monitor = gio::NetworkMonitor::default();
            let id = monitor.connect_network_changed(move |_, available| {
                if let Some(state) = observed.upgrade() {
                    state.update(if available { 1 } else { 2 });
                }
            });
            state.update(if monitor.is_network_available() { 1 } else { 2 });
            *slot.lock().expect("GLib signal owner") = Some(id);
        });
        Ok(Self { state, signal })
    }

    pub fn available(&self) -> Option<bool> {
        self.state.available()
    }

    pub fn bind(&self, handler: Handler) -> Result<(), &'static str> {
        self.state.bind(handler)
    }
}

impl Drop for PathMonitor {
    fn drop(&mut self) {
        self.state.close();
        let signal = self.signal.clone();
        glib::MainContext::default().invoke(move || {
            if let Some(id) = signal.lock().expect("GLib signal owner").take() {
                gio::NetworkMonitor::default().disconnect(id);
            }
        });
    }
}
