# Registered commands over SSH: design (ITF-75)

Ticket: ITF-75. Builds on the [registered command steps](2026-11-04-registered-command-steps-design.md)
(ITF-74) and [ADR 0008](../architecture/decisions/0008-registered-commands-and-machine-approval.md).
The new decision is recorded as ADR 0009.

## 1. Intent

`exec.run` and `exec.verify` run registered commands only on the machine that runs the scenarios.
Most IdM checks need a command on the IdM or eDirectory server itself: `dxcmd` to start a driver or
read its state, `ndstrace`, a site script. Today a consultant has two options, and both are poor:
- run the tests on that server;
- register a local `ssh` command by hand, which has no host-key pinning and puts its password in
  the process list.

This design lets a registered command name a **host**, so it runs there over SSH. ADR 0008's
protections still apply. Scenarios do not change: they name the command and pass parameters.

## 2. Goals, non-goals and anti-goals

**Goals**
- `idm.test.hosts.<name>` declares a Linux host once. `idm.test.commands.<name>.host` runs that
  command there.
- The host key is pinned in the settings. An unknown or different key refuses the connection, and no
  key is trusted on first use.
- The password, or the private key file and its passphrase, come from `secrets.env` by name. They
  never appear in a scenario, a command line, the evidence, a log or a response.
- A parameter is still exactly one argument after matching its pattern. On the remote side it is
  quoted for POSIX `sh`, and the run proves the remote shell parses that quoting before any command
  runs.
- An approval also covers the host. A changed host needs new approvals for the commands that use it.
  Approvals of local commands are untouched.
- Nothing logs in to a host nobody on this machine approved, not even the workbench's Test
  connection (§6.1).
- The same limits as local commands: a timeout that also stops the remote process, an output cap,
  and closed stdin. Stop ends the remote process too (§5.4).
- The guards check hosts without connecting. The workbench shows hosts, edits them like other
  connections and tests them.

**Non-goals**
- Windows servers. A host is assumed to be Linux; there is no `os` setting. A host whose shell fails
  the quoting check (§5.3) is refused.
- sudo handling. A command that needs root registers `sudo` with `-n` as its executable, and the
  server has a passwordless sudo rule for that one command. No sudo password is ever typed into a
  remote session.
- Interactive commands, a pty, jump hosts, agent forwarding, and file transfer (SFTP is a separate
  topic).
- Reusing one SSH connection across commands. Each command run opens its own; see §5.5. (A Stop or a
  local backstop opens one more, to end the remote process.)

**Anti-goals** (would make this a failure even if it works)
- Any path where a scenario's value becomes shell syntax on the server.
- Trusting a host key the settings did not pin, even "just this once".
- Existing approvals of local commands becoming invalid.

## 3. Approaches

- **A. Apache MINA SSHD (`sshd-core` 2.20.x) inside `idm-connector-exec`.** Chosen by Jose. A pure
  Java client, so Windows, macOS and Linux runners work alike. It has full control of host-key
  checking and authentication.
- **B. JSch (the mwiede fork).** Smaller, but an older API and weaker host-key handling. Not chosen.
- **C. Run the system `ssh` executable.** Rejected by the ticket: it needs OpenSSH on Windows
  runners, pinning goes through `known_hosts`, and there is no safe way to pass a password.

## 4. Settings

```yaml
idm:
  test:
    hosts:
      idm-server:
        label: IdM engine (lab)          # optional, shown in the workbench
        address: idm.lab.example.org     # DNS name or IP
        port: 22                         # optional, default 22
        user: idmtest
        host-key: "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA..."   # the server's public key, as ssh-keyscan prints it
        password: ${IDM_SSH_PASSWORD}                         # or:
        # private-key-file: ${IDM_SSH_KEY_FILE}               # a path, per machine
        # private-key-passphrase: ${IDM_SSH_KEY_PASSPHRASE}   # optional
        connect-timeout: 10s             # optional, default 10s
    commands:
      driver-state:
        host: idm-server
        executable: /opt/novell/eDirectory/bin/dxcmd
        args: ["-user", "admin.sa.system", "-password", "${IDM_DXCMD_PASSWORD}", "-getstate", "{driver}"]
        params:
          driver: "[A-Za-z0-9 ._=,-]+"
        timeout: 30s
```

