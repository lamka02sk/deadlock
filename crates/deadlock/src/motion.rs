//! Motion: the Animations switch, the app's few timings, enter animations for things
//! that appear, and the mouse wheel glide.
//!
//! Animations go through GPUI's `with_animation` and gpui-base's transitions, which
//! all read GPUI's reduced-motion flag: turning Animations off takes that flag over,
//! so every animation in the app and the kit snaps, as it does when the system asks
//! for reduced motion.
//!
//! The wheel glide sits at the root of every window. A wheel notch (a whole number of
//! lines) is held back and handed to the window again as small fractions of lines over
//! [`GLIDE`], so whatever is under the pointer scrolls with its own line height and its
//! own rules, exactly as it would for the notch. Touchpad deltas (pixels, or fractions
//! of lines on X11) pass through untouched.

use std::cell::RefCell;
use std::rc::Rc;
use std::time::{Duration, Instant};

use gpui_kit::base::{ReduceMotionPreference, set_reduce_motion_preference};
use gpui_kit::{
    Animation, AnimationElement, AnimationExt as _, App, DispatchPhase, ElementId, IntoElement,
    Modifiers, PlatformInput, Point, ScrollDelta, ScrollEvent, ScrollSource, Styled,
    Transformation, Window, canvas, percentage, point, px,
};

/// Menus, the completion list, tooltips: things that answer a key or a click.
pub const QUICK: Duration = Duration::from_millis(120);
/// Dialogs, panels, result blocks, rows that arrive.
pub const STANDARD: Duration = Duration::from_millis(180);
/// How long a wheel notch takes to land.
pub const GLIDE: Duration = Duration::from_millis(150);

/// How far a floating surface rises while it fades in, in px.
const RISE: f32 = 6.;

/// Applies the Animations setting: off takes GPUI's reduced-motion flag, on gives it
/// back to the system's preference.
pub fn apply(cx: &mut App) {
    let on = cx
        .try_global::<crate::settings::SettingsState>()
        .is_none_or(|s| s.settings.animations);
    set_reduce_motion_preference(
        if on {
            ReduceMotionPreference::System
        } else {
            ReduceMotionPreference::Reduce
        },
        cx,
    );
}

/// Whether wheel notches glide: the setting is on and the system does not ask for
/// reduced motion. Animations off does not stop it; it has its own switch.
fn smooth_scroll(cx: &App) -> bool {
    cx.try_global::<crate::settings::SettingsState>()
        .is_none_or(|s| s.settings.smooth_scroll)
        && !gpui_kit::base::system_reduce_motion(cx)
}

/// The ease of every enter animation: fast start, soft landing.
pub fn ease_out(t: f32) -> f32 {
    gpui_kit::base::animation::ease_out_cubic(t)
}

/// A surface fading in while it rises the last [`RISE`] px into place, once, when it
/// first renders under `id`. Moves through `top`, so the element must not be absolutely
/// placed by its own `top`.
pub fn rise_in<E: IntoElement + Styled + 'static>(
    el: E,
    id: impl Into<ElementId>,
    duration: Duration,
) -> AnimationElement<E> {
    el.with_animation(
        id,
        Animation::new(duration).with_easing(ease_out),
        |el, t| el.opacity(t).top(px(RISE * (1. - t))),
    )
}

/// A dialog's card: rises [`RISE`] px into place over [`STANDARD`] while it fades in,
/// with [`crate::ui::float_shadow`] ramping in by the cube of the fade (GPUI fades each
/// primitive on its own, so a full shadow would show through the half-faded card).
pub fn card<E: IntoElement + Styled + 'static>(
    el: E,
    id: impl Into<ElementId>,
) -> AnimationElement<E> {
    el.with_animation(
        id,
        Animation::new(STANDARD).with_easing(ease_out),
        |el, t| {
            el.opacity(t)
                .top(px(RISE * (1. - t)))
                .shadow(crate::ui::float_shadow(t * t * t))
        },
    )
}

/// A page that replaced another in the same place (a tab switch): it settles from
/// part-way visible over [`QUICK`], so it is readable from the first frame.
pub fn switch_in<E: IntoElement + Styled + 'static>(
    el: E,
    id: impl Into<ElementId>,
) -> AnimationElement<E> {
    el.with_animation(id, Animation::new(QUICK).with_easing(ease_out), |el, t| {
        el.opacity(0.4 + 0.6 * t)
    })
}

