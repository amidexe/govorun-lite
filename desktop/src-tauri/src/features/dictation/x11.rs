use govorun_os_runtime::keyboard::{
    assignment, linux_keys, Action, Binding, Event, Platform, Target,
};
use gtk::{gdk, prelude::*};
use std::sync::{Arc, Mutex};
use std::time::Instant;
use tauri::{AppHandle, Manager, WebviewWindow};
use tauri_plugin_global_shortcut::{GlobalShortcutExt, Modifiers, Shortcut, ShortcutState};

const UNAVAILABLE: &str = "hotkeys_unavailable";
const INVALID: &str = "hotkeys_invalid_binding";
const CONFLICT: &str = "hotkeys_shortcut_taken";
type Sink<T> = Arc<dyn Fn(T) + Send + Sync>;
type Route = (Target, RouteKey);

#[derive(Clone, Copy, PartialEq, Eq)]
enum RouteKey {
    Shortcut(Shortcut),
    RightAlt,
}

pub fn install_global_shortcuts(app: &AppHandle) -> tauri::Result<()> {
    app.manage(Assignment::new());
    app.plugin(tauri_plugin_global_shortcut::Builder::new().build())
}

fn shortcut(binding: Binding) -> Result<Shortcut, &'static str> {
    let name = binding.key.ok_or(INVALID)?.to_string();
    let name = match name.as_str() {
        "Return" => "Enter",
        "Delete" => "Backspace",
        "ForwardDelete" => "Delete",
        "PlayPause" => "MediaPlay",
        "Stop" => "MediaStop",
        "PrevTrack" => "MediaTrackPrevious",
        "NextTrack" => "MediaTrackNext",
        "KeypadPlus" => "NumpadAdd",
        "KeypadMinus" => "NumpadSubtract",
        name => name,
    };
    let name = name.replace("Keypad", "Numpad");
    let key = name.parse::<Shortcut>().map_err(|_| INVALID)?.key;
    let mask = assignment::mask(binding.modifiers);
    let modifiers = [
        (1, Modifiers::CONTROL),
        (2, Modifiers::SHIFT),
        (4, Modifiers::ALT),
        (8, Modifiers::SUPER),
    ]
    .into_iter()
    .filter(|(bit, _)| mask & bit != 0)
    .fold(Modifiers::empty(), |value, (_, modifier)| value | modifier);
    Ok(Shortcut::new(Some(modifiers), key))
}

struct Routes {
    registered: Vec<Route>,
    held: Option<Route>,
}
struct Events {
    routes: Mutex<Routes>,
    sink: Sink<Event>,
    origin: Instant,
}
impl Events {
    fn send(&self, target: Target, action: Action) {
        (self.sink)(Event {
            target,
            action,
            at_nanos: self.origin.elapsed().as_nanos().min(u64::MAX as u128) as u64,
        });
    }

    fn key(&self, key: RouteKey, action: Action) {
        let Ok(mut routes) = self.routes.lock() else {
            return;
        };
        let Some(&route @ (target, _)) = routes.registered.iter().find(|route| route.1 == key) else {
            return;
        };
        match (target, action) {
            (Target::Cancel, Action::Press) => self.send(target, Action::Press),
            (Target::Cancel, _) => {}
            (_, Action::Press) if routes.held.is_none() => {
                routes.held = Some(route);
                self.send(target, Action::Press);
            }
            (_, Action::Release | Action::Abort) if routes.held == Some(route) => {
                routes.held = None;
                self.send(target, action);
            }
            _ => {}
        }
    }

    fn update(&self, registered: Vec<Route>) {
        if let Ok(mut routes) = self.routes.lock() {
            if let Some((target, _)) = routes.held.filter(|held| !registered.contains(held)) {
                routes.held = None;
                self.send(target, Action::Abort);
            }
            routes.registered = registered;
        }
    }
}

#[derive(Default)]
struct State {
    configured: Vec<Route>,
    installed: Vec<Shortcut>,
    right_alt: Option<linux_keys::RightAlt>,
    assigning: bool,
    cancel_enabled: bool,
}

