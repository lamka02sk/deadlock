# Deadlock's patches to gpui-base

Upstream: https://github.com/longbridge/gpui-component, `crates/base`, rev
`1c7e7f7c6c8d6585da909804496614da01bb8663` (the rev `gpui-kit` is pinned to in the
workspace `Cargo.toml`). The workspace `[patch]` section swaps this copy in.

To move to a new upstream rev: copy the new `crates/base/src` over `src/`, reapply the
patches below (grep for `Deadlock patch`), update the rev here and in the workspace.

## 1. Accessibility text window for multi-line editors

`src/input/base/a11y_text.rs`, `src/input/base/state.rs` (the `aria_value` call).

With an accessibility client active, the editor copied the whole document into a
`String`, split it into graphemes and built one AccessKit node per line on every
frame: 146 ms per frame at 50,000 lines. A multi-line field now exposes at most
200 lines centred on the caret (`MULTI_LINE_WINDOW`), as its value and as its text
runs; the selection is mapped into that window. Single-line fields are unchanged.

Measured with `spike_editor` (50,000 lines, scripted scroll), Xvfb + lavapipe, AT-SPI
enabled: draw CPU p50 256 ms before, 4.5 ms after.

## 2. Block widgets between editor rows

New: `src/input/editor/display_map/block_map.rs` (block list, anchors, per-frame
geometry), `src/input/editor/blocks.rs` (public API on `EditorState`). Changed:
`display_map/display_map.rs` (owns the `BlockMap`, adjusts it in
`adjust_folds_for_edit`, `block_layout`), `display_map/mod.rs` and `input/mod.rs`
(module and re-exports), `base/layout.rs` (`LastLayout::blocks`, block-aware
`local_row_y` / `display_row_y`, `block_y`), `base/element.rs` (scroll height, visible
range, scroll-to-caret, prepaint and paint of the blocks, selection outlines split at
blocks, the extra frame below), `base/state.rs` (`scroll_to` and
`character_index_for_point` use the block-aware row tops), `text_wrapper.rs` (test
layouts). About 740 added lines, 160 of them tests; grep for `Deadlock patch`.

API (`EditorState`): `insert_block(row, height, render, cx) -> BlockId`,
`set_block_height`, `set_block_render`, `remove_block`, `clear_blocks`, `block_row`,
`block_height`, `scroll_to_block`. `render` builds the block's element on each frame
it is visible; it is laid out across the text area (not the gutter), `height` tall.

How it works:

- Row geometry was `row × line_height` everywhere. Blocks sit under a display row; for
  one frame, `BlockLayout` holds the visible blocks sorted by row with the running
  total of their heights, so row → y (`row_top`) and y → row (`row_at`) are a binary
  search. `local_row_y` / `display_row_y`, which painting, carets, selections, line
  numbers, folds, gutter marks, indent guides and hit-testing already go through, add
  the blocks between the first laid-out row and the row. Scroll height, the visible
  row range and the reveal of the caret use `row_top`. Without blocks every one of
  these returns early.
- A block is anchored to the end of its line as a byte offset that follows edits:
  typing at the anchor leaves it under its line, edits before it shift it, an edit
  that deletes the start of its line removes it. Blocks under folded lines are hidden.
- Blocks are prepainted after the editor's hitbox in a box that blocks the mouse
  except the wheel, so clicks never place the caret through a block. Their element is
  inside the editor's key dispatch path, so the editor's own key bindings match while
  something in a block has focus: the box swallows every `input::` action so they do
  not edit the text.
