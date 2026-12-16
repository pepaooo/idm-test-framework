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

`random-user` generates `userId`, `firstName`, `lastName`, `email`, `department`, `jobTitle`, `phoneNumber` and `employeeId`. Literal `values` override generated fields. A fixture can also contain only literal values. Fixture values are not evaluated as expressions (use `setup:` with `set:`, see [User functions](#user-functions)).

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

Expressions read scope variables directly: write `user.lastName`, not `${user.lastName}` inside `js:{ ... }`. JavaScript template-literal interpolation is handled by JS itself. Expressions may return plain strings, numbers, booleans, maps or lists, but cannot access Java classes or connectors. For your own functions, see [User functions](#user-functions).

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

## User functions

When a built-in step cannot compute what you need (a naming rule, the next free id), write a function.
Put it in a `.js` file under the workspace's `functions/` folder (sub-folders are fine). Every top-level
`function` is available to every scenario, with no list to maintain:

```js
// functions/naming.js
function loginName(first, last) {
  return (first.charAt(0) + last).toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 20);
}
```

```yaml
- set:
    login: "js:{ loginName(user.firstName, user.lastName) }"
```

A function that only computes runs in any `js:{ }`, with no approval. Its name cannot be reused by a
fixture, a `set:` entry, an `as:` capture or a built-in helper; a syntax error or a duplicate name is found
when the scenarios load.

**Functions that use Java.** A function may use the Java classes on the allow-list
(`idm.test.functions.java-classes`) and the JARs in `functions/lib/`, and may read the read-only
`settings` object (`idm.test.functions.settings`). Expression code never gets Java itself: the function is
called through a bridge, so its arguments and its result must be plain data (text, numbers, true/false,
null, lists and maps of those). Where this is allowed depends on where the call stands:

| Place | Java-using function |
|---|---|
| `function.call` step | runs |
| `set:` values, and the parameters of action steps, in `setup:`, `steps:` and `cleanup:` | runs, once, before the action |
| every parameter of an assertion (`*.verify`), deferred checks, step descriptions | fails: the value would run again on each `wait` poll, or only describes something |

Nothing of this runs until the library is approved on this machine (`idmtest functions approve`, or the
workbench Functions panel); see the [runner guide](runner.md#user-functions). With the library not
approved, fields fall back to plain JavaScript, so a function that uses Java fails with
`` `name` uses Java; the function library is not approved on this machine (`idmtest functions approve`) ``.
A run with `function.call` steps is refused before anything runs.

The messages you will see when a call is in the wrong place:

- in an assertion: `` `name` uses Java, which an assertion cannot call. Call it in `set:` or `function.call` before this step and check the captured value. ``
- in a place that can never call Java: `name uses …, which an expression cannot. Call it with a function.call step or in an action field.`

The `function.call` step shows the call in the report: arguments, result, `console.log` lines, duration:

```yaml
- function.call:
    function: nextEmployeeId
    args: [ "HR", "${user.lastName}" ]
    as: employeeId
- ldap.verify:
    dn: cn=${employeeId},ou=users,o=data
    exists: true
```

A function that returns nothing cannot be captured with `as:`. A function that returns a Java object
fails the step: return a plain value. An argument that is not plain data fails the step. A value captured
under a secret-looking name (`as: password`, `as: apiToken`) is masked in the report, as a `set:` value is.

Numbers cross the boundary as JavaScript numbers, so a Java `long` above 2^53 (a large generated id) loses
precision without warning: return it as text (`String.valueOf(id)` in Java, not `String(...)` in the
function). Stop does not interrupt a running call: the scenario stops when the call returns or reaches its
timeout.

**Fixtures.** Values of a fixture are never evaluated as expressions, and cannot call functions yet. Use
`setup:` with `set:` and refer to the variable:

```yaml
setup:
  - set:
      employeeId: "js:{ nextEmployeeId('HR', user.lastName) }"
```

The [reference](../reference/writing-scenarios.md#user-functions) lists every parameter and failure.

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

## Test groups: several test cases in one file

When you connect an application you usually want its whole account lifecycle covered: create,
change, disable, delete, each with its success and error variants. Most of those tests open the same
way: build a user, create it, wait until it is provisioned. A **group** writes that opening once and
keeps all the test cases of one application in one file.

A file holds either top-level `steps:` (one test, as in the sections above) or `tests:` (a group),
never both. Every single-test file keeps working unchanged. The example is
[group-user-lifecycle-in-ldap.yaml](../../idm-test-scenarios/src/test/resources/scenarios/group-user-lifecycle-in-ldap.yaml);
here it is, shortened:

```yaml
name: User lifecycle in the directory
description: Four independent test cases that share one way of creating a user in the directory

fixtures:                     # shared; built fresh for every test case
  user:
    generate: random-user
    values:
      department: Engineering

setup:                        # runs before each test case's steps, unless the case overrides it
  - ldap.create:
      dn: "cn=${user.userId},ou=users"
      as: createdDn
      attributes:
        cn: "${user.userId}"
        sn: "${user.lastName}"
        ou: "${user.department}"
  - ldap.verify:
      dn: "cn=${user.userId},ou=users"
      exists: true
      wait: true

cleanup:                      # runs after each test case's own cleanup
  - ldap.delete:
      dn: "${createdDn}"

tests:
  - name: create - attributes
    steps:
      - ldap.verify:
          dn: "cn=${user.userId},ou=users"
          expect:
            ou: Engineering

  - name: override - no setup
    setup: []                 # replaces the group setup; [] means no setup at all
    steps:
      - ldap.create:
          dn: "cn=${user.userId}-2,ou=users"
          as: secondDn
          attributes: { cn: "${user.userId}-2", sn: "${user.lastName}" }
    cleanup:
      - ldap.delete:
          dn: "${secondDn}"

  - name: fixture override
    fixtures:                 # replaces the shared fixture of the same name
      user:
        generate: random-user
        values:
          department: Finance
    steps:
      - ldap.verify:
          dn: "cn=${user.userId},ou=users"
          expect:
            ou: Finance
```

### Rules

- **Group keys:** `name` (required), `description`, `fixtures`, `setup`, `cleanup`, `tests` (required,
  not empty). A group has no top-level `steps:`.
- **Test case keys:** `name` (required, unique in the file, no `#` and no line break), `description`,
  `fixtures`, `setup`, `steps` (required, not empty), `cleanup`. Any other key is an error.
- **Test cases are independent.** Each one gets freshly built fixtures, runs the setup, then its own
  steps, its own cleanup and the group cleanup. A case never sees what another case left behind, and
  its result does not depend on whether another case ran. The setup runs again for every case.
- **Fixtures.** The group's fixtures first, then the case's. A case fixture replaces the group fixture
  of the same name as a whole; `values` are not merged.
- **Setup.** A case with its own `setup:` replaces the group setup; `setup: []`, or `setup:` with no
  value, means no setup. Setup entries are ordinary steps (same step types, `as:`, `wait:`), and the
  first failure stops the case. The group setup is checked against the group's own fixtures, so a
  fixture it uses must be declared at group level; a case fixture of the same name then replaces it for
  that case.
- **Cleanup.** The case's cleanup entries run first, then the group's. The group cleanup stays even
  when the case overrides the setup. If the case never bound a name the group cleanup uses (above,
  `createdDn`, because the setup was replaced), that entry is SKIPPED as described in
  [Results and cleanup](#6-results-and-cleanup), and the case still passes. No extra syntax is needed.
- **Name checks.** The group cleanup is validated once, against the group fixtures and the names the
  group setup binds. A case's own cleanup is checked against everything that case can bind.
- **A fixture-only group** (no `setup`, no `cleanup`) is valid.
- **File names.** A scenario file's path (its name and its folders under `scenarios/`) may not contain
  `#`, because `#` selects a test case. Such a file is reported as invalid; rename it.

### Mistakes are reported per test case

A YAML syntax error, or a broken group (both `steps` and `tests`, a missing or duplicate case name, an
unknown key, a bad group fixture such as an unknown generator) makes the whole file invalid: one
problem, no test cases. A problem in one case (its fixtures, setup, steps or cleanup) fails that case
only; the others still load and run, so a typo in case 7 never blocks case 2. A problem in the group
setup or group cleanup fails every case that uses it, and is listed once. Messages name the place:
`test case "modify - department", steps step 2 (ldap.verify): …`, `group setup step 1 …`,
`group cleanup entry 1 …`. A problem in a setup a case inherited, caused by that case (for example its
own fixture lacks a field the setup reads), is reported for that case.

### Running one test case

A test is identified by file plus case name. Select with `file-glob#case-glob`:

```bash
./mvnw test -pl idm-test-scenarios -am -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dscenario='group-user-lifecycle-in-ldap#modify*'
```

- A pattern without `#` selects every case of the matching files, as before.
- The text after the first unescaped `#` is a glob matched against the case name as plain text,
  case-sensitive. `*` and `?` match any character, including `/`. It supports `[...]`, `[!...]`,
  `{a,b}` and `\` escapes.
- A pattern that matches no case fails the run; it never passes by running nothing. A single-test
  file has no case name, so a pattern with a case part matches nothing in it.
- The pre-run checks (for example that a JDBC driver exists) cover only the selected cases, so running
  one case is never refused because another case of the file needs something this lab lacks.
- Totals count test cases: a group of five cases is five tests. The JUnit runners show a group as a
  container named after the file with one test per case.

### Results and reports

A group case's result keeps the file in `sourceName`, takes the case name as `name`, and adds `group`
(the group's name) and `testCase` (the case name) to `results.json`; each step carries a `section`,
`setup` or `steps`. The HTML and PDF reports group results by file with a passed / failed / total
summary per group, and mark steps that came from the setup. A single-test file's result is unchanged.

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
