//! Rusty Droid Craft Home Version Picker (`26.3` -> `26.4` -> `26.4.1` [bundled] -> future)
//! and quick pixel-backdrop switcher for both the Glass and Night/Blocky Home screens.
//!
//! Designed to stay touch-friendly across narrow foldable cover screens (e.g. Samsung Galaxy
//! Z Fold 8 ~23:9), square unfolded inner displays (~6:5), and desktop windows.

use super::*;
use crate::glass_ui as ui;
use crate::plate::alpha;
use horizon_launcher::rusty_engines::{
    self, EngineStatus, RemoteEngineModule, VersionManifest, BUNDLED_ENGINE_VERSION,
    LATEST_RELEASE_ID,
};
use horizon_theme::glass::{ink, radius};
use std::path::PathBuf;
use std::sync::mpsc::{self, Receiver, Sender};

pub(crate) enum RdcVersionsMsg {
    Refreshed {
        manifest: Result<VersionManifest, String>,
        modules: Result<Vec<RemoteEngineModule>, String>,
    },
    EngineInstalled {
        version: String,
        result: Result<PathBuf, String>,
    },
}

pub(crate) struct RdcVersionsState {
    pub manifest: VersionManifest,
    pub remote_modules: Vec<RemoteEngineModule>,
    pub picker_open: bool,
    pub refreshing: bool,
    pub downloading: Option<String>,
    pub status_notice: Option<String>,
    tx: Sender<RdcVersionsMsg>,
    rx: Receiver<RdcVersionsMsg>,
}

impl RdcVersionsState {
    pub fn new() -> Self {
        let (tx, rx) = mpsc::channel();
        let data_dir = backend::data_dir();
        let private_home = rdc_private_home();
        let manifest = rusty_engines::load_cached_or_builtin(&data_dir);
        let status_notice = rusty_engines::take_engine_notice(&private_home);
        Self {
            manifest,
            remote_modules: Vec::new(),
            picker_open: false,
            refreshing: false,
            downloading: None,
            status_notice,
            tx,
            rx,
        }
    }
}

/// Private engine/handoff folder: Android `getFilesDir()` (`HOME`) so `GameActivity.java` and
/// `EngineModules.java` read the exact `selected-engine.txt` and `engines/<ver>/` we write.
pub(crate) fn rdc_private_home() -> PathBuf {
    #[cfg(target_os = "android")]
    if let Some(home) = std::env::var_os("HOME") {
        let path = PathBuf::from(home);
        if !path.as_os_str().is_empty() {
            return path;
        }
    }
    backend::data_dir()
}

fn format_size_mb(bytes: u64) -> String {
    if bytes == 0 {
        return String::new();
    }
    let mb = bytes as f64 / (1024.0 * 1024.0);
    format!(" ({mb:.1} MB)")
}

impl Launcher {
    /// Returns `(raw_selection, resolved_version_id)` for the active Rusty Droid Craft target.
    pub(crate) fn rdc_selected_version(&self) -> (String, String) {
        let raw = self
            .settings
            .rdc_minecraft_version
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(BUNDLED_ENGINE_VERSION)
            .to_owned();
        let resolved = rusty_engines::resolve_version_id(&raw, &self.rdc_versions.manifest);
        (raw, resolved)
    }

    /// Writes `files/selected-engine.txt` and prepares isolated per-version directories for the
    /// currently chosen Minecraft version before launching the Android game.
    pub(crate) fn rdc_sync_selected_engine(&mut self) {
        let (_, resolved) = self.rdc_selected_version();
        let data_dir = backend::data_dir();
        let private_home = rdc_private_home();
        let status = rusty_engines::engine_status(
            &private_home,
            &resolved,
            &self.rdc_versions.remote_modules,
        );
        let _ = rusty_engines::prepare_version_isolation(&data_dir, &private_home, &resolved);
        let external = match &status {
            EngineStatus::InstalledEngine(path) => Some(path.as_path()),
            _ => None,
        };
        if let Err(err) = rusty_engines::write_selected_engine(&private_home, &resolved, external) {
            self.rdc_versions.status_notice = Some(err);
        }
    }

