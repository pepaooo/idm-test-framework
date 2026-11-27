# Registered Commands over SSH: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A registered command can name a host under `idm.test.hosts`. It then runs there over SSH, with a pinned host key, POSIX-quoted arguments, a remote timeout, and Stop that ends the remote process. Its approval covers the host.

**Architecture:**
- **`idm-connector-exec`** gains the host settings and rules, `ShellQuote`, `HostKey`, the v2 and host hashes, and a `RemoteRunner` on Apache MINA SSHD. `CommandConnector` hands a definition with `host` to `RemoteRunner` and keeps today's local path otherwise.
- **The runner** shows hosts in `idmtest commands`, stores host approvals as `host:<name>` entries, and passes the run's Stop to the connector.
- **The workbench** adds a `host:<name>` lab system whose Test connection is gated by host approval.

**Tech Stack:** Java 25, Apache MINA SSHD (`org.apache.sshd:sshd-core`), Spring Boot 4.1.1 binding, Testcontainers, React + TypeScript + Vitest.

**Spec:** `docs/specs/2026-11-26-ssh-registered-commands-design.md` (and ADR 0009)

**Ticket:** ITF-75. Each commit message carries `ITF-75` on its own line before the trailers.

**Branch:** `feat/itf-75-ssh-registered-commands` off `main`, merged back locally with `--no-ff`.

## Global Constraints

- **No secret value anywhere.** None may appear in a `CommandProblem`, a `CommandResult`, the evidence, a log line, an API response or the DOM. This covers a password, a passphrase, private key contents and the presented host key.
- **Local definitions keep `idmtest-command-v1` byte for byte.** A local command's hash must not change.
- **Remote definitions hash as `idmtest-command-v2`, hosts as `idmtest-host-v1`.** Both are taken over the settings as written: `${NAME}` counts by name, the `host-key` is whitespace-normalized with its comment dropped, and `label` is not covered.
- **Host names follow `[A-Za-z0-9_-]+`.** A command name containing `:` is refused with `BAD_DEFINITION`.
- **Host fields are literal.** `address`, `port`, `user`, `host-key` and `connect-timeout` must be written out, never a `${NAME}`. An environment override of any host field is refused with `BAD_HOST`, naming the variable.
- **Remote command rules.**
  - The executable must be absolute.
  - `env` and `working-dir` are refused, and so is a NUL in any argument.
  - The default encoding is UTF-8.
  - The Windows quote and batch-file rules do not apply.
- **Remote string:** `printf 'idmtest-pid:%s\n' "$$" && exec timeout -k 5 <ceil-seconds> '<argv0>' '<argv1>' …`.
  - Each argument is single-quoted, with `'` written as `'\''`.
- **Accepted host-key types:**
  - `ssh-ed25519`;
  - `ecdsa-sha2-nistp256`, `ecdsa-sha2-nistp384`, `ecdsa-sha2-nistp521`;
  - RSA, verified only with `rsa-sha2-512` or `rsa-sha2-256`.
- **Client behaviour.**
  - The client offers only the pinned key's type.
  - Authentication is password or public key only.
  - No pty, forwarding or agent.
- **Local backstop:** timeout + 10 s.
- **`timedOut`:** the local deadline passed, or the exit code is 124 or 137 once at least the timeout has elapsed. `exitCode` is then `-1`.
- **New `CommandProblem.Kind`s:** `HOST_NOT_CONFIGURED`, `BAD_HOST`, `CONNECT_FAILED`, `HOST_KEY_MISMATCH`, `WEAK_HOST_KEY`, `AUTH_FAILED`, `REMOTE_SHELL_UNSAFE`, `NO_REMOTE_TIMEOUT`. Each is a setup problem, worded in English and Spanish.
- **The engine stays Spring-free.** No secret in tests' committed fixtures except generated test keys.
- **Stage files by name.** Never `git add <dir>` or `-A`.

## Plan calls (the spec left these open, or a premise in it was wrong)

1. **Stop does not interrupt a step today.** The engine polls `stopRequested` between steps and inside waits, so a running local command already runs on to its own timeout. The spec's "as for a local command" assumed otherwise.
   - Plan: `CommandConnector.stopWhen(BooleanSupplier)`. `RunService` calls it with the run's stop signal, and the connector polls it every 200 ms while a command runs.
   - Remote: Stop triggers the §5.4 kill.
   - Local: Stop kills the process tree, the same kill as a timeout.
   - The result is `timedOut = true` with a new `stopped = true` field on `CommandResult`.
   - Cost if wrong: one local behaviour change, which the spec's parity intent supports.
2. **A host's Test connection tests the saved host only.** Unsaved form values for a host are refused with "save first" (`runner.ui.lab.host.saveFirst`). The approval is then always over a hash that exists in the settings. Cost if wrong: one extra click before testing an edited host.
3. **The `host:<name>` approval entry is written in the same `ApprovalStore` write as the command's approval.** A new method, `approveAll`, does this.

## Review Focus

