//! Pairing codes and the paired devices.

use std::fmt::Write as _;
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use super::protocol::ErrorCode;
use crate::{Result, io_err, read_json, write_json};

/// How long a pairing code lives.
const LIFE: Duration = Duration::from_secs(120);
/// Wrong codes allowed before pairing closes.
const TRIES: u32 = 5;
/// The longest device name kept, in characters.
const MAX_NAME: usize = 64;

/// The open pairing code, if any. Time is passed in so expiry tests need no sleeping.
#[derive(Debug, Default)]
pub struct Pairing {
    open: Option<Open>,
}

#[derive(Debug)]
struct Open {
    code: String,
    until: Instant,
    tries_left: u32,
}

impl Pairing {
    /// Opens pairing with a new six-digit code, replacing any open one.
    pub fn open(&mut self, now: Instant) -> String {
        // The largest multiple of a million below 2^32: rejecting the rest keeps every code
        // equally likely.
        const LIMIT: u32 = 4_294_000_000;
        let n = loop {
            let n = u32::from_le_bytes(random());
            if n < LIMIT {
                break n % 1_000_000;
            }
        };
        let code = format!("{n:06}");
        self.open = Some(Open {
            code: code.clone(),
            until: now + LIFE,
            tries_left: TRIES,
        });
        code
    }

    /// Takes `code`; the right one closes pairing, as does the last wrong one.
    ///
    /// # Errors
    /// [`ErrorCode::PairingClosed`] when no code is open or it expired,
    /// [`ErrorCode::BadCode`] when `code` is wrong.
    pub fn try_code(&mut self, code: &str, now: Instant) -> Result<(), ErrorCode> {
        let Some(open) = self.open.as_mut().filter(|o| now < o.until) else {
            self.open = None;
            return Err(ErrorCode::PairingClosed);
        };
        if open.code == code {
            self.open = None;
            return Ok(());
        }
        open.tries_left -= 1;
        if open.tries_left == 0 {
            self.open = None;
        }
        Err(ErrorCode::BadCode)
    }
}

/// A paired phone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Device {
    pub id: String,
    pub name: String,
    /// Hex SHA-256 of the token; the token itself is never stored.
    pub token_sha256: String,
    /// Unix time in seconds.
    pub paired_at: u64,
}

/// The paired phones, kept in `devices.json`.
#[derive(Debug)]
pub struct Devices {
    file: PathBuf,
    list: Vec<Device>,
}

impl Devices {
    /// `<config dir>/deadlock/devices.json`, next to `settings.toml`; `None` without a
    /// config directory.
    pub fn default_file() -> Option<PathBuf> {
        dirs::config_dir().map(|d| d.join("deadlock").join("devices.json"))
    }

    /// Reads the list. A missing file is an empty list.
    ///
    /// # Errors
    /// Fails when the file exists but cannot be read or parsed.
    pub fn load(file: &Path) -> Result<Self> {
        let list = if file.exists() {
            read_json(file)?
        } else {
            Vec::new()
        };
        Ok(Self {
            file: file.to_owned(),
            list,
        })
    }

    /// Writes the list, creating the parent directory if needed.
    ///
    /// # Errors
    /// Fails when the file cannot be written.
    pub fn save(&self) -> Result<()> {
        if let Some(dir) = self.file.parent() {
            fs::create_dir_all(dir).map_err(io_err(dir))?;
        }
        write_json(&self.file, &self.list)
    }

    /// Adds a device named `name` (already [`clean_name`]d) and returns it with its
    /// token. Not saved until [`Devices::save`].
    pub fn add(&mut self, name: String) -> (Device, String) {
        let token = hex(&random::<32>());
        let device = Device {
            id: hex(&random::<8>()),
            name,
            token_sha256: sha256(&token),
            paired_at: SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map_or(0, |d| d.as_secs()),
        };
        self.list.push(device.clone());
        (device, token)
    }

    /// The device `token` belongs to.
    pub fn verify(&self, token: &str) -> Option<&Device> {
        let hash = sha256(token);
        self.list.iter().find(|d| d.token_sha256 == hash)
    }