**Host rules.** A step, the guards or the workbench refuse a host that breaks one of these, naming
the setting and never a value.
- `address`, `user` and `host-key` are required.
- `host-key` is one public key in OpenSSH form: `<type> <base64>`, with an optional trailing
  comment, which is ignored.
  - The type must be `ssh-ed25519`, `ecdsa-sha2-nistp256`, `ecdsa-sha2-nistp384`,
    `ecdsa-sha2-nistp521` or `rsa-sha2-512`/`rsa-sha2-256`/`ssh-rsa` (an RSA key).
  - The client offers only the pinned key's type, so the server cannot present a different key it
    also has.
  - We pin the whole key, not a fingerprint, because a fingerprint does not say which key type to
    ask the server for.
- There must be exactly one credential: `password`, or `private-key-file`.
  - `password` and `private-key-passphrase` must each be exactly one `${NAME}` reference. A literal
    is refused, because the settings are committed.
  - `private-key-file` may be a `${NAME}` or a literal path. A path is not a secret, but it differs
    per machine, so the docs recommend `secrets.env`.
- The host name follows `[A-Za-z0-9_-]+`, like lab system names.
- `address`, `port`, `user`, `host-key` and `connect-timeout` must be literal in the YAML, never a
  `${NAME}`. The approval hash covers them as written, so they must not be able to change behind a
  reference. *(Builder-check call.)*
- At run time, the host as bound must equal the host as written in the settings file, with only its
  `${NAME}` references resolved. A value that comes from an environment override through Spring's
  relaxed binding (`IDM_TEST_HOSTS_<NAME>_ADDRESS`, `…_PASSWORD`) is refused, naming the variable.
  This way, what was approved is what connects. A pipeline still supplies the password through the
  `${NAME}` the settings reference. *(Builder-check call.)*
- An RSA key (`ssh-rsa` in `ssh-keyscan` output) is verified only with the `rsa-sha2-512` and
  `rsa-sha2-256` signatures. SHA-1 `ssh-rsa` signatures are refused, which every OpenSSH since 7.2
  (2016) supports. A server that offers only SHA-1 fails with `HOST_KEY_MISMATCH`'s sibling
  `WEAK_HOST_KEY`. *(Builder-check call.)*
- `private-key-file` reads OpenSSH-format keys (encrypted or not) and PEM/PKCS#8. A PuTTY `.ppk` is
  refused with a message to convert it with `puttygen <file> -O private-openssh`. *(Builder-check
  call.)*

**Remote command rules** (a definition with `host`):
- `executable` must be an absolute path. The remote `PATH` of a non-interactive session is
  unpredictable.
- `env` and `working-dir` are refused. Most SSH servers reject client-sent variables, and a
  directory would need a `cd` in the remote string. Use the program's own options, or a site script.
- Arguments and parameters behave as for local commands. The Windows rules (no double quote, no
  batch file) do not apply. A NUL character in any argument is refused, because it cannot be passed.
- `timeout`, `max-output`, `exit-codes` and `encoding` mean what they mean locally. `encoding`
  decodes the remote output; the default is UTF-8, not the platform's.

## 5. How a remote command runs

### 5.1 Connection

- One `SshClient` is shared by the connector and started lazily.
- Each run makes a new session: connect (with `connect-timeout`), verify the host key, authenticate,
  open an exec channel, run, close.
- Host-key verification compares the presented key with the pinned key, using full key equality.
  - If they differ, the connection is refused with `HOST_KEY_MISMATCH`.
  - The message names the host and gives the SHA-256 fingerprint of the presented key and of the
    pinned key, so a person can compare them with the server
    (`ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`).
  - The presented key is never stored.
- Authentication uses password or public key only. Keyboard-interactive, GSSAPI and host-based
  authentication are off.
- A key file is read at connect time. It is never logged, and the passphrase comes from the resolved
  setting.

### 5.2 The remote command string

