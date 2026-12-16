# Configuration Guide

This document explains how to configure the IdM Test Framework for your environment.

## Configuration File Location

The Maven/JUnit scenarios use these files in `idm-test-scenarios/src/test/resources/`:

| File | Purpose |
|---|---|
| `application.yml` | Shared defaults and `spring.profiles.active: ${IDM_TEST_PROFILE:default}` |
| `application-dev.yml` | Generic development overrides |
| `application-test.yml` | Embedded/CI overrides |
| `application-prod.yml` | Production-like overrides |
| `application-local.yml.example` | Template for a personal lab profile |
| `application-local.yml` | Your own lab connections; ignored by Git |

Spring loads the shared file for every profile, then the matching `application-<profile>.yml`.
Only keys in that profile file override the shared values. Keep a profile's settings in its own
file: a `---` document with `spring.config.activate.on-profile` in `application.yml` would create
a second source for the same profile and make precedence harder to review.

## Configuration Structure

```yaml
idm:
  test:
    ldap:          # eDirectory / LDAP configuration
    databases:     # Multiple database connections
    soap:          # SOAP service (Role Service, Resource Service)
    rest:          # REST API endpoints
    executor:      # Test execution settings
```

## Environment-Specific Configuration

The framework supports multiple profiles:

- **default** - Shared local/placeholder values; the embedded suite selects `test`
- **dev** - Development environment with real services
- **test** - CI/CD test environment (uses H2, WireMock)
- **prod** - Production-like integration environment
- **local** - Your own lab connections, inherited from shared defaults

Select a profile for the real-environment scenario runner:
```bash
export IDM_TEST_PROFILE=dev
./mvnw -pl idm-test-scenarios -am test -Dtest=RealEnvironmentScenarios -Dsurefire.failIfNoSpecifiedTests=false
```

Or pass the Spring profile in your Maven command:
```bash
./mvnw -pl idm-test-scenarios -am test -Dtest=RealEnvironmentScenarios -Dsurefire.failIfNoSpecifiedTests=false -Dspring.profiles.active=dev
```

For a personal lab, copy `application-local.yml.example` to `application-local.yml`, set only the
connections your scenarios use, and run with `IDM_TEST_PROFILE=local`. This `local` file inherits
shared timeouts, logging, OAuth clients, and other undeclared settings; it does not inherit the
`dev` profile. Store passwords in environment variables, not in the file.

An overridden profile value still honors the same variables as the shared file. For example,
`application-dev.yml` has `url: ${IDM_LDAP_URL:ldap://dev-edirectory.company.com:389}`: with
`IDM_LDAP_URL` unset, it uses the development fallback; with it set, the variable wins. The same
pattern applies to `test` and `prod`, including `SAP_DB_URL`, `IDM_SOAP_URL`, and REST URLs.
Spring's direct property variable `IDM_TEST_LDAP_URL` also works and takes precedence over a YAML
placeholder. The `test` profile keeps its embedded defaults when no variables are set.

For configuration outside the repository, place `application-local.yml` in an external folder and
add that folder to Spring's search path, for example:

```bash
IDM_TEST_PROFILE=local ./mvnw -pl idm-test-scenarios -am test \
  -Dtest=RealEnvironmentScenarios -Dsurefire.failIfNoSpecifiedTests=false \
  -Dspring.config.additional-location=optional:file:/path/to/private-config/
```

The directory path ends in `/`. Spring loads its `application-local.yml` after the classpath files,
so the external profile file wins for duplicate keys. Alternatively, put this in your ignored
`application-local.yml` to import a single external file:

```yaml
spring:
  config:
    import: optional:file:/path/to/private-lab.yml
```