    /// Drops device `id`; false when there is none. Not saved until [`Devices::save`].
    pub fn revoke(&mut self, id: &str) -> bool {
        let before = self.list.len();
        self.list.retain(|d| d.id != id);
        self.list.len() != before
    }

    pub fn list(&self) -> &[Device] {
        &self.list
    }
}

/// The phone's name as Settings will show it: trimmed, without control characters, at
/// most 64 characters.
///
/// # Errors
/// [`ErrorCode::BadParams`] when nothing is left.
pub fn clean_name(raw: &str) -> Result<String, ErrorCode> {
    let kept: String = raw.chars().filter(|c| !c.is_control()).collect();
    let name: String = kept.trim().chars().take(MAX_NAME).collect();
    if name.is_empty() {
        Err(ErrorCode::BadParams)
    } else {
        Ok(name)
    }
}

fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the OS random source works");
    bytes
}

fn sha256(token: &str) -> String {
    hex(&Sha256::digest(token.as_bytes()))
}

fn hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        let _ = write!(out, "{b:02x}");
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn code_is_six_digits() {
        let code = Pairing::default().open(Instant::now());
        assert_eq!(code.len(), 6);
        assert!(code.bytes().all(|b| b.is_ascii_digit()));
    }

    #[test]
    fn code_expires_after_120_seconds() {
        let start = Instant::now();
        let mut pairing = Pairing::default();
        let code = pairing.open(start);
        assert_eq!(
            pairing.try_code(&code, start + LIFE),
            Err(ErrorCode::PairingClosed)
        );

        let code = pairing.open(start);
        assert_eq!(
            pairing.try_code(&code, start + LIFE - Duration::from_millis(1)),
            Ok(())
        );
    }

    #[test]
    fn code_is_single_use() {
        let now = Instant::now();
        let mut pairing = Pairing::default();
        let code = pairing.open(now);
        assert_eq!(pairing.try_code(&code, now), Ok(()));
        assert_eq!(pairing.try_code(&code, now), Err(ErrorCode::PairingClosed));
    }

    #[test]
    fn fifth_wrong_code_closes_pairing() {
        let now = Instant::now();
        let mut pairing = Pairing::default();
        let code = pairing.open(now);
        let wrong = if code == "000000" { "000001" } else { "000000" };
        for _ in 0..TRIES {
            assert_eq!(pairing.try_code(wrong, now), Err(ErrorCode::BadCode));
        }
        assert_eq!(pairing.try_code(&code, now), Err(ErrorCode::PairingClosed));
    }

    #[test]
    fn no_open_pairing_is_closed() {
        let mut pairing = Pairing::default();
        assert_eq!(
            pairing.try_code("123456", Instant::now()),
            Err(ErrorCode::PairingClosed)
        );
    }

    #[test]
    fn names_are_trimmed_cleaned_and_cut() {
        assert_eq!(clean_name("  Pixel\u{7} 9\n ").as_deref(), Ok("Pixel 9"));
        assert_eq!(clean_name(&"é".repeat(70)), Ok("é".repeat(64)));
        assert_eq!(clean_name(" \t\u{1b} "), Err(ErrorCode::BadParams));
    }

    #[test]
    fn only_the_token_hash_is_stored_and_verifies() {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("deadlock").join("devices.json");
        let mut devices = Devices::load(&file).unwrap();
        let (device, token) = devices.add("Pixel".into());
        assert_eq!((token.len(), device.id.len()), (64, 16));
        devices.save().unwrap();
        assert!(!fs::read_to_string(&file).unwrap().contains(&token));

        let mut devices = Devices::load(&file).unwrap();
        assert_eq!(devices.verify(&token), Some(&device));
        assert_eq!(devices.verify(&"0".repeat(64)), None);
        assert!(devices.revoke(&device.id));
        assert!(!devices.revoke(&device.id));
        assert_eq!(devices.verify(&token), None);
    }
}