pub(super) struct Hook {
    app: AppHandle,
    state: Mutex<State>,
    events: Arc<Events>,
}
impl Hook {
    pub fn start(
        app: AppHandle,
        bindings: Vec<(Target, Binding)>,
        origin: Instant,
        sink: Sink<Event>,
    ) -> Result<Self, &'static str> {
        let hook = Self {
            app,
            state: Mutex::new(State::default()),
            events: Arc::new(Events {
                routes: Mutex::new(Routes {
                    registered: Vec::new(),
                    held: None,
                }),
                sink,
                origin,
            }),
        };
        hook.replace(bindings)?;
        Ok(hook)
    }

    fn apply(&self, state: &mut State, next: Vec<Route>) -> Result<(), &'static str> {
        let plugin = self.app.global_shortcut();
        let use_right_alt = next.iter().any(|route| route.1 == RouteKey::RightAlt);
        let new_right_alt = if use_right_alt && state.right_alt.is_none() {
            let events = self.events.clone();
            Some(linux_keys::RightAlt::start(move |action| {
                events.key(RouteKey::RightAlt, action);
            })?)
        } else {
            None
        };
        let shortcuts: Vec<_> = next
            .iter()
            .filter_map(|&(_, key)| match key {
                RouteKey::Shortcut(shortcut) => Some(shortcut),
                RouteKey::RightAlt => None,
            })
            .collect();
        let mut added = Vec::new();
        for &shortcut in &shortcuts {
            if state.installed.contains(&shortcut) {
                continue;
            }
            let events = self.events.clone();
            if let Err(error) = plugin.on_shortcut(shortcut, move |_, key, event| {
                let action = match event.state {
                    ShortcutState::Pressed => Action::Press,
                    ShortcutState::Released => Action::Release,
                };
                events.key(RouteKey::Shortcut(*key), action);
            }) {
                for shortcut in added {
                    let _ = plugin.unregister(shortcut);
                }
                return Err(match error {
                    tauri_plugin_global_shortcut::Error::GlobalHotkey(message)
                        if message.contains("already registered") =>
                    {
                        CONFLICT
                    }
                    tauri_plugin_global_shortcut::Error::GlobalHotkey(_) => INVALID,
                    _ => UNAVAILABLE,
                });
            }
            added.push(shortcut);
        }
        let removed = state
            .installed
            .iter()
            .copied()
            .filter(|shortcut| !shortcuts.contains(shortcut));
        for shortcut in removed {
            if plugin.unregister(shortcut).is_err() {
                for shortcut in added {
                    let _ = plugin.unregister(shortcut);
                }
                return Err(UNAVAILABLE);
            }
        }
        state.installed = shortcuts;
        self.events.update(next);
        if !use_right_alt {
            state.right_alt = None;
        } else if let Some(new_right_alt) = new_right_alt {
            state.right_alt = Some(new_right_alt);
        }
        Ok(())
    }

    fn sync(&self, state: &mut State, configured: &[Route]) -> Result<(), &'static str> {
        let next = if state.assigning {
            Vec::new()
        } else {
            configured
                .iter()
                .copied()
                .filter(|(target, _)| *target != Target::Cancel)
                .collect()
        };
        let cancel = configured
            .iter()
            .copied()
            .find(|(target, _)| *target == Target::Cancel);
        if state.cancel_enabled && !state.assigning {
            if let Some(cancel) = cancel {
                let mut with_cancel = next.clone();
                with_cancel.push(cancel);
                // The desktop may own Escape. Keep the dictation chords in that case.
                match self.apply(state, with_cancel) {
                    Err(CONFLICT) => {}
                    result => return result,
                }
            }
        }
        self.apply(state, next)
    }

    pub fn replace(&self, bindings: Vec<(Target, Binding)>) -> Result<(), &'static str> {
        let configured = bindings
            .into_iter()
            .map(|(target, binding)| {
                let route = if linux_keys::is_right_alt(binding) {
                    RouteKey::RightAlt
                } else {
                    RouteKey::Shortcut(shortcut(binding)?)
                };
                Ok((target, route))
            })
            .collect::<Result<Vec<_>, &'static str>>()?;
        let mut state = self.state.lock().map_err(|_| UNAVAILABLE)?;
        self.sync(&mut state, &configured)?;
        state.configured = configured;
        Ok(())
    }

    pub fn registered(&self) -> bool {
        self.events.routes.lock().is_ok_and(|routes| {
            routes
                .registered
                .iter()
                .any(|(target, _)| *target == Target::Dictation)
        })
    }

    pub fn set_cancel_enabled(&self, enabled: bool) {
        if let Ok(mut state) = self.state.lock() {
            if state.cancel_enabled != enabled {
                state.cancel_enabled = enabled;
                let configured = state.configured.clone();
                let _ = self.sync(&mut state, &configured);
            }
        }
    }

    pub fn capture(
        &self,
        id: String,
        focus: SinkFocus,
        sink: Sink<assignment::CaptureEvent>,
    ) -> Result<(), &'static str> {
        if !focus() {
            return Err("hotkeys_capture_unfocused");
        }
        let mut state = self.state.lock().map_err(|_| UNAVAILABLE)?;
        self.apply(&mut state, Vec::new())?;
        let result = self.app.state::<Assignment>().start(id, focus, sink);
        state.assigning = result.is_ok();
        if result.is_err() {
            let configured = state.configured.clone();
            self.sync(&mut state, &configured)?;
        }
        result
    }

    pub fn stop_capture(&self, id: &str) -> Result<(), &'static str> {
        let mut state = self.state.lock().map_err(|_| UNAVAILABLE)?;
        if self.app.state::<Assignment>().stop(id)? {
            state.assigning = false;
            let configured = state.configured.clone();
            self.sync(&mut state, &configured)?;
        }
        Ok(())
    }
}
impl Drop for Hook {
    fn drop(&mut self) {
        if let Ok(mut state) = self.state.lock() {
            let _ = self.apply(&mut state, Vec::new());
        }
    }
}

