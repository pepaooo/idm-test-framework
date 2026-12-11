# Writing scenarios

This guide describes the current [capability baseline](../architecture/capabilities.md). Begin in the repository root with Java 25. See [running tests](../reference/running-tests.md) if the build environment is not ready.

For a complete lookup of every key, step and rule, see the [authoring reference](../reference/writing-scenarios.md).

## 1. Run the bundled example

The file [user-provisioning.yaml](../../idm-test-scenarios/src/test/resources/scenarios/user-provisioning.yaml) already exists. Run it through the JUnit adapter:

```bash
./mvnw -pl idm-test-scenarios -am test \
  -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false
```

The example generates a user, computes a display name, creates an LDAP entry, verifies attributes and attempts deletion during cleanup. It uses embedded LDAP. It does not create a user through a real Identity Manager.

To author another scenario, copy this example to a new `.yaml` file directly under `idm-test-scenarios/src/test/resources/scenarios/`. The adapter discovers files in sorted filename order. It does not recursively discover subdirectories or `.yml` files.

```yaml
name: User provisioning to eDirectory
description: Create a user and verify the directory entry carries its attributes
fixtures:
  user:
    generate: random-user
    values:
      department: Engineering
steps:
  - set:
      displayName: "js:{ user.firstName.charAt(0).toUpperCase() + user.firstName.slice(1) + ' ' + user.lastName.toUpperCase() }"
  - ldap.create:
      dn: "cn=${user.userId},ou=users"
      as: created
      attributes:
        cn: ${user.userId}
        sn: ${user.lastName}
        givenName: ${user.firstName}
        mail: ${user.email}
        description: ${displayName}
  - ldap.verify:
      dn: "${created}"
      expect:
        givenName: ${user.firstName}
        sn: ${user.lastName}
        mail: ${user.email}
        description: ${displayName}
      wait:
        timeout: 30s
        poll: 2s
```

The DN is relative to the LDAP base configured by the test context. In the embedded suite that base is `dc=test,dc=com`, so `cn=...,ou=users` addresses an entry beneath it.

## 2. Fixtures and references

`random-user` generates `userId`, `firstName`, `lastName`, `email`, `department`, `jobTitle`, `phoneNumber` and `employeeId`. Literal `values` override generated fields. A fixture can also contain only literal values. Fixture values are not evaluated as expressions.

`${user.firstName}` looks up map keys and substitutes a string. It does not perform arithmetic or return a typed object. References must name a fixture or earlier binding; missing nested properties can still fail at execution.

Use synthetic data. Resolved parameters are written to the results file as resolved; only values under secret-looking keys (`password`, `token`, …) are masked as `***`.

## 3. Expressions, variables and captures

An expression must occupy the whole value and should be quoted in YAML:

```yaml
- set:
    surname: "js:{ user.lastName.toUpperCase() }"
    greeting: "Hello ${surname}"
```

Entries in `set` bind in order; the second entry can use the first. Existing names cannot be overwritten. Use simple identifier names such as `surname` or `created_user`.

Expressions read scope variables directly: write `user.lastName`, not `${user.lastName}` inside `js:{ ... }`. JavaScript template-literal interpolation is handled by JS itself. Expressions may return plain strings, numbers, booleans, maps or lists, but cannot access Java classes or connectors. There is no custom helper library.

A value such as `prefix js:{ ... }` is invalid. For an object literal, use parentheses: `"js:{ ({label: user.firstName}) }"`. Some regex literals containing braces, quotes or comment delimiters are rejected by the outer parser; ordinary string operations avoid this limitation. Expression syntax is checked up front, and so are root names: `js:{ usr.userId }` is rejected at load time exactly like `${usr.userId}`. A misspelled property such as `user.userid`, by contrast, is only caught when the step runs, and a result that contains `undefined` anywhere is an error, not a silent `null`; the message names where it sits (`result.dn`, `result[1]`). This includes an expression whose last statement produces no value, such as `var x = 1` or a call to a function with no `return`; end with the value you want, for example `var x = 1; x`. Write `null` explicitly when no value is intended.

A guarded read such as `typeof created === 'undefined' ? null : created.dn` still counts as reading `created`, so a cleanup entry written like that is SKIPPED, not run with a `null`, when `created` was never bound.

