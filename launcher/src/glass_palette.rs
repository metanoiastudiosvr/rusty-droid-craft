//! The palette (⌘K, Ctrl+K elsewhere): the mockup's `Palette`. A glass card 560 px wide at 14 %
//! of the window's height, over the dimmed launcher: a search line, then up to eight commands,
//! each its name and a hint. Arrows move, Enter runs, Esc or a click outside closes.
//!
//! The commands are the mockup's: Play each instance, Open each page and Settings, New
//! instance, Open the game folder, and from two letters on, Install or Remove the registry's
//! mods that match, in the selected instance.

use super::line_edit::{self, Key, LineEdit};
use super::*;
use crate::glass_ui::{self as ui, white};
use horizon_launcher::browser::Project;
use horizon_launcher::instances::Kind as InstanceKind;
use horizon_theme::glass::ink;
use std::path::PathBuf;
use std::sync::{Arc, Weak};

/// Commands listed at most (`slice(0, 8)`).
const SHOWN: usize = 8;

pub(super) struct Palette {
    query: LineEdit,
    focus: FocusHandle,
    /// The highlighted command.
    index: usize,
    pub(super) mods: Vec<Project>,
    asked: String,
    /// Only this open palette, on this target and query, owns the token.
    search: Arc<()>,
}

impl Palette {
    pub(super) fn new(focus: FocusHandle) -> Self {
        Self {
            query: LineEdit::new(String::new(), 80, 40),
            focus,
            index: 0,
            mods: Vec::new(),
            asked: String::new(),
            search: Arc::default(),
        }
    }

    pub(super) fn reset_mods(&mut self) {
        self.mods.clear();
        self.asked.clear();
        self.search = Arc::default();
    }

    pub(super) fn begin_mods(&mut self, query: &str) -> Weak<()> {
        self.reset_mods();
        self.asked.push_str(query);
        Arc::downgrade(&self.search)
    }

    pub(super) fn accept_mods(&mut self, search: &Weak<()>, mods: Vec<Project>) -> bool {
        if !search.ptr_eq(&Arc::downgrade(&self.search)) {
            return false;
        }
        self.mods = mods;
        true
    }
}

#[derive(Clone)]
enum Run {
    Play(String, PathBuf),
    Go(Page),
    NewInstance,
    Folder(PathBuf),
    Install(Box<Project>),
    Remove(String),
}

struct Command {
    label: String,
    hint: String,
    run: Run,
}

/// A row can outlive a refresh. Match its original folder and repeat the
/// registry uniqueness check before changing selection or starting a game.
pub(super) fn play_target<'a>(
    list: &'a [instances::Instance],
    id: &str,
    work: &std::path::Path,
) -> Option<&'a instances::Instance> {
    let i = list.iter().find(|i| i.id == id && i.work == work)?;
    match i.kind {
        InstanceKind::Pack => crate::instances_page::registry_pack_on_home(list, work),
        InstanceKind::Default | InstanceKind::Own => Some(i),
        InstanceKind::Port => None,
    }
}

impl Launcher {
    /// ⌘K: the palette opens, or closes when it is open.
    pub(super) fn palette_toggle(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if let Some(open) = self.palette.take() {
            self.palette_leaving = Some(open);
            window.focus(&self.root_focus, cx);
            return;
        }
        let focus = cx.focus_handle();
        window.focus(&focus, cx);
        self.palette = Some(Palette::new(focus));
    }

    fn palette_close(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        // Kept a moment, to ease out as it came in.
        if let Some(open) = self.palette.take() {
            self.palette_leaving = Some(open);
        }
        window.focus(&self.root_focus, cx);
    }

