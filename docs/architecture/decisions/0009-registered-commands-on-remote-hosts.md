# 0009 — Registered commands on remote hosts, over SSH

**Status:** Accepted direction (ITF-75). Design:
[registered commands over SSH](../../specs/2026-11-26-ssh-registered-commands-design.md).

**Recorded:** 2026-11-26, decided with jangulo (ITF-75).

**Provenance:** ITF-75 brainstorm. Closes point 5 of
[ADR 0008](0008-registered-commands-and-machine-approval.md) (local only).

## Context

Most IdM checks need a command on the IdM or eDirectory server: `dxcmd`, `ndstrace`, a site script.
ADR 0008 allows only local commands. Registering a local `ssh` by hand has no host-key pinning, puts
the password in the process list, and passes values through a remote shell unchecked.

## Decision

1. **Hosts are settings.** `idm.test.hosts.<name>` declares a Linux host: address, port, user, the
   pinned public host key, and one credential (`password`, or `private-key-file` with an optional
   passphrase) by `${NAME}` reference to `secrets.env`. A command with `host: <name>` runs there.
   Scenarios do not change.
2. **Pure Java client.** Apache MINA SSHD inside `idm-connector-exec`, so every runner OS behaves alike.
   Password or public-key authentication only; no pty, forwarding, jump host or file transfer.
3. **Pinned key, never trust on first use.** The presented key must equal the pinned key exactly.
   RSA keys only with SHA-2 signatures.
4. **One argument stays one argument.** The remote string quotes every argument for POSIX `sh`. Before
   any command, a probe proves the login shell parses that quoting; a host that fails is refused.
5. **Approval covers the host.** Remote definitions are hashed as `idmtest-command-v2`, over the
   definition and the host as written (secret references by name). Local definitions keep
   `idmtest-command-v1`, so existing approvals stay valid. Host fields other than credentials must be
   literal, and an environment override of a host field is refused, so what was approved is what
   connects.
6. **Nothing logs in to an unapproved host.** The workbench's Test connection needs a host approval
   (`idmtest-host-v1`, in the same approvals file). Approving a command approves its host.
7. **Limits reach the server.** The remote `timeout -k 5` enforces the timeout even if our connection
   drops. Stop and the local backstop open a second session and end the remote process group, whose
   PID the remote string reports first.

## Alternatives recorded

- **The system `ssh` executable:** rejected. It needs OpenSSH on Windows runners, pins through
  `known_hosts`, and has no safe way to pass a password.
- **JSch:** smaller, but weaker host-key handling and an older API.
- **Trust on first use, or a fingerprint instead of the key:** rejected. The first use is exactly when
  a redirected address would be trusted, and a fingerprint does not say which key type to ask for.
- **Test connection without a host approval:** rejected. A pushed address change would collect the
  person's password with one click.
- **Leaving a stopped remote command running until its timeout:** rejected. A driver start can run
  for minutes after the person pressed Stop.

## Consequences

- A changed host needs every command that uses it approved again on each machine.
- Windows servers and sudo passwords are out of scope; root commands use `sudo -n` with a server-side
  rule.
- Each command run is one SSH handshake; `exec.verify` polling pays it per attempt.
- The login shell of the remote user must be POSIX-compatible (sh, bash, dash, ksh, zsh).
- Ed25519 keys need a provider MINA can use: BouncyCastle (`org.bouncycastle:bcprov-jdk18on`, about
  7 MB in the runner), chosen over `net.i2p.crypto:eddsa` because it is actively maintained.
