//! An X11 client owns the selection while serving the captured representations.
use std::{
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc,
    },
    thread::{self, JoinHandle},
    time::{Duration, Instant},
};
use x11rb::{
    connection::Connection,
    protocol::{xproto::*, Event},
    rust_connection::RustConnection,
    CURRENT_TIME, NONE,
};

const MAX_BYTES: usize = 8 * 1024 * 1024;
const MAX_TARGETS: usize = 64;
const CAPTURE_FAILED: &str = "clipboard_snapshot_unavailable";
const WRITE_FAILED: &str = "clipboard_write_failed";

pub(super) fn atom(conn: &RustConnection, name: &[u8]) -> Option<Atom> {
    conn.intern_atom(false, name)
        .ok()?
        .reply()
        .ok()
        .map(|reply| reply.atom)
}

pub(super) fn owner(conn: &RustConnection, selection: Atom) -> Option<Window> {
    conn.get_selection_owner(selection)
        .ok()?
        .reply()
        .ok()
        .map(|reply| reply.owner)
}

pub(super) fn clipboard(conn: &RustConnection) -> Option<Atom> {
    atom(conn, b"CLIPBOARD")
}

fn window(conn: &RustConnection, screen: usize) -> Option<Window> {
    let window = conn.generate_id().ok()?;
    conn.create_window(
        x11rb::COPY_DEPTH_FROM_PARENT,
        window,
        conn.setup().roots.get(screen)?.root,
        0,
        0,
        1,
        1,
        0,
        WindowClass::INPUT_ONLY,
        0,
        &CreateWindowAux::new(),
    )
    .ok()?
    .check()
    .ok()?;
    Some(window)
}

#[derive(Clone)]
pub struct Representation {
    target: Atom,
    kind: Atom,
    format: u8,
    data: Vec<u8>,
}

pub(super) struct Snapshot {
    selection: Atom,
    pub(super) owner: Window,
    values: Vec<Representation>,
}

fn read(
    conn: &RustConnection,
    id: Window,
    selection: Atom,
    target: Atom,
    property: Atom,
    deadline: Instant,
) -> Option<GetPropertyReply> {
    conn.convert_selection(id, selection, target, property, CURRENT_TIME)
        .ok()?
        .check()
        .ok()?;
    while Instant::now() < deadline {
        match conn.poll_for_event().ok()? {
            Some(Event::SelectionNotify(event))
                if event.requestor == id && event.target == target =>
            {
                if event.property == NONE {
                    return None;
                }
                let value = conn
                    .get_property(true, id, property, AtomEnum::ANY, 0, (MAX_BYTES / 4) as u32)
                    .ok()?
                    .reply()
                    .ok()?;
                return (value.bytes_after == 0
                    && value.type_ != NONE
                    && [8, 16, 32].contains(&value.format))
                .then_some(value);
            }
            Some(_) => {}
            None => thread::sleep(Duration::from_millis(2)),
        }
    }
    None
}

pub(super) fn capture(
    conn: &RustConnection,
    screen: usize,
    selection: Atom,
) -> Result<Snapshot, &'static str> {
    let initial = owner(conn, selection).ok_or(CAPTURE_FAILED)?;
    if initial == NONE {
        return Ok(Snapshot {
            selection,
            owner: initial,
            values: vec![],
        });
    }
    let id = window(conn, screen).ok_or(CAPTURE_FAILED)?;
    let result = (|| {
        let property = atom(conn, b"GOVORUN_CLIPBOARD_SNAPSHOT")?;
        let targets_atom = atom(conn, b"TARGETS")?;
        let protocol: Vec<_> = [
            b"TARGETS".as_slice(),
            b"MULTIPLE",
            b"TIMESTAMP",
            b"SAVE_TARGETS",
            b"DELETE",
            b"INSERT_SELECTION",
            b"INSERT_PROPERTY",
        ]
        .into_iter()
        .map(|name| atom(conn, name))
        .collect::<Option<_>>()?;
        let incremental = atom(conn, b"INCR")?;
        let deadline = Instant::now() + Duration::from_secs(2);
        let response = read(conn, id, selection, targets_atom, property, deadline)?;
        if response.type_ != u32::from(AtomEnum::ATOM) {
            return None;
        }
        let targets: std::collections::BTreeSet<_> = response
            .value32()?
            .filter(|target| !protocol.contains(target))
            .collect();
        if targets.is_empty() || targets.len() > MAX_TARGETS {
            return None;
        }
        let mut total = 0;
        let mut values = Vec::new();
        for target in targets {
            let response = read(conn, id, selection, target, property, deadline)?;
            if response.type_ == incremental {
                return None;
            }
            total += response.value.len();
            if total > MAX_BYTES {
                return None;
            }
            values.push(Representation {
                target,
                kind: response.type_,
                format: response.format,
                data: response.value,
            });
        }
        (owner(conn, selection)? == initial).then_some(Snapshot {
            selection,
            owner: initial,
            values,
        })
    })();
    let _ = conn.destroy_window(id);
    let _ = conn.flush();
    result.ok_or(CAPTURE_FAILED)
}

