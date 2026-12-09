//! The Settings tab from the design's `Settings` artboard: Project (this project's name,
//! color, pattern, connections and Delete project), General (appearance, editor, results, safety and the first
//! shortcuts), Shortcuts (every binding) and Remote (phone access, paired phones). Each change is saved and applied at once.

use std::net::IpAddr;
use std::path::PathBuf;

use deadlock_core::connection::{ConnectionConfig, Engine, Environment};
use deadlock_core::project::Pattern;
use deadlock_core::settings::{
    EDITOR_SIZES, Indent, KeywordCase, PAGE_SIZES, ResultsPlace, Settings, Theme, TxDefault,
    UI_SIZES,
};
use gpui_kit::base::Button;
use gpui_kit::component::IndexPath;
use gpui_kit::component::checkbox::Checkbox;
use gpui_kit::component::input::{Input, InputEvent, InputState};
use gpui_kit::component::select::{Select, SelectEvent, SelectState};
use gpui_kit::prelude::FluentBuilder as _;
use gpui_kit::{
    AnyElement, App, AppContext as _, Context, Entity, FontWeight, InteractiveElement, IntoElement,
    ParentElement, Render, SharedString, StatefulInteractiveElement, Styled, Subscription,
    Transformation, WeakEntity, Window, div, px, radians, relative, white,
};

use crate::assets::{Icon, icon};
use crate::keymap::{self, ENTRIES, Entry};
use crate::settings::{self, get};
use crate::shell::{Shell, pattern_layer};
use crate::theme::{Palette, RADIUS, data_size, mono_font, row_height, small_size};
use crate::ui::Clickable as _;

type Choice = Entity<SelectState<Vec<SharedString>>>;
/// A font picker: the installed families, searchable, "Default (…)" first.
type FontChoice = Entity<SelectState<gpui_kit::component::select::SearchableVec<SharedString>>>;