1. **A changed host behind an approved command.** Editing only the host's `address` or `host-key` must make every command using it unapproved: in the guard, in `idmtest commands list`, and in the workbench. *Test: Task 3 `testV2CoversEveryHostField`; Task 6 `testChangedHostUnapprovesItsCommands`.*
2. **The PID line split across reads, or arriving with output on the same read.** The connector must strip exactly the first line, even when it arrives in pieces or together with the command's first bytes, and `max-output` counts only the command's bytes. *Test: Task 4 `testPidLineStrippedAcrossChunks`.*
3. **A secret reaching an error message.** MINA's exception text on an auth failure or a bad passphrase can quote the key file path or the user. The problem must carry our own reason only, and never a password or passphrase. *Test: Task 4 `testNoSecretInProblems` runs every failure kind against the in-process server and searches all text for the secret values.*
4. **Stop between connect and the PID line.** A Stop that arrives before the PID is known closes the session, and the evidence says the remote process may keep running. It must not hang or throw. *Test: Task 4 `testStopBeforePidKnown`.*
5. **An env override on a host field, or a `${…}` in a literal field, arriving through `secrets.env`.** `SecretsInitializer` feeds variables like env does. An `IDM_TEST_HOSTS_X_ADDRESS` line in `secrets.env` must be refused the same way. *Test: Task 2 `testHostOverrideFromSecretsRefused`.*

---

### Task 1: Quoting and host keys

**Files:**
- Modify: `idm-connector-exec/pom.xml` (add `org.apache.sshd:sshd-core`, the latest 2.x on Central, version in the parent `dependencyManagement`)
- Create: `idm-connector-exec/src/main/java/com/idm/test/connector/exec/remote/ShellQuote.java`, `HostKey.java`
- Test: `idm-connector-exec/src/test/java/com/idm/test/connector/exec/remote/ShellQuoteTest.java`, `HostKeyTest.java`

**Interfaces:**
- Produces:
  - `ShellQuote.posix(List<String> argv): String`: each argument in single quotes, joined by one space.
  - `ShellQuote.quote(String arg): String`.
  - `HostKey.parse(String text): HostKey`. Throws `IllegalArgumentException` with a value-free reason.
  - `HostKey` has:
    - `type()`, the key type as written: `ssh-ed25519` and so on, with an RSA key reported as `ssh-rsa`;
    - `publicKey(): java.security.PublicKey`;
    - `normalized(): String`, `<type> <base64>` with the comment dropped;
    - `fingerprint(): String`, `SHA256:<base64 without padding>` as `ssh-keygen -l` prints it;
    - `static fingerprint(PublicKey)`;
    - `matches(PublicKey): boolean`, full key equality;
    - `signatureAlgorithms(): List<String>`: RSA gives `[rsa-sha2-512, rsa-sha2-256]`, any other type gives `[type]`.

- [ ] **Step 1: Write the failing tests.**
  - `ShellQuoteTest.testQuotesEverySpecialCharacter`: for each of space, `'`, `"`, `$`, `` ` ``, `\`, `!`, `;`, `|`, `&`, `*`, `?`, `~`, `#`, `\n`, `\t`, a leading `-` and the empty string:
    - `quote(s)` starts and ends with `'`;
    - running `/bin/sh -c "printf '%s' " + quote(s)` locally prints `s` exactly. Skip with an assumption on Windows.
  - `testQuoteOfApostrophe`: `quote("a'b")` is exactly `'a'\''b'`.
  - `testPosixJoins`: `posix(List.of("/bin/echo", "a b"))` is `'/bin/echo' 'a b'`.
  - `HostKeyTest.testParsesEachType`: generate an Ed25519, an EC P-256 and an RSA 3072 key pair. Write each public key in OpenSSH form with MINA's `PublicKeyEntry.toString(key)`, plus a trailing comment. Then:
    - `parse` round-trips `type()`;
    - `matches(original)` is true, and `matches(another key)` is false;
    - `normalized()` has no comment and single spaces.
  - `testFingerprintMatchesSshKeygen`: a fixed committed Ed25519 public key string and its fingerprint as `ssh-keygen -lf` printed it (generate once and paste both into the test). `fingerprint()` equals it.
  - `testRejects`: empty text, one word, bad base64, an unknown type `ssh-dss`, and two keys on one line (each a different reason). The reason never contains the base64.
  - `testRsaSignatures`: RSA gives `[rsa-sha2-512, rsa-sha2-256]`; Ed25519 gives `[ssh-ed25519]`.

- [ ] **Step 2: Run them and check they fail.** Run: `./mvnw test -pl idm-connector-exec -am -Dtest='ShellQuoteTest,HostKeyTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: compile failure.

- [ ] **Step 3: Implement both classes.** Use MINA's `AuthorizedKeyEntry`/`PublicKeyEntry` for parsing and `KeyUtils.getFingerPrint(BuiltinDigests.sha256, key)` for the fingerprint. If the Ed25519 test needs `net.i2p.crypto:eddsa` or BouncyCastle on Java 25, add the smallest one that passes, and ledger the choice.

- [ ] **Step 4: Run them and check they pass.** Same command. Expected: PASS.

- [ ] **Step 5: Commit** `feat(exec): POSIX quoting and pinned host keys for remote commands`, with `ITF-75`.

### Task 2: Host settings and rules

**Files:**
- Create: `idm-connector-exec/src/main/java/com/idm/test/connector/exec/client/HostDefinition.java`, `RegisteredHost.java`, `HostRules.java`
- Create: `idm-connector-exec/src/main/java/com/idm/test/connector/exec/config/HostProperties.java`
- Modify: `CommandDefinition.java` (add `String host`, last component; null for local), `CommandProperties.java` (`host` in `CommandConfig` and `CommandText`), `CommandConfiguration.java`, `RegisteredCommand.java`, `CommandProblem.java`, `CommandConnector.java` (`checkDefinition`)
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/steps/CommandProblems.java`, `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties` and `messages_es.properties`
- Test: `idm-connector-exec/src/test/java/com/idm/test/connector/exec/config/HostConfigurationTest.java`, `.../client/HostRulesTest.java`, and `CommandConnectorTest` (remote definition rules)