/// A dialog's dimmed backdrop fading in over [`QUICK`].
pub fn scrim<E: IntoElement + Styled + 'static>(
    el: E,
    id: impl Into<ElementId>,
) -> AnimationElement<E> {
    fade_in(el, id, QUICK)
}

/// Something in the page (a result block, a section, rows) fading in once, when it
/// first renders under `id`. Opacity only, so nothing around it moves.
pub fn fade_in<E: IntoElement + Styled + 'static>(
    el: E,
    id: impl Into<ElementId>,
    duration: Duration,
) -> AnimationElement<E> {
    el.with_animation(
        id,
        Animation::new(duration).with_easing(ease_out),
        |el, t| el.opacity(t),
    )
}

/// The last change in a view whose elements mount again whenever they scroll into view
/// (a virtual list, an editor's blocks): what changed, when, and a serial that keys its
/// animation, so the change plays once and rows scrolling in later do not.
#[derive(Clone, Debug)]
pub struct Recent<K> {
    key: K,
    serial: u64,
    at: Instant,
}

impl<K> Recent<K> {
    /// Records a change to `key` in `slot`.
    pub fn mark(slot: &mut Option<Self>, key: K) {
        let serial = slot.as_ref().map_or(0, |r| r.serial.wrapping_add(1));
        *slot = Some(Self {
            key,
            serial,
            at: Instant::now(),
        });
    }

    /// The serial to key an animation of `duration` with, while the change is that
    /// recent and `affects` its key. Twice the duration leaves room for a late frame.
    pub fn serial(
        slot: Option<&Self>,
        duration: Duration,
        affects: impl FnOnce(&K) -> bool,
    ) -> Option<u64> {
        slot.filter(|r| r.at.elapsed() < duration * 2 && affects(&r.key))
            .map(|r| r.serial)
    }
}

/// A disclosure chevron: right when closed, down when open. `turning` is the serial of
/// a recent toggle of this one ([`Recent::serial`]): the chevron then turns the quarter
/// over [`QUICK`] instead of jumping.
pub fn chevron(open: bool, turning: Option<u64>, color: gpui_kit::Hsla) -> gpui_kit::AnyElement {
    let (from, to) = if open { (0., 0.25) } else { (0.25, 0.) };
    let turn = move |t: f32| Transformation::rotate(percentage(from + (to - from) * t));
    let svg = crate::assets::icon(crate::assets::Icon::ChevronRight, color);
    match turning {
        Some(serial) => svg
            .with_animation(
                ("turn", serial),
                Animation::new(QUICK).with_easing(ease_out),
                move |svg, t| svg.with_transformation(turn(t)),
            )
            .into_any_element(),
        None => svg.with_transformation(turn(1.)).into_any_element(),
    }
}

/// Lines a wheel event moves by when it is a notch worth gliding: a plain pointer
/// scroll by whole lines with no modifier but Shift (which only turns it sideways).
/// Touchpads send pixels, or fractions of lines on X11; Ctrl and friends mean zoom or
/// other commands to whoever listens.
pub fn notch(event: &ScrollEvent) -> Option<Point<f32>> {
    let ScrollDelta::Lines(lines) = event.delta else {
        return None;
    };
    let Modifiers {
        control,
        alt,
        platform,
        function,
        ..
    } = event.modifiers;
    let whole = |v: f32| v.is_finite() && (v - v.round()).abs() < 1e-3;
    (event.source == ScrollSource::Pointer
        && !(control || alt || platform || function)
        && whole(lines.x)
        && whole(lines.y)
        && (lines.x != 0. || lines.y != 0.))
        .then_some(lines)
}

/// One glide: the lines the notches asked for, handed out along an ease-out curve that
/// restarts from where it is at every notch, so quick notches add up and keep moving.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Glide {
    /// Where the curve starts (lines from the first notch) and where it ends.
    from: Point<f32>,
    to: Point<f32>,
    /// What has been handed out.
    sent: Point<f32>,
    start: Instant,
}

impl Glide {
    pub fn new(lines: Point<f32>, now: Instant) -> Self {
        Self {
            from: point(0., 0.),
            to: lines,
            sent: point(0., 0.),
            start: now,
        }
    }

