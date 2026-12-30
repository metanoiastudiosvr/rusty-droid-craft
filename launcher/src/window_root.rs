//! The window's root: what is behind the launcher (the sunset scene or a theme's painted sky,
//! Hypr Neon's rain, the dimming away from Home) and the launcher over it, as two sibling views.
//! A view's frame dirties the views it sits in, so a drifting sky inside the launcher drew the
//! whole launcher again on every sky frame. As siblings, a sky frame draws the sky and this thin
//! root; the launcher is drawn from its last frame (GPUI Fast retains views).
use crate::{rain, scene, sky, Launcher};
use gpui::{div, prelude::*, Context, Entity, Hsla, IntoElement, Render, RenderImage, Window};
use std::sync::Arc;

/// What is behind the launcher, as its last frame asked for.
#[derive(Clone)]
pub struct Back {
    /// Behind everything, where the sky leaves gaps.
    pub side: Hsla,
    /// The sunset scene (the glass look's own) rather than a theme's sky.
    pub sunset: bool,
    pub rains: bool,
    /// The backdrop dimmed behind the work, away from Home.
    pub dim: bool,
    /// Full-screen 16-bit pixel-art backdrop rendered behind the entire launcher.
    pub image: Option<Arc<RenderImage>>,
}

impl PartialEq for Back {
    fn eq(&self, other: &Self) -> bool {
        self.side == other.side
            && self.sunset == other.sunset
            && self.rains == other.rains
            && self.dim == other.dim
            && match (&self.image, &other.image) {
                (Some(a), Some(b)) => Arc::ptr_eq(a, b),
                (None, None) => true,
                _ => false,
            }
    }
}

pub struct Backdrop {
    back: Option<Back>,
    scene: Entity<scene::Scene>,
    sky: Entity<sky::SkyView>,
    rain: Entity<rain::Rain>,
}

impl Backdrop {
    pub fn new(
        scene: Entity<scene::Scene>,
        sky: Entity<sky::SkyView>,
        rain: Entity<rain::Rain>,
    ) -> Self {
        Self {
            back: None,
            scene,
            sky,
            rain,
        }
    }

    /// Called from the launcher's frame: draws again only when something changed.
    pub fn set(&mut self, back: Back, cx: &mut Context<Self>) {
        if self.back.as_ref() != Some(&back) {
            self.back = Some(back);
            cx.notify();
        }
    }
}

impl Render for Backdrop {
    fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
        let mut back = div().absolute().top_0().left_0().size_full();
        let Some(b) = self.back.clone() else {
            return back;
        };
        back = back.bg(b.side);
        if let Some(image) = b.image {
            back = back
                .child(
                    gpui::img(image)
                        .absolute()
                        .top_0()
                        .left_0()
                        .size_full()
                        .object_fit(gpui::ObjectFit::Cover),
                )
                .child(
                    div()
                        .absolute()
                        .top_0()
                        .left_0()
                        .size_full()
                        .bg(gpui::linear_gradient(
                            180.,
                            gpui::linear_color_stop(gpui::black().opacity(0.22), 0.),
                            gpui::linear_color_stop(gpui::black().opacity(0.52), 1.),
                        )),
                );
        } else if b.sunset {
            back = back.child(self.scene.clone());
        } else {
            back = back.child(self.sky.clone());
        }
        back.when(b.rains, |d| d.child(self.rain.clone()))
            .when(b.dim, |d| {
                d.child(
                    div()
                        .absolute()
                        .top_0()
                        .left_0()
                        .size_full()
                        .bg(gpui::black().opacity(0.42)),
                )
            })
    }
}

pub struct Shell {
    backdrop: Entity<Backdrop>,
    launcher: Entity<Launcher>,
}

impl Shell {
    pub fn new(window: &mut Window, cx: &mut Context<Self>) -> Self {
        let launcher = cx.new(|cx| Launcher::new(window, cx));
        let backdrop = launcher.read(cx).backdrop.clone();
        Self { backdrop, launcher }
    }
}

impl Render for Shell {
    fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
        div()
            .relative()
            .size_full()
            .child(self.backdrop.clone())
            .child(self.launcher.clone())
    }
}