    /// Triggers a non-blocking refresh of Mojang's `version_manifest_v2.json` (`26.3+`) and
    /// published Rusty Droid Craft pluggable engine `.so` modules from GitHub Releases.
    pub(crate) fn rdc_refresh_versions(&mut self) {
        if self.rdc_versions.refreshing {
            return;
        }
        self.rdc_versions.refreshing = true;
        let tx = self.rdc_versions.tx.clone();
        let data_dir = backend::data_dir();
        let abi = rusty_engines::current_android_abi();
        std::thread::spawn(move || {
            let manifest = rusty_engines::fetch_live_manifest(&data_dir);
            let modules = rusty_engines::fetch_remote_engine_modules(abi);
            let _ = tx.send(RdcVersionsMsg::Refreshed { manifest, modules });
        });
    }

    /// Downloads, ELF + SHA-256 verifies, and installs a pluggable native engine module `.so`.
    pub(crate) fn rdc_download_engine(&mut self, module: RemoteEngineModule) {
        if self.rdc_versions.downloading.is_some() {
            return;
        }
        let version = module.version.clone();
        self.rdc_versions.downloading = Some(version.clone());
        self.rdc_versions.status_notice = Some(format!(
            "Downloading native engine for Minecraft {version}{}…",
            format_size_mb(module.size)
        ));
        let tx = self.rdc_versions.tx.clone();
        let private_home = rdc_private_home();
        std::thread::spawn(move || {
            let result = rusty_engines::install_engine_module(&private_home, &module);
            let _ = tx.send(RdcVersionsMsg::EngineInstalled { version, result });
        });
    }

    /// Selects a Minecraft version (or `"latest"`), persists Settings, and updates the Android
    /// engine handoff file immediately.
    pub(crate) fn rdc_select_version(&mut self, selection: String) {
        self.settings.rdc_minecraft_version = Some(selection);
        self.save_settings();
        self.rdc_sync_selected_engine();
        let (_, resolved) = self.rdc_selected_version();
        let status = rusty_engines::engine_status(
            &rdc_private_home(),
            &resolved,
            &self.rdc_versions.remote_modules,
        );
        self.rdc_versions.status_notice = match status {
            EngineStatus::BundledNative => Some(format!(
                "Minecraft {resolved} active (bundled Horizon native engine)."
            )),
            EngineStatus::InstalledEngine(_) => Some(format!(
                "Minecraft {resolved} active (installed pluggable native engine)."
            )),
            EngineStatus::DownloadableEngine(module) => Some(format!(
                "Minecraft {resolved} selected — tap Download Engine{} to install its native module.",
                format_size_mb(module.size)
            )),
            EngineStatus::AwaitingEnginePort => Some(format!(
                "Minecraft {resolved} tracked from Mojang — pluggable native engine port pending (Play uses bundled {BUNDLED_ENGINE_VERSION} until installed)."
            )),
        };
    }

    /// Drains async Mojang manifest & engine module download completions.
    pub(crate) fn rdc_versions_drain(&mut self) -> bool {
        let mut changed = false;
        while let Ok(msg) = self.rdc_versions.rx.try_recv() {
            changed = true;
            match msg {
                RdcVersionsMsg::Refreshed { manifest, modules } => {
                    self.rdc_versions.refreshing = false;
                    let mut notes = Vec::new();
                    match manifest {
                        Ok(m) => {
                            let count = m.versions.len();
                            let latest = m.latest_release.clone();
                            self.rdc_versions.manifest = m;
                            notes.push(format!("Synced {count} Mojang 26.3+ versions (latest {latest})"));
                        }
                        Err(_) => {
                            notes.push("Offline — showing cached/built-in 26.3+ versions".to_owned());
                        }
                    }
                    if let Ok(list) = modules {
                        if !list.is_empty() {
                            notes.push(format!("{} engine module(s) ready", list.len()));
                        }
                        self.rdc_versions.remote_modules = list;
                    }
                    if self.rdc_versions.picker_open {
                        self.rdc_versions.status_notice = Some(notes.join(" · "));
                    }
                    self.rdc_sync_selected_engine();
                }
                RdcVersionsMsg::EngineInstalled { version, result } => {
                    self.rdc_versions.downloading = None;
                    match result {
                        Ok(_) => {
                            self.settings.rdc_minecraft_version = Some(version.clone());
                            self.save_settings();
                            self.rdc_sync_selected_engine();
                            self.rdc_versions.status_notice = Some(format!(
                                "Installed verified native engine for Minecraft {version}!"
                            ));
                        }
                        Err(err) => {
                            self.rdc_versions.status_notice =
                                Some(format!("Engine download failed for {version}: {err}"));
                        }
                    }
                }
            }
        }
        changed
    }

