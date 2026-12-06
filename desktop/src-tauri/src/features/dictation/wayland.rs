//! Wayland owns the shortcut. Only matched portal edges reach the recorder.
use futures_util::StreamExt;
use gio::{glib::Variant, prelude::SettingsExt};
use govorun_os_runtime::keyboard::{Action, Event, Target};
use serde::Serialize;
use std::{
    collections::HashMap,
    future::Future,
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
use tokio::{sync::mpsc, task::JoinHandle, time::timeout};
use zbus::{
    proxy::SignalStream,
    zvariant::{OwnedObjectPath, OwnedValue, Value},
    Connection, Message, Proxy,
};

const SERVICE: &str = "org.freedesktop.portal.Desktop";
const PATH: &str = "/org/freedesktop/portal/desktop";
const PORTAL: &str = "org.freedesktop.portal.GlobalShortcuts";
const SESSION: &str = "org.freedesktop.portal.Session";
const REQUEST: &str = "org.freedesktop.portal.Request";
const DICTATION: &str = "dictation";
const PROBE: Duration = Duration::from_secs(4);
const CONSENT: Duration = Duration::from_secs(120);
type Options = HashMap<&'static str, Value<'static>>;
type ResultMap = HashMap<String, OwnedValue>;
type Shortcuts = Vec<(String, ResultMap)>;
type Sink = Arc<dyn Fn(Event) + Send + Sync>;

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(tag = "state", rename_all = "camelCase")]
pub(super) enum Status {
    #[default]
    Checking,
    Unsupported,
    Available,
    Pending,
    Registered {
        label: String,
    },
    Failed,
}

pub(super) struct Portal {
    status: Arc<Mutex<Status>>,
    request: mpsc::Sender<()>,
    task: JoinHandle<()>,
}

pub(super) fn session_is_wayland() -> bool {
    std::env::var("XDG_SESSION_TYPE").as_deref() == Ok("wayland")
        || std::env::var_os("WAYLAND_DISPLAY").is_some_and(|display| !display.is_empty())
}

impl Portal {
    pub fn spawn(
        id: String,
        clock: Instant,
        sink: Sink,
        notify: Arc<dyn Fn() + Send + Sync>,
    ) -> Self {
        let (request, requests) = mpsc::channel(1);
        let status = Arc::new(Mutex::new(Status::Checking));
        let shared = status.clone();
        let task = tokio::spawn(async move {
            let publish = |next| {
                let changed = shared.lock().is_ok_and(|mut current| {
                    if *current == next {
                        return false;
                    }
                    *current = next;
                    true
                });
                if changed {
                    notify();
                }
            };
            run(id, clock, sink, requests, publish).await;
        });
        Self {
            status,
            request,
            task,
        }
    }

    pub fn status(&self) -> Status {
        self.status
            .lock()
            .map(|status| status.clone())
            .unwrap_or(Status::Failed)
    }

    pub fn request_shortcut(&self) -> Result<(), &'static str> {
        match self.status() {
            Status::Available | Status::Failed => self.request.try_send(()).map_err(|error| {
                if matches!(error, mpsc::error::TrySendError::Full(_)) {
                    "hotkeys_registration_pending"
                } else {
                    "hotkeys_unavailable"
                }
            }),
            Status::Pending | Status::Registered { .. } => Ok(()),
            _ => Err("hotkeys_unavailable"),
        }
    }

    pub fn stop(&self) {
        self.task.abort();
    }
}

impl Drop for Portal {
    fn drop(&mut self) {
        self.stop();
    }
}

async fn bounded<T>(future: impl Future<Output = zbus::Result<T>>) -> Option<T> {
    timeout(PROBE, future).await.ok()?.ok()
}

struct Session {
    shortcuts: Proxy<'static>,
    session: Proxy<'static>,
    handle: OwnedObjectPath,
    sender: String,
}

fn token() -> String {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    format!(
        "govorun_{}_{}",
        std::process::id(),
        NEXT.fetch_add(1, Ordering::Relaxed)
    )
}

