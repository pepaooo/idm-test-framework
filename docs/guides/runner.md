# Running scenarios with `idmtest`

`idmtest` runs the framework's YAML scenarios from a folder you own, with no repository clone, no Maven
and no IDE. It produces the same results JSON and HTML report (English or Spanish) as the JUnit runners,
and its exit code makes it usable in CI. The design is in the
[end-user runner design](../specs/2026-10-15-end-user-runner-design.md) and
[ADR 0007](../architecture/decisions/0007-end-user-runner-and-local-workbench.md).

To write scenarios, see [Writing scenarios](../reference/writing-scenarios.md). To see every connection
setting, see the [Configuration guide](../reference/configuration.md).

To do all of this in a browser instead — create a workspace, edit scenarios, fill in the lab settings,
run and read the findings — start the workbench with `idmtest ui`: see
[The workbench](workbench.md).

## Install

Download the ZIP for your system, `idmtest-<version>-<os>-<arch>.zip` (macOS arm64 or x64, Windows x64,
Linux x64), and unzip it anywhere. The ZIP carries its own Java 25 runtime, so the machine needs no Java.

```
idmtest/
  bin/idmtest, bin/idmtest.cmd
  lib/idm-test-runner-<version>.jar
  lib/drivers/             extra JDBC drivers for every workspace
  runtime/                 the bundled Java 25
  README.md, LICENSE-THIRD-PARTY
```

Put `idmtest/bin` on your `PATH`, then check it:

```bash
idmtest --version
```

The ZIPs are built by the `Runner distribution - idmtest ZIPs` workflow (`.github/workflows/runner-dist.yml`), one job per
operating system, when a version tag is pushed or someone runs it from the Actions tab. To build the ZIP for your own machine:

```bash
./mvnw -Pdist package -pl idm-test-runner -am
```