    fn at(&self, now: Instant) -> Point<f32> {
        let t = (now.saturating_duration_since(self.start).as_secs_f32() / GLIDE.as_secs_f32())
            .clamp(0., 1.);
        let k = ease_out(t);
        point(
            self.from.x + (self.to.x - self.from.x) * k,
            self.from.y + (self.to.y - self.from.y) * k,
        )
    }

    /// Adds a notch. Going on the same way adds to what is left; turning back drops
    /// what is left on that axis, as the reader asked to stop.
    pub fn add(&mut self, lines: Point<f32>, now: Instant) {
        let here = self.at(now);
        let axis = |here: f32, to: f32, add: f32| {
            let left = to - here;
            if left * add < 0. {
                here + add
            } else {
                to + add
            }
        };
        self.to = point(
            axis(here.x, self.to.x, lines.x),
            axis(here.y, self.to.y, lines.y),
        );
        self.from = here;
        self.start = now;
    }

    /// The lines to scroll now since the last step, and whether the glide is over (the
    /// last step hands out exactly what is left).
    pub fn step(&mut self, now: Instant) -> (Point<f32>, bool) {
        let done = now.saturating_duration_since(self.start) >= GLIDE;
        let at = if done { self.to } else { self.at(now) };
        let delta = point(at.x - self.sent.x, at.y - self.sent.y);
        self.sent = at;
        (delta, done)
    }
}

/// How far the pointer may move from its last notch before the rest of the glide is
/// dropped, in px.
const STRAY: f32 = 48.;

/// The pointer left the place of its last notch: what is left of the glide would
/// scroll whatever is under it now, which nobody asked to scroll.
fn strayed(notch: Point<gpui_kit::Pixels>, now: Point<gpui_kit::Pixels>) -> bool {
    let (dx, dy) = (f32::from(now.x - notch.x), f32::from(now.y - notch.y));
    dx.hypot(dy) > STRAY
}

/// A window's glide in flight, and the last notch that fed it.
#[derive(Default)]
struct WheelState {
    glide: Option<(Glide, ScrollEvent)>,
    /// Set while the glide's own events go through the window, so they pass.
    replaying: bool,
}

/// The window's wheel glide. Put it first among the root view's children: it catches
/// wheel notches before anything under it does.
pub fn wheel_glide(window: &mut Window, cx: &mut App) -> impl IntoElement + use<> {
    let state = window
        .use_keyed_state("wheel-glide", cx, |_, _| {
            Rc::new(RefCell::new(WheelState::default()))
        })
        .read(cx)
        .clone();
    canvas(
        |_, _, _| {},
        move |_, (), window, _| {
            window.on_mouse_event(move |event: &ScrollEvent, phase, window, cx| {
                if phase != DispatchPhase::Capture || state.borrow().replaying {
                    return;
                }
                let Some(lines) = notch(event) else {
                    return;
                };
                if !smooth_scroll(cx) {
                    // A glide in flight when the setting went off lands at once.
                    return;
                }
                cx.stop_propagation();
                let now = cx.background_executor().now();
                let mut s = state.borrow_mut();
                match &mut s.glide {
                    Some((glide, last)) => {
                        glide.add(lines, now);
                        *last = event.clone();
                    }
                    None => {
                        s.glide = Some((Glide::new(lines, now), event.clone()));
                        drop(s);
                        pump(state.clone(), window);
                    }
                }
            });
        },
    )
    .absolute()
    .size_0()
}

