# Phase 32a — Object editors (M, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 32", half **a**: the remote calls behind the phone's editors for views, routines, triggers, events, sequences, synonyms, packages, materialized views and object types. No Android code.
Starts from finished Phases 24–31a (`deadlock_core::remote`; `remote/structure.rs` is the closest model: preview, then apply with `confirmed`).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core` only. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

The phone opens an object's definition, edits its properties and source, sees the statements the change needs, and applies them, with the same plan, backup and failure handling as the desktop's object editor. All of that already lives in `objects.rs`, `objects/ddl.rs` and `Driver::object` / `Driver::apply_object`.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test -p deadlock-core` pass, and the ignored tests in section 4 pass on MySQL 8.4 and MariaDB 11.

## 2. Methods

| Method | Params | Result |
|---|---|---|
| `object.kinds` | `session` | `kinds: [{kind, label, group, can_rename: bool}]` |
| `object.get` | `session`, `object: ObjectRef` | `ObjectDefinition` |
| `object.template` | `session`, `schema`, `kind` | `ObjectDraft` |
| `object.plan` | `session`, `change` | `Plan` |
| `object.apply` | `session`, `change`, `confirmed: bool` | `outcome: ApplyOutcome`, `definition?: ObjectDefinition`, `tx: Tx` |

- **`object.kinds`**: `ObjectKind::managed(flavor)` for the session's `Driver::object_flavor()` with `label()`, `group()` and whether `can_rename` allows it. A session without a flavor answers `unsupported` here and in every other call.
- **`object.get`** is `Driver::object`. Give `ObjectDefinition`, `ObjectRef`, `ObjectKind`, `Flavor`, `Properties` and every props struct, `Grant`, `ObjectError`, `ObjectDraft`, `ChangePlan`, `Step`, `StepKind`, `ApplyOutcome`, `StepResult`, `StepStatus`, `FinalState` serde derives and send them as they are; no wire copies.
- **`object.template`** is `objects::template(flavor, kind, schema)`: the draft a "New …" form starts from.
- **`change`** is one tagged enum:
  - `{"kind":"save", "old"?: ObjectRef, "draft": ObjectDraft}`: `old` absent creates. With `old`, the server loads the current definition itself (`Driver::object`) and calls `objects::plan(flavor, Some(&current), &draft)`; it never takes the old definition from the phone.
  - `{"kind":"drop", "object"}` → `drop_plan`; `{"kind":"rename", "object", "to"}` → `rename_plan` on the loaded definition; `{"kind":"recompile", "object"}` → `recompile_plan`.
  - If the desktop's editor offers another action built by `objects/ddl.rs` (reverting to the last valid source with `revert_plan`, refreshing a materialized view), add its variant, mirroring how `crates/deadlock/src/object.rs` calls it.
- **`Plan`**: `{ plan: ChangePlan, preview: string, verb: string, statements: usize, warning?: string, hints: [string] }` from `ChangePlan::preview()`, `verb()`, `statement_count()`, `non_atomic_warning()`. `hints` are whatever else the desktop shows before applying (read `crates/deadlock/src/object.rs` and `crates/deadlock/src/object/`; mirror, do not move). An empty plan (`is_empty`) is `bad_value` "change something first", in the desktop's words if it has its own. A planning error is `bad_value`.
- **`object.apply`** builds the plan again from `change` (never runs a plan sent by the phone), requires `confirmed: true` (`confirm_required` otherwise), refuses on a read-only connection (`read_only`) and on an object whose definition is `read_only` (its reason), then calls `Driver::apply_object(&plan, backup)`. The backup is the desktop's: `objects::Backup` under the session's project root, written when the desktop would write it. It answers the `ApplyOutcome` as it is (the phone shows step results and the final state), the reloaded definition when the object still exists, and the session's `Tx`.
- A failed step is not a wire error: `object.apply` answers normally with the outcome's step statuses, as the desktop shows them. Only failures before any step (planning, read-only, no session) are errors.
- After an apply that ran at least one step, the session's completion catalog is dropped. Statements are recorded in history as the desktop records them for object applies (if it does not, do not).
- Session ownership, `free_driver()`, `busy` during a run: as `structure.rs` does.

## 3. Not in this phase

Calling a routine with arguments, viewing a view's data (that is a table view already), grants editing beyond what `Properties` carries, Redis.

## 4. Tests

No docker: unknown session is `no_session`; `object.apply` without `confirmed` is `confirm_required`; every `change` variant's request golden parses back; goldens for a `Plan` and an `ApplyOutcome`.

Ignored, on MySQL (3306) and MariaDB (3307), each with its own objects:
1. `object.kinds` lists views, procedures, functions, triggers, events (and sequences on MariaDB).
2. Create a view from `object.template` + a query, get it, change its query (plan shows the statements, apply succeeds, the definition follows), rename it, drop it.
3. Create a procedure with a parameter, edit its body, apply; a body with a syntax error answers an outcome whose step failed with the database's message, and the old procedure still exists.
4. A trigger on a test table: create, edit (the MySQL replace plan has several statements and `warning` is set), drop.
5. An event (MySQL) and a sequence (MariaDB): create and drop.
6. A read-only connection refuses `object.apply` with `read_only`.
7. `object.get` of a missing object is `not_found`.

Run `docker compose down` when done.

## 5. Report

What was built (files, the wire shape of `ObjectDefinition`, each `Properties` variant, `change`, `Plan`, `ApplyOutcome`), departures and why, the output of the commands and of the ignored tests per engine, and what the Android object editors should know (which fields each kind's form edits, how Source relates to props, how to show step results).