The imported file wins over the file that declares the import. Keep external files with secrets
outside version control. See [Spring Boot external configuration](https://docs.spring.io/spring-boot/reference/features/external-config.html).

## Workspace configuration (runner and frontend workbench)

The `idmtest` runner and frontend workbench ([guide](../guides/runner.md)) read settings from the
selected workspace's `config/` folder, not the Maven/JUnit scenario files above. A repository
`application-local.yml` does not automatically appear in the workbench. The workspace uses the
same `idm.test.*` keys:

- `config/application-<profile>.yml`: one file per environment, chosen with `--profile <profile>`
  (required for `run`; a profile name may not contain `/`, `\` or `..`)
- `config/application.yml`: optional, shared by every profile
- `secrets.env`: optional `KEY=VALUE` lines in UTF-8 (`#` comments and blank lines allowed), referenced from
  the YAML as `${KEY}`; never commit it
- `drivers/`: optional JDBC driver jars for databases other than PostgreSQL, Oracle and SQL Server, which are
  built in and never replaced by a jar here; `<install>/lib/drivers/` serves every workspace

When a setting is given in several places, the first of these wins:

1. command-line options (`--profile`, `--locale`, which sets `idm.test.report.locale`)
2. real environment variables
3. `secrets.env`
4. `config/application-<profile>.yml`
5. `config/application.yml`
6. the runner's built-in defaults (timeouts and pool sizes; no lab URLs or credentials)

Settings come only from the workspace's `config/` folder and the built-in defaults (the runner sets
`spring.config.location=optional:classpath:/,optional:file:<workspace>/config/`): an `application.yml` or
`config/` folder in the current folder is never read, so `--workspace` never mixes in another workspace's
settings.

The report language follows the order under [Report language](#report-language) with `--locale` first.
During a run the masked `run.log` is the only log output, so `logging.file.*` and `logging.config` are
ignored. The console, `run.log`, `results.json` and `report.html` mask the `secrets.env` values, the
environment variables that override them, and every environment variable whose name looks secret (the
same name rule as the report's parameter masking; `PWD` and `OLDPWD` excepted). Secret values shorter
than 4 characters are not masked, so use real passwords.

### Connection labels

Every connection block (`ldap`, each entry of `directories`, `databases`, `rest` and `files`, and `soap`) may have an
optional `label:`, the name the workbench's lab panel shows for it, such as `label: SAP database`. A label is
set per profile: a profile without one shows the connection's usual name ("Database sap"), and a label in
`config/application.yml` applies to every profile until a profile file sets its own. The label is never
used to connect and never changes what scenarios name: steps keep using the connection's key (`database: sap`).

## Sensitive Data Management

**NEVER commit passwords or secrets to version control!**

Use environment variables for sensitive data:

```yaml
idm:
  test:
    ldap:
      password: ${IDM_LDAP_PASSWORD:default-for-local-dev}
```

Set environment variables:

### Windows
```cmd
set IDM_LDAP_PASSWORD=your-password
set SAP_CLIENT_SECRET=your-secret
```

### Linux/Mac
```bash
export IDM_LDAP_PASSWORD=your-password
export SAP_CLIENT_SECRET=your-secret
```

### CI/CD
Configure secrets in your CI/CD platform (GitHub Actions, GitLab CI, Jenkins, etc.)

## Configuration by Connector

### LDAP Configuration

```yaml
idm:
  test:
    ldap:
      url: ldap://localhost:389
      base-dn: dc=company,dc=com
      user-dn: cn=admin,dc=company,dc=com
      password: ${IDM_LDAP_PASSWORD}
      pooled: true
      min-idle: 1
      max-active: 8
```

| Key | Default | Meaning |
|---|---|---|
| `type` | — | `active-directory` for Active Directory (ITF-33): passwords, `enabled:` and AD's login reasons in the `ldap.*` steps, referrals ignored. Leave it out for eDirectory, OpenLDAP and other directories |
| `url` | — | `ldap://host:389` or `ldaps://host:636`; on Active Directory, the Global Catalog is `ldaps://dc:3269` (or `ldap://dc:3268`), for reading only |
| `base-dn` | — | the base every `ldap.*` step's DN is relative to |
| `user-dn`, `password` | — | the bind account; both blank binds anonymously |
| `pooled` | `true` | pool connections (Spring LDAP `PooledContextSource`) |
| `min-idle` | `1` | idle connections kept open |
| `max-active` | `8` | connections in use at once |
| `max-total` | `8` | connections in total |
| `max-wait` | `-1` | milliseconds to wait for a free connection; `-1` waits indefinitely |

**Environment Variables:**
- `IDM_LDAP_URL` - LDAP server URL
- `IDM_LDAP_BASE_DN` - Base DN for searches
- `IDM_LDAP_USER_DN` - Admin user DN
- `IDM_LDAP_PASSWORD` - Admin password

#### Several directories

To check what IdM provisions into more than one directory, name each under
`idm.test.directories`, with the same keys as `idm.test.ldap`:

```yaml
idm:
  test:
    default-directory: edirectory      # used by ldap.* steps without directory:
    directories:
      edirectory:
        url: ldaps://edir.company.com:636
        base-dn: o=company
        user-dn: cn=admin,o=company
        password: ${EDIR_PASSWORD}
      ad:
        type: active-directory
        url: ldaps://dc01.company.com:636
        base-dn: dc=corp,dc=company,dc=com
        user-dn: CN=svc-idmtest,OU=Service,DC=corp,DC=company,DC=com
        password: ${AD_PASSWORD}
        pooled: false
```

- **The `idm.test.ldap` block above is the directory named `default`,** so existing
  configurations keep working. A `directories.default` entry replaces it (a warning is logged).
- **The default directory** is `default-directory` when set (it must name a configured
  directory, or startup fails), otherwise the only directory, otherwise `default`.
- **The directory `default` always exists** in the scenarios module, because the shipped
  `application.yml` always defines the `idm.test.ldap` block. Once you add named directories,
  set `default-directory` unless the old block is the directory your steps (and the Java tier)
  should use; otherwise steps without `directory:` go to the old block, not to "the only
  named directory".
- **Active Directory needs `type: active-directory`** for the steps to set passwords (`password:`),
  enable and disable accounts (`enabled:`) and read AD's login reasons. Such a directory needs an
  `ldaps://` URL whenever a scenario sends it a password or checks a login: AD accepts passwords only
  encrypted, and the runner refuses the run before anything connects otherwise. An unknown `type`
  fails startup, naming the directory. Referrals are ignored on such a directory, because following
  AD's referrals (`DomainDnsZones`, other domains) can stall on names the test machine can't resolve.
  See the [Active Directory guide](../guides/active-directory.md).
- **Name directories with lower-case letters and digits.** The environment-variable form
  (`IDM_TEST_DIRECTORIES_<NAME>_URL`) upper-cases the name and drops dashes, so other names
  cannot be set from environment variables reliably.
- **Nothing connects at startup:** a directory's connection opens when a step first uses it.
- **Scenarios choose** with `directory: <name>`; see the
  [authoring reference](writing-scenarios.md#ldap).
- **Environment variables** follow Spring's rules, for example
  `IDM_TEST_DIRECTORIES_AD_URL` and `IDM_TEST_DIRECTORIES_AD_PASSWORD`.

### Database Configuration

Configure multiple databases for testing provisioning to different systems:

```yaml
idm:
  test:
    databases:
      sap:
        jdbc-url: ${SAP_DB_URL:jdbc:postgresql://localhost:5432/sap}
        username: ${SAP_DB_USER}
        password: ${SAP_DB_PASSWORD}
        driver-class-name: org.postgresql.Driver
        max-pool-size: 5

      oracle-hr:
        jdbc-url: ${HR_DB_URL:jdbc:oracle:thin:@localhost:1521:HRDB}
        username: ${HR_DB_USER}
        password: ${HR_DB_PASSWORD}
        driver-class-name: oracle.jdbc.OracleDriver
        max-pool-size: 5
```

| Key | Default | Meaning |
|---|---|---|
| `jdbc-url`, `username`, `password` | — | the connection |
| `driver-class-name` | — | the JDBC driver class, for example `org.postgresql.Driver`; set it for every database |
| `max-pool-size` | `10` | connections at most (HikariCP) |
| `min-idle` | `2` | idle connections kept |
| `connection-timeout` | `30000` | milliseconds to wait for a connection |
| `idle-timeout` | `600000` | milliseconds before an idle connection closes |
| `max-lifetime` | `1800000` | milliseconds before a connection is replaced |

A database's pool opens the first time a step uses it (except the embedded `test-db`).

**Environment Variables per Database:**
- `<NAME>_DB_URL` - JDBC connection URL
- `<NAME>_DB_USER` - Database username
- `<NAME>_DB_PASSWORD` - Database password

**Supported Databases:**
- PostgreSQL
- Oracle
- SQL Server
- MySQL/MariaDB
- H2 (for testing)

### Delimited text folders

The [file steps](writing-scenarios.md#files-delimited-text) (`file.write`, `file.verify`,
`file.delete`) name a folder declared here, for example the input and output folders of a NetIQ
Delimited Text driver. A scenario never gives a path: it names the folder and a file inside it.

```yaml
idm:
  test:
    files:
      hr-in:                       # where the driver reads its input
        path: /mnt/idm/hr/in
        access: write
        temp-suffix: .idmtest-tmp  # match the driver's ignore pattern
      hr-out:                      # where the driver writes
        path: /mnt/idm/hr/out
        access: read
        delimiter: ";"
        encoding: ISO-8859-1
```

| Key | Default | Meaning |
|---|---|---|
| `path` | — | the folder on this machine: a local directory or a mounted share (NFS, SMB mounted by the OS). A relative path is relative to the working directory |
| `access` | `read` | what scenarios may do there: `read` (`file.verify`), `write` (`file.write`, `file.delete`) or `read-write` |
| `delimiter` | `,` | one character |
| `quote` | `"` | one character, different from the delimiter |
| `encoding` | `UTF-8` | the files' charset; a UTF-8 byte order mark is accepted on read and never written |
| `line-ending` | `CRLF` | `CRLF` or `LF`, for writing; reading accepts both |
| `header` | `true` | whether the first line is a header row; `file.verify` needs one |
| `temp-suffix` | `.idmtest-tmp` | `file.write` writes `<name><temp-suffix>` and then renames it in one atomic step, so a driver polling the folder never reads half a file; `file.verify` ignores files with this suffix. Set the driver to ignore the same suffix |
| `clock-skew` | `5s` | how much older than the scenario's start a file may look and still count for `file.verify`, because a share stamps files with the server's clock |
| `label` | — | the name the workbench shows (see [Connection labels](#connection-labels)) |

A step may override `delimiter`, `quote`, `encoding`, `line-ending` (as `lineEnding`) and `header`
for one call; it can never change `path`, `access`, `temp-suffix` or `clock-skew`. A share must
support an atomic rename; one that does not fails `file.write` as a setup problem.

Before a real run starts, the guards refuse it when a folder its scenarios use is not declared,
does not exist, or does not allow what they do there, as declared and as the operating system
allows. The guards create nothing in the folder. Messages, results and reports name the folder by
its key, never by its path. SFTP and SMB access by the framework itself are not supported yet:
mount the share first.

### Registered commands

The [command steps](writing-scenarios.md#commands-registered) (`exec.run`, `exec.verify`) run a
command registered here, by name: `dxcmd` to start a driver or read its state, a service restart, a
site script. A scenario never gives an executable or a command line; it names the command and passes
the parameters its definition declares. A command runs on this machine, without a shell, and **only
once its definition is approved on this machine** (see [Approving commands](#approving-commands)).
A command with `host:` runs on that host over SSH instead (see [Commands on a host](#commands-on-a-host-ssh)).

```yaml
idm:
  test:
    commands:
      driver-state:
        executable: /opt/novell/eDirectory/bin/dxcmd
        args: ["-user", "admin.sa.system", "-password", "${IDM_DXCMD_PASSWORD}",
               "-getstate", "{driver}"]
        params:
          driver: "[A-Za-z0-9 ._=,-]+"
        timeout: 30s
        exit-codes: [0]
        label: Driver state
```

| Key | Default | Meaning |
|---|---|---|
| `executable` | — (required) | an absolute path, or a name looked up on `PATH` when the process starts |
| `args` | `[]` | the arguments, in order, each passed as one argument. An argument that is exactly `{name}` is replaced by the parameter `name`; braces anywhere else are literal. `${NAME}` reads `secrets.env` or the environment, as in all settings |
| `params` | `{}` | each parameter a scenario may pass, with a Java regular expression its value must match **in full**. Every `{name}` in `args` must be declared here, and every declared name used |
| `env` | `{}` | extra environment variables for the process; values may use `${NAME}` |
| `working-dir` | the workspace folder | where the process starts; it must exist |
| `timeout` | `60s` | after this the process and every process it started are stopped, and the step fails as a setup problem. A run's **Stop** also ends a running command at once |
| `max-output` | `64KB` | bytes kept of stdout and of stderr each; the rest is read and counted, not kept |
| `exit-codes` | `[0]` | the exit codes `exec.run` treats as success |
| `encoding` | the platform's (UTF-8 on a host) | how stdout and stderr are decoded |
| `label` | — | the name the workbench shows |
| `host` | — | a host under `idm.test.hosts`: the command runs there over SSH |

A parameter value only ever fills an `args` entry that is exactly `{name}`, as one argument: it never
reaches the executable, `env`, `working-dir`, a `${…}` reference or a secret. There is no shell: pipes,
redirection, wildcards, `&&` and `%VAR%` / `$VAR` arrive as plain text. For those, register a script
that does them.

Standard input is closed, so a command that asks a question gets end of file instead of waiting.

**Arguments are visible to other users of the machine.** While a command runs, the operating system
shows its full command line in the process list (`ps`, Task Manager), including an argument that
came from `secrets.env`. Masking covers results, reports and logs, not the process list. Where the
tool allows it, pass a secret in an `env` variable or a password file instead of an argument.

**Windows.** A batch file (`.cmd`, `.bat`) is refused: Windows would run it through `cmd.exe`, which
reads the arguments again as a command line. Register the program itself, or
`powershell.exe -NoProfile -File <script>.ps1`. An argument or parameter value that contains a double
quote (`"`) is refused, because Windows programs split such an argument differently from what was
written. A Java program started on Windows receives its arguments in the system's ANSI code page, so
characters outside it arrive as `?`; set the program's own option for UTF-8 where it has one.

#### Commands on a host (SSH)

Most IdM checks need a command on the IdM or eDirectory server itself. Declare the server once under
`idm.test.hosts` and give a command `host:`; scenarios do not change (ADR 0009).

```yaml
idm:
  test:
    hosts:
      idm-server:
        label: IdM engine (lab)
        address: idm.lab.example.org
        port: 22                                   # optional
        user: idmtest
        host-key: "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA..."
        password: ${IDM_SSH_PASSWORD}              # or private-key-file (+ private-key-passphrase)
        connect-timeout: 10s                       # optional
    commands:
      driver-state:
        host: idm-server
        executable: /opt/novell/eDirectory/bin/dxcmd
        args: ["-user", "admin.sa.system", "-password", "${IDM_DXCMD_PASSWORD}", "-getstate", "{driver}"]
        params:
          driver: "[A-Za-z0-9 ._=,-]+"
        timeout: 30s
```

| Host key | Meaning |
|---|---|
| `address`, `user` | required; written literally, never as `${…}` |
| `port` | default `22`; literal |
| `host-key` | required: the server's public key in one line, as `ssh-keyscan -t ed25519 <address>` prints it (`ssh-ed25519`, `ecdsa-sha2-nistp256/384/521` or `ssh-rsa`); literal. Compare its fingerprint with the server (`ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`) before you save it |
| `password` | exactly one `${NAME}` reference to `secrets.env` or the environment; a literal is refused |
| `private-key-file` | instead of `password`: an OpenSSH or PEM private key file; a `${NAME}` or a path. A PuTTY `.ppk` is refused: convert it with `puttygen <file> -O private-openssh -o <new file>` |
| `private-key-passphrase` | the key's passphrase, as one `${NAME}` |
| `connect-timeout` | default `10s`, for connecting and for logging in; literal |
| `label` | the name the workbench shows |

- **The key is pinned.** A server that presents another key is refused, naming both SHA-256
  fingerprints; no key is ever trusted on first use. An RSA key is checked only with SHA-2 signatures
  (any OpenSSH since 2016).
- **What was approved is what connects.** An environment variable, a `secrets.env` line or a
  command-line option that changes a host field is refused, naming the variable; only the
  `${NAME}` references of the password and passphrase are read from them.
- **The remote command.** The `executable` must be an absolute path; `env` and `working-dir` are
  refused (use the program's own options, or a site script). Each argument is quoted for POSIX `sh`, so
  a value is always one argument and never shell syntax. Before the first command of a run, a check
  proves the user's login shell reads that quoting: a user whose login shell is `csh`, `fish` or a
  restricted shell is refused. The command runs as `timeout -k 5 <seconds> …`, so the host needs
  coreutils' `timeout`; without it the host is refused.
- **Timeout and Stop.** The remote `timeout` ends the command even if the connection drops. Ten
  seconds after the timeout, or at once when the run is stopped, a second connection ends the remote
  process group. If that second connection fails, the step says the command may keep running there
  until its own timeout.
- **Root.** There is no sudo password: register `sudo` with `-n` as the executable, and give the user
  a passwordless sudo rule for exactly that command on the server.
- **Linux only.** Windows servers are not supported. Each command run opens its own SSH connection.

#### Approving commands

A workspace's settings are shared through Git, so a pulled commit can add a command and a scenario
that runs it together. The decision to run a definition is therefore made on each machine, by the
person who runs it (ADR 0008):

- **Approvals** are kept in `~/.idmtest/command-approvals.json`, per workspace folder, profile and
  command name, as a SHA-256 of the definition as written. A `${NAME}` counts by its name, so rotating
  a secret does not ask again; changing anything else in the definition does. For a command on a host
  the hash also covers the host as written (its address, port, user, pinned key, connect timeout and
  credential references, not its label), so a changed host needs its commands approved again.
- **Hosts are approved too.** The workbench's **Test connection** logs in to a host only once it is
  approved on this machine. Approving a command that runs on a host also approves the host.
- A run whose scenarios use a command that is not registered, never approved here, or changed since
  its approval is refused before any step runs, naming the commands and how to approve them.
- **`idmtest commands approve --profile <p>`** shows each definition as it will run and asks y/N for
  each new or changed one; the [runner guide](../guides/runner.md#registered-commands) has the details.
  In the workbench, each command's entry in the lab panel has **Approve on this machine**.

The JUnit runners in `idm-test-scenarios` keep no approvals file: `RealEnvironmentScenarios` refuses
every command, and the embedded suite and `ContainerScenarios` approve only their own harmless
`java-version` command.

### SOAP Configuration

For NetIQ Identity Manager SOAP services (Role Service, Resource Service):

```yaml
idm:
  test:
    soap:
      url: ${IDM_SOAP_URL:https://idm.company.com:8543/IDMProv/role/service}
      resource-url: https://idm.company.com:8543/IDMProv/resource/service
      username: ${IDM_SOAP_USER}
      password: ${IDM_SOAP_PASSWORD}
      connection-timeout: 10000
      read-timeout: 30000
```

| Key | Used by | Meaning |
|---|---|---|
| `url` | `roles.grant`, `roles.revoke` | the Role service endpoint; without it, those steps fail without calling anything |
| `resource-url` | `resources.grant`, `resources.revoke` | the Resource service endpoint; without it, those steps fail without calling anything |
| `username`, `password` | both services | HTTP Basic credentials; set both, or neither for an unauthenticated endpoint (only one fails at startup) |
| `connection-timeout`, `read-timeout` | both services | milliseconds to connect, and to wait for data from the service (defaults 10 000 and 30 000); must be positive, or startup fails. A call that exceeds them fails its step. For SOAP, `read-timeout` limits each wait for the next data, not the whole call |

**Environment Variables:**
- `IDM_SOAP_URL` - Role service endpoint
- `IDM_TEST_SOAP_RESOURCE_URL` - Resource service endpoint (Spring's naming; the shipped
  `application.yml` has no placeholder for it)
- `IDM_SOAP_USER` - Service username
- `IDM_SOAP_PASSWORD` - Service password

### REST API Configuration

Configure multiple REST APIs (IdM, SAP, Workday, ServiceNow, etc.):

```yaml
idm:
  test:
    rest:
      idm:
        base-url: ${IDM_REST_URL:https://idm.company.com:8543/IDMProv}
        username: ${IDM_REST_USER}
        password: ${IDM_REST_PASSWORD}
        connect-timeout: 10000
        read-timeout: 30000

      sap:
        base-url: ${SAP_REST_URL}
        use-oauth: true
        oauth-client-name: sap
        connect-timeout: 15000
        read-timeout: 45000
```

`connect-timeout` and `read-timeout` (milliseconds; defaults 10 000 and 30 000) apply to every
`rest.*` and `http.*` step on that target. `read-timeout` is the overall deadline for the response.
A request that exceeds it fails like an unreachable server (retried under `wait:`); a value that is
not positive fails the step at once, before anything is sent.

**Authentication.** `rest.request`, `rest.verify`, `http.request` and `http.verify` authenticate
with the target's settings, and nothing is written in the scenario:

| Target settings | Header sent |
|---|---|
| `use-oauth: true` and `oauth-client-name: <registration>` | `Authorization: Bearer <token>`, a client-credentials token from that `spring.security.oauth2.client.registration` entry, cached and renewed by Spring Security |
| `username` and `password` | `Authorization: Basic ...` |
| a `login:` block | `Authorization: <token-prefix> <token>`, the token a login request returned (see below) |
| neither | none |

Only one of `username`/`password`, or `use-oauth` naming an unknown registration, fails the step
before anything is sent. A step that sets its own `Authorization` header sends exactly that. In
`application.yml`, `idm` uses basic authentication and `sap`, `workday` and `servicenow` use OAuth2.

**Basic Auth Environment Variables:**
- `<API>_REST_URL` - REST API base URL
- `<API>_REST_USER` - Username (if using basic auth)
- `<API>_REST_PASSWORD` - Password (if using basic auth)

**OAuth2 Configuration:**

For APIs using OAuth2, configure under `spring.security.oauth2.client`:

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          sap:
            client-id: ${SAP_CLIENT_ID}
            client-secret: ${SAP_CLIENT_SECRET}
            authorization-grant-type: client_credentials
            scope: api.read,api.write
        provider:
          sap:
            token-uri: ${SAP_TOKEN_URI}
```

**OAuth2 Environment Variables:**
- `<API>_CLIENT_ID` - OAuth2 client ID
- `<API>_CLIENT_SECRET` - OAuth2 client secret
- `<API>_TOKEN_URI` - Token endpoint URL

**Login-token APIs (ITF-78).** Some APIs are not OAuth2: you `POST` a username and password to a
login endpoint and get a token back, in a response header or in the JSON body, which every later
request carries. Give such a target a `login:` block:

```yaml
idm:
  test:
    rest:
      usermgmt:
        base-url: https://api.example.com/api
        login:
          path: /auth-server/login            # appended to base-url; required
          username: ${USERMGMT_USER}          # required
          password: ${USERMGMT_PASSWORD}      # required; keep it in secrets.env
          username-field: username            # JSON field names of the login body (these are the defaults)
          password-field: password
          token-from: header:Authorization    # default; or body:<dot.path>, e.g. body:data.accessToken
          token-prefix: Bearer                # added with a space unless the token already starts with it; "" sends it bare
          relogin-on: [401, 403]              # the statuses that mean "the token expired"; default [401]
```

- The login is `POST <base-url><path>` with `{"<username-field>": "<username>", "<password-field>":
  "<password>"}` as JSON. It happens once, at the first request to the target, and the token is
  reused for the rest of the run.
- **Expiry.** A token is *proven* once a request with it got a status outside `relogin-on`. When a
  proven token then gets a `relogin-on` status, the step logs in again and repeats the request
  once; its message ends `(logged in again after a 403)`, and its evidence shows the repeated
  request. Concurrent requests share one new login.
- **No lockouts.** A `401` on a token that never worked means the account or the token is wrong:
  the step fails at once, and the target is refused for the rest of the run, so a wrong password
  is never retried into a lockout. Any other `relogin-on` status on a token that never worked (a
  `403` while a role propagates) is just the step's status.
- A login answered with `4xx` fails the step at once and refuses the target for the run; `5xx`, a
  timeout or an unreachable server fail the attempt and are retried under `wait:`.
- `login:` together with `use-oauth: true` or a `username`, a block with a `path` or `username`
  but missing `path`, `username` or `password`, or a `token-from` that is neither `header:<name>`
  nor `body:<path>` fails the step before anything is sent. A block that holds only a `password`
  (left behind when a target switched to basic or OAuth2 in the workbench) is ignored: the target
  is not a login target. The runner refuses a run whose login target has no `path`, `username`
  or `password` before anything connects.
- The token (bare and with its prefix) and the login password are masked by value everywhere a run
  writes, also where they appear JSON-escaped. No message ever
  carries the username, the password, a token or a login response body.

### Encryption keys

`encrypt('<name>', text)` in an expression (see [writing scenarios](writing-scenarios.md#2-values))
encrypts with the key `idm.test.encryption.<name>`:

```yaml
idm:
  test:
    encryption:
      usermgmt:
        key: ${USERMGMT_AES_KEY}   # Base64 of 16, 24 or 32 bytes (AES-128/192/256); keep it in secrets.env
        nonce-length: 12           # bytes, 1-64; default 12
        tag-length: 128            # bits: 96, 104, 112, 120 or 128; default 128
```

The result is `Base64(nonce ‖ ciphertext ‖ tag)` with AES/GCM, a fresh random nonce per call and no
additional authenticated data, the format of the common Java and JavaScript snippets that use
`GCMParameterSpec`. A run that names a key which isn't configured, or whose key is invalid, is
refused before anything connects. The key, the text and the result are never shown.

### Password policies

A `random-user` fixture can generate its password to a system's rules (see
[fixtures](writing-scenarios.md#3-fixtures)). Rules used by several scenarios go in the settings:

```yaml
idm:
  test:
    password-policies:
      usermgmt:
        length: 12          # 4-128; default 16
        upper: 1            # minimum counts; default 1 each
        lower: 1
        digits: 1
        symbols: 1
        symbolSet: "@#$"    # the symbols to use; default !#$%&*@^
```

A run whose scenario names a policy that isn't configured, or is invalid, is refused before
anything connects. Policies are edited in the profile file, not in the workbench.

### Test Executor Configuration

Controls test execution behavior:

```yaml
idm:
  test:
    executor:
      default-timeout-seconds: 300        # 5 minutes
      default-poll-interval-seconds: 5
      ldap-provision-timeout-seconds: 120
      database-provision-timeout-seconds: 180
```

`default-timeout-seconds` and `default-poll-interval-seconds` are the wait used by YAML
scenarios' `wait: true`, and by a `wait:` map that leaves `timeout` or `poll` out (the shipped
`test` profile sets them to 60 s and 1 s). `ldap-provision-timeout-seconds` and
`database-provision-timeout-seconds` are how long the Java workflow tests wait for provisioning to
reach the directory and the databases.

### User functions

Settings of the workspace's function library (`functions/`, see the
[authoring reference](writing-scenarios.md#user-functions)). All keys are optional.

```yaml
idm:
  test:
    functions:
      java-classes: [java.util.*, java.time.*, javax.naming.*, javax.naming.directory.*]
      timeout: 60s
      settings:
        serviceUrl: https://idgen.example.test
        servicePassword: ${IDGEN_PASSWORD}
```

| Key | Default | Meaning |
|---|---|---|
| `java-classes` | `java.lang.String`, `java.lang.Math`, `java.lang.Integer`, `java.lang.Long`, `java.lang.Double`, `java.lang.Boolean`, `java.lang.StringBuilder`, `java.util.*`, `java.text.*`, `java.time.*`, `java.time.format.*`, `java.math.*`, `java.util.regex.*`, `java.nio.charset.*`, `java.security.MessageDigest`, `javax.naming.*`, `javax.naming.directory.*`, `java.net.http.*` | The Java classes a library function may use: exact class names or `package.*`, where `*` matches one package level. Setting it **replaces** the default. The classes of `functions/lib/*.jar` are always available. A class outside the list fails with `<class> is not in idm.test.functions.java-classes` |
| `timeout` | `60s` | How long one call may run; a `function.call` can set its own `timeout` |
| `settings` | none | Values a function reads as `settings.<key>` (read-only). Use them for the function's own connections; a secret goes in `secrets.env`, referenced as `${NAME}` |

The allow-list is a guardrail, not a sandbox: approval is what protects a machine (ADR 0011). A resolved
`${NAME}` value, and a literal value under a secret-looking key (`password`, `secret`, `token`, …), is masked
in every report, log and screen. Pure `js:{ }` expressions never see `settings`.

#### Approving the function library

A workspace is shared through Git, so a pulled commit can change a library file or JAR. The library runs
as trusted code only after the person on the machine approves it (ADR 0011):

- The approval is a SHA-256 over the `.js` files (names and bytes), the JARs (names and bytes), the
  effective `java-classes` list and `settings` as written (a `${NAME}` by its text, not its value). Any
  change to `functions/` or to those settings needs a new approval.
- Approvals are kept in `~/.idmtest/function-approvals.json`, per workspace folder and profile. A missing or
  corrupt file approves nothing.
- `idmtest functions approve --profile <p>` (see the [runner guide](../guides/runner.md#user-functions)), or
  **Approve on this machine** in the workbench's Functions panel.

## Report language

The HTML report and the messages in the JSON results are written in English by default. Set the
language with `idm.test.report.locale` (`en` or `es`). The setting is read once per run, before
any scenario runs; the first non-blank source wins:

0. for `idmtest`, the `--locale` option (the runner passes it on as `idm.test.report.locale`)
1. the Spring property `idm.test.report.locale` (a profile file or `IDM_TEST_REPORT_LOCALE`)
2. the environment variable `IDM_TEST_LOCALE`
3. the system property `-Didm.test.locale`

Translated: report labels, evidence, the framework's step, engine, validation and runner messages,
and JUnit's failure text. Not translated: scenario, step and cleanup names and descriptions, error
text from external servers and drivers (LDAP, JDBC, HTTP, SOAP), log output, JSON field names, step
types and YAML keys.

A few framework texts are still English in a Spanish run:

- the error in an HTTP evidence panel when no response arrived (the step's message above it is Spanish)
- the real-environment refusal when `idm.test.default-directory` names a directory that is not configured
- the container runner's Docker checks, and `-Dscenario` selection errors
- the runner name in the minimal header used when the run could not be described
- check notes or XML reasons longer than 300 characters (shown in English, as written)
- the JavaScript engine's own wording around a list-helper error

An unsupported value stops the run before any scenario executes, with
`unsupported report locale 'fr'; supported: en, es`.

## TLS certificates (LDAPS, HTTPS)

The framework has no TLS settings of its own. Every connector uses the **test JVM's default
truststore**:

| Connector | TLS used for |
|---|---|
| LDAP (`EdirectoryConnector`, via Spring LDAP / JNDI) | `ldaps://` URLs |
| REST and `http.request` (JDK `HttpClient`) | `https://` targets, and OAuth2 token requests |
| SOAP role and resource services (JAX-WS) | `https://` service URLs |

A server whose certificate is signed by a public CA the JDK already trusts needs nothing. For a
server with an internal or self-signed certificate, give the JVM a truststore that contains the
**CA certificate** that signed it (preferred, because it survives a server-certificate renewal) or
the server certificate itself.

**1. Create a truststore file.** Keep it outside the repository.

```bash
keytool -importcert -alias edirectory-ca -file edirectory-ca.pem -keystore idm-truststore.p12 -storetype PKCS12 -storepass changeit -noprompt
```

Repeat `-importcert` with another `-alias` for each further CA (another directory, an internal
REST or SOAP server, a token server).

**2. Point the test JVM at it.** Surefire passes `-D` properties from the Maven command line to the
forked test JVM:

```bash
./mvnw -pl idm-test-scenarios -am test -Dtest=RealEnvironmentScenarios -Dsurefire.failIfNoSpecifiedTests=false -Djavax.net.ssl.trustStore=/path/to/idm-truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12
```

In an IDE, add the same three `-Djavax.net.ssl.*` options to the run configuration's VM options.

For the packaged `idmtest` program, import an internal CA with
`idmtest trust import /path/to/ca.pem`. It creates a per-user store based on the active
Java runtime's public CAs, and `idmtest run` and `idmtest ui` load it automatically.
With only a direct TLS server hostname and port, `idmtest trust import-server lab.example:636`
retrieves and displays its leaf certificate, then asks for confirmation before trusting it.
That retrieval does not authenticate the server; compare the displayed SHA-256 fingerprint
with a trusted source when possible. Renewed leaf certificates must be imported again,
and old imports remain in the store.
Use `idmtest trust refresh` after changing that runtime. An explicit JVM truststore
property still takes precedence. See [the runner guide](../guides/runner.md#trust-internal-ldaps-and-https-certificates).

**Things to know:**

- **`javax.net.ssl.trustStore` replaces the JDK's default truststore; it does not add to it.**
  The JVM then trusts only what is in your file, for LDAP, REST, SOAP and OAuth alike. If any
  endpoint uses a public certificate (for example a SaaS REST API or its token server), either
  import that CA too, or start from a copy of the JDK's `cacerts` and add your CA to it:

  ```bash
  cp "$JAVA_HOME/lib/security/cacerts" idm-truststore.p12
  ```

  ```bash
  keytool -importcert -alias edirectory-ca -file edirectory-ca.pem -keystore idm-truststore.p12 -storepass changeit -noprompt
  ```

- **The hostname must match the certificate.** Java checks the LDAPS server's hostname against
  the certificate's subject alternative names. Use a name the certificate covers, for example
  `ldaps://edir.company.com:636`, not an IP address it doesn't list.
- **Use `ldaps://` (port 636).** StartTLS (`ldap://` upgraded to TLS) is not configured on the
  LDAP context source.
- **Importing into the JDK's own `cacerts`** also works, but it affects every Java program on the
  machine, usually needs administrator rights, and is lost when the JDK is upgraded. A separate
  file passed with `-D` is preferred.
- **Mutual TLS:** only if a server requires a client certificate, also pass
  `-Djavax.net.ssl.keyStore=…`, `-Djavax.net.ssl.keyStorePassword=…` and
  `-Djavax.net.ssl.keyStoreType=PKCS12`. Username/password binds and basic or OAuth2
  authentication don't need it.
- **Diagnosing a handshake failure:** add `-Djavax.net.debug=ssl:handshake` to see which
  certificate the server sent and why it was rejected. `PKIX path building failed` means the
  signing CA is not in the truststore; `No subject alternative names matching` means the hostname
  does not match.

## Profile Examples

### Shared defaults (`application.yml`)

```yaml
# Shared placeholders; the test profile overrides these for embedded runs
idm:
  test:
    ldap:
      url: ${IDM_LDAP_URL:ldap://localhost:389}
    databases:
      test-db:
        jdbc-url: jdbc:h2:mem:testdb
    soap:
      url: ${IDM_SOAP_URL:https://idm.company.com:8543/IDMProv/role/service}
```

### Development Environment (`application-dev.yml`)

```yaml
idm:
  test:
    ldap:
      url: ${IDM_LDAP_URL:ldap://dev-edirectory.company.com:389}
    databases:
      sap:
        jdbc-url: ${SAP_DB_URL:jdbc:postgresql://dev-db.company.com:5432/sap_dev}
```

### CI/CD Testing (`application-test.yml`)

```yaml
# Embedded H2/LDAP/WireMock fallbacks; ContainerScenarios supplies container endpoints
idm:
  test:
    databases:
      sap:
        jdbc-url: ${SAP_DB_URL:jdbc:h2:mem:sap_test;MODE=PostgreSQL}
```

### Production-Like (`application-prod.yml`)

```yaml
idm:
  test:
    ldap:
      url: ${IDM_LDAP_URL:ldaps://prod-edirectory.company.com:636}
    databases:
      sap:
        jdbc-url: ${SAP_DB_URL:jdbc:postgresql://prod-db.company.com:5432/sap}
        max-pool-size: 10
```

### Personal Lab (`application-local.yml`)

Copy `application-local.yml.example`, replace its example connections with your lab addresses,
and export the credential variables it references. Declare only the settings your lab changes.
Run Maven/JUnit scenarios with `IDM_TEST_PROFILE=local`; the frontend workbench uses its own
workspace `config/application-local.yml` instead.

## Adding a New Database

1. Add shared configuration to `application.yml`, or put a lab-only connection in
   `application-local.yml`:

```yaml
idm:
  test:
    databases:
      my-new-app:
        jdbc-url: ${MYAPP_DB_URL}
        username: ${MYAPP_DB_USER}
        password: ${MYAPP_DB_PASSWORD}
        driver-class-name: org.postgresql.Driver
        max-pool-size: 5
```

2. Add driver dependency to `pom.xml` (if not already present):

```xml
<dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
</dependency>
```

3. Use in tests:

```java
databaseConnector.executeQuery("my-new-app", "SELECT * FROM users WHERE id = ?", userId);
```

## Adding a New REST API

1. Add shared configuration to `application.yml`, or put a lab-only target in
   `application-local.yml`:

```yaml
idm:
  test:
    rest:
      my-api:
        base-url: ${MYAPI_URL}
        username: ${MYAPI_USER}
        password: ${MYAPI_PASSWORD}
        connect-timeout: 10000
        read-timeout: 30000
```

Give `username` and `password` for basic authentication, `use-oauth: true` with
`oauth-client-name` for OAuth2, or neither for an unauthenticated API. `connect-timeout` and
`read-timeout` (milliseconds; defaults 10 000 and 30 000) are applied per target; see above.

2. Use it from a scenario by name. Nothing else needs wiring: the steps resolve the base URL and
   add the `Authorization` header from these settings.

```yaml
- rest.request:
    target: my-api
    method: GET
    path: /users/${user.userId}
    as: found
```

A real-environment run checks the target before starting (guards 4 and 5); see
[scenarios-real/README.md](../../idm-test-scenarios/src/test/resources/scenarios-real/README.md).

## Validation

Test your configuration:

```bash
./mvnw -pl idm-test-scenarios -am test -Dtest=ConfigurationTest -Dsurefire.failIfNoSpecifiedTests=false
```

This verifies the embedded `test` profile. `ProfileConfigurationTest` checks the shared,
`dev`, `test`, `prod`, and example `local` configuration:

```bash
./mvnw -pl idm-test-scenarios -am test -Dtest=ProfileConfigurationTest -Dsurefire.failIfNoSpecifiedTests=false
```

## Troubleshooting

### Configuration not loading

- Check `application.yml` and the selected `application-<profile>.yml` syntax (YAML is sensitive to indentation)
- Verify profile is active: add `-Dspring.profiles.active=yourprofile`
- Check for typos in property names

### Environment variables not working

- Verify variable is set: `echo $VARIABLE_NAME` (Linux/Mac) or `echo %VARIABLE_NAME%` (Windows)
- Restart your IDE/terminal after setting variables
- In CI/CD, check secrets are configured correctly

### Database connection fails

- Verify driver is in dependencies
- Check JDBC URL format for your database type
- Ensure database is accessible from test environment
- Verify credentials are correct

### LDAP connection fails

- Check firewall allows LDAP port (389 or 636)
- Verify DN syntax (must be valid LDAP DN)
- For LDAPS (secure), the server's CA must be in the test JVM's truststore; see [TLS certificates](#tls-certificates-ldaps-https)

## Best Practices

1. **Never commit secrets** - Always use environment variables
2. **Use profiles** - Keep dev, test, prod, and local overrides in separate files
3. **Document custom settings** - Add comments to the file that declares them
4. **Test configurations** - Run ConfigurationTest after changes
5. **Use defaults wisely** - Provide sensible defaults for local development
6. **Keep timeouts reasonable** - Balance between waiting for provisioning and test speed

## Reference

- Spring Boot Configuration: https://docs.spring.io/spring-boot/reference/features/external-config.html
- Spring Profiles: https://docs.spring.io/spring-boot/reference/features/profiles.html
- Environment Variables: https://12factor.net/config