    /// The commands for `q` (lower case, trimmed), filtered as the mockup does.
    fn palette_commands(&self, q: &str) -> Vec<Command> {
        let instance = self.selected_instance().map_or_else(
            || "Rusty Droid Craft".to_owned(),
            crate::frame::display_instance_name,
        );
        let mut all = Vec::new();
        for i in &self.instances.list {
            if matches!(i.kind, InstanceKind::Default | InstanceKind::Own)
                || (i.kind == InstanceKind::Pack
                    && crate::instances_page::registry_pack_on_home(&self.instances.list, &i.work)
                        .is_some())
            {
                let shown = crate::frame::display_instance_name(i);
                all.push(Command {
                    label: trf("Play {name}", &[("name", &shown)]),
                    hint: tr("Instance").to_string(),
                    run: Run::Play(i.id.clone(), i.work.clone()),
                });
            }
        }
        // `in_top_bar`: a page the top bar hides stays out of the palette too.
        for (page, label, _) in
            Page::in_top_bar(self.wardrobe_shown()).chain([(Page::Settings, "Settings", "")])
        {
            all.push(Command {
                label: trf("Open {page}", &[("page", tr(label))]),
                hint: tr("Page").to_string(),
                run: Run::Go(page),
            });
        }
        all.push(Command {
            label: tr("New instance").to_string(),
            hint: tr("Instance").to_string(),
            run: Run::NewInstance,
        });
        if !crate::touch_page::wanted() {
            if let Some(home) = self.selected_instance().map(|i| i.home.clone()) {
                all.push(Command {
                    label: tr("Open the game folder").to_string(),
                    hint: crate::glass_toast::tilde(&home),
                    run: Run::Folder(home),
                });
            }
        }
        if q.chars().count() >= 2 {
            let mods = self.palette.as_ref().map_or(&[][..], |p| &p.mods[..]);
            for p in mods.iter().filter(|p| p.title.to_lowercase().contains(q)) {
                let has = self.mods_has(p);
                all.push(Command {
                    label: if has {
                        trf("Remove {name}", &[("name", &p.title)])
                    } else {
                        trf("Install {name}", &[("name", &p.title)])
                    },
                    hint: trf("Mod · {instance}", &[("instance", &instance)]),
                    run: if has {
                        Run::Remove(p.id.clone())
                    } else {
                        Run::Install(Box::new(p.clone()))
                    },
                });
            }
        }
        all.retain(|c| {
            q.is_empty() || c.label.to_lowercase().contains(q) || c.hint.to_lowercase().contains(q)
        });
        all.truncate(SHOWN);
        all
    }

    fn palette_run(&mut self, run: Run, window: &mut Window, cx: &mut Context<Self>) {
        self.palette_close(window, cx);
        match run {
            Run::Play(id, work) => {
                let Some(instance) = play_target(&self.instances.list, &id, &work).cloned() else {
                    return;
                };
                self.select_instance(&instance);
                self.go(Page::Play);
                // Play only when the Play button would; otherwise the page says what it needs.
                let running = self.client.is_some() || self.starting_client.is_some();
                let prepared = self.selected().is_some_and(|t| backend::is_prepared(t));
                if instance.java.is_some() || starts_now(prepared, self.preparing, running) {
                    self.play();
                }
            }
            Run::Go(page) => self.go(page),
            Run::NewInstance => self.open_instance_dialog(None),
            Run::Folder(home) => {
                let _ = std::fs::create_dir_all(&home);
                crate::glass_toast::open(cx, &home);
            }
            Run::Install(p) => {
                self.mods_install(crate::mods_page::InstallRequest::Palette(p));
            }
            Run::Remove(id) => {
                let _ = self.mods_remove(&id);
            }
        }
    }

    /// From two letters on, the registry is asked once for each new query.
    fn palette_ask(&mut self) {
        self.mods_load();
        let Some(p) = self.palette.as_mut() else {
            return;
        };
        let q = p.query.text().trim().to_lowercase();
        if q == p.asked {
            return;
        }
        let search = p.begin_mods(&q);
        self.mods.palette_offers.clear();
        if q.chars().count() >= 2 {
            self.palette_mods(q, search);
        }
    }

