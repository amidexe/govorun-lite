//! Address the original Wayland editor through the accessibility bus. A
//! different focused field is never given the transcript or a paste event.
use gio::{
    glib::{variant::ObjectPath, ToVariant, Variant},
    BusType, Cancellable, DBusCallFlags, DBusConnection, DBusConnectionFlags,
};
use std::time::{Duration, Instant};

const ACCESSIBLE: &str = "org.a11y.atspi.Accessible";
const TEXT: &str = "org.a11y.atspi.Text";
const EDITABLE_TEXT: &str = "org.a11y.atspi.EditableText";
const UNAVAILABLE: &str = "insertion_unavailable";
const TARGET_CHANGED: &str = "insertion_target_changed";
const CANCELLED: &str = "insertion_cancelled";
const ACTIVE: u32 = 1 << 1;
const DEFUNCT: u32 = 1 << 6;
const EDITABLE: u32 = 1 << 7;
const FOCUSED: u32 = 1 << 12;
const SENSITIVE: u32 = 1 << 24;
const SHOWING: u32 = 1 << 25;
const EDITOR_STATES: u32 = EDITABLE | FOCUSED | SENSITIVE | SHOWING;
const ROLE_TEXT: u32 = 61;
const ROLE_ENTRY: u32 = 79;
const MAX_NODES: usize = 240;

#[derive(Clone, PartialEq, Eq)]
struct Node(String, ObjectPath);

#[derive(Clone)]
pub(super) struct Target {
    bus: DBusConnection,
    window: Node,
    field: Node,
}

struct Search<'a> {
    bus: &'a DBusConnection,
    until: Instant,
}

impl Search<'_> {
    fn call<T: gio::glib::variant::FromVariant>(
        &self,
        node: &Node,
        interface: &str,
        method: &str,
        args: Option<&Variant>,
    ) -> Option<T> {
        let remaining = self.until.checked_duration_since(Instant::now())?;
        let timeout = remaining.as_millis().clamp(1, 120) as i32;
        self.bus
            .call_sync(
                Some(&node.0),
                node.1.as_str(),
                interface,
                method,
                args,
                None,
                DBusCallFlags::NO_AUTO_START,
                timeout,
                Cancellable::NONE,
            )
            .ok()?
            .get()
    }

    fn children(&self, node: &Node) -> Option<Vec<Node>> {
        let (children,): (Vec<(String, ObjectPath)>,) =
            self.call(node, ACCESSIBLE, "GetChildren", None)?;
        if children.len() > MAX_NODES {
            return None;
        }
        Some(
            children
                .into_iter()
                .map(|(bus, path)| Node(bus, path))
                .collect(),
        )
    }

    fn has_state(&self, node: &Node, mask: u32) -> bool {
        let states: Option<(Vec<u32>,)> = self.call(node, ACCESSIBLE, "GetState", None);
        states
            .and_then(|(words,)| words.first().copied())
            .is_some_and(|bits| bits & (mask | DEFUNCT) == mask)
    }

    fn editor(&self, node: &Node) -> bool {
        let role: Option<(u32,)> = self.call(node, ACCESSIBLE, "GetRole", None);
        if !matches!(role, Some((ROLE_TEXT | ROLE_ENTRY,))) {
            return false;
        }
        let interfaces: Option<(Vec<String>,)> = self.call(node, ACCESSIBLE, "GetInterfaces", None);
        interfaces.is_some_and(|(values,)| {
            values.iter().any(|name| name == TEXT)
                && values.iter().any(|name| name == EDITABLE_TEXT)
        })
    }

    fn active_window(&self) -> Option<Node> {
        let desktop = Node(
            "org.a11y.atspi.Registry".into(),
            ObjectPath::try_from("/org/a11y/atspi/accessible/root").ok()?,
        );
        let mut active = None;
        for app in self.children(&desktop)? {
            for window in self.children(&app).unwrap_or_default() {
                if window.0.starts_with(':') && self.has_state(&window, ACTIVE) {
                    if active.is_some() {
                        return None;
                    }
                    active = Some(window);
                }
            }
        }
        (Instant::now() < self.until).then_some(active).flatten()
    }

    fn focused_field(&self, window: &Node) -> Option<Node> {
        let mut todo = vec![window.clone()];
        let mut field = None;
        for _ in 0..MAX_NODES {
            let Some(node) = todo.pop() else {
                return field;
            };
            if Instant::now() >= self.until {
                return None;
            }
            if node.0 != window.0 {
                continue;
            }
            if self.has_state(&node, EDITOR_STATES) && self.editor(&node) {
                if field.is_some() {
                    return None;
                }
                field = Some(node.clone());
            }
            if let Some(children) = self.children(&node) {
                todo.extend(children);
            }
        }
        None
    }
}

impl Target {
    pub(super) fn capture() -> Option<Self> {
        let session = gio::bus_get_sync(BusType::Session, Cancellable::NONE).ok()?;
        let (address,): (String,) = session
            .call_sync(
                Some("org.a11y.Bus"),
                "/org/a11y/bus",
                "org.a11y.Bus",
                "GetAddress",
                None,
                None,
                DBusCallFlags::NONE,
                250,
                Cancellable::NONE,
            )
            .ok()?
            .get()?;
        let bus = DBusConnection::for_address_sync(
            &address,
            DBusConnectionFlags::AUTHENTICATION_CLIENT
                | DBusConnectionFlags::MESSAGE_BUS_CONNECTION,
            None,
            Cancellable::NONE,
        )
        .ok()?;
        let search = Search {
            bus: &bus,
            until: Instant::now() + Duration::from_millis(350),
        };
        let window = search.active_window()?;
        let field = search.focused_field(&window)?;
        Some(Self { bus, window, field })
    }

    pub(super) fn insert(
        &self,
        text: &str,
        cancelled: &dyn Fn() -> bool,
    ) -> Result<(), &'static str> {
        if text.contains('\0') {
            return Err(UNAVAILABLE);
        }
        let bytes = i32::try_from(text.len()).map_err(|_| UNAVAILABLE)?;
        let search = Search {
            bus: &self.bus,
            until: Instant::now() + Duration::from_millis(350),
        };
        let is_focused = || {
            search.has_state(&self.window, ACTIVE) && search.has_state(&self.field, EDITOR_STATES)
        };
        if !is_focused() || !search.editor(&self.field) {
            return Err(TARGET_CHANGED);
        }
        let (selections,): (i32,) = search
            .call(&self.field, TEXT, "GetNSelections", None)
            .ok_or(UNAVAILABLE)?;
        if selections != 0 {
            return Err(UNAVAILABLE);
        }
        let (caret,): (Variant,) = search
            .call(
                &self.field,
                "org.freedesktop.DBus.Properties",
                "Get",
                Some(&(TEXT, "CaretOffset").to_variant()),
            )
            .ok_or(UNAVAILABLE)?;
        let offset = caret
            .get::<i32>()
            .filter(|offset| *offset >= 0)
            .ok_or(UNAVAILABLE)?;
        if !is_focused() {
            return Err(TARGET_CHANGED);
        }
        if cancelled() {
            return Err(CANCELLED);
        }
        match search.call(
            &self.field,
            EDITABLE_TEXT,
            "InsertText",
            Some(&(offset, text, bytes).to_variant()),
        ) {
            Some((true,)) => Ok(()),
            _ => Err(UNAVAILABLE),
        }
    }
}