**Interfaces:**
- Produces:
  - `HostDefinition(String address, Integer port, String user, String hostKey, String password, String privateKeyFile, String privateKeyPassphrase, Duration connectTimeout)`. Defaults: port 22, connect timeout 10 s.
  - `RegisteredHost(String name, HostDefinition resolved, HostDefinition asWritten, String hash, Optional<CommandProblem> problem)`. `problem` holds the rule or override failure, found at bind time.
  - `RegisteredCommand(CommandDefinition definition, CommandDefinition asWritten, String hash, RegisteredHost host)`, with `host` null for local. `RegisteredCommand.of(resolved, asWritten)` keeps working for local commands. `of(resolved, asWritten, host)` is for remote ones.
  - `HostRules.check(String name, HostDefinition asWritten, HostDefinition resolved): Optional<CommandProblem>` (`BAD_HOST`, values: host, reason).
  - `CommandConfiguration.registered(CommandProperties, Environment)` now also binds `idm.test.hosts` and attaches each command's `RegisteredHost`. A command naming an undeclared host keeps `host` null in `RegisteredHost`, and `CommandConnector.run` reports `HOST_NOT_CONFIGURED` (values: command, host, declared hosts).
  - `CommandConnector.hostNames(): Set<String>` and `host(String): Optional<RegisteredHost>`, for the guards, CLI and workbench.

- [ ] **Step 1: Write the failing tests.**
  - `HostRulesTest`, one case per rule, each asserting `BAD_HOST` and a reason that names the setting and no value:
    - missing `address`, `user` or `host-key`;
    - a bad `host-key` (the `HostKey.parse` reason);
    - both or neither credential;
    - a literal `password` or `private-key-passphrase`, and one that is not exactly one `${NAME}` (such as `pre${X}`);
    - a `${NAME}` in `address`, `port`, `user`, `host-key` or `connect-timeout` (bound as written);
    - a `.ppk` `private-key-file`, whose reason contains `puttygen <file> -O private-openssh`;
    - a host name `a.b`.
  - `HostConfigurationTest`, using a `StandardEnvironment` with a map property source named like Spring's config data (`Config resource 'class path resource [x.yml]'`), as `CommandConfigurationTest` builds its environments:
    - `testBindsHostAndCommand`: host plus command. `registered.get("driver-state").host().name()` is `idm-server`, and `resolved().password()` is the secret.
    - `testHostOverrideFromEnvironmentRefused`: an extra `systemEnvironment` source with `IDM_TEST_HOSTS_IDM-SERVER_ADDRESS`, in the all-underscores form `IDM_TEST_HOSTS_IDM_SERVER_ADDRESS` if dashes don't bind (as ITF-28 found). `host().problem()` is `BAD_HOST`, and its reason names that variable.
    - `testHostOverrideFromSecretsRefused`: the same through a source named as `SecretsInitializer` names its own (read that class for the name).
    - `testLiteralFieldsMustNotBeReferences`: `address: ${ADDR}` is refused.
  - `CommandConnectorTest`:
    - `testRemoteDefinitionRules`: with `host` set, a relative executable, `env`, `working-dir`, and a NUL in an argument are each `BAD_DEFINITION`;
    - `testUnknownHost`: `HOST_NOT_CONFIGURED`, listing the declared hosts;
    - `testColonInCommandNameRefused`: a command named `host:x` gives `BAD_DEFINITION`.