/// The font picker for `current` (empty: the shipped `default`); a pick sets it with
/// `set`, and "Default (…)" stores an empty name.
fn font_choice(
    current: &str,
    default: &'static str,
    set: fn(&mut Settings, String),
    subs: &mut Vec<Subscription>,
    window: &mut Window,
    cx: &mut Context<SettingsTab>,
) -> FontChoice {
    use gpui_kit::component::select::SearchableVec;
    let first: SharedString = format!("Default ({default})").into();
    let mut names = cx.text_system().all_font_names();
    names.sort_by_key(|n| n.to_lowercase());
    names.dedup();
    let items: Vec<SharedString> = std::iter::once(first.clone())
        .chain(names.into_iter().map(SharedString::from))
        .collect();
    let at = items
        .iter()
        .position(|n| !current.is_empty() && n.as_ref() == current)
        .unwrap_or(0);
    let state = cx.new(|cx| {
        SelectState::new(
            SearchableVec::new(items),
            Some(IndexPath::default().row(at)),
            window,
            cx,
        )
        .searchable(true)
    });
    subs.push(cx.subscribe(
        &state,
        move |_, _, e: &SelectEvent<SearchableVec<SharedString>>, cx| {
            let SelectEvent::Confirm(Some(name)) = e else {
                return;
            };
            let name = if *name == first {
                String::new()
            } else {
                name.to_string()
            };
            settings::update(cx, |s| set(s, name));
        },
    ));
    state
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Section {
    /// This project's own settings, kept in its `project.toml`.
    Project,
    General,
    Shortcuts,
    /// Phone access and the paired phones.
    Remote,
}

/// The General section shows this many shortcuts; the rest are in Shortcuts.
const GENERAL_SHORTCUTS: [&str; 4] = ["run", "run-all", "console", "search"];

/// A shortcut row waiting for its new keys.
struct Capture {
    id: &'static str,
    /// Keys already used by another action: shown with Swap.
    conflict: Option<(String, &'static Entry)>,
    _intercept: Subscription,
}

pub struct SettingsTab {
    section: Section,
    ui_size: Choice,
    editor_size: Choice,
    ui_font: FontChoice,
    mono_font: FontChoice,
    indent: Choice,
    keywords: Choice,
    page_size: Choice,
    null_text: Entity<InputState>,
    /// The remote server's address and port, applied on Enter or when focus leaves.
    remote_address: Entity<InputState>,
    remote_port: Entity<InputState>,
    /// Filters every section's settings and shortcuts at once while it holds text.
    search: Entity<InputState>,
    /// The section last drawn, and when it changed, for the body's fade.
    shown: Option<Section>,
    switched: Option<crate::motion::Recent<()>>,
    capture: Option<Capture>,
    /// Held while a shortcut is captured.
    focus: gpui_kit::FocusHandle,
    /// The project whose history Clear history deletes.
    root: PathBuf,
    /// The window's shell, which holds the project's `project.toml`.
    shell: WeakEntity<Shell>,
    /// The project's display name, saved as it is typed.
    name: Entity<InputState>,
    /// The last Project change could not be written.
    look_error: Option<String>,
    _subs: Vec<Subscription>,
}

/// The select's row for `value` among `options`.
fn row_of<T: PartialEq>(options: &[T], value: &T) -> usize {
    options.iter().position(|o| o == value).unwrap_or(0)
}

fn indent_row(i: Indent) -> usize {
    match i {
        Indent::Two => 0,
        Indent::Four => 1,
        Indent::Tab => 2,
    }
}

fn case_row(k: KeywordCase) -> usize {
    match k {
        KeywordCase::Lower => 0,
        KeywordCase::Upper => 1,
        KeywordCase::Keep => 2,
    }
}

impl SettingsTab {
    /// `name` is the project's display name as saved; the tab is made inside an update
    /// of `shell`, so it cannot read it there.
    pub fn new(
        root: PathBuf,
        shell: WeakEntity<Shell>,
        name: Option<String>,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Self {
        let s = get(cx).clone();
        let mut subs = Vec::new();
        let mut choice = |labels: Vec<SharedString>,
                          at: usize,
                          set: fn(&mut Settings, usize),
                          window: &mut Window,
                          cx: &mut Context<Self>| {
            let state = cx
                .new(|cx| SelectState::new(labels, Some(IndexPath::default().row(at)), window, cx));
            subs.push(cx.subscribe(
                &state,
                move |_, s, _: &SelectEvent<Vec<SharedString>>, cx| {
                    let Some(row) = s.read(cx).selected_index(cx).map(|i| i.row) else {
                        return;
                    };
                    settings::update(cx, |st| set(st, row));
                },
            ));
            state
        };
        let px_labels = |sizes: &[u8]| {
            sizes
                .iter()
                .map(|n| format!("{n} px").into())
                .collect::<Vec<_>>()
        };
        let ui_size = choice(
            px_labels(&UI_SIZES),
            row_of(&UI_SIZES, &s.ui_size),
            |s, r| s.ui_size = UI_SIZES[r.min(UI_SIZES.len() - 1)],
            window,
            cx,
        );
        let editor_size = choice(
            px_labels(&EDITOR_SIZES),
            row_of(&EDITOR_SIZES, &s.editor_size),
            |s, r| s.editor_size = EDITOR_SIZES[r.min(EDITOR_SIZES.len() - 1)],
            window,
            cx,
        );
        let indent = choice(
            vec!["2 spaces".into(), "4 spaces".into(), "Tab".into()],
            indent_row(s.indent),
            |s, r| {
                s.indent = match r {
                    0 => Indent::Two,
                    1 => Indent::Four,
                    _ => Indent::Tab,
                }
            },
            window,
            cx,
        );
        let keywords = choice(
            vec![
                "lower case".into(),
                "UPPER CASE".into(),
                "Leave as typed".into(),
            ],
            case_row(s.keyword_case),
            |s, r| {
                s.keyword_case = match r {
                    0 => KeywordCase::Lower,
                    1 => KeywordCase::Upper,
                    _ => KeywordCase::Keep,
                }
            },
            window,
            cx,
        );
        let page_size = choice(
            PAGE_SIZES
                .iter()
                .map(|n| crate::export::grouped(*n as usize).into())
                .collect(),
            row_of(&PAGE_SIZES, &s.page_size),
            |s, r| s.page_size = PAGE_SIZES[r.min(PAGE_SIZES.len() - 1)],
            window,
            cx,
        );
        let ui_font = font_choice(
            &s.ui_font,
            crate::theme::DEFAULT_UI_FONT,
            |s, f| s.ui_font = f,
            &mut subs,
            window,
            cx,
        );
        let mono_font = font_choice(
            &s.mono_font,
            crate::theme::DEFAULT_MONO_FONT,
            |s, f| s.mono_font = f,
            &mut subs,
            window,
            cx,
        );
        let null_text = cx.new(|cx| InputState::new(window, cx).default_value(s.null_text.clone()));
        subs.push(cx.subscribe(&null_text, |_, input, e: &InputEvent, cx| {
            if matches!(e, InputEvent::Change) {
                let text = input.read(cx).value().to_string();
                settings::update(cx, |s| s.null_text = text);
            }
        }));
        let remote_address = cx.new(|cx| {
            InputState::new(window, cx)
                .placeholder("VPN address, e.g. 100.64.0.5")
                .default_value(s.remote.address.clone())
        });
        // Not per keystroke: each change restarts the server.
        subs.push(
            cx.subscribe(&remote_address, |_, input, e: &InputEvent, cx| {
                if matches!(e, InputEvent::PressEnter { .. } | InputEvent::Blur) {
                    let text = input.read(cx).value().trim().to_owned();
                    settings::update(cx, |s| s.remote.address = text);
                }
            }),
        );
        let remote_port =
            cx.new(|cx| InputState::new(window, cx).default_value(s.remote.port.to_string()));
        subs.push(cx.subscribe_in(
            &remote_port,
            window,
            |_, input, e: &InputEvent, window, cx| {
                if !matches!(e, InputEvent::PressEnter { .. } | InputEvent::Blur) {
                    return;
                }
                match input.read(cx).value().trim().parse::<u16>() {
                    Ok(port) if port != 0 => settings::update(cx, |s| s.remote.port = port),
                    // Not a port: the saved one comes back.
                    _ => {
                        let saved = get(cx).remote.port.to_string();
                        input.update(cx, |i, cx| i.set_value(saved, window, cx));
                    }
                }
            },
        ));
        let search = cx.new(|cx| InputState::new(window, cx).placeholder("Search settings"));
        subs.push(cx.subscribe(&search, |_, _, e: &InputEvent, cx| {
            if matches!(e, InputEvent::Change) {
                cx.notify();
            }
        }));
        let folder = deadlock_core::project::folder_name(&root);
        let name = cx.new(|cx| {
            InputState::new(window, cx)
                .placeholder(folder)
                .default_value(name.unwrap_or_default())
        });
        subs.push(
            cx.subscribe_in(&name, window, |this, _, e: &InputEvent, window, cx| {
                // Saved on every change: a window closed right after typing keeps it.
                if matches!(e, InputEvent::Change) {
                    this.set_look(|_, _| {}, window, cx);
                }
            }),
        );
        Self {
            section: Section::General,
            ui_size,
            editor_size,
            ui_font,
            mono_font,
            indent,
            keywords,
            page_size,
            null_text,
            remote_address,
            remote_port,
            search,
            shown: None,
            switched: None,
            capture: None,
            root,
            shell,
            name,
            look_error: None,
            focus: cx.focus_handle(),
            _subs: subs,
        }
    }

    pub(crate) fn show(&mut self, section: Section, cx: &mut Context<Self>) {
        self.section = section;
        cx.notify();
    }

    /// The project's name, color and pattern as saved.
    fn look(&self, cx: &App) -> Option<(Option<String>, Option<String>, Pattern)> {
        let config = &self.shell.upgrade()?.read(cx).project().config;
        Some((config.name.clone(), config.color.clone(), config.pattern))
    }

    /// Saves the typed name with the saved color and pattern, `change` applied, through
    /// the shell; a failed write is shown in the section. Nothing changed: no write.
    fn set_look(
        &mut self,
        change: impl FnOnce(&mut Option<String>, &mut Pattern),
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        let (Some(shell), Some(saved)) = (self.shell.upgrade(), self.look(cx)) else {
            return;
        };
        let (mut color, mut pattern) = (saved.1.clone(), saved.2);
        change(&mut color, &mut pattern);
        let typed = self.name.read(cx).value().trim().to_owned();
        let typed = (!typed.is_empty()).then_some(typed);
        if (&typed, &color, pattern) == (&saved.0, &saved.1, saved.2) {
            return;
        }
        let saved = shell.update(cx, |s, cx| s.set_look(typed, color, pattern, window, cx));
        self.look_error = saved
            .err()
            .map(|e| format!("The project settings cannot be saved: {e}"));
        cx.notify();
    }

    /// Keeps the selects in step with settings changed elsewhere (another window).
    fn sync(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let s = get(cx).clone();
        let want = [
            (&self.ui_size, row_of(&UI_SIZES, &s.ui_size)),
            (&self.editor_size, row_of(&EDITOR_SIZES, &s.editor_size)),
            (&self.indent, indent_row(s.indent)),
            (&self.keywords, case_row(s.keyword_case)),
            (&self.page_size, row_of(&PAGE_SIZES, &s.page_size)),
        ];
        for (state, row) in want {
            if state.read(cx).selected_index(cx).map(|i| i.row) != Some(row) {
                state.update(cx, |st, cx| {
                    st.set_selected_index(Some(IndexPath::default().row(row)), window, cx);
                });
            }
        }
    }

    /// Change: the next key combination becomes the binding of `id`. Focus leaving
    /// the tab (a click elsewhere, another window) ends the capture.
    fn start_capture(&mut self, id: &'static str, window: &mut Window, cx: &mut Context<Self>) {
        window.focus(&self.focus, cx);
        let this = cx.entity().downgrade();
        let focus = self.focus.clone();
        let intercept = cx.intercept_keystrokes(move |e, window, cx| {
            if !focus.is_focused(window) {
                let _ = this.update(cx, |t, cx| {
                    t.capture = None;
                    cx.notify();
                });
                return;
            }
            cx.stop_propagation();
            let key = e.keystroke.clone();
            let _ = this.update(cx, |t, cx| t.captured(&key, cx));
        });
        self.capture = Some(Capture {
            id,
            conflict: None,
            _intercept: intercept,
        });
        cx.notify();
    }

    fn captured(&mut self, key: &gpui_kit::Keystroke, cx: &mut Context<Self>) {
        let Some(c) = &mut self.capture else { return };
        if key.key == "escape" && !key.modifiers.modified() {
            self.capture = None;
            cx.notify();
            return;
        }
        let Some(keys) = keymap::keystroke_text(key) else {
            return;
        };
        if let Some(other) = keymap::conflict(c.id, &keys, cx) {
            c.conflict = Some((keys, other));
            cx.notify();
            return;
        }
        let id = c.id;
        self.capture = None;
        set_keys(id, &keys, cx);
    }

    /// Swap: the conflicting action takes this one's keys.
    fn swap(&mut self, cx: &mut Context<Self>) {
        let Some(c) = self.capture.take() else { return };
        let Some((keys, other)) = c.conflict else {
            return;
        };
        let mine = keymap::keys(c.id, cx);
        let (id, other_id) = (c.id, other.id);
        settings::update(cx, |s| {
            override_keys(s, id, &keys);
            override_keys(s, other_id, &mine);
        });
        cx.notify();
    }

    fn reset_shortcuts(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let answer = crate::dialog::ask(
            window,
            cx,
            crate::dialog::Ask::new(
                "Reset every shortcut to its default?",
                &["Reset all", "Cancel"],
            )
            .text("Your own key bindings are removed.")
            .danger(true),
        );
        cx.spawn(async move |_, cx| {
            if answer.await == Some(0) {
                cx.update(|cx| settings::update(cx, |s| s.shortcuts.clear()));
            }
        })
        .detach();
    }

    fn clear_history(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let name = self.shell.upgrade().map_or_else(
            || deadlock_core::project::folder_name(&self.root),
            |s| s.read(cx).project().name(),
        );
        let answer = crate::dialog::ask(
            window,
            cx,
            crate::dialog::Ask::new(
                format!("Clear the query history of {name}?"),
                &["Clear history", "Cancel"],
            )
            .text("Every statement recorded for this project is deleted. This cannot be undone.")
            .danger(true),
        );
        let root = self.root.clone();
        cx.spawn(async move |_, cx| {
            if answer.await != Some(0) {
                return;
            }
            cx.update(|cx| {
                let Some(db) = cx.global::<crate::app::HistoryDb>().0.clone() else {
                    return;
                };
                let rx = cx.global::<crate::app::Db>().0.spawn_blocking(move || {
                    db.lock()
                        .unwrap_or_else(std::sync::PoisonError::into_inner)
                        .clear(&root)
                });
                cx.spawn(async move |cx| {
                    if let Ok(Err(e)) = rx.await {
                        eprintln!("deadlock: history: {e}");
                    }
                    // Open History panels list the empty history.
                    cx.update(crate::shell::history_cleared);
                })
                .detach();
            });
        })
        .detach();
    }
}

/// Stores `keys` for `id`, or drops the override when they are the default.
fn override_keys(s: &mut Settings, id: &str, keys: &str) {
    if keymap::entry(id).is_some_and(|e| e.default == keys) {
        s.shortcuts.remove(id);
    } else {
        s.shortcuts.insert(id.to_owned(), keys.to_owned());
    }
}

fn set_keys(id: &str, keys: &str, cx: &mut App) {
    settings::update(cx, |s| override_keys(s, id, keys));
}

/// `.b.bo` buttons, filled with `--tx` while pressed.
fn seg_button(
    id: SharedString,
    label: &'static str,
    on: bool,
    p: &Palette,
) -> gpui_kit::Stateful<gpui_kit::Div> {
    let (bg, fg, border, hover) = if on {
        (p.tx, p.bg, p.tx, p.tx)
    } else {
        (p.bg, p.tx, p.line2, p.hover)
    };
    div()
        .id(id)
        .flex()
        .items_center()
        .h(row_height())
        .px(px(8.))
        .border_1()
        .border_color(border)
        .rounded(RADIUS)
        .bg(bg)
        .text_color(fg)
        .whitespace_nowrap()
        .hover(move |s| s.bg(hover))
        .child(label)
}

/// A label and its help text (`.lbl`).
fn label(
    title: &str,
    help: Option<String>,
    help_color: Option<gpui_kit::Hsla>,
    p: &Palette,
) -> gpui_kit::Div {
    div()
        .flex_grow(1.)
        .flex_basis(px(260.))
        .min_w_0()
        .flex()
        .flex_col()
        .gap(px(2.))
        .child(SharedString::from(title.to_owned()))
        .when_some(help, |d, h| {
            d.child(
                div()
                    .text_size(small_size())
                    .text_color(help_color.unwrap_or(p.tx3))
                    .child(h),
            )
        })
}

thread_local! {
    /// The settings search while a body is built: its lowercase words (none when not
    /// searching), and the matching rows since the last fieldset.
    static SEARCH: std::cell::RefCell<(Vec<String>, usize)> =
        const { std::cell::RefCell::new((Vec::new(), 0)) };
}

/// Whether `text` holds every word searched for; counts a match toward the fieldset.
fn found(text: &str) -> bool {
    SEARCH.with_borrow_mut(|(words, hits)| {
        let text = text.to_lowercase();
        let hit = words.iter().all(|w| text.contains(w.as_str()));
        *hits += usize::from(hit && !words.is_empty());
        hit
    })
}

/// A setting row with its label, hidden while a search misses it.
fn labeled(
    title: &str,
    help: Option<String>,
    help_color: Option<gpui_kit::Hsla>,
    p: &Palette,
) -> gpui_kit::Div {
    let hit = found(&format!("{title} {}", help.as_deref().unwrap_or_default()));
    row(p)
        .child(label(title, help, help_color, p))
        .when(!hit, |d| d.hidden())
}

/// A setting row (`.row`).
fn row(p: &Palette) -> gpui_kit::Div {
    div()
        .flex()
        .flex_wrap()
        .items_center()
        .gap_x(px(24.))
        .gap_y(px(6.))
        .min_h(px(44.))
        .py(px(6.))
        .border_b_1()
        .border_color(p.line)
}

/// A fieldset with its legend. While searching, one with no matching row is hidden,
/// unless its legend matches.
fn fieldset(legend: &'static str, rows: Vec<AnyElement>) -> gpui_kit::Div {
    let empty = SEARCH.with_borrow_mut(|(words, hits)| {
        let legend = legend.to_lowercase();
        let shown =
            words.is_empty() || *hits > 0 || words.iter().all(|w| legend.contains(w.as_str()));
        *hits = 0;
        !shown
    });
    div()
        .flex()
        .flex_col()
        .min_w_0()
        .child(
            div()
                .mb(px(4.))
                .font_weight(FontWeight::SEMIBOLD)
                .child(legend),
        )
        .children(rows)
        // Last: a display set after it would show the fieldset again.
        .when(empty, |d| d.hidden())
}

/// A key chip (`.kb`).
fn kb(keys: &str, capturing: bool, p: &Palette) -> gpui_kit::Div {
    div()
        .flex_none()
        .px(px(6.))
        .py(px(2.))
        .border_1()
        .border_color(if capturing { p.blue } else { p.line2 })
        .rounded(px(4.))
        .bg(p.panel)
        .font_family(mono_font())
        .text_size(small_size())
        .when(capturing, |d| {
            d.shadow(vec![gpui_kit::BoxShadow {
                color: p.sel,
                offset: gpui_kit::point(px(0.), px(0.)),
                blur_radius: px(0.),
                spread_radius: px(2.),
                inset: false,
            }])
        })
        .child(keymap::display(keys))
}

fn small_button(
    id: impl Into<gpui_kit::ElementId>,
    label: SharedString,
    p: &Palette,
) -> gpui_kit::Stateful<gpui_kit::Div> {
    div()
        .id(id)
        .flex()
        .flex_none()
        .items_center()
        .h(row_height())
        .px(px(8.))
        .border_1()
        .border_color(p.line2)
        .rounded(RADIUS)
        .text_color(p.tx)
        .whitespace_nowrap()
        .hover(|s| s.bg(p.hover))
        .child(label)
}

fn checkbox(id: &'static str, on: bool, set: fn(&mut Settings, bool)) -> Checkbox {
    Checkbox::new(id)
        .checked(on)
        .cursor_pointer()
        .on_click(move |checked: &bool, _, cx| {
            let v = *checked;
            settings::update(cx, |s| set(s, v));
        })
}

/// A Pattern tile: the pattern in `color` over its tint, the label under it, ringed
/// while chosen.
fn pattern_tile(pattern: Pattern, color: gpui_kit::Hsla, on: bool, p: &Palette) -> gpui_kit::Div {
    let preview = div()
        .relative()
        .w(px(64.))
        .h(px(32.))
        .overflow_hidden()
        .rounded(RADIUS)
        .border_2()
        .border_color(if on { p.tx } else { p.line2 })
        .bg(crate::color::over(color, crate::shell::BAND_ALPHA, p.panel))
        .children(pattern_layer(pattern, color, p).map(|l| l.right_0()));
    div()
        .flex()
        .flex_col()
        .items_center()
        .gap(px(4.))
        .text_size(small_size())
        .text_color(if on { p.tx } else { p.tx2 })
        .child(preview)
        .child(pattern.label())
}

/// `user@host:port` as the Connections block shows it; Redis and a blank user leave
/// the user out.
fn short_address(c: &ConnectionConfig) -> String {
    if c.engine == Engine::Redis || c.user.is_empty() {
        format!("{}:{}", c.host, c.port)
    } else {
        format!("{}@{}:{}", c.user, c.host, c.port)
    }
}

/// A grey tag beside a connection's name (`Read-only`).
fn tag(text: &'static str, p: &Palette) -> gpui_kit::Div {
    div()
        .flex_none()
        .px(px(6.))
        .py(px(1.))
        .border_1()
        .border_color(p.line2)
        .rounded(px(4.))
        .text_size(small_size())
        .text_color(p.tx2)
        .child(text)
}

/// A connection row being dragged by its grip in the Connections block.
#[derive(Clone)]
struct DragConn {
    from: usize,
    name: SharedString,
}

impl Render for DragConn {
    fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let p = *cx.global::<Palette>();
        div()
            .px(px(10.))
            .py(px(4.))
            .border_1()
            .border_color(p.line2)
            .rounded(RADIUS)
            .bg(p.panel)
            .text_color(p.tx)
            .font_weight(FontWeight::MEDIUM)
            .child(self.name.clone())
    }
}

/// The six dots a row is dragged by.
fn grip(p: &Palette) -> gpui_kit::Div {
    let dots = || {
        div()
            .flex()
            .gap(px(2.))
            .children((0..2).map(|_| div().size(px(2.)).rounded_full().bg(p.tx3)))
    };
    div()
        .flex()
        .flex_col()
        .gap(px(2.))
        .children((0..3).map(|_| dots()))
}

/// A square button with a chevron, for Move up (`up`) and Move down.
fn move_button(id: SharedString, up: bool, on: bool, p: &Palette) -> Button {
    let chevron = icon(Icon::ChevronDown, if on { p.tx2 } else { p.tx3 }).when(up, |i| {
        i.with_transformation(Transformation::rotate(radians(std::f32::consts::PI)))
    });
    Button::new(gpui_kit::ElementId::Name(id))
        .size(row_height())
        .flex_none()
        .border_1()
        .border_color(if on { p.line2 } else { p.line })
        .rounded(RADIUS)
        .when(on, |b| b.cursor_pointer().hover(|s| s.bg(p.hover)))
        .focus(|s| s.border_color(p.blue))
        .disabled(!on)
        .accessibility_label(if up { "Move up" } else { "Move down" })
        .tooltip(move |window, cx| {
            gpui_kit::component::tooltip::Tooltip::new(if up { "Move up" } else { "Move down" })
                .build(window, cx)
        })
        .child(chevron)
}

impl SettingsTab {
    /// Moves a connection in `project.toml` through the shell; a failed write is
    /// shown at the top of the section and the order stays.
    fn move_connection(&mut self, from: usize, to: usize, cx: &mut Context<Self>) {
        let Some(shell) = self.shell.upgrade() else {
            return;
        };
        let saved = shell.update(cx, |s, cx| s.move_connection(from, to, cx));
        self.look_error = saved
            .err()
            .map(|e| format!("The connection order cannot be saved: {e}"));
        cx.notify();
    }

    /// Runs `f` on the window's shell.
    fn on_shell(
        &self,
        window: &mut Window,
        cx: &mut Context<Self>,
        f: impl FnOnce(&mut Shell, &mut Window, &mut Context<Shell>),
    ) {
        if let Some(shell) = self.shell.upgrade() {
            shell.update(cx, |s, cx| f(s, window, cx));
        }
    }

    /// The Connections block: New connection, then each connection in sidebar order
    /// with a grip to drag it, Move up / Move down, Edit, Duplicate and Delete.
    fn connections(&self, cx: &mut Context<Self>) -> gpui_kit::Div {
        let p = *cx.global::<Palette>();
        let Some(shell) = self.shell.upgrade() else {
            return div();
        };
        let list = shell.read(cx).project().config.connections.clone();
        let head = labeled(
            "Servers this project connects to",
            Some("Saved in project.toml; passwords stay in the system keychain.".into()),
            None,
            &p,
        )
        .child(
            small_button("project-new-connection", "New connection".into(), &p).clickable(
                cx.listener(|this, _, window, cx| {
                    this.on_shell(window, cx, |s, window, cx| s.new_connection(window, cx));
                }),
            ),
        );
        let empty = list
            .is_empty()
            .then(|| row(&p).text_color(p.tx3).child("No connections yet."));
        let last = list.len().saturating_sub(1);
        let rows = list.into_iter().enumerate().map(|(i, c)| {
            let mover = |up: bool| {
                let to = if up { i.wrapping_sub(1) } else { i + 1 };
                let on = if up { i > 0 } else { i < last };
                // Keyed by connection: focus stays on the button as its row moves.
                let id = format!("project-conn-{}-{}", if up { "up" } else { "down" }, c.id);
                move_button(id.into(), up, on, &p).on_click(cx.listener(move |this, _, _, cx| {
                    this.move_connection(i, to, cx);
                }))
            };
            let drag = DragConn {
                from: i,
                name: c.name.clone().into(),
            };
            let color = c.color.as_deref().and_then(crate::color::parse_hex);
            let action =
                |id: &'static str,
                 text: &'static str,
                 run: fn(&mut Shell, &str, &mut Window, &mut Context<Shell>)| {
                    let conn = c.id.clone();
                    small_button((id, i), text.into(), &p).clickable(cx.listener(
                        move |this, _, window, cx| {
                            let conn = conn.clone();
                            this.on_shell(window, cx, move |s, window, cx| {
                                run(s, &conn, window, cx)
                            });
                        },
                    ))
                };
            row(&p)
                .drag_over::<DragConn>(move |s, _, _, _| s.bg(p.hover))
                .on_drop(cx.listener(move |this, d: &DragConn, _, cx| {
                    this.move_connection(d.from, i, cx);
                }))
                .child(
                    div()
                        .id(("project-conn-grip", i))
                        .flex_none()
                        .px(px(4.))
                        .py(px(6.))
                        .mr(px(-16.))
                        .cursor_grab()
                        .child(grip(&p))
                        .on_drag(drag, |d, _, _, cx| cx.new(|_| d.clone())),
                )
                .child(
                    div()
                        .flex_grow(1.)
                        .flex_basis(px(260.))
                        .min_w_0()
                        .flex()
                        .flex_col()
                        .gap(px(2.))
                        .child(
                            div()
                                .flex()
                                .items_center()
                                .gap(px(6.))
                                .child(crate::ui::dot(color.unwrap_or(p.tx3)))
                                .child(
                                    div()
                                        .min_w_0()
                                        .overflow_hidden()
                                        .text_ellipsis()
                                        .whitespace_nowrap()
                                        .font_weight(FontWeight::MEDIUM)
                                        .child(c.name.clone()),
                                )
                                .when(c.environment == Environment::Production, |d| {
                                    d.child(crate::dialog::production_badge(&p))
                                })
                                .when(c.read_only, |d| d.child(tag("Read-only", &p))),
                        )
                        .child(
                            div()
                                .pl(px(14.))
                                .text_size(small_size())
                                .text_color(p.tx3)
                                .overflow_hidden()
                                .text_ellipsis()
                                .whitespace_nowrap()
                                .child(format!("{} · {}", c.engine.label(), short_address(&c))),
                        ),
                )
                .child(
                    div()
                        .flex()
                        .gap(px(6.))
                        .child(mover(true))
                        .child(mover(false))
                        .child(action("project-conn-edit", "Edit", |s, id, w, cx| {
                            s.edit_connection(id, true, w, cx);
                        }))
                        .child(action(
                            "project-conn-duplicate",
                            "Duplicate",
                            |s, id, w, cx| {
                                s.edit_connection(id, false, w, cx);
                            },
                        ))
                        .child(
                            action("project-conn-delete", "Delete", |s, id, w, cx| {
                                s.delete_connection(id, w, cx);
                            })
                            .text_color(p.danger),
                        ),
                )
        });
        let mut all: Vec<gpui_kit::Div> = std::iter::once(head).chain(empty).chain(rows).collect();
        if let Some(last) = all.pop() {
            all.push(last.border_b_0());
        }
        fieldset(
            "Connections",
            all.into_iter().map(IntoElement::into_any_element).collect(),
        )
    }

    /// The Danger zone: Delete project….
    fn danger_zone(&self, cx: &mut Context<Self>) -> gpui_kit::Div {
        let p = *cx.global::<Palette>();
        fieldset(
            "Danger zone",
            vec![
                labeled(
                    "Delete project",
                    Some(
                        "Removes Deadlock's data for this folder: connections, saved \
                         passwords, query history, schema cache, diagrams and consoles. \
                         The folder and your files stay."
                            .into(),
                    ),
                    None,
                    &p,
                )
                .border_b_0()
                .child(
                    small_button("project-delete", "Delete project…".into(), &p)
                        .text_color(p.danger)
                        .clickable(cx.listener(|this, _, window, cx| {
                            this.on_shell(window, cx, |s, window, cx| {
                                s.delete_project(window, cx);
                            });
                        })),
                )
                .into_any_element(),
            ],
        )
    }

    /// The Project section: name, color and pattern, connections, Delete project.
    fn project(&self, cx: &mut Context<Self>) -> Vec<AnyElement> {
        let p = *cx.global::<Palette>();
        let Some((_, color, pattern)) = self.look(cx) else {
            return Vec::new();
        };
        let swatches = std::iter::once(("None", None)).chain(
            crate::color::PALETTE
                .iter()
                .map(|(name, hex)| (*name, Some(*hex))),
        );
        let swatches =
            div()
                .flex()
                .flex_wrap()
                .gap(px(6.))
                .children(swatches.map(|(label, hex)| {
                    let on = color.as_deref().map(str::to_lowercase).as_deref() == hex;
                    let fill = hex.and_then(crate::color::parse_hex);
                    div()
                        .id(SharedString::from(format!("project-color-{label}")))
                        .size(px(24.))
                        .flex_none()
                        .flex()
                        .items_center()
                        .justify_center()
                        .rounded_full()
                        .border_2()
                        .border_color(if on { p.tx } else { p.line2 })
                        .when(hex.is_none(), |d| {
                            d.child(icon(Icon::Close, p.tx3).size(px(12.)))
                        })
                        .when_some(fill, |d, c| {
                            d.bg(c)
                                .when(on, |d| d.child(icon(Icon::Commit, white()).size(px(12.))))
                        })
                        .tooltip(move |window, cx| {
                            gpui_kit::component::tooltip::Tooltip::new(label).build(window, cx)
                        })
                        .clickable(cx.listener(move |this, _, window, cx| {
                            this.set_look(|c, _| *c = hex.map(str::to_owned), window, cx);
                        }))
                }));
        // Without a color the tiles show the pattern in grey; it shows once a color is set.
        let tint = color
            .as_deref()
            .and_then(crate::color::parse_hex)
            .unwrap_or(p.tx3);
        let tiles = div().flex().gap(px(8.)).children(Pattern::ALL.map(|pat| {
            div()
                .id(SharedString::from(format!(
                    "project-pattern-{}",
                    pat.label()
                )))
                .child(pattern_tile(pat, tint, pat == pattern, &p))
                .clickable(cx.listener(move |this, _, window, cx| {
                    this.set_look(|_, p| *p = pat, window, cx);
                }))
        }));
        let look = fieldset(
            "Name and color",
            vec![
                labeled(
                        "Name",
                        Some("Shown in the title bar, the window title and recent projects. The folder keeps its name.".into()),
                        None,
                        &p,
                    )
                    .child(div().w(px(240.)).child(
                        gpui_kit::Styled::h(Input::new(&self.name), row_height()),
                    ))
                    .into_any_element(),
                labeled(
                        "Color",
                        Some("Tints the title bar, so this project's windows stand out.".into()),
                        None,
                        &p,
                    )
                    .child(swatches)
                    .into_any_element(),
                labeled(
                        "Pattern",
                        Some(if color.is_some() {
                            "Laid over the color at the left of the title bar.".into()
                        } else {
                            "Shows once the project has a color.".into()
                        }),
                        None,
                        &p,
)
                    .border_b_0()
                    .child(tiles)
                    .into_any_element(),
            ],
        );
        let error = self
            .look_error
            .clone()
            .map(|e| crate::ui::warning_band(div().child(e), &p).into_any_element());
        error
            .into_iter()
            .chain([
                look.into_any_element(),
                self.connections(cx).into_any_element(),
                self.danger_zone(cx).into_any_element(),
            ])
            .collect()
    }

    fn shortcut_row(&self, e: &'static Entry, cx: &mut Context<Self>) -> AnyElement {
        let p = *cx.global::<Palette>();
        let keys = keymap::keys(e.id, cx);
        let capture = self.capture.as_ref().filter(|c| c.id == e.id);
        // Found by its name, its group or its keys ("ctrl+w").
        let hit = found(&format!(
            "{} {} {keys} {}",
            e.name,
            e.group,
            keymap::display(&keys)
        ));
        let Some(c) = capture else {
            return row(&p)
                .child(label(e.name, None, None, &p))
                .when(!hit, |d| d.hidden())
                .child(kb(&keys, false, &p))
                .child(
                    small_button(
                        SharedString::from(format!("change-{}", e.id)),
                        "Change".into(),
                        &p,
                    )
                    .clickable(cx.listener(move |this, _, window, cx| {
                        this.start_capture(e.id, window, cx);
                    })),
                )
                .into_any_element();
        };
        let help = match &c.conflict {
            Some((k, other)) => format!(
                "{} is used by {}. Swap them, or press another shortcut.",
                keymap::display(k),
                other.name
            ),
            None => "Press the new shortcut. Esc cancels.".into(),
        };
        labeled(e.name, Some(help), Some(p.warn), &p)
            .bg(p.warn_bg)
            .child(kb(&keys, true, &p))
            .when(c.conflict.is_some(), |d| {
                d.child(
                    small_button("shortcut-swap", "Swap".into(), &p)
                        .clickable(cx.listener(|this, _, _, cx| this.swap(cx))),
                )
            })
            .child(
                small_button("shortcut-cancel", "Cancel".into(), &p).clickable(cx.listener(
                    |this, _, _, cx| {
                        this.capture = None;
                        cx.notify();
                    },
                )),
            )
            .into_any_element()
    }

    fn general(&self, cx: &mut Context<Self>) -> Vec<AnyElement> {
        let p = *cx.global::<Palette>();
        let s = get(cx).clone();
        let select =
            |state: &Choice, w: f32| div().w(px(w)).child(Select::new(state).h(row_height()));
        let theme_seg = div().flex().gap(px(4.)).children(
            [
                (Theme::System, "System"),
                (Theme::Light, "Light"),
                (Theme::Dark, "Dark"),
            ]
            .into_iter()
            .map(|(t, l)| {
                seg_button(format!("theme-{l}").into(), l, s.theme == t, &p)
                    .clickable(move |_, _, cx| settings::update(cx, |s| s.theme = t))
            }),
        );
        let appearance = fieldset(
            "Appearance",
            vec![
                labeled(
                    "Theme",
                    Some("System follows your desktop's light or dark mode.".into()),
                    None,
                    &p,
                )
                .child(theme_seg)
                .into_any_element(),
                labeled(
                    "Interface text size",
                    Some("Menus, tabs, the sidebar and grids.".into()),
                    None,
                    &p,
                )
                .child(select(&self.ui_size, 100.))
                .into_any_element(),
                labeled(
                    "Editor text size",
                    Some("SQL editor and console.".into()),
                    None,
                    &p,
                )
                .child(select(&self.editor_size, 100.))
                .into_any_element(),
                labeled(
                    "Interface font",
                    Some("Menus, tabs, the sidebar and labels.".into()),
                    None,
                    &p,
                )
                .child(
                    div()
                        .w(px(240.))
                        .child(Select::new(&self.ui_font).h(row_height())),
                )
                .into_any_element(),
                labeled(
                    "Code font",
                    Some("SQL, the values in grids and other code.".into()),
                    None,
                    &p,
                )
                .child(
                    div()
                        .w(px(240.))
                        .child(Select::new(&self.mono_font).h(row_height())),
                )
                .into_any_element(),
                labeled(
                    "Animations",
                    Some(
                        "Dialogs, menus, panels and rows move into place. Off, or when \
                         the system asks for reduced motion, they snap."
                            .into(),
                    ),
                    None,
                    &p,
                )
                .child(checkbox("animations", s.animations, |s, v| {
                    s.animations = v
                }))
                .into_any_element(),
                labeled(
                    "Smooth scrolling",
                    Some("A mouse wheel notch glides instead of jumping.".into()),
                    None,
                    &p,
                )
                .child(checkbox("smooth-scroll", s.smooth_scroll, |s, v| {
                    s.smooth_scroll = v
                }))
                .into_any_element(),
            ],
        );
        let editor = fieldset(
            "Editor",
            vec![
                labeled(
                    "Indent with",
                    Some("Used by Tab and by Format.".into()),
                    None,
                    &p,
                )
                .child(select(&self.indent, 120.))
                .into_any_element(),
                labeled(
                    "Keywords when formatting",
                    Some("How Format writes select, from, where.".into()),
                    None,
                    &p,
                )
                .child(select(&self.keywords, 150.))
                .into_any_element(),
                labeled(
                    "Wrap long lines",
                    Some("Off scrolls sideways instead.".into()),
                    None,
                    &p,
                )
                .child(checkbox("wrap", s.wrap, |s, v| s.wrap = v))
                .into_any_element(),
                labeled(
                    "Autocomplete",
                    Some("Suggest tables, columns and keywords while typing.".into()),
                    None,
                    &p,
                )
                .child(checkbox("autocomplete", s.autocomplete, |s, v| {
                    s.autocomplete = v
                }))
                .into_any_element(),
            ],
        );
        let results_seg = div().flex().gap(px(4.)).children(
            [
                (ResultsPlace::Inline, "Inline"),
                (ResultsPlace::Panel, "Panel"),
            ]
            .into_iter()
            .map(|(r, l)| {
                seg_button(format!("results-{l}").into(), l, s.results == r, &p)
                    .clickable(move |_, _, cx| settings::update(cx, |s| s.results = r))
            }),
        );
        let results = fieldset(
            "Results",
            vec![
                labeled(
                    "Show results",
                    Some(
                        "New projects start with this. Each project remembers its own choice."
                            .into(),
                    ),
                    None,
                    &p,
                )
                .child(results_seg)
                .into_any_element(),
                labeled(
                    "Rows per page",
                    Some("Fetched at a time as you scroll.".into()),
                    None,
                    &p,
                )
                .child(select(&self.page_size, 100.))
                .into_any_element(),
                labeled(
                    "Show NULL as",
                    Some("In grids. Exports are not affected.".into()),
                    None,
                    &p,
                )
                .child(
                    div().w(px(120.)).child(
                        gpui_kit::Styled::h(Input::new(&self.null_text), row_height())
                            .font_family(mono_font())
                            .text_size(data_size()),
                    ),
                )
                .into_any_element(),
            ],
        );
        let tx_seg = div().flex().gap(px(4.)).children(
            [
                (TxDefault::Auto, "Auto commit"),
                (TxDefault::Manual, "Manual"),
            ]
            .into_iter()
            .map(|(t, l)| {
                seg_button(format!("tx-{l}").into(), l, s.tx_mode == t, &p)
                    .clickable(move |_, _, cx| settings::update(cx, |s| s.tx_mode = t))
            }),
        );
        let safety = fieldset(
            "Safety",
            vec![
                labeled(
                    "New connections start in",
                    Some("Production connections always start in Manual.".into()),
                    None,
                    &p,
                )
                .child(tx_seg)
                .into_any_element(),
                labeled(
                    "Ask before UPDATE or DELETE without WHERE",
                    Some("Also TRUNCATE and DROP. Production connections always ask.".into()),
                    None,
                    &p,
                )
                .child(checkbox("ask-dangerous", s.ask_dangerous, |s, v| {
                    s.ask_dangerous = v;
                }))
                .into_any_element(),
                labeled(
                    "Keep query history",
                    Some(format!(
                        "Per project, newest {} statements. Passwords are masked.",
                        crate::export::grouped(deadlock_core::history::KEEP)
                    )),
                    None,
                    &p,
                )
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap(px(12.))
                        .child(checkbox("keep-history", s.keep_history, |s, v| {
                            s.keep_history = v;
                        }))
                        .child(
                            small_button("clear-history", "Clear history".into(), &p).clickable(
                                cx.listener(|this, _, window, cx| {
                                    this.clear_history(window, cx);
                                }),
                            ),
                        ),
                )
                .into_any_element(),
            ],
        );
        let mut shortcut_rows: Vec<AnyElement> = GENERAL_SHORTCUTS
            .iter()
            .filter_map(|id| keymap::entry(id))
            .map(|e| self.shortcut_row(e, cx))
            .collect();
        let more = ENTRIES.len() - GENERAL_SHORTCUTS.len();
        shortcut_rows.push(
            row(&p)
                .border_b_0()
                .child(
                    div().flex_grow(1.).flex_basis(px(260.)).child(
                        div()
                            .id("more-shortcuts")
                            .text_color(p.tx3)
                            .hover(|s| s.text_color(p.tx))
                            .child(format!("{more} more in the Shortcuts section"))
                            .clickable(cx.listener(|this, _, _, cx| {
                                this.section = Section::Shortcuts;
                                cx.notify();
                            })),
                    ),
                )
                .child(
                    small_button("reset-shortcuts", "Reset all to defaults".into(), &p).clickable(
                        cx.listener(|this, _, window, cx| this.reset_shortcuts(window, cx)),
                    ),
                )
                .into_any_element(),
        );
        vec![
            appearance.into_any_element(),
            editor.into_any_element(),
            results.into_any_element(),
            safety.into_any_element(),
            fieldset("Shortcuts", shortcut_rows).into_any_element(),
        ]
    }

    fn shortcuts(&self, cx: &mut Context<Self>) -> Vec<AnyElement> {
        let p = *cx.global::<Palette>();
        let mut groups: Vec<&'static str> = Vec::new();
        for e in ENTRIES {
            if !groups.contains(&e.group) {
                groups.push(e.group);
            }
        }
        let mut out: Vec<AnyElement> = groups
            .into_iter()
            .map(|g| {
                let rows = ENTRIES
                    .iter()
                    .filter(|e| e.group == g)
                    .map(|e| self.shortcut_row(e, cx))
                    .collect();
                fieldset(g, rows).into_any_element()
            })
            .collect();
        out.push(
            row(&p)
                .border_b_0()
                .child(div().flex_grow(1.))
                .child(
                    small_button("reset-shortcuts", "Reset all to defaults".into(), &p).clickable(
                        cx.listener(|this, _, window, cx| this.reset_shortcuts(window, cx)),
                    ),
                )
                .into_any_element(),
        );
        out
    }
}

impl SettingsTab {
    fn revoke(&mut self, id: String, name: String, window: &mut Window, cx: &mut Context<Self>) {
        let answer = crate::dialog::ask(
            window,
            cx,
            crate::dialog::Ask::new(format!("Revoke {name}?"), &["Revoke", "Cancel"])
                .text("The phone is disconnected now and must be paired again to connect.")
                .danger(true),
        );
        cx.spawn(async move |_, cx| {
            if answer.await == Some(0) {
                cx.update(|cx| crate::remote::revoke(id, cx));
            }
        })
        .detach();
    }

    /// The Remote section: phone access, pairing and the paired phones.
    fn remote(&self, cx: &mut Context<Self>) -> Vec<AnyElement> {
        use crate::remote::{Remote, Status};
        let p = *cx.global::<Palette>();
        let s = get(cx).clone();
        let input = |state: &Entity<InputState>, w: f32| {
            div()
                .w(px(w))
                .child(gpui_kit::Styled::h(Input::new(state), row_height()))
        };
        let state = cx.try_global::<Remote>();
        let status = state.map_or(Status::Off, |r| r.status.clone());
        let (status_text, status_color) = match &status {
            Status::Off => ("Off".to_owned(), p.tx2),
            Status::Listening(at) => (format!("Listening on {at}"), p.tx2),
            Status::Failed(e) => (e.clone(), p.danger),
        };
        let access = fieldset(
            "Phone access",
            vec![
                labeled("Let paired phones connect", None, None, &p)
                    .child(checkbox("remote-enabled", s.remote.enabled, |s, v| {
                        s.remote.enabled = v;
                    }))
                    .into_any_element(),
                labeled(
                    "Address",
                    Some(
                        "Phones reach this computer through your VPN (Tailscale, NetBird). \
                         The address must be this computer's address on it."
                            .into(),
                    ),
                    None,
                    &p,
                )
                .child(input(&self.remote_address, 240.))
                .into_any_element(),
                labeled("Port", None, None, &p)
                    .child(input(&self.remote_port, 100.))
                    .into_any_element(),
                labeled("Status", None, None, &p)
                    .border_b_0()
                    .child(div().text_color(status_color).child(status_text))
                    .into_any_element(),
            ]
            .into_iter()
            .chain(not_vpn(&s.remote.address).then(|| {
                div()
                    .pb(px(8.))
                    .child(crate::ui::warning_band(
                        div().child(
                            "This does not look like a VPN address. Without a VPN the \
                             phone's traffic, including passwords it sends, is not encrypted.",
                        ),
                        &p,
                    ))
                    .into_any_element()
            }))
            .collect(),
        );
        let listening = matches!(status, Status::Listening(_));
        let code = state.and_then(|r| r.code.as_ref()).map(|c| c.text.clone());
        let pair_help = match (&code, listening) {
            (Some(_), _) => "Type this code on the phone. It works once, for 2 minutes.",
            (None, true) => "Shows a code to type on the phone.",
            (None, false) => "Turn on phone access first.",
        };
        let pair = labeled("Pair a new phone", Some(pair_help.into()), None, &p)
            .when_some(code, |d, code| {
                d.child(
                    div()
                        .font_family(mono_font())
                        .text_size(px(20.))
                        .font_weight(FontWeight::SEMIBOLD)
                        .child(code),
                )
            })
            .child(
                small_button("remote-pair", "Pair a device".into(), &p)
                    .when(!listening, |b| b.text_color(p.tx3).cursor_default())
                    .when(listening, |b| {
                        b.clickable(|_, _, cx| crate::remote::pair(cx))
                    }),
            );
        let devices = crate::remote::server(cx).map(deadlock_core::remote::Server::devices);
        let empty = match &devices {
            None => Some("Turn on phone access to see the paired phones."),
            Some(list) if list.is_empty() => Some("No phone is paired."),
            Some(_) => None,
        };
        let empty = empty.map(|text| row(&p).text_color(p.tx3).child(text));
        let rows = devices.into_iter().flatten().map(|d| {
            let paired =
                chrono::DateTime::from_timestamp(i64::try_from(d.paired_at).unwrap_or(0), 0)
                    .map(|t| {
                        t.with_timezone(&chrono::Local)
                            .format("%Y-%m-%d %H:%M")
                            .to_string()
                    })
                    .unwrap_or_default();
            let (id, name) = (d.id.clone(), d.name.clone());
            row(&p)
                .child(
                    div()
                        .flex_grow(1.)
                        .flex_basis(px(260.))
                        .min_w_0()
                        .flex()
                        .flex_col()
                        .gap(px(2.))
                        .child(
                            div()
                                .overflow_hidden()
                                .text_ellipsis()
                                .whitespace_nowrap()
                                .font_weight(FontWeight::MEDIUM)
                                .child(d.name),
                        )
                        .child(
                            div()
                                .text_size(small_size())
                                .text_color(p.tx3)
                                .child(format!("Paired {paired}")),
                        ),
                )
                .child(
                    small_button(
                        SharedString::from(format!("remote-revoke-{}", d.id)),
                        "Revoke".into(),
                        &p,
                    )
                    .text_color(p.danger)
                    .clickable(cx.listener(move |this, _, window, cx| {
                        this.revoke(id.clone(), name.clone(), window, cx);
                    })),
                )
        });
        let mut all: Vec<gpui_kit::Div> = std::iter::once(pair).chain(empty).chain(rows).collect();
        if let Some(last) = all.pop() {
            all.push(last.border_b_0());
        }
        let error = state
            .and_then(|r| r.error.clone())
            .map(|e| crate::ui::warning_band(div().child(e), &p).into_any_element());
        error
            .into_iter()
            .chain([
                access.into_any_element(),
                fieldset(
                    "Paired devices",
                    all.into_iter().map(IntoElement::into_any_element).collect(),
                )
                .into_any_element(),
            ])
            .collect()
    }
}

impl Render for SettingsTab {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        self.sync(window, cx);
        let p = *cx.global::<Palette>();
        let project_name = SharedString::from(
            self.shell
                .upgrade()
                .map_or_else(String::new, |s| s.read(cx).project().name()),
        );
        let query = self.search.read(cx).value().trim().to_lowercase();
        let searching = !query.is_empty();
        if self.shown != Some(self.section) {
            if self.shown.is_some() {
                crate::motion::Recent::mark(&mut self.switched, ());
            }
            self.shown = Some(self.section);
        }
        let nav_item =
            |id: &'static str, label: SharedString, s: Section, cx: &mut Context<Self>| {
                let on = self.section == s && !searching;
                div()
                    .id(id)
                    .flex()
                    .items_center()
                    .gap(px(6.))
                    .w_full()
                    .h(row_height() + px(4.))
                    .px(px(10.))
                    .rounded(RADIUS)
                    .whitespace_nowrap()
                    .when(on, |d| d.bg(p.sel).font_weight(FontWeight::MEDIUM))
                    .when(!on, |d| d.hover(|st| st.bg(p.hover)))
                    .child(label)
                    .clickable(cx.listener(move |this, _, window, cx| {
                        this.section = s;
                        this.search.update(cx, |i, cx| i.set_value("", window, cx));
                        cx.notify();
                    }))
            };
        // Fixed beside the body: the design's wrap would put the list above a body
        // that already scrolls.
        let nav = div()
            .flex_none()
            .w(px(200.))
            .py(px(20.))
            .px(px(12.))
            .flex()
            .flex_col()
            .gap(px(1.))
            .border_r_1()
            .border_color(p.line)
            .child(
                div().mb(px(8.)).child(
                    gpui_kit::Styled::h(Input::new(&self.search).cleanable(true), row_height())
                        .prefix(icon(Icon::Search, p.tx3)),
                ),
            )
            .child(nav_item(
                "settings-project",
                project_name.clone(),
                Section::Project,
                cx,
            ))
            .child(nav_item(
                "settings-general",
                "General".into(),
                Section::General,
                cx,
            ))
            .child(nav_item(
                "settings-shortcuts",
                "Shortcuts".into(),
                Section::Shortcuts,
                cx,
            ))
            .child(nav_item(
                "settings-remote",
                "Remote".into(),
                Section::Remote,
                cx,
            ))
            .child(
                div()
                    .mt(px(16.))
                    .mx(px(10.))
                    .text_size(small_size())
                    .text_color(p.tx3)
                    .line_height(relative(1.5))
                    .child(if self.section == Section::Project {
                        "Project settings are saved in the folder's .deadlock/project.toml, \
                         for everyone who opens it."
                    } else {
                        "Settings apply to every project on this computer and take effect at once."
                    }),
            );
        SEARCH.set((query.split_whitespace().map(str::to_owned).collect(), 0));
        let body = if searching {
            // Every section at once, without General's shortcut sample and the
            // Shortcuts reset row, which would repeat or stand alone.
            let mut general = self.general(cx);
            general.pop();
            let mut shortcuts = self.shortcuts(cx);
            shortcuts.pop();
            let mut all = self.project(cx);
            all.extend(general);
            all.extend(shortcuts);
            all.extend(self.remote(cx));
            all
        } else {
            match self.section {
                Section::Project => self.project(cx),
                Section::General => self.general(cx),
                Section::Shortcuts => self.shortcuts(cx),
                Section::Remote => self.remote(cx),
            }
        };
        SEARCH.set((Vec::new(), 0));
        let error = cx
            .global::<settings::SettingsState>()
            .error
            .clone()
            .map(|e| {
                div()
                    .flex()
                    .flex_col()
                    .gap(px(4.))
                    .py(px(12.))
                    .px(px(16.))
                    .border_1()
                    .border_color(p.warn_line)
                    .bg(p.warn_bg)
                    .rounded(RADIUS)
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child("The settings file cannot be read: defaults are in use"),
                    )
                    .child(div().text_color(p.tx2).child(format!(
                        "{e}. It is kept as it is until you change a setting; it is then saved \
                         next to the new file as settings.toml.unreadable."
                    )))
            });
        div()
            .track_focus(&self.focus)
            .size_full()
            .flex()
            .bg(p.bg)
            .text_color(p.tx)
            .child(nav)
            .child(
                div()
                    .id("settings-body")
                    .flex_1()
                    .min_w_0()
                    .h_full()
                    .overflow_y_scroll()
                    .child(div().pt(px(24.)).px(px(32.)).pb(px(32.)).child({
                        let page = div()
                            .max_w(px(720.))
                            .flex()
                            .flex_col()
                            .gap(px(28.))
                            .line_height(relative(1.4))
                            .child(
                                div()
                                    .text_size(px(20.))
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .line_height(relative(1.2))
                                    .child(match self.section {
                                        _ if searching => "Search".into(),
                                        Section::Project => project_name,
                                        Section::General => "Settings".into(),
                                        Section::Shortcuts => "Shortcuts".into(),
                                        Section::Remote => "Remote".into(),
                                    }),
                            )
                            .children(error)
                            .children(body);
                        match crate::motion::Recent::serial(
                            self.switched.as_ref(),
                            crate::motion::QUICK,
                            |_| true,
                        ) {
                            Some(serial) => crate::motion::switch_in(page, ("section", serial))
                                .into_any_element(),
                            None => page.into_any_element(),
                        }
                    })),
            )
    }
}

