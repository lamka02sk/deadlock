//! The connections sidebar: the lazy schema tree, its keyboard navigation, refresh,
//! the schema cache and the search field.

use std::collections::HashSet;
use std::ops::Range;
use std::sync::{Arc, Mutex, PoisonError};

use deadlock_core::cache::SchemaCache;
use deadlock_core::connection::Engine;
use deadlock_core::driver::{NodeKind, ObjectNode, ObjectPath};
use deadlock_core::schema::{ConnectionTree, Load, NodeId, Query, Row, RowKind};
use gpui_kit::ElementId;
use gpui_kit::component::input::{self, Input, InputEvent, InputState};
use gpui_kit::component::menu::ContextMenuExt as _;
use gpui_kit::component::tooltip::Tooltip;
use gpui_kit::prelude::FluentBuilder as _;
use gpui_kit::{
    AnyElement, AppContext as _, ClickEvent, Context, FontWeight, Global, HighlightStyle,
    InteractiveElement, IntoElement, ParentElement, Pixels, Point, ScrollStrategy, SharedString,
    StatefulInteractiveElement, Styled, StyledText, Subscription, Window, div, px, relative,
    uniform_list,
};

use super::{Conn, Shell, type_label};
use crate::app::Db;
use crate::assets::{Icon, icon};
use crate::motion::{self, Recent};
use crate::theme::{Palette, RADIUS, row_height, small_size, tab_height};
use crate::ui::Clickable as _;
use crate::ui::square_button;

/// The schema cache shared by every window; `None` when it could not be opened.
pub(crate) struct Cache(pub Option<Arc<Mutex<SchemaCache>>>);

impl Global for Cache {}

/// The search field while it is open.
pub(super) struct Search {
    input: gpui_kit::Entity<InputState>,
    /// Nodes opened or closed by hand against the search's own choice.
    flipped: HashSet<NodeId>,
    /// The selection and scroll position to restore on close.
    saved: (Option<NodeId>, Point<Pixels>),
    _sub: Subscription,
}

impl Shell {
    pub(super) fn tree_connections(&mut self) {
        self.tree.connections = self
            .project
            .config
            .connections
            .iter()
            .map(|c| ConnectionTree {
                id: c.id.clone(),
                name: c.name.clone(),
                nodes: self
                    .tree
                    .connections
                    .iter_mut()
                    .find(|t| t.id == c.id)
                    .and_then(|t| t.nodes.take()),
                hidden: c.hidden_schemas.clone(),
                show_empty_groups: c.show_empty_groups,
            })
            .collect();
    }

    /// Hidden schema names per connection id.
    pub(super) fn hidden_by_conn(&self) -> std::collections::HashMap<String, Vec<String>> {
        self.project
            .config
            .connections
            .iter()
            .map(|c| (c.id.clone(), c.hidden_schemas.clone()))
            .collect()
    }

    /// Hides or shows a schema of `conn` for good: saved, and the tree follows at once.
    /// The connection's tint, if it has one.
    pub(super) fn color_of(&self, conn: &str) -> Option<gpui_kit::Hsla> {
        self.config(conn)?
            .color
            .as_deref()
            .and_then(crate::color::parse_hex)
    }

    /// Sets the connection's tint (`None` clears it): applies live and is saved.
    pub(super) fn set_color(&mut self, conn: &str, color: Option<String>, cx: &mut Context<Self>) {
        let Some(c) = self
            .project
            .config
            .connections
            .iter_mut()
            .find(|c| c.id == conn)
        else {
            return;
        };
        if c.color == color {
            return;
        }
        c.color = color;
        if let Err(e) = self.project.save_config() {
            eprintln!("deadlock: {e}");
        }
        cx.notify();
    }

    pub(super) fn set_schema_hidden(
        &mut self,
        conn: &str,
        schema: &str,
        hide: bool,
        cx: &mut Context<Self>,
    ) {
        let Some(c) = self
            .project
            .config
            .connections
            .iter_mut()
            .find(|c| c.id == conn)
        else {
            return;
        };
        let changed = if hide {
            c.hide_schema(schema)
        } else {
            c.unhide_schema(schema)
        };
        if !changed {
            return;
        }
        let hidden = c.hidden_schemas.clone();
        if let Some(t) = self.tree.connections.iter_mut().find(|t| t.id == conn) {
            t.hidden = hidden;
        }
        if hide {
            // Selection and open state under it would point at a row that is gone.
            if self
                .selected
                .as_ref()
                .is_some_and(|s| s.len() > 1 && s[0] == conn && s[1] == schema)
            {
                self.selected = Some(vec![conn.to_owned()]);
            }
        }
        if let Err(e) = self.project.save_config() {
            eprintln!("deadlock: {e}");
        }
        self.rebuild(cx);
    }

