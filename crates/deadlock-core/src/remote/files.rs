//! The project's `.sql` files and console buffers, as the desktop's Files panel and
//! consoles see them. Every path a phone sends goes through [`resolve`].

use std::collections::{HashMap, VecDeque};
use std::fs;
use std::io;
use std::path::{Component, Path, PathBuf};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use serde_json::Value;

use super::protocol::{
    ConsoleParams, ConsoleWriteParams, CreateParams, Empty, ErrorCode, FileEntry, FileParams,
    FilesResult, ModifiedResult, ProjectParams, RemoteError, RenameParams, TextResult, WriteParams,
};
use super::rows::bad_params;
use super::server::{Shared, lock, to_value};
use super::sessions::project;
use crate::project::{console_path, load_text, save_text};

/// Entries `files.list` sends at most.
const MAX_LISTED: usize = 5_000;
/// Folders deeper than this are not listed, as on the desktop.
const MAX_DEPTH: usize = 16;
/// Folder entries read at most, so a huge folder cannot stall the scan, as on the
/// desktop.
const MAX_READ: usize = 50_000;
/// Bigger files are not sent to the phone.
const MAX_READ_SIZE: u64 = 4 << 20;

/// `rel` under the canonical `root`, or `bad_params`. The path stays inside `root` even
/// through symlinks, never touches `.deadlock/`, and with `sql` names a `.sql` file.
pub(super) fn resolve(root: &Path, rel: &str, sql: bool) -> Result<PathBuf, RemoteError> {
    let refuse = || bad_params("the path must stay inside the project");
    if rel.is_empty() || rel.starts_with('/') || rel.contains(['\0', '\\']) {
        return Err(refuse());
    }
    let mut parts = rel.split('/');
    if parts.clone().any(|p| p.is_empty() || p == "." || p == "..") {
        return Err(refuse());
    }
    // Case-insensitive file systems reach `.deadlock` by any case.
    if parts
        .next()
        .is_some_and(|p| p.eq_ignore_ascii_case(".deadlock"))
    {
        return Err(bad_params(
            "the project's .deadlock folder is the desktop's",
        ));
    }
    // A Windows drive or root sneaks past the split above; only plain names pass.
    if !Path::new(rel)
        .components()
        .all(|c| matches!(c, Component::Normal(_)))
    {
        return Err(refuse());
    }
    if sql && !is_sql(rel) {
        return Err(bad_params("only .sql files"));
    }
    let path = root.join(rel);
    // The deepest ancestor that exists, a dangling symlink included: its real place
    // must be inside the root. A dangling symlink fails to canonicalize and is refused.
    let existing = path
        .ancestors()
        .find(|a| a.symlink_metadata().is_ok())
        .unwrap_or(root);
    match existing.canonicalize() {
        Ok(real) if real.starts_with(root) && !in_deadlock(root, &real) => Ok(path),
        _ => Err(refuse()),
    }
}

/// Whether the real path `real` is in the root's `.deadlock/`, reached through a
/// symlink (`d -> .deadlock`).
fn in_deadlock(root: &Path, real: &Path) -> bool {
    real.strip_prefix(root)
        .ok()
        .and_then(|rel| rel.components().next())
        .is_some_and(|c| c.as_os_str().eq_ignore_ascii_case(".deadlock"))
}

/// Whether a path the phone named has a hidden component: those are not listed, so
/// they are not the phone's to move or delete.
fn hidden(rel: &str) -> bool {
    rel.split('/').any(|p| p.starts_with('.'))
}

/// A folder the phone may move or delete: it holds nothing but `.sql` files and
/// folders like it, none hidden and none a symlink. Past [`MAX_DEPTH`] it is refused.
fn sql_only(dir: &Path, depth: usize) -> bool {
    depth < MAX_DEPTH
        && fs::read_dir(dir).is_ok_and(|read| {
            read.into_iter().all(|item| {
                let Ok(item) = item else { return false };
                let name = item.file_name();
                let Ok(kind) = item.file_type() else {
                    return false;
                };
                !name.to_string_lossy().starts_with('.')
                    && if kind.is_dir() {
                        sql_only(&item.path(), depth + 1)
                    } else {
                        kind.is_file() && is_sql(&name.to_string_lossy())
                    }
            })
        })
}

