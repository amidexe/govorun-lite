use crate::keyboard::Action;
use std::{
    os::fd::AsRawFd,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    thread::{self, JoinHandle},
};
use x11rb::{
    connection::Connection,
    errors::ReplyError,
    protocol::{
        xkb::{self, ConnectionExt as _},
        xproto::{ConnectionExt as _, GrabMode, Keycode, ModMask, Window},
        ErrorKind, Event,
    },
    rust_connection::RustConnection,
};

const UNAVAILABLE: &str = "hotkeys_unavailable";

fn keycode(conn: &RustConnection) -> Option<Keycode> {
    if !conn.xkb_use_extension(1, 0).ok()?.reply().ok()?.supported {
        return None;
    }
    let names = conn
        .xkb_get_names(xkb::ID::USE_CORE_KBD.into(), xkb::NameDetail::KEY_NAMES)
        .ok()?
        .reply()
        .ok()?;
    // The physical key keeps this name when its symbol is Alt_R or AltGr.
    let offset = names
        .value_list
        .key_names?
        .iter()
        .position(|key| key.name == *b"RALT")?;
    names.first_key.checked_add(offset.try_into().ok()?)
}

pub fn right_alt_keycode() -> Option<Keycode> {
    keycode(&RustConnection::connect(None).ok()?.0)
}

pub struct RightAlt {
    stop: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
}

impl RightAlt {
    pub fn start(send: impl Fn(Action) + Send + 'static) -> Result<Self, &'static str> {
        let (conn, screen) = RustConnection::connect(None).map_err(|_| UNAVAILABLE)?;
        let code = keycode(&conn).ok_or("hotkeys_invalid_binding")?;
        let root = conn.setup().roots[screen].root;
        // Match the existing X11 hotkey backend with Caps Lock and Num Lock.
        for mask in [
            ModMask::default(),
            ModMask::LOCK,
            ModMask::M2,
            ModMask::LOCK | ModMask::M2,
        ] {
            conn.grab_key(false, root, mask, code, GrabMode::ASYNC, GrabMode::SYNC)
                .map_err(|_| UNAVAILABLE)?
                .check()
                .map_err(|error| match error {
                    ReplyError::X11Error(error) if error.error_kind == ErrorKind::Access => {
                        "hotkeys_shortcut_taken"
                    }
                    _ => UNAVAILABLE,
                })?;
        }
        let stop = Arc::new(AtomicBool::new(false));
        let running = stop.clone();
        let worker = thread::Builder::new()
            .name("Govorun right Alt".into())
            .spawn(move || {
                let mut held = false;
                let result = observe(&conn, root, code, &running, &send, &mut held);
                if result.is_err() && held {
                    send(Action::Abort);
                }
            })
            .map_err(|_| UNAVAILABLE)?;
        Ok(Self {
            stop,
            worker: Some(worker),
        })
    }
}

impl Drop for RightAlt {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

fn observe(
    conn: &RustConnection,
    root: Window,
    code: Keycode,
    stop: &AtomicBool,
    send: &impl Fn(Action),
    held: &mut bool,
) -> Result<(), ()> {
    let mut fd = libc::pollfd {
        fd: conn.stream().as_raw_fd(),
        events: libc::POLLIN,
        revents: 0,
    };
    while !stop.load(Ordering::Acquire) {
        while let Some(event) = conn.poll_for_event().map_err(|_| ())? {
            if let Event::KeyPress(event) = event {
                if event.detail != code || event.event != root {
                    continue;
                }
                // Release the active grab so other keys and shortcuts can pass.
                conn.ungrab_keyboard(event.time).map_err(|_| ())?;
                conn.flush().map_err(|_| ())?;
                if !*held {
                    *held = true;
                    send(Action::Press);
                }
            }
        }
        // Query just the bound key while held, since release goes to the focused app.
        if *held {
            let keys = conn
                .query_keymap()
                .map_err(|_| ())?
                .reply()
                .map_err(|_| ())?
                .keys;
            if keys[usize::from(code / 8)] & (1 << (code % 8)) == 0 {
                *held = false;
                send(Action::Release);
            }
        }
        // The socket wakes immediately for the next press. The timeout bounds
        // release detection and lets Drop close the X connection.
        let ready = unsafe { libc::poll(&mut fd, 1, if *held { 10 } else { 40 }) };
        if ready < 0 && std::io::Error::last_os_error().kind() != std::io::ErrorKind::Interrupted {
            return Err(());
        }
    }
    Ok(())
}