/// Whether `address` is an IP that is neither this computer's own nor a VPN's: not
/// loopback, not in `100.64.0.0/10` (Tailscale, NetBird) and not in Tailscale's
/// `fd7a:115c:a1e0::/48`. Text that is no IP is the status line's to explain.
fn not_vpn(address: &str) -> bool {
    match address.trim().parse::<IpAddr>() {
        Ok(IpAddr::V4(a)) => {
            let [first, second, ..] = a.octets();
            !a.is_loopback() && !(first == 100 && second & 0xc0 == 64)
        }
        Ok(IpAddr::V6(a)) => !a.is_loopback() && a.segments()[..3] != [0xfd7a, 0x115c, 0xa1e0],
        Err(_) => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_loopback_and_vpn_addresses_pass_without_a_warning() {
        for vpn in [
            "127.0.0.1",
            "::1",
            "100.64.0.1",
            "100.101.102.103",
            "100.127.255.254",
            " fd7a:115c:a1e0::1 ",
            "",
            "not an address",
        ] {
            assert!(!not_vpn(vpn), "{vpn}");
        }
        for open in [
            "192.168.1.10",
            "10.0.0.5",
            "100.63.255.255",
            "100.128.0.1",
            "8.8.8.8",
            "fd7a:115c:a1e1::1",
            "2001:db8::1",
        ] {
            assert!(not_vpn(open), "{open}");
        }
    }

    #[test]
    fn addresses_leave_out_a_redis_or_blank_user() {
        let mysql = ConnectionConfig {
            user: "app".into(),
            host: "db.local".into(),
            ..ConnectionConfig::new(Engine::Mysql)
        };
        assert_eq!(short_address(&mysql), "app@db.local:3306");
        let anonymous = ConnectionConfig {
            user: String::new(),
            ..mysql
        };
        assert_eq!(short_address(&anonymous), "db.local:3306");
        let redis = ConnectionConfig {
            user: "default".into(),
            ..ConnectionConfig::new(Engine::Redis)
        };
        assert_eq!(short_address(&redis), "localhost:6379");
    }
}