/// `bad_params` unless the folder `rel` at `path` may be moved or deleted.
fn movable_folder(rel: &str, path: &Path) -> Result<(), RemoteError> {
    if hidden(rel) || !sql_only(path, 0) {
        return Err(bad_params(
            "only folders holding nothing but .sql files, none hidden",
        ));
    }
    Ok(())
}

fn is_sql(name: &str) -> bool {
    Path::new(name)
        .extension()
        .is_some_and(|e| e.eq_ignore_ascii_case("sql"))
}

/// The project's canonical root, after checking it is a recent project.
async fn root(shared: &Shared, path: &str) -> Result<PathBuf, RemoteError> {
    let (recent, path) = (shared.recent.clone(), path.to_owned());
    blocking(move || Ok(project(&recent, &path)?.root().to_owned())).await
}

async fn blocking<T: Send + 'static>(
    f: impl FnOnce() -> Result<T, RemoteError> + Send + 'static,
) -> Result<T, RemoteError> {
    tokio::task::spawn_blocking(f)
        .await
        .map_err(|e| RemoteError::new(ErrorCode::Internal, e.to_string()))?
}

/// An I/O failure: `not_found` and `exists` are the phone's to show, the rest
/// `internal`.
fn io_error(e: &io::Error) -> RemoteError {
    let code = match e.kind() {
        io::ErrorKind::NotFound => ErrorCode::NotFound,
        io::ErrorKind::AlreadyExists => ErrorCode::Exists,
        _ => ErrorCode::Internal,
    };
    RemoteError::new(code, e.to_string())
}

fn internal(e: impl ToString) -> RemoteError {
    RemoteError::new(ErrorCode::Internal, e.to_string())
}

/// The file's time in milliseconds since the Unix epoch.
fn modified(path: &Path) -> io::Result<u64> {
    fs::metadata(path)?.modified().map(millis)
}

fn millis(at: SystemTime) -> u64 {
    at.duration_since(UNIX_EPOCH)
        .map_or(0, |d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX))
}

/// `files.list`: the `.sql` files and the folders holding them, plus folders made from
/// the phone that are still empty.
pub(super) async fn list(
    params: &ProjectParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let made: Vec<PathBuf> = {
        let mut made = lock(&shared.made);
        made.retain(|p| p.is_dir());
        made.iter()
            .filter(|p| p.starts_with(&root))
            .cloned()
            .collect()
    };
    let (entries, capped) = blocking(move || Ok(scan(&root, &made))).await?;
    to_value(FilesResult { entries, capped })
}

/// One folder's listed items: name, path, is a folder.
type Listed = HashMap<PathBuf, Vec<(String, PathBuf, bool)>>;

/// What the desktop's Files panel lists (`crates/deadlock/src/files.rs`): hidden entries
/// are skipped, so `.deadlock/` too, symlinks are not followed, and the scan reads level
/// by level so its budget cuts the deepest folders first.
fn scan(root: &Path, made: &[PathBuf]) -> (Vec<FileEntry>, bool) {
    let mut listed = Listed::new();
    let mut budget = MAX_READ;
    let mut queue = VecDeque::from([(root.to_owned(), 0)]);
    'scan: while let Some((dir, depth)) = queue.pop_front() {
        let Ok(read) = fs::read_dir(&dir) else {
            continue;
        };
        let mut items = Vec::new();
        for item in read.flatten() {
            if budget == 0 {
                listed.insert(dir, items);
                break 'scan;
            }
            budget -= 1;
            let name = item.file_name().to_string_lossy().into_owned();
            let Ok(kind) = item.file_type() else { continue };
            // A symlinked file could lead outside, where `resolve` refuses it.
            if name.starts_with('.') || kind.is_symlink() {
                continue;
            }
            let path = item.path();
            if kind.is_dir() {
                if depth + 1 < MAX_DEPTH {
                    queue.push_back((path.clone(), depth + 1));
                    items.push((name, path, true));
                }
            } else if is_sql(&name) && kind.is_file() {
                items.push((name, path, false));
            }
        }
        listed.insert(dir, items);
    }
    let mut out = Vec::new();
    build(root, root, &mut listed, made, &mut out);
    let capped = out.len() > MAX_LISTED;
    out.truncate(MAX_LISTED);
    (out, capped)
}