    pub(super) fn palette_overlay(
        &mut self,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Option<Stateful<Div>> {
        if self.palette.is_some() {
            self.palette_leaving = None;
            let p = motion::toward("palette", true, motion::POP);
            return self.palette_layer(p, false, window, cx);
        }
        // Closed: it eases out as it came in, drawn from what it held when it closed.
        let p = motion::toward("palette", false, motion::POP);
        if p <= 0. {
            self.palette_leaving = None;
            return None;
        }
        let ghost = self.palette_leaving.take()?;
        self.palette = Some(ghost);
        let layer = self.palette_layer(p, true, window, cx);
        self.palette_leaving = self.palette.take();
        layer
    }

    /// The palette over the dimmed launcher, `shown` of the way in (0 to 1). `leaving`: it is
    /// easing out, and takes no presses.
    fn palette_layer(
        &mut self,
        shown: f32,
        leaving: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Option<Stateful<Div>> {
        let rise = motion::POP_RISE * (1. - shown);
        let shown = shown.clamp(0., 1.);
        let p = self.palette.as_ref()?;
        let t = self.theme;
        let raw = p.query.text().to_string();
        let q = raw.trim().to_lowercase();
        let focused = p.focus.is_focused(window);
        let focus = p.focus.clone();
        let touch = crate::touch_page::wanted();
        let input = line_edit::content(
            &p.query,
            &t,
            focused,
            false,
            false,
            "Search instances, pages, or mods…",
        );
        let list = self.palette_commands(&q);
        let index = self
            .palette
            .as_ref()
            .map_or(0, |p| p.index)
            .min(list.len().saturating_sub(1));
        let runs: Vec<Run> = list.iter().map(|c| c.run.clone()).collect();
        let empty = list.is_empty();
        let size = window.viewport_size();
        let (w, h) = (
            f32::from(size.width).max(self.window_width),
            f32::from(size.height).max(200.),
        );
        let short = h < 480.;
        let card_w = if touch {
            (w - 24.).min(720.).max(280.)
        } else {
            (w - 32.).min(620.).max(320.)
        };
        let card_pad = if short {
            10.
        } else if touch {
            14.
        } else {
            10.
        };
        let top_pad = if short {
            10.
        } else {
            (h * 0.08).clamp(20., 76.)
        };
        let row_h = if short {
            46.
        } else if touch {
            54.
        } else {
            46.
        };
        let field_h = if short {
            48.
        } else if touch {
            56.
        } else {
            50.
        };
        let field_text = if touch { 17. } else { 15.5 };
        let row_text = if touch { 16. } else { 14.5 };
        let hint_text = if touch { 13.5 } else { 13. };
        let list_max_h = (h - top_pad - field_h - card_pad * 2. - 24.)
            .max(96.)
            .min(h * 0.62);
        let focus_t = motion::toward("palette-focus", focused, horizon_theme::QUICK);

        let close_btn = ui::icon_button(
            "palette-close",
            tr("Close"),
            "cancel-01",
            36.,
            18.,
            horizon_theme::glass::radius::CONTROL,
            false,
            &t,
        )
        .on_click(cx.listener(|this, _: &ClickEvent, window, cx| {
            this.palette_close(window, cx);
            cx.notify();
        }));

        let field = div()
            .id("palette-search")
            .track_focus(&focus)
            .child(crate::pad_nav::field(&focus))
            .flex()
            .items_center()
            .gap(px(12.))
            .h(px(field_h))
            .px(px(14.))
            .rounded(px(horizon_theme::glass::radius::CONTROL))
            .bg(white(0.06 + 0.04 * focus_t))
            .border_2()
            .border_color(if focus_t > 0.05 {
                ui::color(self.look.accent).opacity(0.4 + 0.55 * focus_t)
            } else {
                gpui::black().opacity(0.55)
            })
            .cursor_text()
            .font_family(horizon_theme::glass::FONT)
            .text_size(px(field_text))
            .text_color(white(ink::FULL))
            .child(ui::icon("search-01", 21., white(0.65)))
            .child(div().flex_1().min_w_0().overflow_hidden().child(input))
            .children((!touch).then(|| ui::text(12., FontWeight::NORMAL, 0.45).child(tr("Esc"))))
            .child(close_btn)
            .on_key_down(cx.listener(move |this, ev: &KeyDownEvent, window, cx| {
                let Some(p) = this.palette.as_mut() else {
                    return;
                };
                match ev.keystroke.key.as_str() {
                    "down" => p.index = p.index.saturating_add(1),
                    "up" => p.index = p.index.saturating_sub(1),
                    _ => match line_edit::handle(&mut p.query, ev, cx) {
                        Key::Enter => {
                            let q = p.query.text().trim().to_lowercase();
                            let index = p.index;
                            let list = this.palette_commands(&q);
                            if let Some(c) = list.into_iter().nth(index) {
                                this.palette_run(c.run, window, cx);
                            }
                        }
                        Key::Escape => this.palette_close(window, cx),
                        Key::Edited => {
                            p.index = 0;
                            this.palette_ask();
                        }
                        Key::Pass => return,
                        _ => {}
                    },
                }
                // Past the last command the highlight stays on it.
                let q = this
                    .palette
                    .as_ref()
                    .map(|p| p.query.text().trim().to_lowercase());
                if let Some(q) = q {
                    let last = this.palette_commands(&q).len().saturating_sub(1);
                    if let Some(p) = this.palette.as_mut() {
                        p.index = p.index.min(last);
                    }
                }
                cx.stop_propagation();
                cx.notify();
            }));
        let field =
            crate::a11y::text_input("palette-search", field, tr("Search commands"), raw.as_str());

        let mut rows = div()
            .id("palette-list")
            .flex()
            .flex_col()
            .gap(px(4.))
            .pt(px(8.))
            .max_h(px(list_max_h))
            .overflow_y_scroll();
        for (i, (c, run)) in list.into_iter().zip(runs).enumerate() {
            rows = rows.child(
                div()
                    .id(("palette-row", i))
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap(px(16.))
                    .h(px(row_h))
                    .px(px(14.))
                    .rounded(px(horizon_theme::glass::radius::ROW))
                    .when(i == index, |d| {
                        d.bg(white(0.12))
                            .border_1()
                            .border_color(ui::color(self.look.accent).opacity(0.65))
                    })
                    .cursor_pointer()
                    .on_hover(cx.listener(move |this, hovered: &bool, _, cx| {
                        if let (true, Some(p)) = (*hovered, this.palette.as_mut()) {
                            if p.index != i {
                                p.index = i;
                                cx.notify();
                            }
                        }
                    }))
                    .on_click(cx.listener(move |this, _: &ClickEvent, window, cx| {
                        this.palette_run(run.clone(), window, cx);
                        cx.notify();
                    }))
                    .child(
                        ui::text(row_text, FontWeight::MEDIUM, ink::FULL)
                            .min_w_0()
                            .truncate()
                            .child(c.label),
                    )
                    .child(
                        ui::text(hint_text, FontWeight::NORMAL, 0.55)
                            .flex_none()
                            .child(c.hint),
                    ),
            );
        }
        if empty {
            rows = rows.child(
                ui::text(row_text, FontWeight::NORMAL, 0.65)
                    .px(px(14.))
                    .py(px(16.))
                    .child(trf("Nothing matches “{query}”.", &[("query", raw.trim())])),
            );
        }

        // Responsive 16-bit blocky dialog plate sized cleanly for both narrow cover screens,
        // phone landscape, and wide unfolded inner screens (e.g. Samsung Galaxy Z Fold 8).
        let card = ui::dialog_plate(horizon_theme::glass::radius::MODAL)
            .flex()
            .flex_col()
            .top(px(-rise))
            .opacity(shown)
            .id("palette")
            .occlude()
            .w(px(card_w))
            .p(px(card_pad))
            .child(
                div()
                    .relative()
                    .flex()
                    .flex_col()
                    .w_full()
                    .child(field)
                    .child(crate::pad_nav::viewport_scope(rows)),
            )
            .on_mouse_down(gpui::MouseButton::Left, |_, _, cx| cx.stop_propagation());
        Some(
            div()
                .id("palette-scrim")
                .absolute()
                .top_0()
                .left_0()
                .size_full()
                .flex()
                .justify_center()
                .items_start()
                .pt(px(top_pad))
                .px(px(12.))
                .occlude()
                .on_scroll(|_, _, cx| cx.stop_propagation())
                .child(
                    div()
                        .absolute()
                        .top_0()
                        .left_0()
                        .size_full()
                        .opacity(shown)
                        .child(ui::scrim_backdrop()),
                )
                .child(
                    div()
                        .absolute()
                        .top_0()
                        .left_0()
                        .size_full()
                        .bg(ui::scrim())
                        .opacity(shown)
                        .on_mouse_down(
                            gpui::MouseButton::Left,
                            cx.listener(|this, _: &MouseDownEvent, window, cx| {
                                this.palette_close(window, cx);
                                cx.notify();
                            }),
                        ),
                )
                .child(card)
                // Easing out, it is already closed: a cover takes the presses meant for it.
                .when(leaving, |d| {
                    d.child(div().absolute().top_0().left_0().size_full().occlude())
                }),
        )
    }
}