- A notification raised while drawing does not reach observers in this GPUI, so when
  blocks change rows the editor requests one more frame; overlays positioned with
  `range_to_bounds` (Deadlock's gutter run icons) follow without a stale frame.
- Selection and frame decorations are outlined per run of touching rows, so a range
  around a block does not paint over it.

Measured with `spike_editor` (50,000 lines, scripted scroll, Xvfb + lavapipe), draw CPU
p50: 3.5 ms before the patch, 3.8–4.4 ms after with no blocks, 3.8–4.0 ms with 50
blocks of 120 px the scroll passes through (frame interval is capped at 48 ms by
lavapipe in all runs).

Known gaps: page up / down moves by the viewport's height in rows, so it skips further
when blocks are on screen; the scrollbar's markers (diagnostics, search) ignore block
heights; with soft wrap a block sits under the line's last wrapped row (untested);
block contents were not checked with an accessibility client; IME candidate placement
near blocks is untested. The block map's tests run from the
Deadlock workspace (`cargo test -p deadlock --test editor_blocks`), because this
crate's own test suite needs GPUI's git test-support build.

## 3. Roomier context menus (`vendor/gpui-component`, not gpui-base)

`vendor/gpui-component` is `crates/component` from the same rev, wired in by the
workspace `[patch]`; only `src/menu/popup_menu.rs` differs (grep `Deadlock patch`, plus
the container `p_1p5`/`min_w(px(180.))`, separator `my_1`, and `gap_2` after icons): 6 px
container padding, 30 px items with 12 px side padding, 180 px minimum width, 16 px
item icons. Its `Cargo.toml` has the workspace-inherited fields written out.

`PopupMenu::toggles(true)` (grep `Deadlock patch: toggle`) makes every item a toggle: a
click runs its handler, flips the item's check and leaves the menu open, and the check
column stays reserved while items flip. The sidebar's schema list uses it.

## 4. Gutter widgets and Ctrl/Cmd links without a mouse move

`src/input/editor/blocks.rs` (`EditorState::set_gutter_widgets`),
`display_map/block_map.rs` (`GutterWidgets`), `display_map/display_map.rs` (the
callback is kept on the `DisplayMap`), `base/element.rs` (`prepaint_gutter_widgets`,
painted after the fold icons; the modifiers listener in `paint_mouse_listeners`).
Grep `Deadlock patch`.

- `set_gutter_widgets(Some(render))`: on every frame the editor calls `render` with the
  visible buffer lines and lays out each returned `(line, element)` at that line's
  first display row, from this frame's layout (block-aware `local_row_y`), in a box
  the gutter's width and one line high, after the text's hitbox so it takes clicks and
  hovers. Deadlock's run ▶ icons used to be absolutely positioned overlays read from
  last frame's `range_to_bounds`, so they trailed a scroll by a frame and only caught up
  when the tab re-rendered; now they move with the text.
- Pressing or releasing Cmd/Ctrl over the text runs the mouse-move hover path with the
  pointer's position, so the definition underline shows and goes without moving the
  mouse. Modifier events reach the listener only when the editor is on the focus path.
  Not observable under Xvfb (XTEST modifier presses produce no `ModifiersChanged` there);
  the mouse-move path was checked.

## 5. Editors that grow in a scrolling page

`src/input/base/state.rs` (`EditorState::grow_in`, `page_panel_offset`, `set_page_top`,
the hook at the top of `scroll_to_with_padding`), `base/element.rs` (prepaint), and
`vendor/gpui-component/src/input/input.rs` (`render_editor`). Grep `Deadlock patch`.

`EditorState::grow_in(page)` makes a code editor as many rows tall as its text (no
trailing empty rows), inside a div that scrolls with `page` (`track_scroll`). The object
editor's view queries and routine bodies use it, so the whole form scrolls as one page.

- Rows follow `wrap_row_count` in prepaint; a change asks for one more frame.
- Only the rows inside the window's content mask are laid out: `calculate_visible_range`
  gets the clipped part of the editor as its viewport. 5,000 lines (110,000 px tall) drew
  at p50 11.0 ms CPU under Xvfb + lavapipe, the stock 50,000-line editor at 11.4 ms.
- The wheel already goes to the page: text that fits does not take it.
- The caret is revealed by scrolling `page` (focused editor, selection changed), and so
  is any offset `scroll_to_with_padding` is asked for (search stepping to a match).
- The search panel floats over the rows at the top of the page's viewport instead of
  sitting above the first line; matches are revealed four rows below the top to clear it.

Known gaps: the reveal lands one frame after the caret moves; a page-up / page-down moves
by the editor's (whole) height.

## 6. The system's reduced-motion reading while the app overrides it

`src/reduce_motion.rs` (`system_reduce_motion`), re-exported from `src/lib.rs`. Grep
`Deadlock patch`.

Deadlock's Settings → Appearance → Animations off calls
`set_reduce_motion_preference(Reduce)`, which takes GPUI's reduced-motion flag over so
every kit and app animation snaps. Its wheel glide has a switch of its own (Smooth
scrolling) and must still stop when the *system* asks for reduced motion, which the flag
no longer says once the app owns it. `system_reduce_motion(cx)` returns the last system
reading kept in the module's global (false until one arrives). Eight lines, no
behaviour change for anything else.

## 7. Enter motion for popovers, context menus and the completion list (`vendor/gpui-component`)

`src/popover.rs` (`Popover`'s `content`), `src/menu/popup_menu.rs` (`PopupMenu::render`),
`src/input/popovers/completion_menu.rs` (`CompletionMenu::render`). Grep
`Deadlock patch`.

Upstream animates only the Select / Combobox / DatePicker dropdowns
(`popover::dropdown_popup`: 150 ms, fade, 8 px slide out of the trigger, shadow ramped by
the cube of the fade so it never shows through the half-faded panel). Every other popup
appeared in one frame:

- A `Popover` that draws its own surface (`appearance(true)`, the default) now enters the
  same way, sliding down out of the trigger, or up when anchored at a bottom corner
  (it opens above). `appearance(false)` popovers (DropdownMenu, which hosts a
  PopupMenu) are left alone, so nothing animates twice. Deadlock's project switcher,
  schema menu, Tx menu, export menus, page-size menu and diagram menus are Popovers.
- `PopupMenu` (context menus and their submenus) fades in over 120 ms while it settles
  the last 4 px down, shadow ramped the same way.
- The editor's completion list fades in over 100 ms when it opens, without a slide (it
  opens under the text being typed); narrowing the list while typing does not replay it.

All three use GPUI's `with_animation`, keyed under the surface, so they replay each time
the surface mounts and adopt the end state at once under reduced motion. No exit motion:
a closing surface stops rendering in the frame its state flips, as upstream's dropdowns.

Measured in the real app under Xvfb + lavapipe (frames ~48 ms apart): a context menu
reaches full opacity on the second frame after the click, a Popover on the third; with
Deadlock's Animations off the context menu is complete in the first frame. Not measured: frame cost
(three or four extra frames of a small surface per open).