- [ ] **Step 2: Run them and check they fail.** Run: `./mvnw test -pl idm-connector-exec -am -Dtest='HostRulesTest,HostConfigurationTest,CommandConnectorTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: compile failure.

- [ ] **Step 3: Implement.**
  - **The override check.** Bind `idm.test.hosts` as written twice, with no placeholder resolution:
    - once over all property sources;
    - once over only the sources whose name starts with `Config resource` (Spring Boot's config-data sources).
  - A field that differs between the two bindings came from an override, so it is `BAD_HOST`. The reason names `IDM_TEST_HOSTS_<NAME>_<FIELD>`, in the form `RealEnvironmentGuards.variableFor` gives. Copy that method's rule rather than depending on idm-test-wiring.
  - Add the new kinds with their English text, the `CommandProblems` keys `step.exec.connector.<camelKind>`, and Spanish texts.
  - The `HOST_KEY_MISMATCH` values are host, presented fingerprint, pinned fingerprint. Its English text: `Host '<host>' presented the key <presented>, but the settings pin <pinned>. Compare with the server (ssh-keygen -lf /etc/ssh/ssh_host_<type>_key.pub)`.

- [ ] **Step 4: Run them and check they pass.** Same command, plus `./mvnw test -pl idm-connector-exec,idm-test-engine -am`. Expected: PASS. The existing `CommandConnectorTest`, `CommandConfigurationTest` and `ExecStepsTest` must be unchanged.

- [ ] **Step 5: Commit** `feat(exec): declare hosts and let a command name one`, with `ITF-75`.

### Task 3: Hashes

**Files:**
- Modify: `DefinitionHash.java`
- Create: `idm-connector-exec/src/main/java/com/idm/test/connector/exec/client/HostHash.java`
- Test: `idm-connector-exec/src/test/java/com/idm/test/connector/exec/client/DefinitionHashTest.java`

**Interfaces:**
- Consumes: `HostDefinition`, `HostKey.normalized()` (Tasks 1–2).
- Produces:
  - `DefinitionHash.of(CommandDefinition)`: v1 when `host` is null; otherwise throws `IllegalArgumentException("a remote definition is hashed with its host")`.
  - `DefinitionHash.of(CommandDefinition, String hostName, HostDefinition hostAsWritten)`: v2.
  - `HostHash.of(String hostName, HostDefinition asWritten)`: host v1.
  - `RegisteredCommand.of` and `RegisteredHost` use these.

- [ ] **Step 1: Before changing anything, pin v1.** On the branch's first commit of this task, write `testV1Unchanged`. It runs a fixed local definition (every field set, two params, two env entries) through `DefinitionHash.of` and asserts the hex the current code produces. Run it to get the value, paste it into the assertion, and ledger it as the pinned value.
- [ ] **Step 2: Write the failing tests.**
  - `testV2CoversEveryHostField`: changing each of the following, one at a time, changes the v2 hash:
    - `address`, `port`, `user`, `connect-timeout`;
    - the `host-key` base64;
    - the credential kind;
    - the `password` reference name;
    - the `private-key-file`;
    - the `private-key-passphrase` reference;
    - the host name.
  - `testV2IgnoresLabelCommentAndWhitespace`: a different `label`, a `host-key` comment, or doubled spaces in the `host-key` leave the hash unchanged.
  - `testV2DiffersFromV1`: the same command fields with a host differ from v1 without one.
  - `testHostHashCoversTheSameFields`: as `testV2CoversEveryHostField`, using `HostHash`.
  - `testSecretValuesNotHashed`: two resolved definitions with different passwords but one as-written definition give one hash.
- [ ] **Step 3: Run them and check they fail.** Run: `./mvnw test -pl idm-connector-exec -am -Dtest=DefinitionHashTest -Dsurefire.failIfNoSpecifiedTests=false`. Expected: the new tests fail to compile, and `testV1Unchanged` passes.
- [ ] **Step 4: Implement.**
  - Prefix `idmtest-command-v2\n`, then the v1 fields in v1 order.
  - Then `host`, `address`, `port`, `user`, `host-key` (normalized), `connect-timeout` (ISO duration) and `credential` (`password` or `private-key`).
  - Then `password`, or `private-key-file` and `private-key-passphrase`, as written.
  - Each field uses the existing length-prefixed `field` helper.
  - The host hash uses the same host fields after `idmtest-host-v1\n`.
- [ ] **Step 5: Run them and check they pass.** Same command, plus `./mvnw test -pl idm-connector-exec -am`. Expected: PASS, and `testV1Unchanged` is still green.
- [ ] **Step 6: Commit** `feat(exec): hash remote definitions with their host, keep v1 for local`, with `ITF-75`.

### Task 4: RemoteRunner against an in-process SSH server

**Files:**
- Create: `idm-connector-exec/src/main/java/com/idm/test/connector/exec/remote/RemoteRunner.java`, `RemoteOutput.java` (the PID-line splitter in front of `OutputBuffer`)
- Modify: `CommandConnector.java` (delegate, `stopWhen`, local stop), `CommandResult.java` (add `String host` and `boolean stopped`; update every constructor call)
- Modify: `idm-test-engine/.../steps/ExecSteps.java` (evidence: `on host '<name>'`; the stopped and "may still be running" note)
- Test: `idm-connector-exec/src/test/java/com/idm/test/connector/exec/remote/RemoteRunnerTest.java`, `TestSshServer.java` (test support), `RemoteOutputTest.java`, and `CommandConnectorTest` (`testStopKillsLocalCommand`)

**Interfaces:**
- Consumes: `ShellQuote`, `HostKey`, `RegisteredHost`, `CommandDefinition` (Tasks 1–3).
- Produces:
  - `RemoteRunner implements AutoCloseable`. Its constructor is `RemoteRunner()`, with one lazily started MINA `SshClient`.
  - `OperationResult<CommandResult> run(String command, RegisteredHost host, CommandDefinition definition, List<String> argv, BooleanSupplier stop)`.
  - `RemoteRunner.Probe test(RegisteredHost host)`, where `record Probe(boolean ok, CommandProblem problem, List<String> steps)`. The `steps` are the step keys passed: `connected`, `hostKey`, `authenticated`, `shell`.
  - `CommandConnector.stopWhen(BooleanSupplier stop)`, and `CommandConnector.remote(): RemoteRunner` for the workbench's Test connection. `CommandConnector` becomes `AutoCloseable`, and closes the runner.
  - `CommandResult(int exitCode, String stdout, String stderr, long stdoutBytes, long stderrBytes, long durationMillis, boolean timedOut, List<String> argv, String host, boolean stopped)`.
  - Evidence key `step.exec.evidence.remoteMayRun` (values: command, seconds), used when the kill session fails or no PID was read.

- [ ] **Step 1: Write the test server.** `TestSshServer` is a JUnit-closeable helper.
  - MINA `SshServer.setUpDefaultServer()`, on port 0, with a generated Ed25519 host key (`SimpleGeneratorHostKeyProvider` in a temp dir).
  - A password authenticator for `tester` / `fake-ssh-pw-1`, and a public-key authenticator for one generated client key, written to a temp file in OpenSSH format (with and without a passphrase).
  - A command factory that runs `/bin/sh -c <command>` as a local process with stdin, stdout and stderr wired. When `command -v timeout` fails locally (macOS), it puts a temp dir first on `PATH` holding a shim `timeout` script that honours `-k N SECS` with `sleep` and `kill`.
  - Options: `noTimeoutShim()`, a shim that runs the command without a limit (for the backstop), and `csh()`, where the factory runs `/bin/csh -c` when present.
  - `hostKeyLine()` and `connections()` (a counter).
  - The class is assumption-skipped on Windows.
- [ ] **Step 2: Write the failing tests** in `RemoteRunnerTest`. Each test builds a `RegisteredHost` for the server.
  - `testRunsWithQuotedArguments`: `/bin/sh` with `-c`, `printf '%s|' "$@"`, `x`, and a parameter value holding every Task 1 special character. Stdout is exactly the value plus `|`. Exit 0. `host` is the name. `argv` is the list, not the remote string.
  - `testWrongHostKeyRefused`: pin another Ed25519 key. The result is `HOST_KEY_MISMATCH`, whose values hold both fingerprints, and `connections()` is 1 with no command run.
  - `testWrongPasswordRefused` and `testMissingKeyFileRefused` give `AUTH_FAILED` and `BAD_HOST` respectively. `testKeyFileWithPassphrase` passes.
  - `testOutputCap`: 100 KB of output, `max-output` 1 KB. `stdoutBytes` counts only the command's bytes, so the PID line is not counted.
  - `testStdinClosed`: `cat` returns at once with empty stdout.
  - `testTimeoutStopsRemote`: `sleep 30`, timeout 1 s. `timedOut` is true, `exitCode` is -1, and it returns within 8 s.
  - `testBackstop`: with `noTimeoutShim()`, `sleep 60` and timeout 1 s. It returns in under 20 s with `timedOut`, and a second session ran (`connections()` is 2).
  - `testStopKillsRemote`: `sh -c 'echo $$ > <tmp>/pid; sleep 60'`, timeout 60 s, and the `stop` supplier turns true after 1 s. It returns within 10 s with `stopped` true, and the PID in the file is no longer alive (`ProcessHandle.of(pid)` empty or not alive within 7 s).
  - `testStopBeforePidKnown`: `stop` is true from the start. It returns without hanging, with `stopped` true, and the evidence note applies.
  - `testUnsafeShellRefused` (only if `/bin/csh` exists): `REMOTE_SHELL_UNSAFE`, and no command runs.
  - `testNoTimeoutRefused`: the factory's `PATH` has no `timeout` and no shim, which gives `NO_REMOTE_TIMEOUT`.
  - `testProbeSteps`: `test(host)` is ok, with steps `[connected, hostKey, authenticated, shell]`. With a wrong key it is not ok, with steps `[connected]` and the problem `HOST_KEY_MISMATCH`.
  - `testNoSecretInProblems`: run the wrong password, a wrong passphrase, the wrong key and an unreachable port (`CONNECT_FAILED`). For each, `english()`, every value, and the stringified result contain neither `fake-ssh-pw-1` nor the passphrase.
- [ ] **Step 3: Write the failing `RemoteOutputTest.testPidLineStrippedAcrossChunks`.**
  - Feed `idm`, `test-pid:12`, `3\nhel`, `lo` as separate writes. `pid()` is `123`, and the buffer holds `hello`.
  - Feed `garbage\n`. The result is a malformed state, which `RemoteRunner` turns into `REMOTE_SHELL_UNSAFE`.
  - Feed a stream with no newline after 64 bytes. That is also malformed.
- [ ] **Step 4: Write the failing `CommandConnectorTest.testStopKillsLocalCommand`.** Use `TestProgram` sleeping 60 s with timeout 60 s, and `stopWhen` true after 1 s. It returns within 10 s with `stopped` and `timedOut` both true.
- [ ] **Step 5: Run them and check they fail.** Run: `./mvnw test -pl idm-connector-exec -am -Dtest='RemoteRunnerTest,RemoteOutputTest,CommandConnectorTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: compile failure.
- [ ] **Step 6: Implement `RemoteRunner`.**
  - **Client setup.**
    - Signature factories and key-exchange host-key algorithms are limited to `HostKey.signatureAlgorithms()`, set per session through `ClientSession` properties or factories.
    - A `ServerKeyVerifier` that compares the presented key with `HostKey.matches`, and on a mismatch keeps the presented fingerprint for the problem.
    - User auth factories are password and public key only.
    - Load the key file through `FileKeyPairProvider` with a `FilePasswordProvider` from the resolved passphrase.
  - **Session order:** connect with `connect-timeout`, authenticate (also bounded by `connect-timeout`), probe once per host hash per runner, then the exec channel with the remote string.
  - **Waiting:** in 200 ms slices, until the channel closes, the backstop, or `stop`.
  - **Kill session:** `kill -TERM -- -<pid>` over a new session with the same checks. Close both sessions.
  - **Mapping MINA failures to problem kinds:**
    - `ConnectException`, `UnknownHostException` and connect timeouts give `CONNECT_FAILED`, with a fixed reason per class (`refused`, `unknown host`, `timed out`, `unreachable`), never the exception text.
    - A verifier refusal gives `HOST_KEY_MISMATCH`.
    - No common signature algorithm when the pin is RSA gives `WEAK_HOST_KEY`.
    - An auth failure gives `AUTH_FAILED` (reason: `password rejected` or `key rejected`).
    - A key file that can't be read or decrypted gives `BAD_HOST`, naming the setting.
  - **`CommandConnector`:**
    - `run` checks the host: `HOST_NOT_CONFIGURED`, then `host().problem()`, then the remote definition rules.
    - It builds `argv` as today, without the Windows rules, and with UTF-8 as the default charset.
    - It calls `remote().run(...)` with the `stopWhen` supplier (default `() -> false`).
    - The local path polls the supplier during `waitFor` in 200 ms slices.
