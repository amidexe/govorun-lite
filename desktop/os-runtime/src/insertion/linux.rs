//! X11 insertion is confined to the original focused window and restores the
//! selection only while this transaction still owns it.
mod selection;
mod wayland;
use super::{Outcome, Port};
use std::{
    thread,
    time::{Duration, Instant},
};
use x11rb::{
    connection::Connection,
    protocol::{xproto::*, xtest},
    rust_connection::RustConnection,
    CURRENT_TIME,
};

const UNAVAILABLE: &str = "insertion_unavailable";
const SHIFT_L: Keysym = 0xffe1;
const INSERT: Keysym = 0xff63;

fn is_wayland() -> bool {
    std::env::var("XDG_SESSION_TYPE").as_deref() == Ok("wayland")
        || std::env::var_os("WAYLAND_DISPLAY").is_some_and(|display| !display.is_empty())
}

fn connection() -> Option<(RustConnection, usize)> {
    if is_wayland() {
        return None;
    }
    x11rb::connect(None).ok()
}

fn focus(conn: &RustConnection) -> Option<Window> {
    let window = conn.get_input_focus().ok()?.reply().ok()?.focus;
    (window > 1).then_some(window)
}

#[derive(Clone)]
pub struct Target(TargetKind);

#[derive(Clone)]
enum TargetKind {
    X11(Option<Window>),
    Wayland(Option<wayland::Target>),
}
impl Target {
    pub fn capture() -> Self {
        if is_wayland() {
            Self(TargetKind::Wayland(wayland::Target::capture()))
        } else {
            Self(TargetKind::X11(
                connection().and_then(|(conn, _)| focus(&conn)),
            ))
        }
    }
    pub fn application(&self) -> Option<String> {
        None
    }
}

pub struct Snapshot {
    clipboard: selection::Snapshot,
    primary: selection::Snapshot,
}

pub struct Linux {
    clipboard: Option<selection::Selection>,
    primary: Option<selection::Selection>,
    pressed: [bool; 2],
}
impl Linux {
    pub fn new() -> Result<Self, &'static str> {
        Ok(Self {
            clipboard: None,
            primary: None,
            pressed: [false; 2],
        })
    }
}

fn keysym(conn: &RustConnection, symbol: Keysym) -> Option<Keycode> {
    let setup = conn.setup();
    let first = setup.min_keycode;
    let reply = conn
        .get_keyboard_mapping(first, setup.max_keycode.checked_sub(first)?.checked_add(1)?)
        .ok()?
        .reply()
        .ok()?;
    let width = usize::from(reply.keysyms_per_keycode);
    if width == 0 {
        return None;
    }
    let index = reply
        .keysyms
        .chunks_exact(width)
        .position(|row| row.contains(&symbol))?;
    first.checked_add(u8::try_from(index).ok()?)
}

fn send(conn: &RustConnection, key: Keycode, pressed: bool) -> bool {
    let kind = if pressed {
        KEY_PRESS_EVENT
    } else {
        KEY_RELEASE_EVENT
    };
    xtest::ConnectionExt::xtest_fake_input(conn, kind, key, CURRENT_TIME, 0, 0, 0, 0)
        .is_ok_and(|cookie| cookie.check().is_ok())
}

impl Port for Linux {
    type Snapshot = Snapshot;
    type Target = Target;
    type Keys = [Keycode; 2];
    type Revision = [Window; 2];