`as` captures a successful operation's value:

| Step | Captured value |
|---|---|
| `ldap.create` | Relative DN string |
| `ldap.verify` | Attribute view built by the step from the same read the check used |

`as` must be a fresh literal identifier. A requested capture with no value fails the scenario. The `ldap.verify` capture holds every attribute of the entry except `userPassword` (a list for a multi-valued attribute), plus `dn`.

## 4. Steps

The framework has 19 step types across LDAP, databases, delimited text files, registered commands,
the SOAP role and resource services, REST and raw HTTP. Every step's parameters, what `as:` captures, how it fails and an example
are in the [authoring reference](../reference/writing-scenarios.md#4-step-reference), which a
test keeps in step with the code.

For the NetIQ Identity Manager Driver for Delimited Text, the
[file steps](../reference/writing-scenarios.md#files-delimited-text) write a CSV into a named folder
(`file.write`), check the file the driver writes (`file.verify`, which waits for it) and remove
written files in `cleanup:` (`file.delete`). Folders are declared in the settings, never as paths
in the scenario; see [folders](../reference/configuration.md#delimited-text-folders).

For what only a command can do, such as starting a driver with `dxcmd` or waiting until it reports
running, the [command steps](../reference/writing-scenarios.md#commands-registered) run a command
registered in the settings by name (`exec.run`), or run it until its exit code and output match
(`exec.verify`, which accepts `wait:`). A scenario passes only declared parameters, each checked
against its pattern; it never writes a command line. A command runs only once its definition is
approved on the machine that runs it; see
[registered commands](../reference/configuration.md#registered-commands).

For calling a SOAP service or any API with a raw body, see
[`http.request`](../reference/writing-scenarios.md#httprequest); for how REST targets
authenticate, see [targets and configuration](../reference/writing-scenarios.md#7-targets-and-configuration).

## 5. Waiting

An assertion without `wait` runs once. `wait: true` uses configured defaults; `wait: false` also runs once. An explicit map supports `timeout` and `poll`:

```yaml
wait: { timeout: 30s, poll: 2s }
```

Use positive integer durations with `s`, `m` or `h`. The test profile defaults to 60 seconds and a 1-second poll interval. Actions reject `wait`. Waiting repeats the assertion with already resolved parameters; it does not recompute expressions on every attempt or impose a hard deadline on a blocking protocol call.

Some failures cannot change by waiting, and they end the wait at once instead of polling until the timeout. The step's message ends with `(not retried: waiting cannot change this)`. They are:

- **a malformed assertion:** an empty or misspelled `expect`, or both or neither of `expect`/`exists`
- **a name that isn't configured:** an unknown REST target or database, or a REST target with no `base-url`
- **bad credentials:**
  - credentials that are only half configured
  - an OAuth registration that doesn't exist
  - a token request the token server rejected
  - a login endpoint that refused the login (a `4xx`), or a `401` on a token that never worked; the
    target is then refused for the rest of the run, so a wrong password is never retried into a lockout

Everything else retries until the timeout. That includes a missing entry, row or table; a connection error; a token server that is down; and an API answering 401 or 403, because access often appears once a role grant has propagated. On a login-token target, a `relogin-on` status on a token that has already worked means it expired: the step logs in again and repeats the request once, then retries as usual.

## 6. Results and cleanup

The adapter writes `idm-test-scenarios/target/scenario-results.json`. Each record contains the source, status, duration and executed steps. Retry records include attempts and elapsed waiting. Surefire reports appear in each module's `target/surefire-reports/`.

A representative failure summary has this shape; values below are illustrative:

```text
example.yaml, step 2 (ldap.verify): ldap.verify failed for cn=example,ou=users: ...
```

For a timed-out assertion, the summary also reports attempts and waited milliseconds. Read the underlying message to distinguish a missing entry, mismatched attribute, or connection error. Invalid files produce failures with no executed steps; a normal step failure stops later steps.

Each failed step is also labelled a **finding** (the system answered, not as expected: look at the lab) or a **setup problem** (unreachable, credentials refused, malformed parameter: fix the settings or the scenario), in the JSON (`failureKind`), the HTML report and the workbench. Verify steps record expected versus found per check (`checks`), and waited steps record how the observed value changed (`waitHistory`). See [Results in the authoring reference](../reference/writing-scenarios.md#9-results).

> **Superseded by ITF-19** (docs/specs/2026-09-24-explicit-cleanup-design.md): steps no longer register undos; teardown is the author's cleanup: block, and a FAILED cleanup entry fails the scenario.

The engine no longer infers teardown. A scenario writes its own top-level `cleanup:` block: a list
of steps with the same shape as `steps:`, run after the steps, whether they passed or failed. Every
cleanup entry is attempted, in declaration order, even if an earlier one fails.

The idiom for conditional teardown is to capture with `as:` in `steps:` and reference that capture
in `cleanup:`:

```yaml
steps:
  - ldap.create:
      dn: "cn=${user.userId},ou=users"
      attributes: { cn: "${user.userId}", sn: "${user.lastName}" }
      as: createdDn

cleanup:
  - ldap.delete:
      dn: "${createdDn}"
```

Each cleanup entry ends in exactly one of three outcomes:

- **SUCCEEDED** — the step returned success.
- **FAILED** — the step returned failure, or resolving its parameters failed for any reason other
  than an unbound root name (for example, a typo'd field on a bound value). A FAILED cleanup entry
  fails the scenario, even if every step passed. If a step already failed, that failure leads the
  summary and any cleanup failures are listed after it.
- **SKIPPED** — a parameter references a root name that was never bound because the step that
  would have bound it (via `as:`) never ran, e.g. `${createdDn}` when `ldap.create` never executed.
  SKIPPED never fails the scenario.

Cleanup entries see the scenario's full scope (fixtures plus every capture bound anywhere in
`steps:`), not just names bound before them. At load time, `wait:` and `as:` are rejected on
cleanup entries — they run once, and nothing runs after cleanup to consume a capture — and a
reference to a name that is bound nowhere in the scenario is a load-time error, not a runtime
SKIPPED. Cleanup entries must be actions; a retryable `*.verify` step is rejected there.

Cleanup outcomes appear in the JSON report per entry (`ScenarioResult.cleanup()`), each carrying
its type, resolved parameters (empty for SKIPPED), status and message.

## 7. When to use Java

Use Java when an operation has no YAML step, or when the workflow needs branching or computation beyond value expressions. Existing workflows live under [scenario sources](../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/).

This excerpt comes from `UserProvisioningWorkflowTest.testUserProvisioningToLdap`, after the test has prepared `testUser` and `userDn`:

```java
OperationResult<LdapUser> createResult = edirectoryConnector.create(
        testUser.toLdapUser(userDn)
);

assertThat(createResult.isSuccess())
        .as("User should be created successfully in LDAP")
        .isTrue();

trackLdapDn(userDn);
```

This is a method-body excerpt, not a standalone class. For imports, fixture preparation and the full workflow, use [UserProvisioningWorkflowTest](../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/provisioning/UserProvisioningWorkflowTest.java). Its `BaseIntegrationTest` supplies the connector and tracking helper. Java test cleanup is distinct from the YAML engine's `cleanup:` block and currently has incomplete role cleanup.

## 8. Adding a step as a developer

Implement the existing [StepType](../../idm-test-engine/src/main/java/com/idm/test/engine/spi/StepType.java) contract:

```java
String name();
boolean retryable();
Set<String> requiredParams();
Set<String> acceptedParams();
StepOutcome execute(Map<String, Object> params, boolean captureRequested);
```

The metadata methods other than `name` have defaults. Declare required and optional fields accurately. Validation adds required keys, `as`, and `wait` for retryable steps to the effective accepted set.

The engine supplies resolved parameters with `as` and `wait` removed. Return an outcome instead of throwing. If capture is requested on success, supply a non-null plain value. Steps no longer register undo actions; an author who needs teardown writes it explicitly as a `cleanup:` entry. Mark an assertion retryable only when repeated execution is appropriate.

Add the step to [ScenarioSupport.registry](../../idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ScenarioSupport.java), which every runner uses and which supplies the same registry to validation and execution. Add any connector dependency to the engine POM. Test failure, capture, and cleanup behavior against suitable embedded protocol fixtures, then update the supported-step table and capability matrix.
