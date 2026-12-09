//! Power saver: while the system saves power, GPUI draws a window at 30 frames a
//! second, and that limit is fixed when the window opens. The status bar says so and
//! switches it; the switch takes effect in a window opened after it, so the bar
//! offers to open this one again.

use std::time::Duration;

use gpui_kit::{AppContext as _, Context, PowerMode, Task, Window};

use super::{CloseThen, Shell};
use crate::dialog::{self, Ask};
use crate::settings;

/// How often the system's power mode is read: GPUI keeps it current but tells nobody.
const POLL: Duration = Duration::from_secs(3);

/// What the status bar shows about the limit.
#[derive(Debug, PartialEq, Eq)]
pub(super) struct Chip {
    pub text: &'static str,
    /// This window still draws the other way than the switch says.
    pub reopen: bool,
}

/// `None` unless the system saves power: nothing is limited then. `window_full`: the
/// window opened without the limit; `setting_full`: the switch as it is now.
pub(super) fn chip(low_power: bool, window_full: bool, setting_full: bool) -> Option<Chip> {
    low_power.then_some(Chip {
        text: if setting_full {
            "Power saver: full speed"
        } else {
            "Power saver: 30 fps"
        },
        reopen: window_full != setting_full,
    })
}

pub(super) const TIP: &str = "While the system saves power, Deadlock draws 30 frames a second \
    unless this says full speed. Click to switch. It takes effect when the window is opened \
    again.";

impl Shell {
    /// Follows the system's power mode while the window is open, and says once, ever,
    /// that it made drawing slower.
    pub(super) fn watch_power(window: &Window, cx: &mut Context<Self>) -> Task<()> {
        let handle = window.window_handle();
        cx.spawn(async move |this, cx| {
            loop {
                cx.background_executor().timer(POLL).await;
                let Ok(note) = this.update(cx, |this, cx| {
                    let low = cx.power_mode() == PowerMode::LowPower;
                    if low != this.low_power {
                        this.low_power = low;
                        cx.notify();
                    }
                    low && !this.full_speed && !settings::get(cx).power_saver_noted
                }) else {
                    return;
                };
                if note {
                    let _ = cx.update_window(handle, |_, window, cx| {
                        this.update(cx, |this, cx| this.note_power_saver(window, cx))
                    });
                }
            }
        })
    }

    fn note_power_saver(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        settings::update(cx, |s| s.power_saver_noted = true);
        let answer = dialog::ask(
            window,
            cx,
            Ask::new(
                "Power saver is on: Deadlock draws 30 frames a second",
                &["Keep 30 fps", "Draw at full speed"],
            )
            .text(
                "Your system is saving power, so scrolling and animations are less smooth. \
                 The status bar switches this at any time. Full speed opens this window \
                 again, which closes its database sessions.",
            ),
        );
        let handle = window.window_handle();
        cx.spawn(async move |this, cx| {
            if answer.await != Some(1) {
                return;
            }
            let _ = cx.update_window(handle, |_, window, cx| {
                this.update(cx, |this, cx| {
                    settings::update(cx, |s| s.full_speed_on_power_saver = true);
                    this.reopen(window, cx);
                })
            });
        })
        .detach();
    }

    pub(super) fn toggle_full_speed(&mut self, cx: &mut Context<Self>) {
        settings::update(cx, |s| {
            s.full_speed_on_power_saver = !s.full_speed_on_power_saver;
        });
        cx.notify();
    }

    /// Opens this project in a new window, which takes the limit as the switch says
    /// now, and closes this one: after the checks any closing window goes through.
    pub(super) fn reopen(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.close_then = CloseThen::Reopen;
        if self.should_close(window, cx) {
            self.finish_close(window, cx);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_chip_shows_only_in_power_saver_and_asks_to_reopen_when_the_window_differs() {
        assert_eq!(chip(false, false, false), None);
        assert_eq!(chip(false, true, true), None);
        let limited = chip(true, false, false).unwrap();
        assert_eq!(
            (limited.text, limited.reopen),
            ("Power saver: 30 fps", false)
        );
        let switched = chip(true, false, true).unwrap();
        assert_eq!(
            (switched.text, switched.reopen),
            ("Power saver: full speed", true)
        );
        let full = chip(true, true, true).unwrap();
        assert_eq!((full.text, full.reopen), ("Power saver: full speed", false));
        assert!(chip(true, true, false).unwrap().reopen);
    }
}
