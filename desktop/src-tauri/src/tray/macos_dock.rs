use crate::persistence::macos_defaults::Defaults;
use objc2::MainThreadMarker;
use objc2_app_kit::{NSApplication, NSApplicationActivationPolicy};
use tauri::{menu::CheckMenuItem, ActivationPolicy, App, Manager, Wry};

pub(super) const MENU_ID: &str = "showInDock";
const HIDDEN: &str = "govorunDockIconHidden";

pub(super) struct Dock {
    defaults: Defaults,
    pub(super) item: CheckMenuItem<Wry>,
}

pub fn prepare(app: &mut App) -> Result<(), Box<dyn std::error::Error>> {
    let defaults =
        Defaults::new(app.config().identifier.clone()).map_err(|_| "dock_defaults_unavailable")?;
    // Seed the preference before the new app creates any data. An upgrade from
    // either the old Defaults storage or the current profile keeps its tray mode.
    let hidden = defaults
        .initialize_boolean(HIDDEN, |has_preferences| {
            has_preferences
                || app
                    .path()
                    .app_config_dir()
                    .map_or(true, |path| path.try_exists().unwrap_or(true))
        })
        .unwrap_or(true);
    let visible = !hidden;
    // The bundle starts as an agent so a saved hidden icon doesn't flash at launch.
    app.set_activation_policy(if visible {
        ActivationPolicy::Regular
    } else {
        ActivationPolicy::Accessory
    });
    let item = CheckMenuItem::with_id(
        app,
        MENU_ID,
        "Показывать в Dock",
        true,
        visible,
        None::<&str>,
    )?;
    app.manage(Dock { defaults, item });
    Ok(())
}

impl Dock {
    pub(super) fn toggle(&self) {
        let Some(main_thread) = MainThreadMarker::new() else {
            return;
        };
        let Ok(visible) = self.item.is_checked() else {
            return;
        };
        // AppKit's menu item has already flipped its checkmark for this click.
        let app = NSApplication::sharedApplication(main_thread);
        let previous = app.activationPolicy();
        let next = if visible {
            NSApplicationActivationPolicy::Regular
        } else {
            NSApplicationActivationPolicy::Accessory
        };
        if app.setActivationPolicy(next) && self.defaults.set_boolean(HIDDEN, !visible).is_err() {
            app.setActivationPolicy(previous);
        }
        let _ = self
            .item
            .set_checked(app.activationPolicy() == NSApplicationActivationPolicy::Regular);
    }
}