/// Appends `dir`'s entries depth first; whether it had any.
fn build(
    root: &Path,
    dir: &Path,
    listed: &mut Listed,
    made: &[PathBuf],
    out: &mut Vec<FileEntry>,
) -> bool {
    let mut items = listed.remove(dir).unwrap_or_default();
    // Folders first, then by name, case-insensitively, as on the desktop.
    items.sort_by(|a, b| {
        b.2.cmp(&a.2)
            .then_with(|| a.0.to_lowercase().cmp(&b.0.to_lowercase()))
            .then_with(|| a.0.cmp(&b.0))
    });
    let start = out.len();
    for (_, path, folder) in items {
        // A path that is not UTF-8 cannot travel as a JSON string.
        let Some(rel) = path
            .strip_prefix(root)
            .ok()
            .and_then(Path::to_str)
            .map(|r| r.replace('\\', "/"))
        else {
            continue;
        };
        let entry = FileEntry {
            path: rel,
            dir: folder,
            modified: modified(&path).unwrap_or(0),
        };
        if folder {
            let at = out.len();
            out.push(entry);
            if !build(root, &path, listed, made, out) && !made.contains(&path) {
                out.truncate(at);
            }
        } else {
            out.push(entry);
        }
    }
    out.len() > start
}

/// The text of `path` and its time; `None` when there is no such file.
fn read_text(path: &Path) -> Result<Option<(String, u64)>, RemoteError> {
    let meta = match fs::metadata(path) {
        Ok(m) => m,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(io_error(&e)),
    };
    if !meta.is_file() {
        return Err(bad_params("not a file"));
    }
    if meta.len() > MAX_READ_SIZE {
        return Err(RemoteError::new(
            ErrorCode::TooLarge,
            "the file is over 4 MiB: open it on the desktop",
        ));
    }
    let text = load_text(path).map_err(internal)?;
    Ok(Some((text, meta.modified().map_or(0, millis))))
}

/// Writes `text` unless the file's time is no longer `seen`; its new time.
fn write_text(path: &Path, text: &str, seen: Option<u64>) -> Result<u64, RemoteError> {
    if let Some(seen) = seen
        && modified(path).ok() != Some(seen)
    {
        return Err(RemoteError::new(
            ErrorCode::Stale,
            "the file changed on the desktop since it was read",
        ));
    }
    save_text(path, text).map_err(internal)?;
    modified(path).map_err(|e| io_error(&e))
}

pub(super) async fn read(params: FileParams, shared: &Arc<Shared>) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let (text, modified) = blocking(move || {
        read_text(&resolve(&root, &params.path, true)?)?
            .ok_or_else(|| RemoteError::new(ErrorCode::NotFound, "no such file"))
    })
    .await?;
    to_value(TextResult {
        text,
        modified: Some(modified),
    })
}

pub(super) async fn write(params: WriteParams, shared: &Arc<Shared>) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let modified = blocking(move || {
        let path = resolve(&root, &params.path, true)?;
        write_text(&path, &params.text, params.modified)
    })
    .await?;
    to_value(ModifiedResult { modified })
}

pub(super) async fn create(
    params: CreateParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let dir = params.dir;
    let (path, modified) = blocking(move || {
        let path = resolve(&root, &params.path, !params.dir)?;
        let created = if params.dir {
            fs::create_dir(&path)
        } else {
            fs::File::create_new(&path).map(drop)
        };
        created.map_err(|e| io_error(&e))?;
        let modified = modified(&path).map_err(|e| io_error(&e))?;
        Ok((path, modified))
    })
    .await?;
    if dir {
        lock(&shared.made).insert(path);
    }
    to_value(ModifiedResult { modified })
}

pub(super) async fn rename(
    params: RenameParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let (from, to) = blocking(move || {
        let from = resolve(&root, &params.from, false)?;
        let folder = from.is_dir();
        if folder {
            movable_folder(&params.from, &from)?;
        } else {
            // A file keeps `.sql`, so it stays listed.
            resolve(&root, &params.from, true)?;
        }
        if hidden(&params.to) {
            return Err(bad_params("the new name must not be hidden"));
        }
        let to = resolve(&root, &params.to, !folder)?;
        // Only a change of case may land on an existing name: the same file.
        let same = matches!((from.canonicalize(), to.canonicalize()), (Ok(a), Ok(b)) if a == b);
        if to.symlink_metadata().is_ok() && !same {
            return Err(RemoteError::new(ErrorCode::Exists, "that name is taken"));
        }
        fs::rename(&from, &to).map_err(|e| io_error(&e))?;
        Ok((from, to))
    })
    .await?;
    let mut made = lock(&shared.made);
    let moved: Vec<PathBuf> = made
        .extract_if(|p| p.starts_with(&from))
        .filter_map(|p| Some(to.join(p.strip_prefix(&from).ok()?)))
        .collect();
    made.extend(moved);
    drop(made);
    to_value(Empty {})
}