The string is `printf 'idmtest-pid:%s\n' "$$" && exec timeout -k 5 <seconds> 'argv0' 'argv1' …`.
- The first part prints the remote shell's PID on stdout's first line. `exec` makes `timeout` take
  over that PID, and coreutils' `timeout` puts itself and the command in a new process group led by
  it. That PID is what Stop ends (§5.4).
- The connector reads that first line before anything goes to the `OutputBuffer` and strips it, so
  the evidence and `max-output` see only the command's own output. The line must match
  `idmtest-pid:[0-9]+`; anything else fails the run as `REMOTE_SHELL_UNSAFE`, and the session is
  closed.
- `<seconds>` is the definition's timeout, rounded up to whole seconds.
- Each argument is wrapped in single quotes, and every `'` inside it becomes `'\''`.
- In POSIX `sh` nothing is special inside single quotes, so a value cannot become syntax. This is
  `ShellQuote.posix(List<String>)`. It is pure, and unit-tested with every special character: space,
  `'`, `"`, `$`, `` ` ``, `\`, `!`, `;`, `|`, `&`, `*`, `?`, `~`, `#`, newline, tab, and a leading
  `-`.
- `timeout` is coreutils' `timeout`. `-k 5` sends SIGKILL 5 seconds after the TERM. It ends the
  command even if our connection has gone.

### 5.3 The quoting check

The first time a host is used in a run, or in a connection test, before any command:
- the connector runs `printf '%s' <ShellQuote of a fixed sample> && command -v timeout`;
- the sample covers every special character above, including a newline and `'`.
- The host passes only if stdout is the sample exactly, followed by a line with a `timeout` path,
  and the exit code is 0.
  - A different echo means the login shell (OpenSSH runs the command through it) does not parse
    POSIX quoting: csh, fish, or a restricted shell. The host is refused with
    `REMOTE_SHELL_UNSAFE`, and no command runs.
  - A missing `timeout` is refused with `NO_REMOTE_TIMEOUT`.
- The result is remembered per host definition (its hash) for the connector's lifetime, which is one
  run.

### 5.4 Limits and results

- stdin: the channel's input is closed at once.
- stdout and stderr are separate streams. There is no pty, so they never merge. Each goes into the
  existing `OutputBuffer` with `max-output`.
- Timeout has two layers.
  - Remotely: `timeout` as above.
  - Locally: if the channel is still open 10 seconds after the timeout, the connector ends the remote
    process (below), then closes the session.
  - The result is `timedOut = true` when the local deadline passed, or when the exit code is 124 or
    137 and at least the timeout has elapsed. `exitCode` is `-1` when timed out, as for local
    commands.
- **Stop and the local backstop end the remote process.** Closing an SSH session without a pty does
  not end the remote command. So when the run is stopped (the thread is interrupted, as for a local
  command) or the local backstop fires, the connector:
  1. opens a second session to the same host, with the same key check and credential, bounded by
     `connect-timeout`;
  2. runs `kill -TERM -- -<pid>`, the process group `timeout` leads. `timeout` then sends KILL 5
     seconds later to anything still running, as it does on its own timeout. `<pid>` is the digits
     parsed in §5.2 and nothing else;
  3. closes both sessions.

  The kill session needs no new approval: it is the same approved host, and its command is fixed.
  If it cannot connect or `kill` fails, the step's evidence says the remote process may keep running
  until its own timeout of `<seconds>`, and the run carries on stopping. If the PID line never
  arrived, there is nothing to kill: the evidence says the same.
- `CommandResult.argv` is the argument list, not the remote string.
- `CommandResult` gains `host`: the host's settings key, or null for a local command.

### 5.5 Why a session per run

`exec.verify` polls, and reconnecting costs one TCP and SSH handshake per attempt, typically under a
second on a lab network. Reusing sessions would need keep-alive, invalidation when the host changes,
and cleanup on Stop. That is not worth it until someone measures a problem.

### 5.6 Problems

`CommandProblem.Kind` gains these, each worded in English and Spanish and each a setup problem:
- `HOST_NOT_CONFIGURED`: the command names a host that isn't declared; the message lists the
  declared hosts.
