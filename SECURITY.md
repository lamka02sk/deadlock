# Security policy

## Supported versions

Deadlock is pre-1.0. Only the latest release and the `master` branch receive security
fixes.

## Reporting a vulnerability

Please do not open a public issue. Report it privately through GitHub:

<https://github.com/lamka02sk/deadlock/security/advisories/new>

Include what you found, how to reproduce it, the affected version and the impact you
see. Expect an acknowledgement within a few days. Once a fix is released the advisory is
published and you are credited unless you prefer otherwise.

## Scope

Things Deadlock promises and that count as vulnerabilities when broken:

- **Database passwords** are kept in the OS keychain (through the `keyring` crate), keyed
  by project folder and connection id. They are never written to `.deadlock/project.toml`,
  `state.json` or the query history (history masks secrets).
- **SSH passwords and key passphrases** are kept in memory for the session only. SSH
  private keys are read from the file you point to, or taken from your SSH agent, and are
  never copied. Host keys are checked against `~/.ssh/known_hosts` and Deadlock's own
  known-hosts file; a changed key is refused.
- **Read-only connections** refuse statements that change data, in the client and, where
  the engine allows, on the server (MySQL / MariaDB read-only sessions, Oracle read-only
  transactions, PostgreSQL `default_transaction_read_only`).
- Local Redis and database ports in `docker-compose.yml` bind to 127.0.0.1 and use
  throwaway development credentials. That setup is for tests, not production.

Out of scope: weaknesses in the databases you connect to, a compromised user account or
keychain, and the "Prefer" and "Require" TLS modes not verifying certificates (use
"Verify certificate" for that). Known gaps are listed in the README.

Findings in vendored upstream code (`vendor/`) that also exist upstream should be
reported to the upstream project as well.

## Remote server and the Android companion

The desktop can serve the Android app in `android/`. These are its promises:

- **Off by default.** The remote server runs only after you turn it on in Settings →
  Remote. It binds the one address you type there, meant to be the computer's VPN address
  (Tailscale or NetBird), and refuses to listen on every address. Settings warns when the
  address does not look like a VPN address.
- **No TLS of its own.** The VPN is the encryption. Do not make the port reachable from a
  network the VPN does not cover.
- **Pairing.** A phone pairs with a six-digit code shown on the desktop. The code is valid
  for 2 minutes and for one pairing, and pairing closes after 5 wrong tries. The phone
  then holds a random 256-bit token; the computer stores only its SHA-256, in
  `devices.json` in its config directory.
- **What a paired phone can do.** In the project's databases, what the desktop user can:
  browse, read and edit rows, run SQL, change structure and objects. It can also read and
  write the project's `.sql` files, create connections and change the three Safety
  settings. A read-only connection refuses writes from the phone as it does from the
  desktop.
- **What stays on the computer.** Database connections and their passwords. The phone
  never receives a saved password.
- **Revoking.** Revoke a phone in Settings → Remote; its sessions close at once. A phone
  that is away for 60 seconds loses its database sessions, and their open transactions
  roll back.

A lost phone holds a token with the same reach as the desktop user, so revoke it from the
computer. The app can also ask for the phone's fingerprint or screen lock when it opens
(its Settings → Computer).