    /// Paints the tree from the cache. Nodes the server already sent win.
    pub(super) fn load_cache(&mut self, cx: &mut Context<Self>) {
        let Some(cache) = cx.global::<Cache>().0.clone() else {
            return;
        };
        let root = self.project.root().to_owned();
        let ids: Vec<String> = self.tree.connections.iter().map(|c| c.id.clone()).collect();
        let rx = cx.global::<Db>().0.spawn_blocking(move || {
            let cache = cache.lock().unwrap_or_else(PoisonError::into_inner);
            ids.into_iter()
                .map(|id| {
                    let rows = cache.load(&root, &id);
                    (id, rows)
                })
                .collect::<Vec<_>>()
        });
        cx.spawn(async move |this, cx| {
            let Ok(list) = rx.await else { return };
            let _ = this.update(cx, |this, cx| {
                for (conn, rows) in list {
                    match rows {
                        Ok(rows) => {
                            for (path, nodes) in rows {
                                let mut id = vec![conn.clone()];
                                id.extend(path);
                                if !this.fresh.contains(&id) {
                                    this.tree.set_children(&id, nodes);
                                }
                            }
                        }
                        Err(e) => eprintln!("deadlock: {e}"),
                    }
                }
                this.rebuild(cx);
            });
        })
        .detach();
    }

    fn save_cache(&self, id: &[String], nodes: &[ObjectNode], cx: &Context<Self>) {
        let Some(cache) = cx.global::<Cache>().0.clone() else {
            return;
        };
        // Keys change too often for a cached tree to be worth showing. A deleted
        // connection or project keeps no rows.
        if self.is_redis(&id[0]) || self.deleted || self.config(&id[0]).is_none() {
            return;
        }
        let (root, path) = (self.project.root().to_owned(), id.to_vec());
        // The databases are saved by name; each database keeps its own row.
        let nodes: Vec<ObjectNode> = if id.len() == 1 {
            nodes
                .iter()
                .map(|n| ObjectNode {
                    children: None,
                    ..n.clone()
                })
                .collect()
        } else {
            nodes.to_vec()
        };
        drop(cx.global::<Db>().0.spawn_blocking(move || {
            let mut cache = cache.lock().unwrap_or_else(PoisonError::into_inner);
            if let Err(e) = cache.save(&root, &path[0], &path[1..], &nodes) {
                eprintln!("deadlock: {e}");
            }
        }));
    }

    /// Asks the connection's driver for the children of `id`.
    pub(super) fn load(&mut self, id: NodeId, cx: &mut Context<Self>) {
        let Some(Conn::Connected(driver)) = id.first().and_then(|c| self.conns.get(c)) else {
            return;
        };
        let driver = Arc::clone(driver);
        self.tree.status.insert(id.clone(), Load::Loading);
        let path = ObjectPath(id[1..].to_vec());
        let rx = cx
            .global::<Db>()
            .0
            .spawn(async move { driver.children(&path).await.map_err(|e| e.to_string()) });
        cx.spawn(async move |this, cx| {
            let result = rx
                .await
                .unwrap_or_else(|_| Err("schema task failed".into()));
            let _ = this.update(cx, |this, cx| this.loaded(id, result, cx));
        })
        .detach();
    }

    fn loaded(
        &mut self,
        id: NodeId,
        result: Result<Vec<ObjectNode>, String>,
        cx: &mut Context<Self>,
    ) {
        match result {
            Ok(nodes) => {
                self.tree.status.remove(&id);
                self.save_cache(&id, &nodes, cx);
                // Children replacing the Loading row fade in; a reload does not.
                if self.tree.node(&id).is_some_and(|n| n.children.is_none()) {
                    crate::motion::Recent::mark(&mut self.revealed, id.clone());
                }
                if self.tree.set_children(&id, nodes) {
                    self.fresh.insert(id.clone());
                }
                if id.len() == 2 {
                    // Open Add foreign key forms list this database's tables.
                    for (t, _) in &self.tabs {
                        if t.read(cx)
                            .connection
                            .as_ref()
                            .is_some_and(|c| c.id == id[0])
                        {
                            t.update(cx, |t, cx| t.tables_changed(cx));
                        }
                    }
                }
                if id.len() == 1 {
                    // A reloaded connection reloads its open databases.
                    let open: Vec<NodeId> = self
                        .tree
                        .expanded
                        .iter()
                        .filter(|e| e.len() == 2 && e[0] == id[0] && !self.tree.is_gone(e))
                        .cloned()
                        .collect();
                    for db in open {
                        self.load(db, cx);
                    }
                }
                self.tree.prune();
                while let Some(sel) = &self.selected
                    && sel.len() > 1
                    && !super::sessions::is_screen_row(sel)
                    && self.tree.is_gone(sel)
                {
                    self.selected = Some(sel[..sel.len() - 1].to_vec());
                }
                if let Some(r) = self.reveal.take_if(|r| r.starts_with(&id))
                    && self.tree.reveal(&r)
                {
                    self.selected = Some(r);
                    self.rebuild(cx);
                    if let Some(ix) = self.selected_ix() {
                        self.list.scroll_to_item(ix, ScrollStrategy::Nearest);
                    }
                }
            }
            Err(e) => {
                self.tree.status.insert(id, Load::Failed(e));
            }
        }
        self.rebuild(cx);
    }

    /// Reloads a connection after it connects or on Refresh.
    pub(super) fn reload(&mut self, conn: &str, cx: &mut Context<Self>) {
        self.fresh.retain(|f| f[0] != conn);
        self.load(vec![conn.to_owned()], cx);
    }

    /// F5 and the toolbar button: reloads the active connection, connecting it if needed.
    pub(super) fn refresh(&mut self, cx: &mut Context<Self>) {
        let Some(id) = self.active(cx) else {
            return;
        };
        match self.conns.get(&id) {
            Some(Conn::Connected(_)) => self.reload(&id, cx),
            Some(Conn::Connecting) => {}
            _ => self.connect(&id, cx),
        }
    }

