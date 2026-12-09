//! New connections from the phone: the form's starting values, Test connection, and
//! saving into `project.toml` with the password in the desktop's keychain.

use std::path::Path;
use std::sync::Arc;
use std::time::Instant;

use serde_json::Value;

use super::history::internal;
use super::protocol::{
    Created, DefaultsParams, ErrorCode, NewConnectionParams, RemoteError, TestResult,
};
use super::server::{Notice, Shared, to_value};
use super::sessions::{project, ssh_required, wire};
use crate::connection::{ConnectionConfig, Engine, keychain, new_id};
use crate::driver;
use crate::ssh::{self, SshAuth, SshConfig};

/// `connection.defaults`: the New connection form's starting values.
pub(super) fn defaults(params: &DefaultsParams) -> Result<Value, RemoteError> {
    to_value(ConnectionConfig::new(params.engine))
}

/// `connection.test`: connects as `session.open` would, with the given password and SSH
/// secret only (a test never reads the keychain or a remembered secret), and stores
/// nothing but the SSH secret, once it worked.
pub(super) async fn test(
    params: NewConnectionParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let recent = shared.recent.clone();
    let path = params.project;
    let saved =
        tokio::task::spawn_blocking(move || project(&recent, &path).map(|p| p.config.connections))
            .await
            .map_err(internal)??;
    let config = checked(params.config)?;
    tunnel_allowed(&config, &saved)?;
    let secret = params.ssh_secret.filter(|_| needs_secret(&config));
    if needs_secret(&config) && secret.is_none() {
        return Err(ssh_required(config.ssh.auth));
    }
    let started = Instant::now();
    let password = params.password.unwrap_or_default();
    let driver = driver::connect_with(&config, &password, Some(secret.as_deref().unwrap_or("")))
        .await
        .map_err(|e| RemoteError::new(ErrorCode::ConnectFailed, e.to_string()))?;
    if let Some(secret) = secret {
        ssh::remember(&config.ssh, secret);
    }
    let result = TestResult {
        elapsed_ms: u64::try_from(started.elapsed().as_millis()).unwrap_or(u64::MAX),
        server_version: driver.server_version().to_owned(),
    };
    drop(driver);
    to_value(result)
}

/// `connection.create`: appends the connection to `project.toml` and tells the desktop
/// app. It does not connect, so it remembers no SSH secret: one that was never tried
/// must not replace a working one.
pub(super) async fn create(
    params: NewConnectionParams,
    shared: &Arc<Shared>,
) -> Result<Value, RemoteError> {
    let recent = shared.recent.clone();
    let NewConnectionParams {
        project: path,
        config,
        password,
        ssh_secret,
    } = params;
    let (root, created) = tokio::task::spawn_blocking(move || {
        let mut project = project(&recent, &path)?;
        let mut config = checked(config)?;
        tunnel_allowed(&config, &project.config.connections)?;
        config.id = new_id(&config.name, &project.config.connections);
        let secret = ssh_secret.filter(|_| needs_secret(&config));
        if config.keychain {
            forget(project.root(), &config.id, keychain::delete)
                .map_err(|e| internal(format!("keychain: {e}")))?;
        }
        project.config.connections.push(config.clone());
        project.save_config().map_err(internal)?;
        // Saved after the file, so a failed save leaves no orphaned entry.
        let warning = config
            .keychain
            .then(|| keep(project.root(), &config.id, password, secret).err())
            .flatten()
            .map(|e| format!("keychain: {e}"));
        let created = Created {
            connection: wire(&config),
            warning,
        };
        Ok::<_, RemoteError>((project.root().to_owned(), created))
    })
    .await
    .map_err(internal)??;
    shared.notify(Notice::ProjectChanged(root));
    to_value(created)
}

fn keep(
    root: &Path,
    id: &str,
    password: Option<String>,
    secret: Option<String>,
) -> keyring::Result<()> {
    if let Some(p) = password {
        keychain::save(root, id, &p)?;
    }
    if let Some(s) = secret {
        keychain::save(root, &keychain::ssh_entry(id), &s)?;
    }
    Ok(())
}