- [ ] **Step 7: Run them and check they pass.** Same command, then `./mvnw test -pl idm-connector-exec,idm-test-engine -am`. Expected: PASS.
- [ ] **Step 8: Commit** `feat(exec): run registered commands on a host over SSH`, with `ITF-75`.

### Task 5: Container suite through a real OpenSSH

**Files:**
- Create: `idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/SshCommandContainerTest.java`
- Create: `idm-test-scenarios/src/test/resources/ssh/Dockerfile` (debian:bookworm-slim with `openssh-server`, `coreutils` and `csh`). It has three users, all with password login:
  - `tester`, with `/bin/sh`;
  - `cshuser`, with `/bin/csh`;
  - `stubborn`, with `/bin/sh`. An `sshd_config` block, `Match User stubborn` with `SetEnv PATH=/opt/notimeout:/usr/bin:/bin`, puts `/opt/notimeout/timeout` first on its path. That file is a shim that runs its command with no limit.
- Modify: `idm-test-scenarios/pom.xml` (Testcontainers core in test scope, if `testcontainers-postgresql` doesn't already bring it)

**Interfaces:**
- Consumes: `CommandConnector`, `RegisteredCommand.of(…, host)`, `HostDefinition`, `ExecRunStep` and `ExecVerifyStep` (Tasks 2–4), and `ScenarioEngine` as `ExecStepsTest` builds it.

- [ ] **Step 1: Write the tests.** The class is skipped when Docker is not available, like `ContainerScenarios` (`DockerClientFactory.instance().isDockerAvailable()`).
  - Build the image with `ImageFromDockerfile` and expose 22.
  - Read the host key with `execInContainer("cat", "/etc/ssh/ssh_host_ed25519_key.pub")`.
  - `testQuotingRoundTrip`: `/usr/bin/printf` with `%s|` and the full special-character value gives exactly the value plus `|`.
  - `testTimeoutKillsRemote`: `/bin/sh -c 'echo $$ > /tmp/p; exec sleep 60'`, timeout 2 s. After the result, `execInContainer("sh","-c","kill -0 $(cat /tmp/p)")` exits non-zero.
  - `testStopKillsRemote`: the same command, timeout 60 s, with Stop after 1 s. The process is gone within 7 s, and the step returned in under 10 s.
  - `testBackstop`: user `stubborn`, `sleep 60`, timeout 1 s. The result is `timedOut`, it returns in under 20 s, and the process is gone afterwards.
  - `testCshUserRefused`: user `cshuser` gives `REMOTE_SHELL_UNSAFE`.
  - `testExecVerifyThroughEngine`: a scenario with `exec.verify` on `/bin/cat /tmp/state`, whose stdout contains `Running`. The state file is written by a `docker exec` 2 s into the wait. The scenario passes, and its evidence contains `on host 'lab'` and not the container address.
- [ ] **Step 2: Run them.** Run: `./mvnw test -pl idm-test-scenarios -am -Dtest=SshCommandContainerTest -Dsurefire.failIfNoSpecifiedTests=false`. Expected: PASS with Docker, skipped without it. These tests exercise Task 4's code, so record in the ledger which ones passed first time. If one fails, debug it as a defect in Task 4 code, with a RED→GREEN in `RemoteRunnerTest` where the in-process server can reproduce it.
- [ ] **Step 3: Commit** `test(exec): remote commands through a real OpenSSH container`, with `ITF-75`.

### Task 6: Approvals, CLI, guards and the run's Stop

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/commands/ApprovalStore.java` (`approveAll`), `WorkspaceCommands.java` (host approval), `CommandsCommand.java` (host lines and approval), `idm-test-runner/.../run/RunService.java` (`stopWhen`, and closing the connector with the context), the runner `messages*.properties`
- Modify: `idm-test-wiring/src/main/java/com/idm/test/wiring/RealEnvironmentGuards.java` (`requireCommands`), and the wiring `messages*.properties` (wherever `runner.guard.*` lives)
- Test: `ApprovalStoreTest`, `CommandsCommandTest`, `WorkspaceCommandsTest`, `RealEnvironmentGuardsTest`, `RunServiceTest` (the existing classes; add methods)

**Interfaces:**
- Consumes: `RegisteredCommand.host()`, `RegisteredHost.hash()`, `CommandConnector.stopWhen` (Tasks 2–4).
- Produces:
  - `ApprovalStore.approveAll(Path workspace, String profile, Map<String, String> hashesByEntry)`: one write. Host entries are keyed `host:<name>`.
  - `WorkspaceCommands.hostApproval(Path root, String profile, RegisteredHost host): Approval`, and `approveHost(Path root, String profile, String name, String hash)`.
  - `WorkspaceCommands.approve(...)` for a remote command also records the host, through `approveAll`.
  - `CommandsCommand.describeHost(RegisteredHost, PrintStream, Locale)`. It prints these lines:
    - `host: <name>`;
    - `address: <address>:<port>`;
    - `user: <user>`;
    - `host key: <type> <fingerprint>`;
    - `credential: password ${NAME}` or `credential: private key <file> (passphrase ${NAME})`.

- [ ] **Step 1: Write the failing tests.**
  - `ApprovalStoreTest.testApproveAllOneWrite`: approve a command and `host:idm-server` together. Both read back after the one call. A second `ApprovalStore` on the same file sees both.
  - `CommandsCommandTest`:
    - `testListShowsHostLines`: a remote command's listing contains the five host lines, the fingerprint, `${IDM_SSH_PASSWORD}`, and not the secret value.
    - `testApproveAlsoApprovesHost`: after `approve --yes`, the store holds `host:idm-server` with `HostHash`.
    - `testChangedHostUnapprovesItsCommands`: approve, then change the host's `address` in `config/application-lab.yml`. `list` shows `changed` for the command.
  - `RealEnvironmentGuardsTest`:
    - `testRemoteCommandUnknownHost`: refused with `runner.guard.unknownHost` (values: command, host, declared hosts).
    - `testRemoteCommandBadHost`: a host with a problem is refused with that problem's text, and nothing connects (the host address is `localhost:1`).
    - `testRemoteCredentialMustResolve`: a blank resolved password, or a `private-key-file` that doesn't exist, gives `runner.guard.hostCredential` (values: host, setting).
  - `RunServiceTest.testStopReachesRunningCommand`: a local command that sleeps 60 s with timeout 60 s, approved in a temp approvals file. The stop supplier turns true after 1 s. The run ends within 15 s, and the step is reported stopped.
- [ ] **Step 2: Run them and check they fail.** Run: `./mvnw test -pl idm-test-wiring,idm-test-runner -am -Dtest='ApprovalStoreTest,CommandsCommandTest,RealEnvironmentGuardsTest,RunServiceTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: the new tests fail.
- [ ] **Step 3: Implement.**
  - `RunService` calls `context.getBean(CommandConnector.class).stopWhen(stopRequested)` once the context is up.
  - `idmtest commands approve` approves the host in the same `approveAll` as each remote command.
  - `revoke` of a command leaves its host entry. `revoke host:<name>` removes that entry.
- [ ] **Step 4: Run them and check they pass.** Same command, then `./mvnw test -pl idm-test-wiring,idm-test-runner -am -Dskip.npm` (or the module's flag that skips the front end, if one exists; otherwise the full runner build). Expected: PASS.
- [ ] **Step 5: Commit** `feat(runner): approve hosts with their commands, show them, and stop running commands`, with `ITF-75`.

### Task 7: Workbench host system (server)

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/lab/LabSettings.java`, `ConnectionTester.java`, `idm-test-runner/src/main/java/com/idm/test/runner/ui/api/LabController.java`, and the runner `messages.properties` and `messages_es.properties`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/api/LabControllerTest.java`

**Interfaces:**
- Consumes: `WorkspaceCommands.hostApproval`/`approveHost`, `CommandConnector.remote().test(...)`, `HostKey`, `TestSshServer` (copy it into the runner's test sources, or move it to `idm-test-utils` if both modules need it; ledger the choice).
- Produces:
  - `Kind.HOST`, whose `json()` is `host`. `SystemRef.parse("host:<name>")` has the prefix `idm.test.hosts.<name>`.
  - `HOST_FIELDS`, with keys in this order: `label`, `address`, `port`, `user`, `host-key`, `password` (secret), `private-key-file`, `private-key-passphrase` (secret).
    - `required` for an empty form: `address`, `user`, `host-key`.
    - The template is included after `folder`.
  - `SystemView.host`, a new `HostView(String approval, String hash, String address, int port, String user, String keyType, String fingerprint, String credential, List<String> commands, int commandsNeedingApproval)`. `approval` is `approved`, `changed` or `not-approved`.
  - `CommandView` gains `String host`.
  - `POST /api/lab/hosts/approve` takes `{name, hash}`. It answers 409 `runner.ui.lab.host.changed` when the hash moved on, and otherwise answers as GET does.
  - `LabSettings.test` for `host:<name>`:
    - Any non-empty `values` or `secrets` gives 400 `runner.ui.lab.host.saveFirst`.
    - An unapproved or stale host gives `Result(false, <rendered runner.ui.lab.host.notApproved>, 0)` without connecting.
    - Otherwise `remote().test(host)` runs, rendered step by step (`runner.ui.lab.host.step.*`). A mismatch shows both fingerprints.

- [ ] **Step 1: Write the failing tests** in `LabControllerTest`:
  - `testHostTemplate`: the `templates.host` keys and required set as above, and the secret flags on `password` and `private-key-passphrase`.
  - `testSaveHostWritesSecretReference`: saving `host:idm-server` with a password writes `idm.test.hosts.idm-server.password: ${…}` to the profile, and the value to `secrets.env`. No response contains the value.
  - `testHostViewListsCommandsAndApprovals`: two commands use the host, one of them approved. Then `commandsNeedingApproval` is 1, and `host.approval` is `approved` when approved through the command.
  - `testTestConnectionRefusesUnapprovedHost`: against `TestSshServer`, `ok` is false, the message is `notApproved`, and `connections()` is 0.
  - `testTestConnectionAfterApproval`: approve via `/api/lab/hosts/approve` with the shown hash, then test. `ok` is true, and the message lists the four steps.
  - `testApproveStaleHostConflicts`: the hash from before an address change gives 409.
  - `testHostTestRefusesFormValues`: `values: {address: "x"}` gives 400 `saveFirst`.
  - `testHostKeyMismatchShowsBothFingerprints`: the pin is another key and the host is approved. The message contains both `SHA256:` fingerprints and not the presented key's base64.
- [ ] **Step 2: Run them and check they fail.** Run: `./mvnw test -pl idm-test-runner -am -Dtest='LabControllerTest#testHost*+testTestConnection*+testApproveStaleHost*' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: FAIL.
- [ ] **Step 3: Implement.** Reuse the existing save, delete and secret paths for the new kind. Deleting a host that a command still uses is refused like other in-use systems, with the commands as the users.
- [ ] **Step 4: Run them and check they pass.** Run: `./mvnw test -pl idm-test-runner -am`. Expected: BUILD SUCCESS. The front end's tests must still pass with the new `host` template present; add it to the `TEMPLATES` test fixture in `src/test/labServer.ts` here if `tsc` requires it.
- [ ] **Step 5: Commit** `feat(lab): hosts as lab systems, tested only once approved`, with `ITF-75`.

### Task 8: Workbench host system (front end)

**Files:**
- Modify: `idm-test-runner/src/main/frontend/src/lab/types.ts`, `LabPanel.tsx`, `SystemForm.tsx`, `CommandPanel.tsx`, `labState.ts` if needed, `src/i18n/en.json`, `src/i18n/es.json`, `src/test/labServer.ts`
- Create: `idm-test-runner/src/main/frontend/src/lab/HostApproval.tsx`
- Test: `idm-test-runner/src/main/frontend/src/lab/LabPanel.test.tsx`, `CommandPanel.test.tsx`

**Interfaces:**
- Consumes: the Task 7 JSON.
- Produces:
  - `LabSystem['kind']` includes `'host'`, and `LabSystem.host?: HostView`.
  - `LabCommand.host?: string`.

- [ ] **Step 1: Write the failing tests.**
  - `'+ add offers a host and builds its form from the template'`.
  - `'an unapproved host shows its address, user and fingerprint with Approve on this machine'`: clicking it posts `{name, hash}` to `/api/lab/hosts/approve`, using the hash shown.
  - `'Test connection on an unapproved host is disabled'`.
  - `'a host key mismatch shows both fingerprints'`: the test result message is rendered as sent.
  - `'saving a changed host says how many commands need approval again'`: the save answer has `commandsNeedingApproval: 2`, and the text says 2.
  - `CommandPanel`: `'a remote command shows its host'`.
- [ ] **Step 2: Run them and check they fail.** Run (from `idm-test-runner/src/main/frontend`, with the Maven Node on `PATH`): `npx vitest run src/lab`. Expected: the new tests FAIL.
- [ ] **Step 3: Implement.** The approval panel follows `CommandPanel`'s approve flow and wording style. The workbench never approves on its own.
- [ ] **Step 4: Run them and check they pass.** Run `npm test`, then `npm run build`. Expected: PASS, and the build and type check succeed.
- [ ] **Step 5: Commit** `feat(lab): host form, host approval and host shown on commands`, with `ITF-75`.

### Task 9: Docs and the runner distribution

**Files:**
- Modify: `docs/reference/configuration.md`, `docs/reference/writing-scenarios.md`, `docs/guides/workbench.md`, the runner guide that documents `idmtest commands` (find it with `grep -rl "commands approve" docs/guides docs/reference`), `docs/architecture/capabilities.md`, `idm-test-runner/pom.xml` (jlink modules, only if needed)

- [ ] **Step 1: Document.**
  - `idm.test.hosts` with the §4 example and rules.
  - The remote command rules, how to get the host key (`ssh-keyscan -t ed25519 <host>`), and `sudo -n`.
  - The login shell must be POSIX.
  - Stop and timeout behaviour, now also for local commands (Plan call 1).
  - Host approval and the save-first rule for Test connection.
  - The capability row.
- [ ] **Step 2: Verify the dist runtime.**
  - Run `./mvnw -Pdist package -pl idm-test-runner -am -DskipTests`.
  - Then run Surefire on the jlink runtime: `./mvnw test -pl idm-connector-exec -Dtest=RemoteRunnerTest -Djvm=<path to the dist runtime>/bin/java`. Find the path under `idm-test-runner/target`.
  - Expected: PASS. If a test fails with a missing class or algorithm, add the module it needs to the `--add-modules` list, ledger it, and rerun.
- [ ] **Step 3: Run the whole suite.** Run: `./mvnw test`. Expected: BUILD SUCCESS.
- [ ] **Step 4: Commit** `docs: registered commands over SSH`, with `ITF-75`. Stage the docs by name.