async fn request(
    portal: &Proxy<'_>,
    sender: &str,
    wait: Duration,
    call: impl Future<Output = zbus::Result<OwnedObjectPath>>,
    request_token: &str,
) -> Option<(u32, ResultMap)> {
    let path =
        OwnedObjectPath::try_from(format!("{PATH}/request/{sender}/{request_token}")).ok()?;
    let handle = bounded(Proxy::new(portal.connection(), SERVICE, &path, REQUEST)).await?;
    let mut replies = bounded(handle.receive_signal("Response")).await?;
    if bounded(call).await? != path {
        return None;
    }
    match timeout(wait, replies.next()).await {
        Ok(Some(reply)) => reply.body().deserialize().ok(),
        _ => {
            let _ = bounded(handle.call::<_, _, ()>("Close", &())).await;
            None
        }
    }
}

impl Session {
    async fn connect(id: &str) -> Option<Proxy<'static>> {
        let bus = bounded(Connection::session()).await?;
        // Portal identity for native .deb and .rpm installs is the installed desktop file.
        let _ = bounded(bus.call_method(
            Some(SERVICE),
            PATH,
            Some("org.freedesktop.host.portal.Registry"),
            "Register",
            &(id, Options::new()),
        ))
        .await;
        bounded(Proxy::new_owned(bus, SERVICE, PATH, PORTAL)).await
    }

    async fn create(shortcuts: Proxy<'static>) -> Option<Self> {
        let sender = shortcuts
            .connection()
            .unique_name()?
            .as_str()
            .strip_prefix(':')?
            .replace('.', "_");
        let id = token();
        let params = (Options::from([
            ("handle_token", Value::from(id.clone())),
            ("session_handle_token", Value::from(token())),
        ]),);
        let (code, response) = request(
            &shortcuts,
            &sender,
            PROBE,
            shortcuts.call("CreateSession", &params),
            &id,
        )
        .await?;
        if code != 0 {
            return None;
        }
        let value: String = response
            .into_iter()
            .find(|(name, _)| name == "session_handle")?
            .1
            .try_into()
            .ok()?;
        let handle = OwnedObjectPath::try_from(value).ok()?;
        let session = bounded(Proxy::new_owned(
            shortcuts.connection().clone(),
            SERVICE,
            handle.clone(),
            SESSION,
        ))
        .await?;
        Some(Self {
            shortcuts,
            session,
            handle,
            sender,
        })
    }

    async fn listed(&self) -> Option<String> {
        let id = token();
        let params = (
            &self.handle,
            Options::from([("handle_token", Value::from(id.clone()))]),
        );
        let (code, values) = request(
            &self.shortcuts,
            &self.sender,
            PROBE,
            self.shortcuts.call("ListShortcuts", &params),
            &id,
        )
        .await?;
        (code == 0).then(|| label_from(values)).flatten()
    }

    async fn bind(&self, changes: &mut SignalStream<'_>, preferred: bool) -> Option<String> {
        let id = token();
        let mut properties = Options::from([("description", Value::from(include_str!("wayland-shortcut-description.txt").trim_end()))]);
        if preferred {
            properties.insert("preferred_trigger", Value::from("CTRL+space"));
        }
        let params = (
            &self.handle,
            vec![(DICTATION, properties)],
            "",
            Options::from([("handle_token", Value::from(id.clone()))]),
        );
        let (code, values) = request(
            &self.shortcuts,
            &self.sender,
            CONSENT,
            self.shortcuts.call("BindShortcuts", &params),
            &id,
        )
        .await?;
        match code {
            0 => label_from(values),
            2 => {
                // GNOME 48.0 may return 2 after success. Accept only the
                // matching success signal plus the session's active listing.
                let signal = timeout(PROBE, async {
                    while let Some(message) = changes.next().await {
                        if let Some(label) = self.changed(&message).flatten() {
                            return Some(label);
                        }
                    }
                    None
                })
                .await
                .ok()
                .flatten()?;
                self.listed().await.filter(|listed| listed == &signal)
            }
            _ => None,
        }
    }

    fn changed(&self, message: &Message) -> Option<Option<String>> {
        if message.header().member()?.as_str() != "ShortcutsChanged" {
            return None;
        }
        let (handle, shortcuts): (OwnedObjectPath, Shortcuts) =
            message.body().deserialize().ok()?;
        (handle == self.handle).then(|| label(shortcuts))
    }

    fn edge(&self, message: &Message) -> Option<Action> {
        let header = message.header();
        let action = match header.member()?.as_str() {
            "Activated" => Action::Press,
            "Deactivated" => Action::Release,
            _ => return None,
        };
        let (handle, shortcut, _, _): (OwnedObjectPath, String, u64, ResultMap) =
            message.body().deserialize().ok()?;
        (handle == self.handle && shortcut == DICTATION).then_some(action)
    }

    async fn close(&self) {
        let _ = bounded(self.session.call::<_, _, ()>("Close", &())).await;
    }
}

