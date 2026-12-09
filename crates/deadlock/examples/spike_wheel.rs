//! Mouse wheel notches through the window, as a wheel sends them, for 5 s: one notch of
//! three lines down every 60 ms over a 50,000-line SQL editor (`-- editor`, default) or
//! a 1,000,000-row grid (`-- table`), with the app's wheel glide (`on`, default) or
//! without it (`off`). Prints frame stats like the other spikes.

#[path = "support/frames.rs"]
mod frames;

use std::time::Duration;

use deadlock::theme::{self, Palette};
use gpui_kit::base::ScrollbarHandle as _;
use gpui_kit::component::input::{Editor, EditorState};
use gpui_kit::component::table::{Column, DataTable, TableDelegate, TableState};
use gpui_kit::prelude::FluentBuilder as _;
use gpui_kit::*;

const LINES: usize = 50_000;
const ROWS: usize = 1_000_000;

struct Rows;

impl TableDelegate for Rows {
    fn columns_count(&self, _: &App) -> usize {
        8
    }

    fn rows_count(&self, _: &App) -> usize {
        ROWS
    }

    fn column(&self, col: usize, _: &App) -> Column {
        Column::new(format!("c{col}"), format!("column {col}")).width(px(140.))
    }

    fn render_td(
        &mut self,
        row: usize,
        col: usize,
        _: &mut Window,
        _: &mut Context<TableState<Self>>,
    ) -> impl IntoElement {
        div().child(format!("{row}.{col} {}", row * 7919 % 50_000))
    }
}

enum Body {
    Editor(Entity<EditorState>),
    Table(Entity<TableState<Rows>>),
}

struct Spike {
    body: Body,
    glide: bool,
    frames: frames::FrameStats,
}

impl Render for Spike {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        if self.frames.tick() {
            window.request_animation_frame();
        }
        let p = cx.global::<Palette>();
        div()
            .relative()
            .size_full()
            .bg(p.bg)
            .text_color(p.tx)
            .when(self.glide, |d| {
                d.child(deadlock::motion::wheel_glide(window, cx))
            })
            .child(match &self.body {
                Body::Editor(e) => Editor::new(e)
                    .bordered(false)
                    .h(relative(1.))
                    .font_family(theme::mono_font())
                    .text_size(theme::editor_size())
                    .into_any_element(),
                Body::Table(t) => div()
                    .size_full()
                    .font_family(theme::mono_font())
                    .text_size(theme::data_size())
                    .child(DataTable::new(t).bordered(false))
                    .into_any_element(),
            })
            .child(gpui_fps::fps_monitor(window, cx))
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let table = args.iter().any(|a| a == "table");
    let glide = !args.iter().any(|a| a == "off");
    gpui_kit::application()
        .with_assets(gpui_kit::assets::Assets)
        .run(move |cx| {
            deadlock::init(cx).expect("init");
            gpui_kit::open_window(WindowOptions::default(), cx, |window, cx| {
                theme::follow_system(window, cx);
                window.set_window_title("spike_wheel");
                let body = if table {
                    Body::Table(cx.new(|cx| TableState::new(Rows, window, cx)))
                } else {
                    let text = (0..LINES)
                        .map(|i| format!("SELECT o.id, o.total FROM orders o WHERE o.id = {i};"))
                        .collect::<Vec<_>>()
                        .join("\n");
                    Body::Editor(cx.new(|cx| {
                        EditorState::new(window, cx)
                            .language("sql")
                            .line_number(true)
                            .soft_wrap(false)
                            .default_value(text)
                    }))
                };
                let label = match (table, glide) {
                    (false, true) => "spike_wheel editor glide",
                    (false, false) => "spike_wheel editor jump",
                    (true, true) => "spike_wheel table glide",
                    (true, false) => "spike_wheel table jump",
                };
                let scrolled = match &body {
                    Body::Editor(e) => Body::Editor(e.clone()),
                    Body::Table(t) => Body::Table(t.clone()),
                };
                window
                    .spawn(cx, async move |cx| {
                        // Let the first frame lay out, then turn the wheel.
                        cx.background_executor()
                            .timer(Duration::from_millis(300))
                            .await;
                        for _ in 0..90 {
                            let sent = cx.update(|window, cx| {
                                let center = window.viewport_size().center();
                                window.dispatch_event(
                                    PlatformInput::Scroll(ScrollEvent {
                                        position: center,
                                        delta: ScrollDelta::Lines(point(0., -3.)),
                                        modifiers: Modifiers::default(),
                                        touch_phase: TouchPhase::default(),
                                        source: ScrollSource::Pointer,
                                    }),
                                    cx,
                                );
                            });
                            if sent.is_err() {
                                return;
                            }
                            cx.background_executor()
                                .timer(Duration::from_millis(60))
                                .await;
                        }
                        cx.background_executor()
                            .timer(Duration::from_millis(500))
                            .await;
                        // The same 90 notches must land at the same place either way.
                        cx.update(|_, cx| {
                            let y = match &scrolled {
                                Body::Editor(e) => e.read(cx).scroll_offset().y,
                                Body::Table(t) => t.read(cx).vertical_scroll_handle.offset().y,
                            };
                            println!("[{label}] scrolled to {y:?}");
                        })
                        .ok();
                    })
                    .detach();
                cx.new(|_| Spike {
                    body,
                    glide,
                    frames: frames::FrameStats::new(label, Duration::from_secs(5)),
                })
            })
            .expect("open window");
        });
}