type SinkFocus = Arc<dyn Fn() -> bool + Send + Sync>;
struct Capture {
    keys: assignment::Capture,
    owner: Option<(String, SinkFocus, Sink<assignment::CaptureEvent>)>,
}
struct Assignment {
    capture: Mutex<Capture>,
    right_alt: Option<u16>,
}
impl Assignment {
    fn new() -> Self {
        Self {
            capture: Mutex::new(Capture {
                keys: assignment::Capture::new(Platform::Windows),
                owner: None,
            }),
            right_alt: linux_keys::right_alt_keycode().map(u16::from),
        }
    }

    fn start(
        &self,
        id: String,
        focus: SinkFocus,
        sink: Sink<assignment::CaptureEvent>,
    ) -> Result<(), &'static str> {
        if !focus() {
            return Err("hotkeys_capture_unfocused");
        }
        let mut capture = self.capture.lock().map_err(|_| UNAVAILABLE)?;
        capture.keys.start(id.clone())?;
        capture.owner = Some((id, focus, sink));
        Ok(())
    }

    fn stop(&self, id: &str) -> Result<bool, &'static str> {
        let mut capture = self.capture.lock().map_err(|_| UNAVAILABLE)?;
        if capture
            .owner
            .as_ref()
            .is_some_and(|(active, _, _)| active == id)
        {
            capture.keys.recover();
            capture.owner = None;
            return Ok(true);
        }
        Ok(false)
    }

    fn event(
        &self,
        window: &impl IsA<gtk::Widget>,
        event: &gdk::EventKey,
        down: bool,
    ) -> gtk::glib::Propagation {
        use gtk::glib::Propagation::{Proceed, Stop};
        let Ok(mut capture) = self.capture.lock() else {
            return Proceed;
        };
        let Some((_, focus, sink)) = &capture.owner else {
            return Proceed;
        };
        if !focus() {
            return Proceed;
        }
        let sink = sink.clone();
        let hardware_code = event.hardware_keycode();
        let code = if Some(hardware_code) == self.right_alt {
            Some(linux_keys::RIGHT_ALT)
        } else {
            gdk::Keymap::for_display(&window.display())
                .and_then(|map| {
                    map.entries_for_keycode(u32::from(hardware_code))
                        .into_iter()
                        .find_map(|(_, symbol)| linux_keys::logical(symbol))
                })
                .or_else(|| linux_keys::logical(*event.keyval()))
        };
        let Some(code) = code else { return Stop };
        let mask = [
            (1, gdk::ModifierType::CONTROL_MASK),
            (2, gdk::ModifierType::SHIFT_MASK),
            (4, gdk::ModifierType::MOD1_MASK),
            (
                8,
                gdk::ModifierType::SUPER_MASK | gdk::ModifierType::MOD4_MASK,
            ),
        ]
        .into_iter()
        .filter(|(_, group)| event.state().intersects(*group))
        .fold(0, |mask, (bit, _)| mask | bit);
        let packet = linux_keys::capture(&mut capture.keys, code, mask, down);
        if let Some(event) = packet.event {
            sink(event);
        }
        Stop
    }
}

pub fn connect_assignment(window: &WebviewWindow) {
    if !govorun_os_runtime::keyboard::permission_ready() {
        return;
    }
    if let Ok(gtk_window) = window.gtk_window() {
        let app = window.app_handle().clone();
        gtk_window.connect_key_press_event(move |window, event| {
            app.state::<Assignment>().event(window, event, true)
        });
        let app = window.app_handle().clone();
        gtk_window.connect_key_release_event(move |window, event| {
            app.state::<Assignment>().event(window, event, false)
        });
    }
}