/// `files.delete`: to the system trash, as the desktop's Delete does.
pub(super) async fn delete(params: FileParams, shared: &Arc<Shared>) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    blocking(move || {
        let path = resolve(&root, &params.path, false)?;
        let meta = path.symlink_metadata().map_err(|e| io_error(&e))?;
        // Only what `files.list` shows: folders of `.sql` files and `.sql` files.
        if meta.is_dir() {
            movable_folder(&params.path, &path)?;
        } else {
            resolve(&root, &params.path, true)?;
        }
        trash::delete(&path).map_err(|e| internal(format!("cannot move to the trash: {e}")))
    })
    .await?;
    to_value(Empty {})
}

/// The console file of `connection`. Every part of it that exists is no symlink, so it
/// stays in `<root>/.deadlock/consoles`.
fn console(root: &Path, connection: &str) -> Result<PathBuf, RemoteError> {
    let path = console_path(root, connection).map_err(|_| bad_params("not a connection id"))?;
    let existing = path
        .ancestors()
        .find(|a| a.symlink_metadata().is_ok())
        .unwrap_or(root);
    if existing.canonicalize().ok().as_deref() != Some(existing) {
        return Err(bad_params(
            "the console must be in the project's .deadlock/consoles folder",
        ));
    }
    Ok(path)
}

/// `console.read`: a console never written reads as empty, with no time.
pub(super) async fn console_read(
    params: ConsoleParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let read = blocking(move || read_text(&console(&root, &params.connection)?)).await?;
    to_value(match read {
        Some((text, modified)) => TextResult {
            text,
            modified: Some(modified),
        },
        None => TextResult {
            text: String::new(),
            modified: None,
        },
    })
}

