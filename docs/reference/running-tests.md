# Running the tests

Everything below runs from the repository root with Java 25 and the Maven wrapper. The default
suite needs nothing else: no Docker, no external services.

## The default suite

```bash
./mvnw clean test
```

This starts an embedded UnboundID directory and a WireMock server on ephemeral ports, creates an
H2 schema, and runs every module's tests: 1407 Java tests on 2026-10-20, plus the workbench's
181 front-end tests. Every test runs; none is skipped
for a missing service. A connector the context cannot build fails the context, so a broken
environment is red, never quietly green.

CI (`.github/workflows/ci.yml`) runs the same suite on every push and pull request to `main`, with
`./mvnw -B verify`, and keeps the surefire reports and the YAML results as a run artifact.

It includes `YamlScenarioTest`, which runs the 21 YAML scenarios in
`idm-test-scenarios/src/test/resources/scenarios/` against the embedded services and writes
`idm-test-scenarios/target/scenario-results.json`.

## Narrowing a run

A module depends on its siblings (the scenarios module needs core, utils, the engine and every
connector), and Maven must find their jars somewhere. `-am` ("also make") builds them in the same
run, so pair `-pl` with `-am` unless you have installed them (see
[Skipping the upstream build](#skipping-the-upstream-build)). With `-am`, add
`-Dsurefire.failIfNoSpecifiedTests=false` when naming a test, because the sibling modules have no
test by that name.

`-am` compiles the upstream modules but runs none of their tests when `-Dtest` names a class they
don't have, so a single-scenario run still reports `Tests run: 1`. Most of its time is the Spring
context the scenario starts, which any run pays.

```bash
# One module
./mvnw -pl idm-connector-rest -am test

# One test class, or one method
./mvnw -pl idm-test-scenarios -am test -Dtest=UserProvisioningWorkflowTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl idm-test-scenarios -am test -Dtest='UserProvisioningWorkflowTest#testUserProvisioningToLdap' -Dsurefire.failIfNoSpecifiedTests=false

# One YAML scenario, or a glob-selected group (quote patterns containing * or braces)
./mvnw -pl idm-test-scenarios -am test -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false -Dscenario=provisioning-user-to-ldap.yaml
./mvnw -pl idm-test-scenarios -am test -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false -Dscenario='provisioning-*'

# One test case of a group file: a file glob, then # and a glob on the case name
./mvnw -pl idm-test-scenarios -am test -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false -Dscenario='group-user-lifecycle-in-ldap#modify*'

# Debug logging
./mvnw test -Dlogging.level.com.idm.test=DEBUG
```

`-Dscenario` matches file names with or without `.yaml`. A blank value, an invalid glob, or a
pattern that matches nothing fails the run instead of running zero scenarios.

A group file (several named test cases in one file, see the
[authoring guide](../guides/scenario-authoring.md#test-groups-several-test-cases-in-one-file)) runs
each test case as its own JUnit test, named after the case, inside a container named after the
file. Without a `#`, the pattern selects every case of the matching files. The part after the
first `#` is a glob on the case name; write `\#` for a `#` that is part of a file name.

### Skipping the upstream build

When you are only editing scenario YAML or the scenarios module's own tests, install the other
modules once and then build the scenarios module alone:

```bash
./mvnw install -DskipTests
./mvnw -pl idm-test-scenarios test -Dtest=YamlScenarioTest -Dscenario=provisioning-user-to-ldap.yaml
```

Without `-am` only `idm-test-scenarios` is built, and `-Dsurefire.failIfNoSpecifiedTests=false`
is no longer needed.

The installed jars are a snapshot in `~/.m2`. After you change the engine, a connector, core or
utils, or pull such a change, run `./mvnw install -DskipTests` again. Otherwise the scenarios
module keeps testing the old code, and nothing tells you so. When in doubt, use `-am`.

## Against containers (optional, needs Docker)

```bash
./mvnw -pl idm-test-scenarios -am test -Dtest=ContainerScenarios -Dsurefire.failIfNoSpecifiedTests=false
```

`ContainerScenarios` runs the same 21 scenarios against OpenLDAP, PostgreSQL and WireMock started
by Testcontainers. It has no `Test` suffix, so the default suite never runs it, and a machine
without Docker is never asked for one. It accepts `-Dscenario` too.

## Against a real lab

```bash
IDM_TEST_PROFILE=local ./mvnw -pl idm-test-scenarios -am test -Dtest=RealEnvironmentScenarios -Dsurefire.failIfNoSpecifiedTests=false
```

Copy `idm-test-scenarios/src/test/resources/application-local.yml.example` to the ignored
`application-local.yml` in the same folder, then configure only your lab's connections. The
shared `application.yml` supplies everything else. The committed `dev`, `test`, and `prod`
profiles use their own files and the same environment-variable convention.

`RealEnvironmentScenarios` runs the scenarios you put in
`idm-test-scenarios/src/test/resources/scenarios-real/` against the environment your profile and
environment variables name. Before any scenario runs, it refuses:

- the embedded `test` profile
- an empty scenario directory
- for the LDAP and SOAP services the selected scenarios use: a URL that is unset or still the placeholder
- for the REST targets and databases they use: one that is unconfigured, or still the placeholder
- placeholder or half-given credentials for the REST targets and SOAP services they use
- for the folders the file steps use: one that is not declared under `idm.test.files`, does not
  exist, or does not allow what the scenarios do there (checked without creating anything)
- every registered command the selected scenarios run: this runner keeps no approvals, so a scenario
  with an `exec.*` step is refused (run it with `idmtest`, which asks for an approval on the machine)

Nothing the selected scenarios don't use is checked or contacted.

[scenarios-real/README.md](../../idm-test-scenarios/src/test/resources/scenarios-real/README.md)
lists the variables to set. Both the profile files' `${IDM_*:...}` placeholders and direct
`IDM_TEST_*` environment overrides work.

## Without Maven

People who do not write Java can run the same YAML scenarios from their own folder with the `idmtest`
runner: see [Running scenarios with `idmtest`](../guides/runner.md).

## Building the runner

The `idm-test-runner` module produces two artifacts: an executable jar for anyone with Java 25, and a
ZIP that carries its own Java runtime.

**The jar.** Any normal build with `package` or `install` produces it:

```bash
./mvnw package -pl idm-test-runner -am -DskipTests
```

It lands in `idm-test-runner/target/idm-test-runner-<version>.jar` and runs with
`java -jar idm-test-runner-<version>.jar --version`. Extra JDBC drivers go on the class path with
`-Dloader.path=<folder>`.

**The ZIP for your own machine.** The `dist` profile adds the runtime and the ZIP:

```bash
./mvnw -Pdist package -pl idm-test-runner -am -DskipTests
```

It runs `jlink` from the JDK Maven runs on, so that must be a full JDK 25 (not a runtime-only
image). The result is `idm-test-runner/target/idmtest-<version>-<os>.zip`, where `<os>` is
`macos-arm64`, `macos-x64`, `windows-x64` or `linux-x64`. It contains `bin/` (the `idmtest` and
`idmtest.cmd` launchers), `lib/` (the jar, plus an empty `drivers/` folder for extra JDBC drivers),
`runtime/` (the trimmed Java 25), `README.md` and `LICENSE-THIRD-PARTY`.

`jlink` can only build a runtime for the operating system it runs on, so a machine produces only its
own ZIP: a Mac on Apple silicon builds `macos-arm64`, and so on. Without `-Pdist` no runtime or ZIP is
built; the default build and `./mvnw test` never run `jlink`.

**All four ZIPs, through GitHub Actions.** The `Runner distribution - idmtest ZIPs` workflow
([`.github/workflows/runner-dist.yml`](../../.github/workflows/runner-dist.yml)) builds them:

- **When:** not on every commit. It runs when you push a version tag, on demand with **Run workflow**
  in the Actions tab (pick a branch), and on pull requests that change the packaging itself
  (`idm-test-runner/src/dist/**`, `idm-test-runner/src/assembly/**`, `idm-test-runner/pom.xml` or the
  workflow). To build the ZIPs for a release, tag the commit and push the tag:

  ```bash
  git tag v1.0.0
  ```

  ```bash
  git push origin v1.0.0
  ```

  The ZIP names carry the version in the POMs (`<version>` in `pom.xml`), not the tag name, so set
  the version before tagging if it should match.

  To build them on every push to `main` again, uncomment the `branches` and `paths` lines under
  `push:` in the workflow; tag pushes keep building. Each run builds the exact commit that triggered
  it, so a push build holds the latest code on `main`, although its file name still shows the POM
  version (`1.0.0-SNAPSHOT`); tell such builds apart by the workflow run's commit and date.
- **How:** four parallel jobs, one each on macOS arm64, macOS Intel, Windows and Ubuntu. Each job
  installs Temurin JDK 25 and runs the same `-Pdist` command. It then smoke-tests the unzipped
  launcher from a folder whose name has a space: `--version`, `init`, and `validate` on the new
  workspace.
- **Where:** open the workflow run in the Actions tab. Its **Artifacts** section has one ZIP per
  operating system, kept for 14 days.

Nothing is published as a GitHub Release: to hand the ZIPs to users, download them from the run and
attach them to a release, or share them another way. The launcher scripts are not signed; macOS users
remove the quarantine flag once, as the [runner guide](../guides/runner.md) explains.

## The workbench front end

The workbench that `idmtest ui` serves is a React and TypeScript app in
`idm-test-runner/src/main/frontend/`, built with Vite. You do not need Node installed: Maven's
`frontend-maven-plugin` provides it.

- **The first build downloads Node** (v24, about 50 MB) once into the local Maven repository
  (`~/.m2/repository/com/github/eirslett/node/`) and unpacks it into `idm-test-runner/target/node/`
  (again after each `clean`). The build needs network access: nodejs.org for Node (until it is in
  `~/.m2`) and the npm registry for the packages (unless npm has them cached).
- **Every build of `idm-test-runner`** then runs `npm ci` (the exact versions in `package-lock.json`,
  into `src/main/frontend/node_modules/`, which Git ignores) and `npm run build` (type check, then the
  bundle into `target/classes/static/`, so the jar and the ZIPs carry the app). The `test` phase also
  runs the front-end tests with `npm test` (Vitest); `-DskipTests` skips them with the Java tests.
- **End users need no Node**: the built app is inside the runner jar.

To work on the front end without a full Maven build, use the Node that Maven installed. Put it on
`PATH` (from the repository root):

```bash
export PATH="$PWD/idm-test-runner/target/node:$PATH"
```

Go to the front end:

```bash
cd idm-test-runner/src/main/frontend
```

Run its tests:

```bash
npm test
```

Build it into `idm-test-runner/target/classes/static/`:

```bash
npm run build
```

A jar built after that serves the new app, and so does `idmtest ui` started from the IDE with
`target/classes` on the class path. Starting the workbench from the IDE, from the jar or with
`spring-boot:run`: [The workbench, From a clone of the repository](../guides/workbench.md#from-a-clone-of-the-repository-no-zip). The Java test `UiServerTest` checks that `/` serves the built
`index.html`, so run a Maven build (or `npm run build`) before running the Java tests from an IDE.

## Reading the results

- Surefire reports: each module's `target/surefire-reports/`.
- YAML results: `idm-test-scenarios/target/scenario-results.json` for the embedded run, or
  `idm-test-scenarios/target/real-environment-results.json` for container and real-lab runs. Each record has the scenario's status,
  duration, every step with its resolved parameters, retry attempts, and every `cleanup:` entry;
  a failed step or cleanup entry also has `failureKind` (`FINDING` or `SETUP`), verify steps have
  `checks` (expected vs found) and waited steps a `waitHistory`. Field list and the finding/setup
  rule: [writing-scenarios.md, section 9](writing-scenarios.md#9-results).
  A test case of a group file is one record with `group` and `testCase` set, and each of its
  steps has `section` (`setup` or `steps`); single-test files have none of these fields.
  Parameters are not redacted; keep secrets in target settings, not in scenario YAML.
- Each run also writes an HTML report beside its results file, e.g. `idm-test-scenarios/target/real-environment-report.html`; see the authoring reference, section 9.
- The report is in English unless you ask for Spanish; the setting is read once per run:

  ```bash
  IDM_TEST_LOCALE=es ./mvnw test -pl idm-test-scenarios -am -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false
  ```

  Other sources and what is translated: [Report language](configuration.md#report-language).

To total the tests across modules:

```bash
grep -h "tests=" */target/surefire-reports/TEST-*.xml | sed -E 's/.*tests="([0-9]+)".*/\1/' | paste -sd+ - | bc
```

## Troubleshooting

- **"Unresolved compilation problems" at run time:** an IDE wrote stale `.class` files into
  `target/`. Run `./mvnw clean test`.
- **Mockito/Byte Buddy agent attachment fails:** seen only in sandboxed environments; the same
  command outside the sandbox passes.
