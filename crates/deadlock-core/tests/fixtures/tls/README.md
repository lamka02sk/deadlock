Certificates for the `postgres-tls` test server in `docker-compose.yml` only. They
guard nothing: the keys are public, and no real client trusts `ca.crt`.

- `ca.crt`: the test CA ("Deadlock test CA (test only)"). Its key was thrown away.
- `server.crt`, `server.key`: the server's certificate, signed by the test CA, valid
  for the host name `localhost` only (not `127.0.0.1`), until 2126.
- `pg_hba.conf`: TCP sign-ins over TLS only, so a plain connection is refused.

To make new ones, see the `openssl` commands in `CONTRIBUTING.md`.