    fn wait_for_input_release(
        &mut self,
        target: &Target,
        cancelled: &dyn Fn() -> bool,
    ) -> Result<(), &'static str> {
        let TargetKind::X11(Some(window)) = &target.0 else {
            return Err("insertion_target_changed");
        };
        let (conn, _) = connection().ok_or(UNAVAILABLE)?;
        let mapping = conn
            .get_modifier_mapping()
            .ok()
            .and_then(|reply| reply.reply().ok())
            .ok_or(UNAVAILABLE)?;
        let paste = keysym(&conn, INSERT).ok_or(UNAVAILABLE)?;
        let pressed = |key: Keycode, keys: &[u8; 32]| {
            key != 0 && keys[usize::from(key) / 8] & (1 << (key % 8)) != 0
        };
        let deadline = Instant::now() + Duration::from_secs(1);
        loop {
            if cancelled() {
                return Err("insertion_cancelled");
            }
            if focus(&conn) != Some(*window) {
                return Err("insertion_target_changed");
            }
            let keys = conn
                .query_keymap()
                .ok()
                .and_then(|reply| reply.reply().ok())
                .ok_or(UNAVAILABLE)?
                .keys;
            if !pressed(paste, &keys) && !mapping.keycodes.iter().any(|key| pressed(*key, &keys)) {
                return Ok(());
            }
            if Instant::now() >= deadline {
                return Err("insertion_keys_held");
            }
            thread::sleep(Duration::from_millis(12));
        }
    }

    fn insert_directly(
        &mut self,
        text: &str,
        target: &Target,
        keep_clipboard: bool,
        cancelled: &dyn Fn() -> bool,
    ) -> Option<Outcome> {
        let TargetKind::Wayland(target) = &target.0 else {
            return None;
        };
        let result = target
            .as_ref()
            .ok_or(UNAVAILABLE)
            .and_then(|target| target.insert(text, cancelled));
        #[cfg(feature = "clipboard")]
        if result.is_ok() && keep_clipboard && !cancelled() {
            let _ = crate::clipboard::copy(text);
        }
        #[cfg(not(feature = "clipboard"))]
        let _ = keep_clipboard;
        Some(Outcome {
            sent: result.is_ok(),
            restored: false,
            failure: result.err(),
        })
    }

    fn capture(&mut self) -> Result<Self::Snapshot, &'static str> {
        let (conn, screen) = connection().ok_or(UNAVAILABLE)?;
        let clipboard = selection::clipboard(&conn).ok_or(UNAVAILABLE)?;
        Ok(Snapshot {
            clipboard: selection::capture(&conn, screen, clipboard)?,
            primary: selection::capture(&conn, screen, AtomEnum::PRIMARY.into())?,
        })
    }
    fn keys(&mut self) -> Result<Self::Keys, &'static str> {
        let (conn, _) = connection().ok_or(UNAVAILABLE)?;
        Ok([
            keysym(&conn, SHIFT_L).ok_or(UNAVAILABLE)?,
            keysym(&conn, INSERT).ok_or(UNAVAILABLE)?,
        ])
    }
    fn write(
        &mut self,
        saved: &Self::Snapshot,
        text: &str,
    ) -> Result<Self::Revision, &'static str> {
        let (conn, _) = connection().ok_or(UNAVAILABLE)?;
        let values = selection::text(&conn, text).ok_or("clipboard_write_failed")?;
        let clipboard = saved.clipboard.replace(values.clone())?;
        let clipboard_revision = clipboard.window;
        self.clipboard = Some(clipboard);
        match saved.primary.replace(values) {
            Ok(primary) => {
                let revision = [clipboard_revision, primary.window];
                self.primary = Some(primary);
                Ok(revision)
            }
            Err(error) => {
                saved
                    .clipboard
                    .restore(&mut self.clipboard, clipboard_revision)?;
                Err(error)
            }
        }
    }
    fn revision(&self) -> Self::Revision {
        connection()
            .and_then(|(conn, _)| {
                Some([
                    selection::owner(&conn, selection::clipboard(&conn)?)?,
                    selection::owner(&conn, AtomEnum::PRIMARY.into())?,
                ])
            })
            .unwrap_or([u32::MAX; 2])
    }
    fn admissible(&self, target: &Target) -> bool {
        matches!(&target.0, TargetKind::X11(Some(window)) if connection().and_then(|(conn, _)| focus(&conn)) == Some(*window))
    }
    fn target(&mut self, target: &Target, cancelled: &dyn Fn() -> bool) -> bool {
        !cancelled() && self.admissible(target)
    }
    fn press(&mut self, keys: &Self::Keys) -> bool {
        let Some((conn, _)) = connection() else {
            return false;
        };
        let Some(state) = conn
            .query_keymap()
            .ok()
            .and_then(|reply| reply.reply().ok())
        else {
            return false;
        };
        if keys
            .iter()
            .any(|key| state.keys[usize::from(*key) / 8] & (1 << (*key % 8)) != 0)
        {
            return false;
        }
        for (index, key) in keys.iter().enumerate() {
            self.pressed[index] = send(&conn, *key, true);
            if !self.pressed[index] {
                return false;
            }
        }
        true
    }
    fn release(&mut self, keys: &Self::Keys, _: bool) -> bool {
        let Some((conn, _)) = connection() else {
            return false;
        };
        let mut released = true;
        for (index, key) in keys.iter().enumerate().rev() {
            if std::mem::take(&mut self.pressed[index]) {
                released &= send(&conn, *key, false);
            }
        }
        released
    }
    fn restore(
        &mut self,
        saved: &Self::Snapshot,
        [clipboard, primary]: Self::Revision,
        keep_clipboard: bool,
    ) -> Result<bool, &'static str> {
        let restored_primary = saved.primary.restore(&mut self.primary, primary);
        if keep_clipboard {
            return restored_primary.map(|_| false);
        }
        let restored_clipboard = saved.clipboard.restore(&mut self.clipboard, clipboard);
        Ok(restored_primary? && restored_clipboard?)
    }
    fn wait(&mut self, duration: Duration) {
        thread::sleep(duration);
    }
}
