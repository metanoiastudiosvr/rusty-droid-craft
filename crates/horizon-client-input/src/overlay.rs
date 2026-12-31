//! Events from Android's external in-game Rusty Droid overlay (`GameActivity` / `RustyOverlay`):
//! live touch-layout reloads, F1–F12 function keys, F3 debug combinations, and quick actions.
//! Java pushes from the UI thread; the game drains once per tick on the main loop.
use std::sync::{Mutex, OnceLock, PoisonError};

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum OverlayEvent {
    /// Reload `horizon-touch.json` from disk immediately without restarting the game.
    ReloadTouch,
    /// Press or release a key token (`key.keyboard.f1`..`key.keyboard.f12`, `key.keyboard.tab`,
    /// `action:key.drop`, etc.).
    Key { token: String, down: bool },
    /// Fire a Minecraft `F3 + <ch>` debug shortcut (`g` chunks, `b` hitboxes, `h` tooltips,
    /// `a` reload chunks, `n` gamemode switcher, `d` clear chat, `q` help).
    F3Combo(char),
}

static EVENTS: Mutex<Vec<OverlayEvent>> = Mutex::new(Vec::new());
static OPEN_MENU: OnceLock<fn()> = OnceLock::new();

/// Registers the platform callback that opens the external Rusty Droid overlay menu.
pub fn on_open_menu(open: fn()) {
    let _ = OPEN_MENU.set(open);
}

/// Asks the platform to open the Rusty Droid overlay menu; returns `false` if unavailable.
pub fn open_menu() -> bool {
    OPEN_MENU.get().map(|f| f()).is_some()
}

pub fn push(event: OverlayEvent) {
    EVENTS
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .push(event);
}

/// Takes every queued overlay event since the last tick.
pub fn take() -> Vec<OverlayEvent> {
    std::mem::take(&mut EVENTS.lock().unwrap_or_else(PoisonError::into_inner))
}