fn label_from(mut data: ResultMap) -> Option<String> {
    label(data.remove("shortcuts")?.try_into().ok()?)
}

fn label(shortcuts: Shortcuts) -> Option<String> {
    let (_, mut binding) = shortcuts.into_iter().find(|(id, _)| id == DICTATION)?;
    let trigger: String = binding.remove("trigger_description")?.try_into().ok()?;
    (!trigger.trim().is_empty() && trigger.chars().count() <= 128).then_some(trigger)
}

fn saved_gnome_shortcut(id: &str) -> Option<bool> {
    // GNOME 48's ListShortcuts reports only the current session. Let the OS
    // rebind an already approved action without inventing a second preference.
    let schemas = gio::SettingsSchemaSource::default()?;
    let schema = schemas.lookup("org.gnome.settings-daemon.global-shortcuts", true)?;
    let registry = gio::Settings::new_full(&schema, gio::SettingsBackend::NONE, None);
    let applications: Vec<String> = registry.value("applications").get()?;
    if !applications.iter().any(|app| app == id) {
        return Some(false);
    }
    let application = schemas.lookup(
        "org.gnome.settings-daemon.global-shortcuts.application",
        true,
    )?;
    let path = format!("/org/gnome/settings-daemon/global-shortcuts/{id}/");
    let settings = gio::Settings::new_full(&application, gio::SettingsBackend::NONE, Some(&path));
    let bindings: Vec<(String, HashMap<String, Variant>)> = settings.value("shortcuts").get()?;
    Some(bindings.iter().any(|(name, spec)| {
        name == DICTATION
            && spec
                .get("shortcuts")
                .and_then(Variant::get::<Vec<String>>)
                .is_some_and(|keys| keys.iter().any(|key| !key.is_empty()))
    }))
}

async fn run(
    id: String,
    clock: Instant,
    sink: Sink,
    mut requests: mpsc::Receiver<()>,
    publish: impl Fn(Status),
) {
    let emit = |action| {
        sink(Event {
            target: Target::Dictation,
            action,
            at_nanos: super::now(clock),
        })
    };
    let mut initial = true;
    let mut requested = false;
    loop {
        let session = if let Some(shortcuts) = Session::connect(&id).await {
            if bounded(shortcuts.get_property::<u32>("version"))
                .await
                .is_none()
            {
                publish(Status::Unsupported);
                return;
            }
            Session::create(shortcuts).await
        } else {
            None
        };
        let Some(session) = session else {
            publish(Status::Failed);
            if requests.recv().await.is_none() {
                return;
            }
            requested = true;
            continue;
        };
        let restore = if initial && !requested {
            let id = id.clone();
            session.listed().await.is_some()
                || tokio::task::spawn_blocking(move || saved_gnome_shortcut(&id) == Some(true))
                    .await
                    .unwrap_or(false)
        } else {
            false
        };
        if !restore && !requested {
            if initial {
                publish(Status::Available);
            }
            if requests.recv().await.is_none() {
                return;
            }
        }
        initial = false;
        requested = false;
        publish(Status::Pending);
        let signals = bounded(session.shortcuts.receive_all_signals()).await;
        let closed = bounded(session.session.receive_signal("Closed")).await;
        if let (Some(mut signals), Some(mut closed)) = (signals, closed) {
            if let Some(label) = session.bind(&mut signals, !restore).await {
                publish(Status::Registered { label });
                let mut held = false;
                loop {
                    let signal = tokio::select! {
                        _ = closed.next() => break,
                        signal = signals.next() => signal,
                    };
                    let Some(signal) = signal else {
                        break;
                    };
                    if let Some(label) = session.changed(&signal) {
                        let Some(label) = label else {
                            break;
                        };
                        publish(Status::Registered { label });
                    } else {
                        match session.edge(&signal) {
                            Some(Action::Press) if !held => {
                                held = true;
                                emit(Action::Press);
                            }
                            Some(Action::Release) if std::mem::take(&mut held) => {
                                emit(Action::Release)
                            }
                            _ => {}
                        }
                    }
                }
                if held {
                    emit(Action::Abort);
                }
            }
        }
        session.close().await;
        publish(Status::Failed);
    }
}