pub(super) async fn console_write(
    params: ConsoleWriteParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let root = root(shared, &params.project).await?;
    let modified = blocking(move || {
        let path = console(&root, &params.connection)?;
        write_text(&path, &params.text, params.modified)
    })
    .await?;
    to_value(ModifiedResult { modified })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn project() -> (tempfile::TempDir, PathBuf) {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap().join("shop");
        fs::create_dir_all(root.join("reports")).unwrap();
        fs::create_dir_all(root.join(".deadlock")).unwrap();
        fs::write(root.join("reports/daily.sql"), "").unwrap();
        (dir, root)
    }

    fn refused(root: &Path, rel: &str, sql: bool) -> bool {
        resolve(root, rel, sql).is_err_and(|e| e.code == ErrorCode::BadParams)
    }

    #[test]
    fn plain_paths_inside_the_project_resolve() {
        let (_dir, root) = project();
        assert_eq!(
            resolve(&root, "reports/daily.sql", true).unwrap(),
            root.join("reports/daily.sql")
        );
        // Not there yet: its folder is checked.
        assert_eq!(
            resolve(&root, "reports/new/q.SQL", true).unwrap(),
            root.join("reports/new/q.SQL")
        );
        assert_eq!(
            resolve(&root, "reports", false).unwrap(),
            root.join("reports")
        );
    }

    #[test]
    fn paths_that_could_leave_the_project_are_refused() {
        let (_dir, root) = project();
        for rel in [
            "",
            "/etc/passwd",
            "../x.sql",
            "a/../../x.sql",
            "reports/../daily.sql",
            "./x.sql",
            "reports//x.sql",
            "reports/",
            "a\\..\\x.sql",
            "x\0.sql",
        ] {
            assert!(refused(&root, rel, false), "{rel:?}");
        }
    }

    #[test]
    fn the_deadlock_folder_is_refused_in_any_case() {
        let (_dir, root) = project();
        for rel in [".deadlock/project.toml", ".deadlock", ".DeadLock/x.sql"] {
            assert!(refused(&root, rel, false), "{rel:?}");
        }
        // Only the first component is the desktop's.
        assert!(resolve(&root, "reports/.deadlock.sql", true).is_ok());
    }

    #[test]
    fn files_must_be_sql_when_asked() {
        let (_dir, root) = project();
        assert!(refused(&root, "notes.txt", true));
        assert!(refused(&root, "reports", true));
        assert!(resolve(&root, "notes.txt", false).is_ok());
    }

    #[cfg(unix)]
    #[test]
    fn symlinks_leading_out_are_refused() {
        let (dir, root) = project();
        let outside = dir.path().join("outside");
        fs::create_dir(&outside).unwrap();
        fs::write(outside.join("secret.sql"), "").unwrap();
        std::os::unix::fs::symlink(&outside, root.join("out")).unwrap();
        std::os::unix::fs::symlink(outside.join("secret.sql"), root.join("s.sql")).unwrap();
        std::os::unix::fs::symlink(outside.join("gone.sql"), root.join("dangling.sql")).unwrap();
        for rel in [
            "out/secret.sql",
            "out/new.sql",
            "out",
            "s.sql",
            "dangling.sql",
        ] {
            assert!(refused(&root, rel, false), "{rel:?}");
        }
        // A symlink that stays inside is fine.
        std::os::unix::fs::symlink(root.join("reports"), root.join("r")).unwrap();
        assert!(resolve(&root, "r/daily.sql", true).is_ok());
    }

    #[cfg(unix)]
    #[test]
    fn a_symlink_into_the_deadlock_folder_is_refused() {
        let (_dir, root) = project();
        fs::write(root.join(".deadlock/project.toml"), "").unwrap();
        std::os::unix::fs::symlink(root.join(".deadlock"), root.join("d")).unwrap();
        std::os::unix::fs::symlink(root.join(".deadlock/x.sql"), root.join("x.sql")).unwrap();
        for rel in ["d", "d/project.toml", "d/new.sql", "x.sql"] {
            assert!(refused(&root, rel, false), "{rel:?}");
        }
    }

    #[cfg(unix)]
    #[test]
    fn a_console_reached_through_a_symlink_is_refused() {
        let (dir, root) = project();
        let outside = dir.path().join("outside");
        fs::create_dir(&outside).unwrap();
        assert!(console(&root, "a").is_ok());
        std::os::unix::fs::symlink(&outside, root.join(".deadlock/consoles")).unwrap();
        assert!(console(&root, "a").is_err());
        fs::remove_file(root.join(".deadlock/consoles")).unwrap();
        fs::create_dir(root.join(".deadlock/consoles")).unwrap();
        std::os::unix::fs::symlink(outside.join("x"), root.join(".deadlock/consoles/a.sql"))
            .unwrap();
        assert!(console(&root, "a").is_err());
        assert!(console(&root, "b").is_ok());
    }

    #[test]
    fn only_visible_folders_of_sql_files_may_move() {
        let (_dir, root) = project();
        for f in [
            ".git/config",
            "src/main.rs",
            "deep/a.sql",
            "deep/inner/b.rs",
            "queries/a.sql",
            "queries/inner/b.sql",
        ] {
            let path = root.join(f);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, "").unwrap();
        }
        fs::create_dir_all(root.join("queries/empty")).unwrap();
        let movable = |rel: &str| movable_folder(rel, &root.join(rel)).is_ok();
        assert!(!movable(".git"));
        assert!(!movable("src"));
        assert!(!movable("deep"));
        assert!(movable("queries"));
        assert!(movable("queries/empty"));
        fs::create_dir(root.join("queries/.hidden")).unwrap();
        assert!(!movable("queries"));
    }

    #[test]
    fn scan_lists_sql_files_and_folders_holding_them_folders_first() {
        let (_dir, root) = project();
        for f in [
            "b.sql",
            "A.SQL",
            "notes.txt",
            "empty/readme.md",
            ".git/x.sql",
        ] {
            let path = root.join(f);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, "").unwrap();
        }
        fs::write(root.join(".deadlock/x.sql"), "").unwrap();
        fs::create_dir(root.join("made")).unwrap();
        let (entries, capped) = scan(&root, &[root.join("made")]);
        let paths: Vec<_> = entries.iter().map(|e| (e.path.as_str(), e.dir)).collect();
        assert_eq!(
            paths,
            [
                ("made", true),
                ("reports", true),
                ("reports/daily.sql", false),
                ("A.SQL", false),
                ("b.sql", false),
            ]
        );
        assert!(!capped);
    }
}