    /// Loads what an opened node needs: a connection connects, a database not fetched
    /// this session reloads, anything without children asks the driver.
    fn ensure_loaded(&mut self, id: &NodeId, cx: &mut Context<Self>) {
        // A node reopened from the last run, under a connection not connected yet:
        // connecting reloads the open databases.
        if id.len() > 1
            && self
                .conns
                .get(&id[0])
                .is_none_or(|c| matches!(c, Conn::Failed(_)))
        {
            self.connect(&id[0], cx);
            return;
        }
        if id.len() == 1 {
            match self.conns.get(&id[0]) {
                Some(Conn::Connected(_)) if !self.fresh.contains(id) => self.load(id.clone(), cx),
                Some(Conn::Connected(_) | Conn::Connecting) => {}
                _ => self.connect(&id[0], cx),
            }
            return;
        }
        let needed = self.tree.node(id).is_some_and(|n| {
            n.children.is_none() || n.kind == NodeKind::Database && !self.fresh.contains(id)
        });
        if needed && self.tree.status.get(id) != Some(&Load::Loading) {
            self.load(id.clone(), cx);
        }
    }

    fn toggle(&mut self, id: &NodeId, cx: &mut Context<Self>) {
        let row_open = self.rows.iter().find(|r| &r.id == id).map(|r| r.expanded);
        if let Some(search) = self.search.as_mut().filter(|_| self.query_active) {
            if !search.flipped.remove(id) {
                search.flipped.insert(id.clone());
            }
        } else if !self.tree.expanded.remove(id) {
            self.tree.expanded.insert(id.clone());
        }
        if row_open == Some(false) {
            self.ensure_loaded(id, cx);
            crate::motion::Recent::mark(&mut self.revealed, id.clone());
        }
        crate::motion::Recent::mark(&mut self.turned, id.clone());
        self.rebuild(cx);
    }

    /// Rebuilds the rows from the tree and the search, then repaints.
    pub(super) fn rebuild(&mut self, cx: &mut Context<Self>) {
        let query = self
            .search
            .as_ref()
            .and_then(|s| Query::new(&s.input.read(cx).value()));
        self.query_active = query.is_some();
        let text = self
            .search
            .as_ref()
            .map(|s| s.input.read(cx).value().trim().to_owned())
            .unwrap_or_default();
        self.search_keys(&text, cx);
        (self.rows, self.found) = match (&query, &self.search) {
            (Some(q), Some(s)) => {
                let (mut rows, mut found) = self.tree.search(q, &s.flipped);
                self.search_rows(&mut rows, &mut found, &text);
                (rows, found)
            }
            _ => {
                let mut rows = self.tree.rows();
                self.add_diagram_rows(&mut rows);
                self.add_sessions_rows(&mut rows);
                (rows, 0)
            }
        };
        let mut open: Vec<NodeId> = self.tree.expanded.iter().cloned().collect();
        open.sort();
        if open != self.project.state.expanded {
            self.project.state.expanded = open;
            self.schedule_save(cx);
        }
        cx.notify();
    }

    fn select(&mut self, ix: usize, cx: &mut Context<Self>) {
        let Some(row) = self.rows.get(ix) else { return };
        self.selected = Some(row.id.clone());
        self.sidebar_last = true;
        if row.kind == RowKind::Connection {
            let id = row.id[0].clone();
            self.activate(&id, cx);
        }
        self.list.scroll_to_item(ix, ScrollStrategy::Nearest);
        cx.notify();
    }

    fn selected_ix(&self) -> Option<usize> {
        let sel = self.selected.as_ref()?;
        self.rows.iter().position(|r| &r.id == sel)
    }

    fn on_click_row(
        &mut self,
        ix: usize,
        e: &ClickEvent,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        window.focus(&self.tree_focus, cx);
        let row = self.rows.get(ix).map(|r| (r.kind, r.id.clone()));
        match row {
            Some((RowKind::Node(NodeKind::More), id)) => return self.load_more(id, cx),
            Some((RowKind::Node(NodeKind::Key), id))
                if e.modifiers().control || e.modifiers().platform =>
            {
                return self.toggle_mark(id, cx);
            }
            Some((RowKind::Node(NodeKind::Key), _)) if e.click_count() < 2 => {
                self.keys.marked.clear();
            }
            _ => {}
        }
        self.select(ix, cx);
        // A link, as in the design: one click opens it.
        let link = self.rows.get(ix).is_some_and(|r| {
            matches!(
                r.kind,
                RowKind::Sessions | RowKind::Config | RowKind::Diagram
            )
        });
        if (link || e.click_count() >= 2) && self.open_selected_table(window, cx) {
            return;
        }
        if e.click_count() >= 2
            && let Some(row) = self.rows.get(ix).filter(|r| r.expandable)
        {
            let id = row.id.clone();
            self.toggle(&id, cx);
        }
    }

