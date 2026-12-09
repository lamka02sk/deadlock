//! Engine-neutral core of Deadlock. No UI dependencies.

pub mod cache;
pub mod classify;
pub mod complete;
pub mod config;
pub mod confirm;
pub mod connection;
pub mod diagram;
pub mod driver;
pub mod edit;
pub mod export;
pub mod format;
mod heal;
pub mod history;
pub mod import;
#[cfg(unix)]
pub mod instance;
mod mysql;
pub mod objects;
mod oracle;
pub mod plan;
mod postgres;
pub mod project;
pub mod recent;
pub mod redis;
pub mod redis_driver;
mod redis_driver_admin;
pub mod remote;
pub mod schema;
pub mod search;
pub mod session_schema;
pub mod sessions;
pub mod settings;
pub mod split;
pub mod ssh;
pub mod structure;

use std::io;
use std::path::{Path, PathBuf};

/// Errors from reading and writing Deadlock's files.
#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("{}: {source}", path.display())]
    Io {
        path: PathBuf,
        #[source]
        source: io::Error,
    },
    #[error("{0:?} is not a valid connection id")]
    BadName(String),
    #[error("{} is not a folder", .0.display())]
    NotADirectory(PathBuf),
    #[error("{}: {source}", path.display())]
    Toml {
        path: PathBuf,
        #[source]
        source: toml::de::Error,
    },
    #[error("{}: {source}", path.display())]
    TomlWrite {
        path: PathBuf,
        #[source]
        source: toml::ser::Error,
    },
    #[error("{}: {source}", path.display())]
    Json {
        path: PathBuf,
        #[source]
        source: serde_json::Error,
    },
    #[error("keychain: {0}")]
    Keychain(#[from] keyring::Error),
    #[error(transparent)]
    Cache(#[from] cache::CacheError),
}

pub type Result<T, E = Error> = std::result::Result<T, E>;

fn io_err(path: &Path) -> impl FnOnce(io::Error) -> Error + '_ {
    move |source| Error::Io {
        path: path.to_owned(),
        source,
    }
}

/// Writes through a temporary file and a rename, so a crash never leaves a half-written file.
/// The temporary file is made new: a symlink left at its name is removed, never followed.
fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    use std::io::Write;
    let mut tmp = path.as_os_str().to_owned();
    tmp.push(".tmp");
    let tmp = PathBuf::from(tmp);
    match std::fs::remove_file(&tmp) {
        Err(e) if e.kind() != io::ErrorKind::NotFound => return Err(io_err(&tmp)(e)),
        _ => {}
    }
    std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&tmp)
        .and_then(|mut f| f.write_all(bytes))
        .map_err(io_err(&tmp))?;
    std::fs::rename(&tmp, path).map_err(io_err(path))
}

fn write_json<T: serde::Serialize>(path: &Path, value: &T) -> Result<()> {
    let mut bytes = serde_json::to_vec_pretty(value).map_err(|source| Error::Json {
        path: path.to_owned(),
        source,
    })?;
    bytes.push(b'\n');
    write_atomic(path, &bytes)
}

fn read_json<T: serde::de::DeserializeOwned>(path: &Path) -> Result<T> {
    let bytes = std::fs::read(path).map_err(io_err(path))?;
    serde_json::from_slice(&bytes).map_err(|source| Error::Json {
        path: path.to_owned(),
        source,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(unix)]
    #[test]
    fn a_symlink_at_the_temporary_name_is_replaced_not_followed() {
        let dir = tempfile::tempdir().unwrap();
        let target = dir.path().join("elsewhere");
        std::fs::write(&target, "keep").unwrap();
        let file = dir.path().join("a.sql");
        std::os::unix::fs::symlink(&target, dir.path().join("a.sql.tmp")).unwrap();
        write_atomic(&file, b"new").unwrap();
        assert_eq!(std::fs::read_to_string(&target).unwrap(), "keep");
        assert_eq!(std::fs::read_to_string(&file).unwrap(), "new");
        assert!(dir.path().join("a.sql.tmp").symlink_metadata().is_err());
    }
}