    /// Touch-friendly Rusty Droid Craft Home strip:
    /// - Clickable Minecraft version selector (`26.3+` -> `26.4.1` -> future) + expandable picker
    /// - One-tap pixel-art backdrop cycler (`Rusty Mine`, `Deepslate Forge`, `Pixelated Rust`, `Cobble & Copper`)
    pub(crate) fn rdc_home_strip(&mut self, cx: &mut Context<Self>) -> Div {
        let t = self.theme;
        let n = t.night;
        let (raw_sel, resolved) = self.rdc_selected_version();
        let private_home = rdc_private_home();
        let active_status = rusty_engines::engine_status(
            &private_home,
            &resolved,
            &self.rdc_versions.remote_modules,
        );
        let is_latest = raw_sel.eq_ignore_ascii_case(LATEST_RELEASE_ID);
        let version_label = if is_latest {
            format!("MC Latest ({resolved}) · {}", active_status.badge())
        } else {
            format!("MC {resolved} · {}", active_status.badge())
        };
        let chevron = if self.rdc_versions.picker_open {
            "▲"
        } else {
            "▼"
        };
        let status_dot_color = match active_status {
            EngineStatus::BundledNative => t.success,
            EngineStatus::InstalledEngine(_) => gpui::rgb(0x4dd0e1).into(),
            EngineStatus::DownloadableEngine(_) => gpui::rgb(0xd97736).into(),
            EngineStatus::AwaitingEnginePort => t.warn,
        };

        let chip_bg = alpha(n.card, 0.90);
        let chip_border = gpui::black().opacity(0.75);
        let chip_hover = alpha(n.accent_hi, 0.28);

        let version_btn = div()
            .id("rdc-version-picker-toggle")
            .flex()
            .items_center()
            .gap(px(8.))
            .h(px(38.))
            .px(px(12.))
            .rounded(px(radius::CONTROL))
            .bg(chip_bg)
            .border_2()
            .border_b_4()
            .border_color(chip_border)
            .cursor_pointer()
            .hover(move |s| s.bg(chip_hover))
            .child(div().flex_none().size(px(8.)).bg(status_dot_color))
            .child(
                div()
                    .font_family(horizon_theme::PIXEL)
                    .text_size(px(14.))
                    .font_weight(FontWeight::BOLD)
                    .text_color(gpui::rgb(n.ink))
                    .child(format!("{version_label}  {chevron}")),
            )
            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| {
                this.rdc_versions.picker_open = !this.rdc_versions.picker_open;
                if this.rdc_versions.picker_open && !this.rdc_versions.manifest.fetched_from_network {
                    this.rdc_refresh_versions();
                }
                cx.notify();
            }));

        let bg_label = format!(
            "BG: {}",
            horizon_launcher::themes::active_backdrop_label(self.settings.background.as_deref())
        );
        let bg_btn = div()
            .id("rdc-home-backdrop-cycle")
            .flex()
            .items_center()
            .gap(px(6.))
            .h(px(38.))
            .px(px(12.))
            .rounded(px(radius::CONTROL))
            .bg(chip_bg)
            .border_2()
            .border_b_4()
            .border_color(chip_border)
            .cursor_pointer()
            .hover(move |s| s.bg(chip_hover))
            .child(
                div()
                    .font_family(horizon_theme::PIXEL)
                    .text_size(px(14.))
                    .font_weight(FontWeight::SEMIBOLD)
                    .text_color(gpui::rgb(n.ink_soft))
                    .child(bg_label),
            )
            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| {
                let next = horizon_launcher::themes::next_backdrop_setting(
                    this.settings.background.as_deref(),
                );
                this.settings.background = Some(next.to_owned());
                this.background_error = None;
                this.save_settings();
                cx.notify();
            }));

        let mut root = div()
            .flex()
            .flex_col()
            .gap(px(10.))
            .mt(px(12.))
            .w_full()
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .items_center()
                    .gap(px(8.))
                    .child(version_btn)
                    .child(bg_btn),
            );

        let picker_t = motion::toward(
            "rdc-version-picker",
            self.rdc_versions.picker_open,
            motion::POP,
        );
        if self.rdc_versions.picker_open || picker_t > 0.01 {
            let p = picker_t.clamp(0., 1.);
            root = root.child(
                self.rdc_version_picker_panel(cx)
                    .relative()
                    .opacity(p)
                    .top(px(-motion::POP_RISE * (1. - p))),
            );
        } else if let Some(note) = &self.rdc_versions.status_notice {
            root = root.child(
                div()
                    .text_size(px(12.))
                    .text_color(gpui::rgb(n.ink_soft))
                    .child(note.clone()),
            );
        }

        root
    }

    fn rdc_version_picker_panel(&mut self, cx: &mut Context<Self>) -> Div {
        let t = self.theme;
        let n = t.night;
        let (raw_sel, resolved) = self.rdc_selected_version();
        let private_home = rdc_private_home();
        let show_snapshots = self.settings.rdc_show_snapshots;
        let latest_release = self.rdc_versions.manifest.latest_release.clone();
        let is_latest_selected = raw_sel.eq_ignore_ascii_case(LATEST_RELEASE_ID);
        let refreshing = self.rdc_versions.refreshing;
        let downloading = self.rdc_versions.downloading.clone();

        let visible: Vec<_> = self
            .rdc_versions
            .manifest
            .visible(show_snapshots)
            .into_iter()
            .cloned()
            .collect();

        let pill_bg = alpha(n.page, 0.72);
        let active_bg = alpha(n.accent_hi, 0.24);
        let hover_bg = alpha(n.accent_hi, 0.14);
        let border = alpha(n.stroke, 0.22);

        let snapshots_btn = div()
            .id("rdc-toggle-snapshots")
            .px(px(10.))
            .py(px(5.))
            .rounded(px(radius::CONTROL))
            .bg(if show_snapshots { active_bg } else { pill_bg })
            .border_1()
            .border_color(border)
            .cursor_pointer()
            .text_size(px(12.))
            .font_weight(FontWeight::MEDIUM)
            .text_color(gpui::rgb(if show_snapshots { n.ink } else { n.ink_soft }))
            .child(if show_snapshots {
                "Snapshots: On"
            } else {
                "Snapshots: Off"
            })
            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| {
                this.settings.rdc_show_snapshots = !this.settings.rdc_show_snapshots;
                this.save_settings();
                cx.notify();
            }));

        let refresh_btn = div()
            .id("rdc-refresh-versions")
            .px(px(10.))
            .py(px(5.))
            .rounded(px(radius::CONTROL))
            .bg(pill_bg)
            .border_1()
            .border_color(border)
            .cursor_pointer()
            .hover(move |s| s.bg(hover_bg))
            .text_size(px(12.))
            .font_weight(FontWeight::MEDIUM)
            .text_color(gpui::rgb(n.ink))
            .child(if refreshing {
                "Syncing…"
            } else {
                "Refresh Mojang"
            })
            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| {
                this.rdc_refresh_versions();
                cx.notify();
            }));

        let latest_row = div()
            .id("rdc-version-latest")
            .flex()
            .items_center()
            .justify_between()
            .gap(px(10.))
            .px(px(12.))
            .py(px(9.))
            .rounded(px(radius::CONTROL))
            .bg(if is_latest_selected { active_bg } else { pill_bg })
            .border_1()
            .border_color(if is_latest_selected {
                gpui::rgb(n.accent_hi).into()
            } else {
                border
            })
            .cursor_pointer()
            .hover(move |s| s.bg(hover_bg))
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(2.))
                    .child(
                        div()
                            .text_size(px(13.))
                            .font_weight(FontWeight::SEMIBOLD)
                            .text_color(gpui::rgb(n.ink))
                            .child(format!("Latest Release (tracks {latest_release})")),
                    )
                    .child(
                        div()
                            .text_size(px(11.))
                            .text_color(gpui::rgb(n.muted))
                            .child("Auto-tracks newest Minecraft 26.3+ release from Mojang"),
                    ),
            )
            .child(
                div()
                    .text_size(px(11.))
                    .font_weight(FontWeight::SEMIBOLD)
                    .text_color(gpui::rgb(if is_latest_selected {
                        n.accent_hi
                    } else {
                        n.ink_soft
                    }))
                    .child(if is_latest_selected { "Selected" } else { "Use Latest" }),
            )
            .on_click(cx.listener(|this, _: &ClickEvent, _, cx| {
                this.rdc_select_version(LATEST_RELEASE_ID.to_owned());
                cx.notify();
            }));

        let mut rows = div().flex().flex_col().gap(px(6.)).child(latest_row);

        for (idx, entry) in visible.into_iter().enumerate() {
            let status = rusty_engines::engine_status(
                &private_home,
                &entry.id,
                &self.rdc_versions.remote_modules,
            );
            let selected = !is_latest_selected && resolved == entry.id;
            let badge_color: gpui::Hsla = match &status {
                EngineStatus::BundledNative => t.success,
                EngineStatus::InstalledEngine(_) => gpui::rgb(0x4dd0e1).into(),
                EngineStatus::DownloadableEngine(_) => gpui::rgb(0xd97736).into(),
                EngineStatus::AwaitingEnginePort => t.warn,
            };
            let is_downloading = downloading.as_deref() == Some(entry.id.as_str());
            let ver_id = entry.id.clone();
            let subtitle = match &status {
                EngineStatus::BundledNative => "Native Rust 26.4.1 engine built into this APK".to_owned(),
                EngineStatus::InstalledEngine(_) => {
                    "Verified pluggable native .so installed on device".to_owned()
                }
                EngineStatus::DownloadableEngine(m) => {
                    format!(
                        "Pluggable {} engine ready{}",
                        m.abi,
                        format_size_mb(m.size)
                    )
                }
                EngineStatus::AwaitingEnginePort => {
                    "Version tracked from Mojang · awaiting pluggable native engine".to_owned()
                }
            };

            let download_action = match status.clone() {
                EngineStatus::DownloadableEngine(module) => {
                    let dl_id = SharedString::from(format!("rdc-dl-{idx}"));
                    Some(
                        div()
                            .id(dl_id)
                            .px(px(10.))
                            .py(px(5.))
                            .rounded(px(radius::CONTROL))
                            .bg(gpui::rgb(n.accent))
                            .text_size(px(12.))
                            .font_weight(FontWeight::SEMIBOLD)
                            .text_color(gpui::rgb(n.on_accent))
                            .cursor_pointer()
                            .child(if is_downloading {
                                "Downloading…"
                            } else {
                                "Download Engine"
                            })
                            .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                                this.rdc_download_engine(module.clone());
                                cx.stop_propagation();
                                cx.notify();
                            })),
                    )
                }
                _ => None,
            };

            let row = div()
                .id(SharedString::from(format!("rdc-ver-{idx}")))
                .flex()
                .flex_wrap()
                .items_center()
                .justify_between()
                .gap(px(8.))
                .px(px(12.))
                .py(px(9.))
                .rounded(px(radius::CONTROL))
                .bg(if selected { active_bg } else { pill_bg })
                .border_1()
                .border_color(if selected {
                    gpui::rgb(n.accent_hi).into()
                } else {
                    border
                })
                .cursor_pointer()
                .hover(move |s| s.bg(hover_bg))
                .child(
                    div()
                        .flex()
                        .flex_col()
                        .gap(px(2.))
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .gap(px(8.))
                                .child(
                                    div()
                                        .size(px(7.))
                                        .rounded_full()
                                        .bg(badge_color),
                                )
                                .child(
                                    div()
                                        .text_size(px(13.))
                                        .font_weight(FontWeight::SEMIBOLD)
                                        .text_color(gpui::rgb(n.ink))
                                        .child(format!("Minecraft {}", entry.id)),
                                )
                                .child(
                                    div()
                                        .px(px(6.))
                                        .py(px(2.))
                                        .rounded(px(4.))
                                        .bg(alpha(n.card, 0.9))
                                        .text_size(px(11.))
                                        .font_weight(FontWeight::MEDIUM)
                                        .text_color(badge_color)
                                        .child(status.badge()),
                                ),
                        )
                        .child(
                            div()
                                .text_size(px(11.))
                                .text_color(gpui::rgb(n.muted))
                                .child(subtitle),
                        ),
                )
                .children(download_action)
                .on_click(cx.listener(move |this, _: &ClickEvent, _, cx| {
                    this.rdc_select_version(ver_id.clone());
                    cx.notify();
                }));

            rows = rows.child(row);
        }

        let panel_bg = if t.glass {
            alpha(n.card, 0.86)
        } else {
            alpha(n.card, 0.95)
        };

        div()
            .flex()
            .flex_col()
            .gap(px(10.))
            .p(px(14.))
            .w_full()
            .max_w(px(640.))
            .rounded(px(radius::LARGE))
            .bg(panel_bg)
            .border_1()
            .border_color(border)
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .items_center()
                    .justify_between()
                    .gap(px(8.))
                    .child(
                        ui::text(14., FontWeight::SEMIBOLD, ink::FULL)
                            .child("Minecraft Versions (26.3+ → Future)"),
                    )
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap(px(6.))
                            .child(snapshots_btn)
                            .child(refresh_btn),
                    ),
            )
            .child(rows)
            .children(self.rdc_versions.status_notice.clone().map(|note| {
                div()
                    .pt(px(4.))
                    .text_size(px(12.))
                    .text_color(gpui::rgb(n.ink_soft))
                    .child(note)
            }))
    }
}