See [Building the runner](../reference/running-tests.md#building-the-runner) for what the build produces,
the JDK it needs, and where to download the ZIPs that CI builds.

### macOS: first start

The launcher is not signed. Once, after unzipping, remove the quarantine flag macOS puts on downloaded
files. Run it in the folder that contains the unzipped `idmtest` folder:

```bash
xattr -dr com.apple.quarantine idmtest
```

### Windows: how to call it

Call `idmtest` without quotes, from a folder on `PATH` or by its path. If the path has spaces and needs
quotes, name the launcher with its extension:

```bash
"C:\My Tools\idmtest\bin\idmtest.cmd" --version
```

A quoted call without `.cmd` makes Windows report the wrong folder to the launcher, which then cannot
find its runtime.

### Your own Java

By default the launcher uses `runtime/` from the ZIP. To use a Java 25 or newer of your own, set
`IDM_TEST_JAVA_HOME` to its folder (the one that holds `bin/java` and `release`). `JAVA_HOME` is not read,
because it often points at an older JDK used by other tools. On Windows the value may be quoted.

```bash
export IDM_TEST_JAVA_HOME=~/.sdkman/candidates/java/25.0.3-zulu
idmtest --version
```

### The plain jar

Anyone with Java 25 can run the executable jar directly, with the same commands:

```bash
java -jar idm-test-runner-<version>.jar run --profile lab
```

To give the jar extra JDBC drivers, add `-Dloader.path=<folder with jars>` before `-jar`.

### Trust internal LDAPS and HTTPS certificates

Import the issuing CA certificate once, outside any workspace:

```bash
idmtest trust import /path/to/lab-ca.pem
```

If you have only the server hostname and port, use the interactive command instead:

```bash
idmtest trust import-server lab.example:636
```

It connects with direct TLS, displays the presented leaf certificate's subject, issuer,
validity, alternative names, and SHA-256 fingerprint, then asks before importing it.
Run it in an interactive terminal; piping `yes` into the command cannot approve an import.
This first connection does **not** authenticate the server. Compare the fingerprint with
one obtained through a trusted channel when possible. A confirmation alone cannot detect
an intercepted first connection. The command checks that the certificate is valid and
matches the hostname before offering to import it. It does not support STARTTLS or proxies.
If the leaf is renewed, repeat the command; older imported certificates stay trusted.
Import the issuing CA with `trust import` when you have its certificate and want trust to
survive leaf renewal.

`idmtest` stores it with a copy of the current Java runtime's public CAs at
`~/.idmtest/truststore.p12`. Every subsequent `idmtest run` and `idmtest ui` uses this
per-user store automatically. Import another CA with the same command. A PEM file containing
multiple certificates imports each one; DER certificates also work. The command prints each
certificate's subject and SHA-256 fingerprint.

After replacing the bundled Java runtime or changing `IDM_TEST_JAVA_HOME`, refresh the public
CAs while preserving certificates you imported:

```bash
idmtest trust refresh
```

An explicit JVM `javax.net.ssl.trustStore` property takes precedence over this automatic
selection. If the per-user store is corrupt or unreadable, `idmtest` stops with recovery
instructions rather than connecting with different trust settings.

## Create a workspace

A workspace is the folder that holds your scenarios, settings and results. Create one:

```bash
idmtest init my-tests
```

`init` prints `created <file>` for each file it writes, and `skipped <file> (already exists)` for each one
it leaves alone; it never overwrites. It ends with `workspace ready: <dir>`. Without a folder name it
uses the current folder.

```
my-tests/
  scenarios/                 your scenarios: *.yaml and *.yml, sub-folders allowed
  config/application-lab.yml connection settings for the "lab" profile (every key commented out)
  secrets.env.example        the passwords the example settings refer to
  drivers/README.md          where extra JDBC drivers go
  functions/README.md        where your own JavaScript functions go (see User functions)
  .gitignore                 lists secrets.env, reports/ and drivers/*.jar
  README.md
```

`scenarios/example.yaml` creates a user in the directory, checks it and cleans up. A scenario's name is its
path under `scenarios/`, with `/` separators (`users/create.yaml`), and scenarios run sorted by that name.

Every command works on the current folder, or on another one with `--workspace <dir>`. A folder without
a `scenarios/` folder is not a workspace. A path with spaces is fine.

## Connect to your lab

The connection settings are the framework's usual `idm.test.*` keys, in one file per environment:
`config/application-<profile>.yml`. The profile name is yours: `lab`, `dev`, `uat`. Edit
`config/application-lab.yml`: for each system you use, replace the placeholder values and remove the
`# ` in front of its lines. The rest of the keys are described in the
[Configuration guide](../reference/configuration.md).

```yaml
idm:
  test:
    ldap:
      url: ldap://directory.example.com:389
      base-dn: o=data
      user-dn: cn=admin,o=data
      password: ${IDM_TEST_LDAP_PASSWORD}
```

Settings that every profile shares can go in an optional `config/application.yml`.

Never write a password in these files. Refer to it as `${NAME}` and keep the value in `secrets.env`, in
the workspace folder. Copy the example and fill it in:

```bash
cp secrets.env.example secrets.env
```

```
# One KEY=VALUE per line; '#' starts a comment; blank lines are fine.
IDM_TEST_LDAP_PASSWORD=the-real-password
```

`secrets.env` must be UTF-8. The key is used exactly as written, and everything after the first `=` is the
value, so a value may contain `=`.

Secret values are masked as `****` on the console, in `run.log`, in `results.json` and in `report.html`.
A secret value is each `secrets.env` value (and the environment variable that overrides it, the value the
run actually uses), and the value of every environment variable whose name contains `password`, `passwd`,
`pwd`, `secret`, `token`, `authorization`, `credential`, `apikey`, `api_key`, `api-key` or `cookie`, in
any case (except `PWD` and `OLDPWD`, which hold folders). Use real passwords: a value shorter than 4
characters is not masked.

Never commit `secrets.env`. `init` puts it, and `reports/`, in `.gitignore`, and `run` warns when Git
tracks it (see Troubleshooting).

When the same setting is given in several places, the first of these wins:

1. command-line options (`--profile`, `--locale`)
2. real environment variables
3. `secrets.env`
4. `config/application-<profile>.yml`
5. `config/application.yml`
6. the runner's built-in defaults (timeouts and pool sizes; no URLs and no credentials)

So an environment variable overrides `secrets.env`, which is how a CI job supplies its own passwords. A
setting that no layer gives stays missing, and `run` reports it before any scenario runs.

Settings come only from these layers. An `application.yml` or a `config/` folder in the folder you run
`idmtest` from is never read: `--workspace <dir>` uses that workspace's settings and no other's.

The language of the console and the report is, in the same first-wins order: `--locale`, the environment
variable `IDM_TEST_LOCALE`, `-Didm.test.locale`, the profile's `idm.test.report.locale`, then English.

During a run, the masked `run.log` is the only log output (the console shows it too with `--verbose`).
`logging.file.*` and `logging.config` in workspace settings are ignored, so no settings file can send the
log, or a secret in it, somewhere unmasked.

A profile name may not contain `/`, `\` or `..`.

## Validate and run

```bash
idmtest validate
```

`validate` checks every scenario (YAML shape, step names and parameters, expressions) and connects to
nothing. It prints `✔ <name>` or `✖ <name> — <problem>` for each scenario (`[OK]` and `[FAIL]` when the
console encoding cannot show `✔` and `✖`, as on a Windows console) and a summary:
`<n> scenarios: <v> valid, <i> invalid`.

A scenario file can be a group of test cases (see [Test groups](../guides/scenario-authoring.md#test-groups-several-test-cases-in-one-file)). `validate` then lists one line per test case, and the counts are per test case. With `--scenario`, it lists only the problems of the selected test cases. A problem of the whole file, such as a YAML error, is listed once and counts as one failed test.

```bash
idmtest validate --scenario 'users/*' --locale es --profile lab
```

With `--profile`, `validate` also checks that the profile's settings file exists.

```bash
idmtest run --profile lab
```

`run` needs `--profile`. It checks the scenarios, checks that a JDBC driver exists for every database they
use, refuses a run that would test nothing real (a missing or placeholder URL or credential), and then
runs the scenarios in name order:

```
✔ users/create.yaml  2.1 s
✖ users/disable.yaml  5.3 s — <what failed, in the run's language> · finding
2 tests: 1 passed, 1 failed · report: reports/20261016-093012-lab/report.html
```

A failed scenario ends with `· finding` when the lab answered, just not as the scenario expects, and
with `· setup problem` when a system could not be reached, refused the credentials, or the scenario or
settings need fixing. The [workbench guide](workbench.md#read-the-result-findings-and-setup-problems)
gives the rule.

An invalid scenario file counts as a failed scenario, and the others still run.

A group file (several test cases in one file) prints one line per test case, named `file › case`,
and the totals count test cases, not files:

```
✔ users/appa.yaml › create - success  2.1 s
✖ users/appa.yaml › modify - department  5.3 s — <what failed> · finding
2 tests: 1 passed, 1 failed · report: reports/20261016-093012-lab/report.html
```

A problem in one test case fails that case only; the other cases of the file still run. A problem in
the whole file (a YAML error, a broken group structure) is one failed test.

| Option | Meaning |
|---|---|
| `--workspace <dir>` | the workspace folder (default: the current folder) |
| `--profile <name>` | the settings profile: `config/application-<name>.yml` |
| `--scenario <glob>` | only scenarios whose name matches; `file-glob#case-glob` selects test cases of a group |
| `--locale <en\|es>` | the language of messages and reports |
| `--verbose` | `run`: also show the framework log on the console, and stack traces for start-up errors |
| `--yes` | `commands approve`, `functions approve`: approve without asking |
| `--help`, `-h` | the usage text |
| `--version` | the version |

`--scenario` takes a glob matched against the scenario's path, with or without the extension.
Quote it, so your shell does not expand it:

```bash
idmtest run --profile lab --scenario 'users/*'
idmtest run --profile lab --scenario 'roles.grant-v2'
```

To run test cases of a group, add `#` and a glob matched against the case name:

```bash
idmtest run --profile lab --scenario 'users/appa#modify*'
idmtest run --profile lab --scenario 'users/appa#create - success'
```

The part after the first unescaped `#` is a glob over the case name as plain text: case-sensitive,
`*` and `?` match any character (including `/`), and `[...]`, `[!...]`, `{a,b}` and `\` escapes work.
Without `#`, every case of the matching files runs. A pattern that matches no test case ends the run
with exit code 2, so a typo never passes by running nothing. A single-test file has no case name, so
a pattern with a case part matches nothing in it. The checks before the run (drivers, placeholders)
look only at the selected test cases. Quote the pattern: a shell treats an unquoted `#` as the start
of a comment.

**Compatibility:** a `#` in `--scenario` now separates the file from the test case; before test groups
it was an ordinary character of the file glob. A scenario file's path may not contain `#`: such a file
is reported as invalid. Rename it. Until you do, the workbench's run panel lists it split at its last
`#`, as if it were a test case: `a#b.yaml` appears as `a › b.yaml`.

Exit codes:

| Code | Meaning |
|---|---|
| `0` | every selected scenario or test case passed (or validated) |
| `1` | at least one scenario or test case failed or did not validate |
| `2` | the run could not start: bad option, not a workspace, missing profile, unsupported locale, malformed `secrets.env`, missing driver, a refusal from the checks, no matching scenario. For `idmtest report`: bad arguments, a missing or unreadable `results.json`, a refused overwrite, or an unexpected failure while rendering |

## Registered commands

Scenarios can run commands the settings register under `idm.test.commands` (`dxcmd` to start a
driver, a site script), with the `exec.run` and `exec.verify` steps; the
[configuration reference](../reference/configuration.md#registered-commands) describes a definition.
Because a workspace's settings come through Git, a command runs only once **you have approved its
exact definition on this machine**. Until then `idmtest run` refuses the run before any step, exit
code `2`, naming the commands:

```
Scenarios run commands that are not approved on this machine, or whose definition changed since: [driver-state]. Review them and run idmtest commands approve --profile <profile>, or approve them in the workbench's lab panel.
```

```bash
idmtest commands list --profile lab
```

`list` shows each command of the profile as it will run, and changes nothing: the executable, every
argument (a secret as its `${NAME}`, never its value), each parameter with its pattern, the names of
the environment variables it sets, the working folder, the timeout, the output cap and the exit codes,
and whether it is approved, changed since its approval, or new. A command that runs on a host also
shows the host: its name, address and port, user, the pinned key's type and SHA-256 fingerprint, and
the credential by reference (`password ${IDM_SSH_PASSWORD}`). Compare the fingerprint with the server
before you approve.

```bash
idmtest commands approve --profile lab
```

`approve` shows the same and asks `y/N` for each new or changed command (`s`/`sí` also mean yes).
Name commands to approve only those: `idmtest commands approve --profile lab driver-state`. `--yes`
approves without asking, for a pipeline whose operator has reviewed the definitions; it is accepted
only with `approve`. Approving a command that runs on a host also approves that host, which the
workbench's **Test connection** needs.

```bash
idmtest commands revoke --profile lab driver-state
```

`revoke` removes approvals (all of the profile's, without names). Approvals are kept in
`~/.idmtest/command-approvals.json`, per workspace folder, profile and command, so they are yours and
this machine's: a colleague who pulls the same workspace approves on their own machine. An approval
lasts until the definition changes, or, for a command on a host, until the host's settings change;
rotating a secret in `secrets.env` does not ask again. **Stop** in the workbench ends a running
command at once, here or on its host.

## User functions

A workspace may hold its own JavaScript functions in `functions/` (`*.js`, sub-folders allowed) and the
JARs they use in `functions/lib/`. Scenarios call them from `js:{ }` and with the `function.call` step
([authoring guide](scenario-authoring.md#user-functions)). A function that only computes needs no
approval. A function that uses Java, or any `function.call`, runs only once **you have approved the
library, exactly as it is now, on this machine** (ADR 0011). Until then `idmtest run` refuses a run whose
scenarios contain `function.call`, before any step, with exit code `2`:

```
Scenarios call user functions, but the function library (<hash>) is not approved on this machine, or its files changed since. Review the library and run idmtest functions approve --profile <profile>, or approve it in the workbench's lab panel.
```

```bash
idmtest functions list --profile lab
```

`list` (also the default) shows what one approval covers, and changes nothing: the files and the JARs
with their sizes, the Java classes allowed (`idm.test.functions.java-classes`), the settings
(`idm.test.functions.settings`) as written, a secret as its `${NAME}`, and the library's hash with
whether it is approved.

```bash
idmtest functions approve --profile lab
```

`approve` shows the same and asks `y/N`. `--yes` approves without asking, for a pipeline whose operator
has reviewed the library; it is accepted only with `approve`. `idmtest functions revoke --profile lab`
removes the approval.

The hash covers the `.js` files, the JARs, the allow-list and the settings as written. A change to any
of them, or to a file in `functions/`, needs a new approval; rotating a secret in `secrets.env` does not.
Approvals are kept in `~/.idmtest/function-approvals.json`, per workspace folder and profile, so they are
yours and this machine's. A JAR is read once at the start of a run, so a JAR changed during a run does
not take effect. A JAR whose manifest has a `Class-Path` attribute is refused: put every JAR it needs in
`functions/lib/`.

## The workbench

```bash
idmtest ui
```

`ui` starts the local workbench on `127.0.0.1` and opens the browser: the same workspace, settings,
checks and reports as `run`, in one screen. It takes `--workspace <dir>`, `--port <n>` and
`--locale en|es`; Ctrl+C stops it. See [The workbench](workbench.md).

## Results

Every run writes its own folder, `reports/<run-id>/`, where `<run-id>` is `yyyyMMdd-HHmmss-<profile>`:

| File | Content |
|---|---|
| `report.html` | the report: open it in a browser |
| `results.json` | the structured results |
| `run.json` | the runner kind, start time, profiles, filter, sanitised endpoints and language (not the user): what `idmtest report` reads for the PDF header |
| `run.log` | the framework log, with secret values masked, and the JDBC driver jars that were loaded |

`results.json` and `report.html` are rewritten after each scenario, so a run that stops half-way still
leaves a readable report of the scenarios that ran.

## PDF evidence reports

A run writes no PDF. Make one from a finished run folder when you need a file to attach to a ticket or
hand to an auditor:

```
idmtest report reports/20261105-101500-lab --pdf summary
idmtest report reports/20261105-101500-lab --pdf detailed --out evidence.pdf --locale es
```

| Option | Meaning |
|---|---|
| `<run-folder>` | a `reports/<run-id>/` folder that has a `results.json` |
| `--pdf summary\|detailed` | required. `summary` is the header, the totals and one line per scenario. `detailed` adds every step, its evidence (HTTP and SOAP exchanges, SQL and rows, LDAP entries) and the cleanup, each scenario starting on a new page |
| `--out <file>` | where to write it. The default is `<run-folder>/<run-id>-summary.pdf` or `<run-id>-detailed.pdf` |
| `--locale en\|es` | the language of the PDF. Without it the run's own language (from `run.json`) is used, else English |

`report` reads no settings or secrets and contacts nothing. Values are masked exactly as in
`report.html`. A run from before `run.json` existed still works: the header fields it lacks read "Not
recorded". It overwrites a file only if that file is a PDF `idmtest` wrote earlier; any other existing
file is left alone and named in the error. On POSIX systems the PDF is written readable by its owner only (0600). Exit code 0
means written. Exit code 2 covers bad arguments, a missing or unreadable `results.json`, a refused
overwrite and an unexpected failure while rendering. `reports/` is already in the `.gitignore` that `init` writes, so PDFs
written there stay out of Git.

## Other databases

PostgreSQL, Oracle (`ojdbc11`) and SQL Server (`mssql-jdbc`) drivers are included. A jar in `drivers/`
never replaces one of these; for those databases the included driver is used, and `run.log` says so.
For any other database (MySQL, DB2, ...), put its driver jar in one of two places:

- `<workspace>/drivers/`, for that workspace only
- `<install>/lib/drivers/`, for every workspace

```bash
cp mysql-connector-j-9.0.0.jar my-tests/drivers/
```

Then name the database as usual under `idm.test.databases` with its `jdbc-url`.

Driver jars in `<workspace>/drivers/` are per tester: each tester copies in their own, and they are not
committed. A driver runs its code on every run (and on **Test connection** in the workbench), so a
committed one would run on every tester's machine after a pull, chosen by nobody there. The `.gitignore`
that `init` writes lists `drivers/*.jar`, and a jar that Git tracks is not loaded: the run warns, names
the jar and goes on without it. A workspace created before this rule needs the line `drivers/*.jar`
added to its `.gitignore` by hand (`init` never overwrites a file). The check asks the `git` command: when
`git` is not on the `PATH` (Git used only through a desktop client) or Git refuses the folder, nothing
is skipped and no warning is shown, so the `.gitignore` line is what keeps drivers out of commits.

## Troubleshooting

Each message below stops the run with exit code 2. `<...>` stands for your value.

| Message | What to do |
|---|---|
| `not a workspace: <dir> has no scenarios/ folder (run 'idmtest init <dir>' to create one)` | You are in the wrong folder. Go to the workspace, pass `--workspace <dir>`, or run `idmtest init <dir>`. |
| `no settings for profile '<p>': config/application-<p>.yml not found` | Create the file in the workspace's `config/` folder, or check the spelling of `--profile`. |
| `run needs --profile <name>` | Add `--profile <name>` to `run`. |
| `profile name '<p>' may not contain '/', '\' or '..'` | Use a plain name such as `lab`. |
| `secrets.env line <n> is not KEY=VALUE` | Fix line `<n>`: `KEY=VALUE`, a `#` comment or a blank line. The line's content is never printed. |
| `secrets.env is not UTF-8 text; save it as UTF-8` | Re-save the file as UTF-8 in your editor. |
| `secrets.env is not a file` | Something other than a file is named `secrets.env`; remove it. |
| `no scenario matches '<glob>'` | The glob matches no scenario, or, with `#case`, no test case. The file part is compared with the path under `scenarios/`, such as `users/create`; the case part with the case name. |
| `unsupported report locale '<x>'; supported: en, es` | Use `en` or `es` in `--locale`, `IDM_TEST_LOCALE` or `idm.test.report.locale`. |
| `no JDBC driver for '<url>' (database '<name>'); put the driver jar in <workspace>/drivers/` | Put that database's driver jar in `<workspace>/drivers/` or `<install>/lib/drivers/`. |
| `the run could not start: <reason>` | The settings could not be loaded; the reason names the problem. Add `--verbose` for the stack trace. |
| `IDM_TEST_JAVA_HOME points to Java <n> (<path>); idmtest needs Java 25 or newer` | Point `IDM_TEST_JAVA_HOME` at a Java 25 or newer, or unset it to use the bundled runtime. |
| `IDM_TEST_JAVA_HOME points to <path>, which is not a Java installation; idmtest needs Java 25 or newer` | The folder must hold `bin/java` and a `release` file. |
| `the bundled Java runtime in <path> is missing or broken; reinstall idmtest or set IDM_TEST_JAVA_HOME to a Java 25+` | The ZIP's `runtime/` folder is damaged: unzip `idmtest` again, or point `IDM_TEST_JAVA_HOME` at your own Java 25 or newer. |

Refusals from the checks before a run name the setting to change, for example `<setting> is not set. Set
<variable> or activate a profile that defines it.`, or that the settings are still the placeholder values.
They also tell you when the embedded `test` profile is active, which would test nothing real:
`Active profiles [test] include 'test', the embedded test configuration. Run with --profile set to the
profile that names your real environment, for example --profile lab.`

These messages do not stop the run:

| Message | What to do |
|---|---|
| `secrets.env is tracked by Git; remove it with 'git rm --cached secrets.env'` | Run that command, then commit. Change any password that was already committed. |
| `drivers/<name>.jar is tracked by Git and was not loaded; remove it with 'git rm --cached drivers/<name>.jar'` | Run that command, add `drivers/*.jar` to `.gitignore`, commit, and run again. Each tester keeps their own driver jars (see Other databases). |