/// Hands out the glide frame by frame until it lands, then stops asking for frames.
fn pump(state: Rc<RefCell<WheelState>>, window: &Window) {
    window.on_next_frame(move |window, cx| {
        let now = cx.background_executor().now();
        let pointer = window.mouse_position();
        if state
            .borrow()
            .glide
            .as_ref()
            .is_some_and(|(_, e)| strayed(e.position, pointer))
        {
            state.borrow_mut().glide = None;
            return;
        }
        let Some((delta, done, event)) = state.borrow_mut().glide.as_mut().map(|(g, e)| {
            let (delta, done) = g.step(now);
            (delta, done, e.clone())
        }) else {
            return;
        };
        if done {
            state.borrow_mut().glide = None;
        }
        if delta.x != 0. || delta.y != 0. {
            state.borrow_mut().replaying = true;
            window.dispatch_event(
                PlatformInput::Scroll(ScrollEvent {
                    // Where the pointer is now: GPUI hit-tests there whatever this says.
                    position: pointer,
                    delta: ScrollDelta::Lines(delta),
                    ..event
                }),
                cx,
            );
            state.borrow_mut().replaying = false;
        }
        if !done {
            pump(state, window);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wheel(lines: Point<f32>, modifiers: Modifiers) -> ScrollEvent {
        ScrollEvent {
            position: point(px(0.), px(0.)),
            delta: ScrollDelta::Lines(lines),
            modifiers,
            touch_phase: gpui_kit::TouchPhase::default(),
            source: ScrollSource::Pointer,
        }
    }

    #[test]
    fn a_pointer_that_left_drops_the_rest_of_the_glide() {
        let notch = point(px(400.), px(300.));
        assert!(!strayed(notch, notch));
        assert!(!strayed(notch, point(px(430.), px(330.))));
        assert!(strayed(notch, point(px(400.), px(349.))));
        assert!(strayed(notch, point(px(360.), px(260.))));
    }

    #[test]
    fn only_whole_unmodified_line_notches_glide() {
        let plain = Modifiers::default();
        assert_eq!(notch(&wheel(point(0., -3.), plain)), Some(point(0., -3.)));
        let shift = Modifiers {
            shift: true,
            ..plain
        };
        assert_eq!(notch(&wheel(point(3., 0.), shift)), Some(point(3., 0.)));
        // X11 touchpads send fractions of lines.
        assert_eq!(notch(&wheel(point(0., -0.37), plain)), None);
        assert_eq!(notch(&wheel(point(0., 0.), plain)), None);
        let ctrl = Modifiers {
            control: true,
            ..plain
        };
        assert_eq!(notch(&wheel(point(0., 3.), ctrl)), None);
        let pixels = ScrollEvent {
            delta: ScrollDelta::Pixels(point(px(0.), px(-40.))),
            ..wheel(point(0., 0.), plain)
        };
        assert_eq!(notch(&pixels), None);
        let touch = ScrollEvent {
            source: ScrollSource::Touch,
            ..wheel(point(0., -3.), plain)
        };
        assert_eq!(notch(&touch), None);
    }

    fn ms(start: Instant, n: u64) -> Instant {
        start + Duration::from_millis(n)
    }

    #[test]
    fn a_notch_lands_exactly_and_decelerates() {
        let t0 = Instant::now();
        let mut g = Glide::new(point(0., -3.), t0);
        let mut total = 0.;
        let mut steps = Vec::new();
        for n in [16, 32, 48, 64, 80, 96, 112, 128, 144] {
            let (d, done) = g.step(ms(t0, n));
            assert!(!done);
            assert!(d.y <= 0.);
            total += d.y;
            steps.push(d.y.abs());
        }
        // Ease-out: every frame moves less than the one before.
        assert!(steps.windows(2).all(|w| w[1] < w[0]), "{steps:?}");
        let (d, done) = g.step(ms(t0, 150));
        assert!(done);
        total += d.y;
        assert!((total + 3.).abs() < 1e-5, "{total}");
        assert_eq!(d.x, 0.);
    }

    #[test]
    fn notches_in_a_row_add_up() {
        let t0 = Instant::now();
        let mut g = Glide::new(point(0., -3.), t0);
        let (a, _) = g.step(ms(t0, 40));
        g.add(point(0., -3.), ms(t0, 50));
        let (b, _) = g.step(ms(t0, 60));
        let (c, done) = g.step(ms(t0, 50 + 150));
        assert!(done);
        assert!((a.y + b.y + c.y + 6.).abs() < 1e-5);
        // The second notch restarts the curve from where the first one was.
        assert!(b.y < 0.);
    }

    #[test]
    fn turning_back_drops_what_was_left() {
        let t0 = Instant::now();
        let mut g = Glide::new(point(0., -3.), t0);
        let (a, _) = g.step(ms(t0, 30));
        g.add(point(0., 3.), ms(t0, 30));
        let (b, done) = g.step(ms(t0, 30 + 150));
        assert!(done);
        // Lands three lines back from where it turned, not where the first notch aimed.
        assert!(a.y < 0.);
        assert!((b.y - 3.).abs() < 1e-5, "{b:?}");
    }

    #[test]
    fn a_late_step_finishes_at_once() {
        let t0 = Instant::now();
        let mut g = Glide::new(point(2., 0.), t0);
        let (d, done) = g.step(ms(t0, 1000));
        assert!(done);
        assert_eq!(d, point(2., 0.));
    }
}