    /// Double-click or Enter on a table or view: opens its data tab. Returns whether
    /// the selected row was one.
    pub(super) fn open_selected_table(
        &mut self,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> bool {
        let Some(row) = self.selected_ix().and_then(|ix| self.rows.get(ix)) else {
            return false;
        };
        if row.kind == RowKind::Sessions {
            let conn = row.id[0].clone();
            self.open_sessions(&conn, window, cx);
            return true;
        }
        if row.kind == RowKind::Config {
            let conn = row.id[0].clone();
            self.open_config(&conn, window, cx);
            return true;
        }
        if row.kind == RowKind::Diagram {
            let (conn, schema) = (row.id[0].clone(), row.id[1].clone());
            self.open_diagram(&conn, schema, window, cx);
            return true;
        }
        if row.kind == RowKind::Node(NodeKind::Key) {
            let id = row.id.clone();
            self.open_key(&id, window, cx);
            return true;
        }
        let RowKind::Node(kind) = row.kind else {
            return false;
        };
        let id = row.id.clone();
        self.open_node(&id, kind, window, cx)
    }

    /// Opens the tree object `id` (`[conn, schema, group, name]`, or a trigger under
    /// its table) of `kind`: procedures, triggers, events… in the object editor;
    /// tables and views (which keep their data tab) on Data. Returns whether it was
    /// one of those.
    pub(super) fn open_node(
        &mut self,
        id: &[String],
        kind: NodeKind,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> bool {
        if kind == NodeKind::Routine
            && self.flavor(&id[0]).is_some()
            && let Some(object) = deadlock_core::objects::ObjectRef::from_node(id)
        {
            let conn = id[0].clone();
            self.open_object(&conn, object, None, window, cx);
            return true;
        }
        let (NodeKind::Table | NodeKind::View, [conn, db, _, table]) = (kind, id) else {
            return false;
        };
        let (conn, table) = (
            conn.clone(),
            deadlock_core::edit::TableRef {
                database: db.clone(),
                table: table.clone(),
            },
        );
        self.open_table(&conn, table, crate::query::View::Data, window, cx);
        true
    }

    pub(super) fn on_nav(&mut self, nav: Nav, cx: &mut Context<Self>) {
        let last = self.rows.len().saturating_sub(1);
        let current = self.selected_ix();
        let row = current.and_then(|ix| self.rows.get(ix));
        let target = match (nav, current, row) {
            (_, _, _) if self.rows.is_empty() => return,
            (Nav::First, ..) | (Nav::Next | Nav::Prev, None, _) => 0,
            (Nav::Last, ..) => last,
            (Nav::Next, Some(ix), _) => (ix + 1).min(last),
            (Nav::Prev, Some(ix), _) => ix.saturating_sub(1),
            (Nav::Expand, Some(ix), Some(r)) if r.expandable && !r.expanded => {
                let id = r.id.clone();
                self.toggle(&id, cx);
                ix
            }
            (Nav::Expand, Some(ix), Some(r)) if r.expanded => (ix + 1).min(last),
            (Nav::Collapse, Some(ix), Some(r)) if r.expanded => {
                let id = r.id.clone();
                self.toggle(&id, cx);
                ix
            }
            (Nav::Collapse, Some(ix), Some(r)) if r.id.len() > 1 => {
                let parent = &r.id[..r.id.len() - 1];
                self.rows.iter().position(|p| p.id == parent).unwrap_or(ix)
            }
            (Nav::Toggle, Some(ix), Some(r)) if r.expandable => {
                let id = r.id.clone();
                self.toggle(&id, cx);
                ix
            }
            (_, Some(ix), _) => ix,
            (_, None, _) => return,
        };
        self.select(target, cx);
    }

    pub(super) fn open_search(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        if let Some(s) = &self.search {
            s.input.update(cx, |s, cx| s.focus(window, cx));
            return;
        }
        let input =
            cx.new(|cx| InputState::new(window, cx).placeholder("Search connections and objects"));
        let sub = cx.subscribe(&input, |this, _, e: &InputEvent, cx| {
            if matches!(e, InputEvent::Change) {
                if let Some(s) = &mut this.search {
                    s.flipped.clear();
                }
                this.rebuild(cx);
            }
        });
        input.update(cx, |s, cx| s.focus(window, cx));
        self.search = Some(Search {
            input,
            flipped: HashSet::new(),
            saved: (
                self.selected.clone(),
                self.list.0.borrow().base_handle.offset(),
            ),
            _sub: sub,
        });
        cx.notify();
    }

    /// Esc and the clear button: the tree comes back as it was before the search.
    fn close_search(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(search) = self.search.take() else {
            return;
        };
        self.clear_key_searches();
        let (selected, offset) = search.saved;
        self.selected = selected;
        self.rebuild(cx);
        self.list.0.borrow().base_handle.set_offset(offset);
        window.focus(&self.tree_focus, cx);
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum Nav {
    Prev,
    Next,
    First,
    Last,
    Expand,
    Collapse,
    Toggle,
}

/// `.t` rows: chevron at `4 + 16 × depth`; leaves start their icon there.
fn indent(row: &Row) -> Pixels {
    match row.kind {
        // Redis keys line up with their namespace's name, as in the design.
        RowKind::Node(NodeKind::Key | NodeKind::More) => {
            px((22. + 16. * row.depth().saturating_sub(1) as f32).max(58.))
        }
        _ => px(4. + 16. * row.depth() as f32),
    }
}

pub(super) fn label(text: &str, hits: &[Range<usize>], p: &Palette) -> StyledText {
    // `.hit`: semibold in the link color.
    let style = HighlightStyle {
        font_weight: Some(FontWeight::SEMIBOLD),
        color: Some(p.link),
        ..HighlightStyle::default()
    };
    StyledText::new(SharedString::from(text.to_owned()))
        .with_highlights(hits.iter().map(|r| (r.clone(), style)))
}

fn row_icon(row: &Row, p: &Palette) -> Option<gpui_kit::Svg> {
    Some(match row.kind {
        RowKind::Connection => icon(Icon::Database, p.tx3),
        RowKind::Node(NodeKind::Database) => icon(Icon::Folder, p.tx3),
        RowKind::Node(NodeKind::Table | NodeKind::View) => icon(Icon::Table, p.tx3),
        RowKind::Node(NodeKind::Routine) => icon(Icon::Routine, p.tx3),
        RowKind::Node(NodeKind::Column) if row.primary_key => icon(Icon::PrimaryKey, p.warn),
        RowKind::Node(NodeKind::Column) if row.foreign_key => icon(Icon::ForeignKey, p.link),
        RowKind::Sessions => icon(Icon::Sessions, p.tx3),
        RowKind::Config => icon(Icon::Config, p.tx3),
        RowKind::Diagram => icon(Icon::Diagram, p.tx3),
        _ => return None,
    })
}

/// A tree row; the children a toggle or a load just showed fade in.
fn render_row(shell: &Shell, ix: usize, row: &Row, cx: &mut Context<Shell>) -> AnyElement {
    let element = row_element(shell, ix, row, cx);
    match Recent::serial(shell.revealed.as_ref(), motion::STANDARD, |k| {
        row.id.len() > k.len() && row.id.starts_with(k)
    }) {
        Some(serial) => motion::fade_in(
            div().child(element),
            ElementId::NamedInteger(format!("reveal-{serial}").into(), ix as u64),
            motion::STANDARD,
        )
        .into_any_element(),
        None => element,
    }
}

fn row_element(shell: &Shell, ix: usize, row: &Row, cx: &mut Context<Shell>) -> AnyElement {
    let p = *cx.global::<Palette>();
    // A screen row is on while its tab is in front.
    let selected = match (row.kind, shell.front) {
        (RowKind::Sessions, super::Front::Sessions(i)) => shell
            .sessions
            .get(i)
            .is_some_and(|(t, _)| t.read(cx).connection.id == row.id[0]),
        (RowKind::Sessions, _) => false,
        (RowKind::Config, super::Front::Config(i)) => shell
            .configs
            .get(i)
            .is_some_and(|(t, _)| t.read(cx).connection.id == row.id[0]),
        (RowKind::Config, _) => false,
        (RowKind::Diagram, super::Front::Diagram(i)) => {
            shell.diagrams.get(i).is_some_and(|(t, _)| {
                let t = t.read(cx);
                t.connection.id == row.id[0] && t.schema == row.id[1]
            })
        }
        (RowKind::Diagram, _) => false,
        _ => shell.selected.as_ref() == Some(&row.id),
    };
    let is_conn = row.kind == RowKind::Connection;
    let mono = matches!(row.kind, RowKind::Node(NodeKind::Key | NodeKind::Namespace));
    let more = row.kind == RowKind::Node(NodeKind::More);
    let marked = shell.keys.marked.contains(&row.id);
    let redis_menu = matches!(
        row.kind,
        RowKind::Node(NodeKind::Key | NodeKind::Namespace | NodeKind::Database)
    ) && shell.is_redis(&row.id[0]);
    // "Load more of user:" under a namespace, "Load more keys" under a database.
    let shown_label = if more && row.label == deadlock_core::redis::MORE {
        format!(
            "Load more of {}",
            row.id
                .get(row.id.len().saturating_sub(2))
                .cloned()
                .unwrap_or_default()
        )
    } else if more {
        "Load more".to_owned()
    } else {
        row.label.clone()
    };
    let active = is_conn && shell.active(cx).as_deref() == Some(row.id[0].as_str());
    let color = match row.kind {
        RowKind::Error => p.danger,
        RowKind::Node(NodeKind::More) => p.link,
        RowKind::Loading => p.tx3,
        _ if row.dim => p.tx3,
        RowKind::Connection if !row.expanded && !active => p.tx2,
        _ => p.tx,
    };
    let detail = if is_conn && !row.dim {
        shell.state_label(&row.id[0])
    } else {
        row.detail.clone()
    };
    let chevron = row.expandable.then(|| {
        let id = row.id.clone();
        let chevron = motion::chevron(
            row.expanded,
            Recent::serial(shell.turned.as_ref(), motion::QUICK, |k| *k == row.id),
            p.tx3,
        );
        div()
            .id(("chevron", ix))
            .flex_none()
            .child(chevron)
            .clickable(cx.listener(move |this, _, window, cx| {
                cx.stop_propagation();
                window.focus(&this.tree_focus, cx);
                this.select(ix, cx);
                this.toggle(&id, cx);
            }))
    });
    // Leaf groups and schemas keep the chevron's place, so they line up with their
    // siblings; leaf objects start at it. A column without a key icon keeps that
    // icon's place.
    let spacer = !row.expandable
        && match row.kind {
            RowKind::Node(NodeKind::Column) => !(row.primary_key || row.foreign_key),
            RowKind::Node(NodeKind::Routine | NodeKind::Key | NodeKind::More) => false,
            _ => true,
        };
    let tip: Option<SharedString> = match (row.kind, shell.conns.get(&row.id[0])) {
        (RowKind::Connection, Some(Conn::Failed(e))) => Some(e.clone().into()),
        (RowKind::Error, _) => Some(row.label.clone().into()),
        // The count may not fit beside the label.
        (RowKind::Node(NodeKind::More), _) => {
            Some(format!("{shown_label}: {} keys loaded", row.detail).into())
        }
        _ => None,
    };
    // The connection's tint: strong on its own row, faint down its subtree.
    let tint = shell.color_of(&row.id[0]);
    let (base, hover, sel) = match tint {
        Some(t) if is_conn => (
            Some(crate::color::over(t, 0.16, p.panel)),
            crate::color::over(t, 0.26, p.panel),
            crate::color::over(t, 0.34, p.panel),
        ),
        Some(t) => (
            Some(crate::color::over(t, 0.06, p.panel)),
            crate::color::over(t, 0.16, p.panel),
            crate::color::over(t, 0.26, p.panel),
        ),
        None => (None, p.hover, p.sel),
    };
    let element = div()
        .id(("tree-row", ix))
        .h(row_height() + px(1.))
        .pb(px(1.))
        .child(
            div()
                // GPUI tracks hover only on elements with an id; without one the
                // highlight stuck on the first row the pointer entered.
                .id(("tree-cell", ix))
                .flex()
                .items_center()
                .gap(px(6.))
                .size_full()
                .pl(indent(row))
                .pr(px(8.))
                .rounded(RADIUS)
                .whitespace_nowrap()
                .text_color(color)
                .when_some(base, |d, b| d.bg(b))
                .when(selected || marked, |d| {
                    d.bg(sel).font_weight(FontWeight::MEDIUM)
                })
                .when(is_conn && row.expanded, |d| {
                    d.font_weight(FontWeight::MEDIUM)
                })
                .when(!selected, |d| d.hover(|s| s.bg(hover)))
                // 3 px bar down the connection row's left edge.
                .when_some(tint.filter(|_| is_conn), |d, t| {
                    d.relative().child(
                        div()
                            .absolute()
                            .left_0()
                            .top_0()
                            .bottom_0()
                            .w(px(3.))
                            .rounded_l(RADIUS)
                            .bg(t),
                    )
                })
                .children(chevron)
                // Icons are rem sized, so the stand-in is too.
                .when(spacer, |d| d.child(div().size_4().flex_none()))
                .children(row_icon(row, &p))
                // Names keep their width up to three quarters of the row; the type
                // label gives way first.
                .child(
                    div()
                        // The waiting count matters more than the screen's name.
                        .when(row.kind == RowKind::Sessions, |d| {
                            d.flex_shrink(1.).min_w_0()
                        })
                        .when(row.kind != RowKind::Sessions, |d| d.flex_shrink_0())
                        .max_w(relative(0.75))
                        .overflow_hidden()
                        .text_ellipsis()
                        .when(mono, |d| {
                            d.font_family(crate::theme::mono_font())
                                .text_size(crate::theme::data_size())
                        })
                        .child(label(&shown_label, &row.hits, &p)),
                )
                // The type label gives way before the name does.
                .when(!detail.is_empty(), |d| {
                    d.child(
                        type_label(&detail, &p)
                            .when(row.kind == RowKind::Sessions, |d| d.flex_none())
                            .min_w_0()
                            .overflow_hidden()
                            .text_ellipsis(),
                    )
                }),
        )
        .clickable(cx.listener(move |this, e: &ClickEvent, window, cx| {
            this.on_click_row(ix, e, window, cx);
        }))
        .when_some(tip, |d, tip| {
            d.tooltip(move |window, cx| Tooltip::new(tip.clone()).build(window, cx))
        });
    if is_conn {
        let (id, shell_entity) = (row.id[0].clone(), cx.entity());
        let hidden = shell
            .config(&id)
            .map(|c| c.hidden_schemas.clone())
            .unwrap_or_default();
        let current = shell.config(&id).and_then(|c| c.color.clone());
        // Every schema the tree knows, then hidden ones it has not loaded (yet).
        let mut schemas: Vec<String> = shell
            .tree
            .children(std::slice::from_ref(&id))
            .unwrap_or_default()
            .iter()
            .filter(|n| n.kind == NodeKind::Database)
            .map(|n| n.name.clone())
            .collect();
        schemas.extend(
            hidden
                .iter()
                .filter(|h| !schemas.contains(h))
                .cloned()
                .collect::<Vec<_>>(),
        );
        let schemas_label = if shell
            .config(&id)
            .is_some_and(|c| matches!(c.engine, Engine::Oracle | Engine::Postgres))
        {
            "Schemas"
        } else {
            "Databases"
        };
        return element
            .context_menu(move |menu, window, cx| {
                let item = |label: &'static str, ic: Icon, editing: bool| {
                    let (shell, id) = (shell_entity.clone(), id.clone());
                    crate::assets::menu_item(label, ic).on_click(move |_, window, cx| {
                        shell.update(cx, |s, cx| s.edit_connection(&id, editing, window, cx));
                    })
                };
                let menu = menu
                    .item(item("Edit connection…", Icon::Rename, true))
                    .item(item("Duplicate connection…", Icon::Duplicate, false));
                let (cshell, cid, current) = (shell_entity.clone(), id.clone(), current.clone());
                let menu = menu.submenu_with_icon(
                    Some(crate::assets::menu_icon(Icon::Color)),
                    "Color",
                    window,
                    cx,
                    move |m, _, _| color_menu(m, &cshell, &cid, current.as_deref()),
                );
                let menu = if schemas.is_empty() {
                    menu
                } else {
                    let (shell, id, schemas, hidden) = (
                        shell_entity.clone(),
                        id.clone(),
                        schemas.clone(),
                        hidden.clone(),
                    );
                    menu.separator().submenu_with_icon(
                        Some(crate::assets::menu_icon(Icon::Eye)),
                        schemas_label,
                        window,
                        cx,
                        move |m, _, _| schemas_menu(m, &shell, &id, &schemas, &hidden),
                    )
                };
                let menu = if hidden.is_empty() {
                    menu
                } else {
                    menu.item(
                        crate::assets::menu_item(
                            format!("Show all {}", schemas_label.to_lowercase()),
                            Icon::Eye,
                        )
                        .on_click({
                            let (shell, id) = (shell_entity.clone(), id.clone());
                            let all = hidden.clone();
                            move |_, _, cx| {
                                shell.update(cx, |s, cx| {
                                    for h in &all {
                                        s.set_schema_hidden(&id, h, false, cx);
                                    }
                                });
                            }
                        }),
                    )
                };
                let (shell, id) = (shell_entity.clone(), id.clone());
                menu.separator().item(
                    crate::assets::menu_item_danger("Delete connection…", Icon::Trash, cx)
                        .on_click(move |_, window, cx| {
                            shell.update(cx, |s, cx| s.delete_connection(&id, window, cx));
                        }),
                )
            })
            .into_any_element();
    }
    let is_db = row.kind == RowKind::Node(NodeKind::Database);
    let object_menu = !redis_menu && shell.has_object_menu(row);
    let table_menu = row.kind == RowKind::Node(NodeKind::Table)
        && row.id.len() == 4
        && row.id[2] == "Tables"
        && shell.flavor(&row.id[0]).is_some();
    if !redis_menu && !is_db && !object_menu && !table_menu {
        return element.into_any_element();
    }
    let (row, shell_entity) = (row.clone(), cx.entity());
    let term = if shell
        .config(&row.id[0])
        .is_some_and(|c| matches!(c.engine, Engine::Oracle | Engine::Postgres))
    {
        "schema"
    } else {
        "database"
    };
    element
        .context_menu(move |menu, _, cx| {
            let menu = if redis_menu {
                shell_entity
                    .read(cx)
                    .key_menu(&row, menu, shell_entity.clone(), cx)
            } else {
                menu
            };
            let menu = if object_menu {
                shell_entity
                    .read(cx)
                    .object_menu(&row, menu, shell_entity.clone(), cx)
            } else {
                menu
            };
            let menu = if table_menu {
                shell_entity
                    .read(cx)
                    .table_menu(&row, menu, shell_entity.clone(), cx)
            } else {
                menu
            };
            if !is_db {
                return menu;
            }
            let (shell, conn, name) = (shell_entity.clone(), row.id[0].clone(), row.id[1].clone());
            menu.item(
                crate::assets::menu_item(format!("Hide {term}"), Icon::EyeOff).on_click(
                    move |_, _, cx| {
                        shell.update(cx, |s, cx| s.set_schema_hidden(&conn, &name, true, cx));
                    },
                ),
            )
        })
        .into_any_element()
}

/// The search field from the design's search-open state.
fn search_field(
    search: &Search,
    found: Option<usize>,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let p = *cx.global::<Palette>();
    // The 2 px `--sel` outline sits outside the 1 px blue border.
    div()
        .flex_none()
        .mx(px(-2.))
        .mt(px(-2.))
        .mb(px(2.))
        .border_2()
        .border_color(p.sel)
        .rounded(px(8.))
        .on_action(cx.listener(|this, _: &input::Escape, window, cx| {
            this.close_search(window, cx);
        }))
        .child(
            div()
                .flex()
                .items_center()
                .gap(px(6.))
                .h(row_height())
                .pl(px(8.))
                .pr(px(4.))
                .border_1()
                .border_color(p.blue)
                .rounded(RADIUS)
                .bg(p.bg)
                .child(icon(Icon::Search, p.tx3))
                .child(
                    div().flex_1().min_w_0().child(
                        Input::new(&search.input)
                            .appearance(false)
                            .h(px(24.))
                            .px_0(),
                    ),
                )
                .when_some(found, |d, n| {
                    d.child(
                        div()
                            .flex_none()
                            .text_size(small_size())
                            .text_color(p.tx3)
                            .child(format!("{n} found")),
                    )
                })
                .child(
                    div()
                        .id("clear-search")
                        .flex()
                        .flex_none()
                        .items_center()
                        .justify_center()
                        .size(px(20.))
                        .rounded(px(4.))
                        .hover(|s| s.bg(p.hover))
                        .child(icon(Icon::Close, p.tx3))
                        .tooltip(|window, cx| Tooltip::new("Clear search (Esc)").build(window, cx))
                        .clickable(
                            cx.listener(|this, _, window, cx| this.close_search(window, cx)),
                        ),
                ),
        )
}

pub(super) fn sidebar(shell: &Shell, cx: &mut Context<Shell>) -> impl IntoElement {
    let p = *cx.global::<Palette>();
    let empty = shell.project.config.connections.is_empty();
    let found = shell.query_active.then_some(shell.found);
    div()
        .size_full()
        .flex()
        .flex_col()
        .gap(px(4.))
        .px(px(8.))
        .pb(px(8.))
        .bg(p.panel)
        // The header lines up with the tab strip: same height, same bottom rule.
        .child(
            div()
                .flex()
                .flex_none()
                .items_center()
                .justify_between()
                .h(tab_height() + px(1.))
                .mx(px(-8.))
                .mb(px(4.))
                .pl(px(16.))
                .pr(px(8.))
                .border_b_1()
                .border_color(p.line)
                .child(
                    div()
                        .text_size(small_size())
                        .font_weight(FontWeight::MEDIUM)
                        .text_color(p.tx2)
                        .child("Connections"),
                )
                .child(
                    div()
                        .flex()
                        .gap(px(2.))
                        .child(
                            square_button(
                                "search",
                                Icon::Search,
                                format!(
                                    "Search connections and objects ({})",
                                    crate::keymap::label("search", cx)
                                ),
                                cx,
                            )
                            .clickable(cx.listener(
                                |this, _, window, cx| {
                                    this.open_search(window, cx);
                                },
                            )),
                        )
                        .child(
                            square_button("add-connection", Icon::Plus, "Add connection", cx)
                                .clickable(cx.listener(|this, _, window, cx| {
                                    this.new_connection(window, cx);
                                })),
                        ),
                ),
        )
        .when_some(shell.search.as_ref(), |d, s| {
            d.child(search_field(s, found, cx))
        })
        .children(super::keys::search_status(shell, cx))
        .when(empty, |d| {
            d.child(
                div()
                    .px(px(8.))
                    .py(px(4.))
                    .text_color(p.tx3)
                    .line_height(gpui_kit::relative(1.5))
                    .child("No connections yet. Add one with +."),
            )
        })
        .child(
            div()
                .id("tree")
                .key_context("Tree")
                .track_focus(&shell.tree_focus)
                .flex_1()
                .min_h_0()
                .child(
                    uniform_list(
                        "tree-rows",
                        shell.rows.len(),
                        cx.processor(|this, range: Range<usize>, _, cx| {
                            range
                                .filter_map(|ix| {
                                    let row = this.rows.get(ix)?.clone();
                                    Some(render_row(this, ix, &row, cx))
                                })
                                .collect::<Vec<_>>()
                        }),
                    )
                    .track_scroll(&shell.list)
                    .size_full(),
                ),
        )
        .children(super::keys::job_status(shell, cx))
}

/// The connection menu's schema list: checked ones show in the tree. A click flips
/// one and the menu stays open for the next.
fn schemas_menu(
    menu: gpui_kit::component::menu::PopupMenu,
    shell: &gpui_kit::Entity<Shell>,
    id: &str,
    schemas: &[String],
    hidden: &[String],
) -> gpui_kit::component::menu::PopupMenu {
    schemas
        .iter()
        .fold(menu.toggles(true).scrollable(true), |menu, name| {
            let (shell, id, name) = (shell.clone(), id.to_owned(), name.clone());
            menu.item(
                gpui_kit::component::menu::PopupMenuItem::new(name.clone())
                    .checked(!hidden.contains(&name))
                    .on_click(move |_, _, cx| {
                        shell.update(cx, |s, cx| {
                            let hide = !s.config(&id).is_some_and(|c| c.is_hidden(&name));
                            s.set_schema_hidden(&id, &name, hide, cx);
                        });
                    }),
            )
        })
}

/// The Color submenu: None and the palette, the current one marked.
fn color_menu(
    mut menu: gpui_kit::component::menu::PopupMenu,
    shell: &gpui_kit::Entity<Shell>,
    id: &str,
    current: Option<&str>,
) -> gpui_kit::component::menu::PopupMenu {
    let choices = std::iter::once(("None", None)).chain(
        crate::color::PALETTE
            .iter()
            .map(|(name, hex)| (*name, Some(*hex))),
    );
    for (name, hex) in choices {
        let on = current.map(str::to_lowercase).as_deref() == hex;
        let swatch = hex.and_then(crate::color::parse_hex);
        let (shell, id) = (shell.clone(), id.to_owned());
        menu = menu.item(
            gpui_kit::component::menu::PopupMenuItem::element(move |_, cx| {
                let p = *cx.global::<Palette>();
                div()
                    .flex()
                    .items_center()
                    .gap(px(8.))
                    .child(match swatch {
                        Some(c) => div().size(px(12.)).rounded_full().bg(c),
                        None => div()
                            .size(px(12.))
                            .rounded_full()
                            .border_1()
                            .border_color(p.line2),
                    })
                    .child(name)
                    .when(on, |d| d.child(icon(Icon::Commit, p.tx3)))
            })
            .on_click(move |_, _, cx| {
                shell.update(cx, |s, cx| s.set_color(&id, hex.map(str::to_owned), cx));
            }),
        );
    }
    menu
}