- `BAD_HOST`: a host rule from §4 is broken.
- `CONNECT_FAILED`: DNS, refused, unreachable, or a connect timeout.
- `HOST_KEY_MISMATCH`
- `WEAK_HOST_KEY`: the server offers the pinned RSA key only with SHA-1 signatures.
- `AUTH_FAILED`
- `REMOTE_SHELL_UNSAFE`
- `NO_REMOTE_TIMEOUT`

## 6. Approval (ADR 0009)

The hash rules come first; §6.1 adds host approvals for logins that aren't a command run.

- **Local commands.** `DefinitionHash` stays at `idmtest-command-v1` for definitions without `host`,
  so their hashes, and every existing approval, are unchanged.
- **Remote commands.** A definition with `host` is hashed as `idmtest-command-v2`: every v1 field,
  then `host` (the name) and the host as written. That means `address`, `port`, `user`, `host-key`
  (whitespace-normalized, comment dropped), `connect-timeout`, and the credential kind with its
  setting as written:
  - `password=${IDM_SSH_PASSWORD}`, or
  - `private-key-file=<as written>` and `private-key-passphrase=<as written>`.

  `label` is not covered. Rotating the secret behind a `${NAME}` needs no new approval. Changing the
  name it points to, the key path, the address or the pinned key does.
- **Display.** `idmtest commands list|approve` and the workbench's command entry show the host lines
  with the definition: address, port, user, key type and SHA-256 fingerprint, and the credential
  reference. Approval approves what is shown.
- The approvals file format does not change. It stores the hash per workspace, profile and command.

### 6.1 Host approvals (for Test connection)

A run only logs in to a host through an approved command, whose v2 hash already covers the host. The
workbench's Test connection would otherwise log in to whatever address the committed settings name,
with the person's own `secrets.env` password. A pushed change to the address and pinned key could
then collect that password with one click. So a host is approved per machine too.
- **Host hash.** `idmtest-host-v1`: the host name and the same host fields v2 covers, as written
  (`address`, `port`, `user`, normalized `host-key`, `connect-timeout`, the credential kind and its
  references). Not the label, never a secret value.
- **Stored** in the same approvals file as an ordinary entry whose command is `host:<name>`. Command
  names are already `[A-Za-z0-9_-]+`-style names; a command name containing `:` is refused
  (`BAD_DEFINITION`), so the two can't collide. A runner from before this change reads the entry as a
  command approval for a command that can't exist, which approves nothing. *(My call; the builder
  confirms the current command-name rule and adds the `:` refusal if it isn't there.)*
- **Approving a command that uses a host also approves the host,** at the host hash of the settings
  the command's hash was computed from, in the same write. The person saw the host lines in the
  command's display (§6, Display), so they approved them.
- **Test connection checks the host approval first.** Without one, or with a stale one, it does not
  connect. It shows the host lines (address, port, user, key type and SHA-256 fingerprint, the
  credential reference) and an **Approve on this machine** button, by the hash the panel showed,
  like command approval. The workbench never approves a host on its own.
- `idmtest commands list` shows each host with its approval state; `idmtest commands approve` covers
  the hosts of the commands it approves. There is no separate host command: a host with no command
  is approved from the workbench, which is the only place that connects to one without a command.
- The guards and runs don't check host approvals. A run's login is always through a command whose
  approval covers the host.

## 7. Guards, runner and workbench

- **Guards (`RealEnvironmentGuards.requireCommands`).** Each needed command with `host` passes only
  if:
  - the host is declared;
  - the host rules hold;
  - its credential resolves to a non-blank value (a password, or a key file that exists and can be
    read).

  The guards never connect. The unapproved-commands refusal is unchanged; the hash now covers the
  host.
- **Masking.** Resolved host secrets join the masked values, as every `secrets.env` value already
  does. The evidence names the host by its key (`on host 'idm-server'`), never its address. The
  address is not secret, but it belongs to the settings view, not every report.
