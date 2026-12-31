//! The game for the Android app, built as `libhorizon_android.so`. `GameActivity` (android/app), a
//! `NativeActivity` in a process of its own, loads it and says in the environment where the app's
//! files are; android-activity then calls [`android_main`] on a thread of its own, which starts the
//! game the way `horizon-client`'s `main` does.

#[cfg(any(target_os = "android", test))]
mod thread_keys;

#[cfg(target_os = "android")]
mod controllers;
#[cfg(target_os = "android")]
mod gyro;
#[cfg(target_os = "android")]
mod java;
#[cfg(target_os = "android")]
mod keyboard;
#[cfg(target_os = "android")]
mod overlay;

#[cfg(target_os = "android")]
use horizon_client::entry::{self, AndroidApp};
#[cfg(target_os = "android")]
use std::path::PathBuf;

/// Starts the game. When it returns the activity finishes, and `GameActivity` ends the process.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
fn android_main(app: AndroidApp) {
    let Some(files) = std::env::var_os("HORIZON_ANDROID_FILES").map(PathBuf::from) else {
        eprintln!("Horizon: HORIZON_ANDROID_FILES is not set; GameActivity starts the game");
        return;
    };
    let path = |name: &str| files.join(name).to_string_lossy().into_owned();
    // When signed in with a Microsoft account, the launcher passes `--session-file` (and
    // `HORIZON_SESSION_FILE` / `HORIZON_ACCOUNT_SESSIONS`) so Multiplayer and Minecraft Realms
    // run natively on Android. Without a session, fall back cleanly to single-player worlds.
    let more = std::fs::read_to_string(files.join("arguments")).unwrap_or_default();
    let extra_args: Vec<String> = more
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty())
        .map(String::from)
        .collect();
    let has_session = extra_args
        .iter()
        .any(|arg| arg == "--session-file" || arg.starts_with("--session-file="))
        || std::env::var_os("HORIZON_SESSION_FILE").is_some_and(|v| !v.is_empty());
    let mut args = vec![
        "--resources".into(),
        path("resources"),
        "--game-dir".into(),
        path("game"),
        "--home".into(),
        path("home"),
    ];
    if !has_session {
        args.push("--developer-single-player".into());
    }
    args.extend(
        extra_args
            .into_iter()
            .filter(|arg| arg != "--developer-single-player"),
    );
    entry::set_args(args);
    java::start(&app);
    controllers::start();
    keyboard::start();
    gyro::start();
    overlay::start();
    entry::set_android_app(app);
    // As horizon-game's `main` starts it, minus the main-stack check (GameActivity sizes this
    // thread's stack) and the compile child, which an app can't run.
    horizon_game::give_menu_look();
    horizon_mod_host::register_platform();
    let startup = entry::prepare();
    horizon_mod_host::start(startup);
}