pub(super) fn text(conn: &RustConnection, value: &str) -> Option<Vec<Representation>> {
    let utf8 = atom(conn, b"UTF8_STRING")?;
    [
        utf8,
        atom(conn, b"text/plain;charset=utf-8")?,
        atom(conn, b"TEXT")?,
    ]
    .into_iter()
    .map(|target| {
        Some(Representation {
            target,
            kind: utf8,
            format: 8,
            data: value.as_bytes().to_vec(),
        })
    })
    .collect()
}

pub(super) struct Selection {
    pub(super) window: Window,
    end: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

impl Selection {
    pub(super) fn start(
        selection: Atom,
        values: Vec<Representation>,
        expected: Window,
    ) -> Result<Self, &'static str> {
        let end = Arc::new(AtomicBool::new(false));
        let running = end.clone();
        let (ready, started) = mpsc::sync_channel(1);
        let thread = thread::Builder::new()
            .name("Govorun X11 selection".into())
            .spawn(move || {
                let Some((conn, id, targets)) = (|| {
                    let (conn, screen) = x11rb::connect(None).ok()?;
                    let targets = atom(&conn, b"TARGETS")?;
                    let id = window(&conn, screen)?;
                    // The server serializes the final owner check and change. Do not query
                    // another client or send callbacks while its requests are paused.
                    conn.grab_server().ok()?.check().ok()?;
                    let took_selection = owner(&conn, selection) == Some(expected)
                        && conn
                            .set_selection_owner(id, selection, CURRENT_TIME)
                            .ok()
                            .is_some_and(|request| request.check().is_ok())
                        && owner(&conn, selection) == Some(id);
                    conn.ungrab_server().ok()?.check().ok()?;
                    took_selection.then_some((conn, id, targets))
                })() else {
                    return;
                };
                if ready.send(id).is_err() {
                    return;
                }
                let mut advertised = vec![targets];
                advertised.extend(values.iter().map(|value| value.target));
                while !running.load(Ordering::Acquire) {
                    match conn.poll_for_event() {
                        Ok(Some(Event::SelectionClear(event))) if event.selection == selection => {
                            break
                        }
                        Ok(Some(Event::SelectionRequest(request)))
                            if request.selection == selection =>
                        {
                            let property = if request.property == NONE {
                                request.target
                            } else {
                                request.property
                            };
                            let accepted = if request.target == targets {
                                x11rb::wrapper::ConnectionExt::change_property32(
                                    &conn,
                                    PropMode::REPLACE,
                                    request.requestor,
                                    property,
                                    AtomEnum::ATOM,
                                    &advertised,
                                )
                                .is_ok_and(|cookie| cookie.check().is_ok())
                            } else if let Some(value) =
                                values.iter().find(|value| value.target == request.target)
                            {
                                conn.change_property(
                                    PropMode::REPLACE,
                                    request.requestor,
                                    property,
                                    value.kind,
                                    value.format,
                                    (value.data.len() / (usize::from(value.format) / 8)) as u32,
                                    &value.data,
                                )
                                .is_ok_and(|cookie| cookie.check().is_ok())
                            } else {
                                false
                            };
                            let notification = SelectionNotifyEvent {
                                response_type: SELECTION_NOTIFY_EVENT,
                                sequence: 0,
                                time: request.time,
                                requestor: request.requestor,
                                selection,
                                target: request.target,
                                property: if accepted { property } else { NONE },
                            };
                            let _ = conn.send_event(
                                false,
                                request.requestor,
                                EventMask::NO_EVENT,
                                notification,
                            );
                            let _ = conn.flush();
                        }
                        Ok(Some(_)) => {}
                        Ok(None) => thread::park_timeout(Duration::from_millis(8)),
                        Err(_) => break,
                    }
                }
            })
            .map_err(|_| WRITE_FAILED)?;
        let window = started.recv_timeout(Duration::from_secs(2)).map_err(|_| {
            end.store(true, Ordering::Release);
            WRITE_FAILED
        })?;
        Ok(Self {
            window,
            end,
            thread: Some(thread),
        })
    }
}
impl Drop for Selection {
    fn drop(&mut self) {
        self.end.store(true, Ordering::Release);
        if let Some(thread) = self.thread.take() {
            thread.thread().unpark();
            let _ = thread.join();
        }
    }
}

impl Snapshot {
    pub(super) fn replace(&self, values: Vec<Representation>) -> Result<Selection, &'static str> {
        Selection::start(self.selection, values, self.owner)
    }

    pub(super) fn restore(
        &self,
        slot: &mut Option<Selection>,
        expected: Window,
    ) -> Result<bool, &'static str> {
        let current_owner = || {
            x11rb::connect(None)
                .ok()
                .and_then(|(conn, _)| owner(&conn, self.selection))
        };
        match current_owner() {
            Some(current) if current != expected => return Ok(false),
            None => return Err("clipboard_restore_failed"),
            _ => {}
        }
        if self.owner == NONE {
            // Dropping our owner clears only a selection which still belongs to it.
            *slot = None;
            return Ok(true);
        }
        match Selection::start(self.selection, self.values.clone(), expected) {
            Ok(owner) => {
                *slot = Some(owner);
                Ok(true)
            }
            Err(_) if current_owner().is_some_and(|owner| owner != expected) => Ok(false),
            Err(_) => Err("clipboard_restore_failed"),
        }
    }
}