- **Workbench lab panel.**
  - A new system kind `host:<name>` with fields: label, address, port, user, host key, password
    (secret), private key file, key passphrase (secret).
  - It is saved like other connections. A secret goes to `secrets.env` with a `${…}` reference.
  - It appears in "+ add" through the ITF-65 templates.
  - **Test connection** first requires the host's approval on this machine (§6.1). Then it connects,
    verifies the pinned key, authenticates and runs the quoting check. It reports each step, and on a
    key mismatch it reports both fingerprints. It never writes the presented key anywhere.
  - A host's tab lists the commands that use it. Saving a changed host says how many commands now
    need approval again.
  - Command entries show their host.
- **JUnit real-environment runner.** It still refuses every command (no approvals). `ContainerScenarios`
  is unchanged.

## 8. Verification

- **Unit tests (default suite, every OS):**
  - `ShellQuote` on the full special-character set;
  - definition and host rule checks;
  - hash v1 is unchanged for a local definition, pinned to a hash computed before this change;
  - hash v2 covers each host field, and ignores the label and secret values;
  - the host hash covers the same fields; approving a command records its host's approval in the
    same write; a command name with `:` is refused;
  - the PID line is parsed and stripped before the output cap, and a malformed first line is
    `REMOTE_SHELL_UNSAFE`;
  - host-key parsing and the fingerprint text;
  - guard cases without connecting.
- **In-process server (default suite, Linux and macOS; skipped on Windows):** MINA's own `SshServer`
  in the test, with a generated host key and password and public-key auth, running commands through
  the test machine's `/bin/sh`. macOS has no `timeout`, so the server's command `PATH` starts with a
  small test shim when the machine lacks one. It covers:
  - a command runs with quoted arguments;
  - a wrong host key is refused;
  - a missing or wrong credential is refused;
  - the output cap;
  - closed stdin;
  - no secret in the result or the problem text.
- **Container (needs Docker; skipped without it, like `ContainerScenarios`):** an image built by
  Testcontainers from `debian:bookworm-slim` with `openssh-server` and coreutils. The test reads the
  container's host key with `docker exec`. It covers:
  - the quoting round-trip through a real OpenSSH login shell;
  - a timeout stops the remote process (a `sleep` that writes a pid file; after the step the pid no
    longer exists in the container);
  - Stop ends the remote process: the same `sleep` with a long timeout, the step's thread
    interrupted mid-run; within a few seconds the pid no longer exists, and the step returns well
    before the command's timeout;
  - the local backstop: with a `timeout` shim on that user's `PATH` that does not enforce the limit,
    the command outlives timeout + 10 s; the backstop's kill session runs, the pid is gone
    afterwards, and the result is `timedOut`;
  - `exec.verify` end to end through the engine;
  - a user whose login shell is not POSIX (`/bin/csh` installed for one user) is refused with
    `REMOTE_SHELL_UNSAFE`.
- **Workbench:**
  - Java tests: host lab systems, connection test steps, the re-approval count, and Test connection
    refusing an unapproved or stale host without connecting (the in-process server sees no
    connection), then working after approval by the shown hash.
  - Vitest: the host form, and that the key mismatch shows both fingerprints.
- **Runner distribution:** the jlink module list must include what MINA needs for the supported key
  types. The builder verifies the dist ZIP's runtime against the in-process server, and adds modules
  if needed (e.g. `jdk.crypto.ec` is already there).

## 9. Documentation

- `docs/reference/configuration.md`: `idm.test.hosts`, the `host` field and the remote rules.
- `docs/reference/writing-scenarios.md`: one paragraph. Scenarios don't change; a command may run
  on a host.
- The runner and workbench guides: the host display in approvals, and the host lab system.
- `docs/architecture/capabilities.md`: the command steps row.
- ADR 0009, which closes ADR 0008's point 5.

## 10. Left to the builder

- Class names and package split inside `idm-connector-exec`. For example: `RemoteRunner`,
  `HostDefinition`, `HostProperties` next to `CommandProperties`, and `ShellQuote`.
- How `CommandConnector` delegates: a host present means remote, otherwise today's code path.
- Whether MINA needs `net.i2p.crypto:eddsa` or BouncyCastle for ed25519 on Java 25. Add the smallest
  dependency that makes the ed25519 test pass.
- The exact text of the probe sample, as long as it covers the §5.2 set.
- The `timeout` shims for the in-process server and the container's backstop user.
- The container image's Dockerfile details.