/// Clears what a deleted connection with the same id left in the keychain, so its
/// password never goes to the host the phone names. A machine with no keychain service
/// has nothing to clear.
///
/// # Errors
/// The keychain refused, a locked one included.
fn forget(
    root: &Path,
    id: &str,
    mut delete: impl FnMut(&Path, &str) -> keyring::Result<()>,
) -> keyring::Result<()> {
    for entry in [id.to_owned(), keychain::ssh_entry(id)] {
        match delete(root, &entry) {
            Ok(()) => {}
            Err(keyring::Error::NoDefaultStore | keyring::Error::PlatformFailure(_)) => break,
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

fn needs_secret(config: &ConnectionConfig) -> bool {
    config.ssh_tunnel && config.ssh.auth != SshAuth::Agent
}

/// A key file and the SSH agent are the desktop's own identity: a tunnel from the phone
/// may use them only exactly as a connection of the project already does. A password
/// comes from the phone.
fn tunnel_allowed(c: &ConnectionConfig, saved: &[ConnectionConfig]) -> Result<(), RemoteError> {
    if !c.ssh_tunnel || c.ssh.auth == SshAuth::Password {
        return Ok(());
    }
    let same = |s: &ConnectionConfig| {
        let (a, b) = (&c.ssh, &s.ssh);
        s.ssh_tunnel
            && (&a.host, a.port, &a.user, a.auth) == (&b.host, b.port, &b.user, b.auth)
            && (a.auth != SshAuth::Key || a.key_file == b.key_file)
    };
    if saved.iter().any(same) {
        return Ok(());
    }
    Err(RemoteError::new(
        ErrorCode::BadValue,
        "To use a key file or the SSH agent from the phone, the tunnel must match one already \
         used in this project.",
    ))
}

/// The desktop form's checks, in its words, on the config tidied as the form builds it:
/// text trimmed, an empty name taking the host, unused SSH and Oracle fields cleared.
fn checked(mut c: ConnectionConfig) -> Result<ConnectionConfig, RemoteError> {
    for text in [
        &mut c.name,
        &mut c.host,
        &mut c.database,
        &mut c.user,
        &mut c.ssh.host,
        &mut c.ssh.user,
        &mut c.ssh.key_file,
    ] {
        *text = text.trim().to_owned();
    }
    if c.name.is_empty() {
        c.name.clone_from(&c.host);
    }
    if !c.ssh_tunnel {
        c.ssh = SshConfig::default();
    } else if c.ssh.auth != SshAuth::Key {
        c.ssh.key_file.clear();
    }
    if c.engine != Engine::Oracle {
        (c.sid, c.thick) = (false, false);
    }
    let bad = |message: &str| Err(RemoteError::new(ErrorCode::BadValue, message));
    if c.host.is_empty() {
        return bad("Enter a host.");
    }
    if c.port == 0 {
        return bad("Port must be a number from 1 to 65535.");
    }
    if c.ssh_tunnel {
        if c.ssh.host.is_empty() || c.ssh.user.is_empty() {
            return bad("Enter the SSH host and user.");
        }
        if c.ssh.port == 0 {
            return bad("SSH port must be a number from 1 to 65535.");
        }
        if c.ssh.auth == SshAuth::Key && c.ssh.key_file.is_empty() {
            return bad("Enter the SSH key file.");
        }
    }
    Ok(c)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn code(c: ConnectionConfig) -> Option<String> {
        checked(c).err().map(|e| e.message)
    }

    #[test]
    fn checks_match_the_desktop_form() {
        let base = ConnectionConfig {
            name: "  Shop ".into(),
            ..ConnectionConfig::new(Engine::Mysql)
        };
        let ok = checked(base.clone()).unwrap();
        assert_eq!(ok.name, "Shop");
        let unnamed = ConnectionConfig {
            name: String::new(),
            host: " db.internal ".into(),
            ..base.clone()
        };
        assert_eq!(checked(unnamed).unwrap().name, "db.internal");
        let no_host = ConnectionConfig {
            host: " ".into(),
            ..base.clone()
        };
        assert_eq!(code(no_host).as_deref(), Some("Enter a host."));
        let no_port = ConnectionConfig {
            port: 0,
            ..base.clone()
        };
        assert_eq!(
            code(no_port).as_deref(),
            Some("Port must be a number from 1 to 65535.")
        );
        let mut tunnel = ConnectionConfig {
            ssh_tunnel: true,
            ..base.clone()
        };
        assert_eq!(
            code(tunnel.clone()).as_deref(),
            Some("Enter the SSH host and user.")
        );
        tunnel.ssh.host = "bastion".into();
        tunnel.ssh.user = "me".into();
        assert_eq!(
            code(tunnel.clone()).as_deref(),
            Some("Enter the SSH key file.")
        );
        tunnel.ssh.auth = SshAuth::Agent;
        assert!(checked(tunnel).is_ok());
    }

    fn tunnel(auth: SshAuth, key_file: &str) -> ConnectionConfig {
        let mut c = ConnectionConfig {
            ssh_tunnel: true,
            ..ConnectionConfig::new(Engine::Mysql)
        };
        c.ssh = SshConfig {
            host: "bastion".into(),
            user: "me".into(),
            auth,
            key_file: key_file.into(),
            ..SshConfig::default()
        };
        c
    }

    #[test]
    fn a_key_or_agent_tunnel_must_match_one_in_the_project() {
        let saved = [
            tunnel(SshAuth::Key, "~/.ssh/id_ed25519"),
            tunnel(SshAuth::Agent, ""),
        ];
        let allowed = |c: &ConnectionConfig| tunnel_allowed(c, &saved).is_ok();
        assert!(allowed(&tunnel(SshAuth::Key, "~/.ssh/id_ed25519")));
        assert!(allowed(&tunnel(SshAuth::Agent, "")));
        assert!(!allowed(&tunnel(SshAuth::Key, "~/.ssh/other")));
        let mut elsewhere = tunnel(SshAuth::Agent, "");
        elsewhere.ssh.host = "other-bastion".into();
        assert!(!allowed(&elsewhere));
        elsewhere.ssh.auth = SshAuth::Password;
        assert!(allowed(&elsewhere));
        // Without a tunnel in the project, the agent is refused in its words.
        let e = tunnel_allowed(&tunnel(SshAuth::Agent, ""), &[]).unwrap_err();
        assert_eq!(e.code, ErrorCode::BadValue);
        assert!(e.message.starts_with("To use a key file or the SSH agent"));
        assert!(tunnel_allowed(&ConnectionConfig::new(Engine::Mysql), &[]).is_ok());
    }

    #[test]
    fn a_new_ids_leftover_keychain_entries_are_cleared() {
        let mut store: std::collections::HashMap<String, String> = [
            ("shop".into(), "old password".into()),
            ("shop#ssh".into(), "old secret".into()),
            ("other".into(), "kept".into()),
        ]
        .into();
        forget(Path::new("/p"), "shop", |_, id| {
            store.remove(id);
            Ok(())
        })
        .unwrap();
        assert_eq!(store.keys().collect::<Vec<_>>(), ["other"]);
        let locked = forget(Path::new("/p"), "shop", |_, _| {
            Err(keyring::Error::NoStorageAccess("locked".into()))
        });
        assert!(locked.is_err());
        let none = forget(Path::new("/p"), "shop", |_, _| {
            Err(keyring::Error::PlatformFailure("no secret service".into()))
        });
        assert!(none.is_ok());
    }

    #[test]
    fn unused_ssh_and_oracle_fields_are_not_saved() {
        let mut c = ConnectionConfig {
            sid: true,
            thick: true,
            ..ConnectionConfig::new(Engine::Mysql)
        };
        c.ssh.host = "bastion".into();
        let c = checked(c).unwrap();
        assert_eq!(c.ssh, SshConfig::default());
        assert!(!c.sid && !c.thick);
    }
}
