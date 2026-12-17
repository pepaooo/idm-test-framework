# Workspace Drivers Out of Git Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A driver JAR that Git tracks in `<workspace>/drivers/` is never loaded, and new workspaces ignore driver JARs by default.

**Architecture:** `DriverLoader.open` asks `GitTracking.isTracked` about each JAR before it builds the class loader, leaves tracked JARs out and reports them in `Drivers.skipped()`. Its two callers, `RunService` (every run) and `ConnectionTester` (workbench **Test connection**), turn each skipped JAR into a warning or a failed result. `idmtest init` adds `drivers/*.jar` to the starter `.gitignore`.

**Tech Stack:** Java 25, JUnit 5 + AssertJ, `git` CLI via `GitTracking`, Maven (`./mvnw`).

**Spec:** `docs/specs/2026-12-16-itf-103-drivers-out-of-git-design.md`

## Global Constraints

- Branch `feat/itf-103-drivers-out-of-git` off main; merged locally with `--no-ff` at the end; never pushed.
- Stage files by name only (never `git add -A`, `git add .` or a folder): the repository holds untracked files with real passwords.
- Commit messages: the ticket id `ITF-103` on its own line before the trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Message key `runner.drivers.tracked`, argument `{0}` = the JAR as shown in logs, `drivers/<file name>`:
  - en: `{0} is tracked by Git and was not loaded; remove it with ''git rm --cached {0}''`
  - es: `{0} está bajo control de Git y no se cargó; quítelo con ''git rm --cached {0}''`
  (in `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties` and `messages_es.properties`, after `runner.secrets.tracked`).
- Without Git, outside a repository, or for an untracked JAR, nothing changes: `GitTracking.isTracked` returns false and the JAR loads as today.
- A tracked JAR's code never runs: it is not put on the class loader's URLs at all (not merely left unregistered).
- `<install>/lib/drivers/` is untouched.
- Starter ignore line is exactly `drivers/*.jar`; `drivers/README.md` stays tracked; `init` never overwrites an existing `.gitignore`.

## Review Focus

1. A JAR that is staged (`git add`) but not yet committed: `git ls-files --error-unmatch` sees the index, so it counts as tracked and is skipped. Test in Task 1.
2. Every JAR in `drivers/` tracked: the result must look like an empty folder (`loader()` null, `jars()` empty), not a class loader with no URLs. Test in Task 1.
3. A JAR whose file name has a space (`my driver.jar`): the Git check and the message must name it whole. Test in Task 2 (run path).
4. Workbench **Test connection** when the only driver for the URL was skipped: the result names the skipped JAR, not just "no JDBC driver". Test in Task 2.
5. Test connection that succeeds through a built-in driver while some JAR was skipped: still OK, no failure. Covered by the existing `testDatabaseOk` staying green with no repo; no new test.

---

### Task 1: DriverLoader leaves tracked JARs out

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/DriverLoader.java`
- Modify: `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties`, `messages_es.properties`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/DriverLoaderTest.java`

**Interfaces:**
- Consumes: `GitTracking.isTracked(Path workspace, Path file)` (existing; pass the drivers folder as `workspace`, Git finds the enclosing repository).
- Produces:
  - `public static Drivers open(Path driversFolder, ClassLoader parent)` — unchanged signature; now delegates with `jar -> GitTracking.isTracked(driversFolder, jar)`.
  - `static Drivers open(Path driversFolder, ClassLoader parent, Predicate<Path> tracked)` — package-private seam for tests.
  - `record Drivers(List<Path> jars, ClassLoader loader, List<Driver> registered, List<Path> skipped)` — `jars` holds only loaded JARs; `skipped` the tracked ones, sorted by name like `jars`.
  - `public static String shown(Path driversFolder, Path jar)` returning `<folder name>/<jar file name>` (the form already used in log lines), for callers building the message argument.
  - Message key `runner.drivers.tracked` (see Global Constraints).

- [ ] **Step 1: Write the failing tests** in `DriverLoaderTest`:

```java
@Test
@DisplayName("Should leave a JAR that Git tracks off the class loader and list it as skipped")
void testTrackedJarSkipped() throws Exception {
    Path drivers = Files.createDirectories(temp.resolve("drivers"));
    serviceOnlyJar(drivers.resolve("a-tracked.jar"), "no.such.Driver\n");
    Path h2 = copyH2(drivers);
    isolate();
    try (DriverLoader.Drivers loaded = DriverLoader.open(drivers, thread.getContextClassLoader(),
            jar -> jar.getFileName().toString().equals("a-tracked.jar"))) {
        assertThat(loaded.jars()).containsExactly(h2);
        assertThat(loaded.skipped()).containsExactly(drivers.resolve("a-tracked.jar"));
        assertThat(((URLClassLoader) loaded.loader()).getURLs()).hasSize(1);
        isolatedH2 = ((DelegatingDriver) loaded.registered().getFirst()).wrapped().getClass();
        assertThat(log()).contains("drivers/a-tracked.jar: tracked by Git; not loaded");
        assertThat(log()).noneMatch(line -> line.contains("no.such.Driver"));
    }
}

@Test
@DisplayName("Should load nothing, as for an empty folder, when every JAR is tracked")
void testAllTracked() throws Exception {
    Path drivers = Files.createDirectories(temp.resolve("drivers"));
    serviceOnlyJar(drivers.resolve("x.jar"), "no.such.Driver\n");
    try (DriverLoader.Drivers loaded = DriverLoader.open(drivers, previousLoader, jar -> true)) {
        assertThat(loaded.jars()).isEmpty();
        assertThat(loaded.loader()).isNull();
        assertThat(loaded.skipped()).hasSize(1);
    }
}

@Test
@DisplayName("Should skip a JAR committed or only staged in Git, and load an untracked one")
void testGitTrackedAndStaged() throws Exception {
    Assumptions.assumeTrue(gitAvailable(), "git is not on the PATH");
    Path ws = Files.createDirectories(temp.resolve("ws"));
    Path drivers = Files.createDirectories(ws.resolve("drivers"));
    serviceOnlyJar(drivers.resolve("committed.jar"), "no.such.Driver\n");
    serviceOnlyJar(drivers.resolve("staged.jar"), "no.such.Driver\n");
    serviceOnlyJar(drivers.resolve("mine.jar"), "no.such.Driver\n");
    // git init; add + commit committed.jar; add staged.jar (no commit) — helper as in GitTrackingTest
    try (DriverLoader.Drivers loaded = DriverLoader.open(drivers, previousLoader)) {
        assertThat(loaded.skipped()).extracting(p -> p.getFileName().toString())
                .containsExactly("committed.jar", "staged.jar");
        assertThat(loaded.jars()).extracting(p -> p.getFileName().toString()).containsExactly("mine.jar");
    }
}
```

Copy the `git(...)` and `gitAvailable()` helpers from `GitTrackingTest` (same hooks/gpg/user flags).

- [ ] **Step 2: Run them to see them fail**

Run: `./mvnw test -pl idm-test-runner -am -Dtest=DriverLoaderTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: compilation failure (no 3-argument `open`, no `skipped()`).

- [ ] **Step 3: Implement** the Interfaces above in `DriverLoader`. Partition `jars(driversFolder)` into loaded and skipped before building the `URLClassLoader`; log each skipped JAR at WARN as `<shown>: tracked by Git; not loaded`; when no JAR is left, return `new Drivers(List.of(), null, List.of(), skipped)`. Add `runner.drivers.tracked` to both message files. Update the class Javadoc to say tracked JARs are left out and why (code a pull brought in runs on the tester's machine).

- [ ] **Step 4: Run the tests**

Run: same command as Step 2, then `./mvnw test -pl idm-test-runner -am -Dtest='DriverLoaderTest,DriverCheckTest,Messages*' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS (a message-bundle completeness test, if any, sees both keys).

- [ ] **Step 5: Commit**

```bash
git add idm-test-runner/src/main/java/com/idm/test/runner/DriverLoader.java \
  idm-test-runner/src/test/java/com/idm/test/runner/DriverLoaderTest.java \
  idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties \
  idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages_es.properties
git commit -m "feat(runner): never load a driver JAR that Git tracks

ITF-103

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Runs and Test connection say which JAR was skipped

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/run/RunService.java` (~line 190, after `DriverLoader.open`)
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/lab/ConnectionTester.java` (`database(...)`, ~line 426)
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/RunCommandTest.java`, `idm-test-runner/src/test/java/com/idm/test/runner/ui/lab/ConnectionTesterTest.java`

**Interfaces:**
- Consumes: `Drivers.skipped()`, `DriverLoader.shown(Path, Path)`, key `runner.drivers.tracked` (Task 1).
- Produces: nothing new for later tasks.

- [ ] **Step 1: Write the failing tests**

`RunCommandTest` (beside "Should warn when secrets.env is tracked by Git and still run", reuse its `git` helpers and workspace setup):

```java
@Test
@DisplayName("Should not load a driver JAR tracked by Git, warn with the fix, and still run")
void testTrackedDriverWarned() throws Exception {
    Assumptions.assumeTrue(gitAvailable(), "git is not on the PATH");
    // workspace as in the secrets.env test; a jar "drivers/my driver.jar" (any small valid jar),
    // git init, add + commit that jar
    // run the workspace's scenarios as the secrets.env test does
    assertThat(err()).contains("drivers/my driver.jar is tracked by Git and was not loaded; "
            + "remove it with 'git rm --cached drivers/my driver.jar'");
    // exit code is the same as that test's (the run goes on)
}
```

`ConnectionTesterTest`:

```java
@Test
@DisplayName("Database: when the only driver JAR was skipped as tracked by Git, the result names it")
void testDatabaseTrackedDriver() throws Exception {
    Assumptions.assumeTrue(gitAvailable(), "git is not on the PATH");
    Path drivers = Files.createDirectories(temp.resolve("drivers"));
    // a jar drivers/vendor.jar whose service file names no.such.Driver; git init in temp; add + commit it
    ConnectionTester.Result result = test("database:hr", props("idm.test.databases.hr.jdbc-url", "jdbc:nosuch://db.test/hr"));
    assertThat(result.ok()).isFalse();
    assertThat(result.message()).contains("drivers/vendor.jar is tracked by Git and was not loaded");
}
```

- [ ] **Step 2: Run them to see them fail**

Run: `./mvnw test -pl idm-test-runner -am -Dtest='RunCommandTest#testTrackedDriverWarned,ConnectionTesterTest#testDatabaseTrackedDriver' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL — no warning text; result says "no JDBC driver for …".

- [ ] **Step 3: Implement**
  - `RunService`: after `DriverLoader.open`, for each `drivers.skipped()` jar, `events.warning(m, Messages.render(m, early))` with `m = Message.of("runner.drivers.tracked", DriverLoader.shown(workspace.drivers(), jar))`, the same way the `secrets.env` warning is emitted.
  - `ConnectionTester.database`: where it now returns `runner.ui.lab.noDriver` (both branches), return `Outcome.failed("runner.drivers.tracked", DriverLoader.shown(driversFolder, first skipped))` instead when `drivers.skipped()` is not empty. A successful connection is unaffected.

- [ ] **Step 4: Run the tests**

Run: `./mvnw test -pl idm-test-runner -am -Dtest='RunCommandTest,ConnectionTesterTest,DriverLoaderTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add idm-test-runner/src/main/java/com/idm/test/runner/run/RunService.java \
  idm-test-runner/src/main/java/com/idm/test/runner/ui/lab/ConnectionTester.java \
  idm-test-runner/src/test/java/com/idm/test/runner/RunCommandTest.java \
  idm-test-runner/src/test/java/com/idm/test/runner/ui/lab/ConnectionTesterTest.java
git commit -m "feat(runner): warn about a skipped tracked driver JAR in runs and Test connection

ITF-103

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Starter .gitignore and docs

**Files:**
- Modify: `idm-test-runner/src/main/resources/com/idm/test/runner/init/gitignore`
- Modify: `idm-test-runner/src/main/resources/com/idm/test/runner/init/drivers-README.md`
- Modify: `docs/guides/runner.md` (starter-files list ~line 149, secrets paragraph ~201 if it lists the ignore rules, "Other databases" ~461, Troubleshooting table ~505)
- Modify: `docs/guides/workbench.md` (the database **Test connection** text, ~line 254, one sentence)
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/InitCommandTest.java`

**Interfaces:**
- Consumes: the message text of `runner.drivers.tracked` (Global Constraints) for the Troubleshooting row.

- [ ] **Step 1: Write the failing test** — in `testInitWritesStarterWorkspace`, change the `.gitignore` assertion to:

```java
assertThat(Files.readAllLines(target.resolve(".gitignore"))).contains("secrets.env", "reports/", "drivers/*.jar");
```

and in the same test:

```java
assertThat(Files.readString(target.resolve("drivers/README.md"))).contains("not committed", "drivers/*.jar");
```

- [ ] **Step 2: Run it to see it fail**

Run: `./mvnw test -pl idm-test-runner -am -Dtest=InitCommandTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL on `drivers/*.jar`.

- [ ] **Step 3: Implement**
  - `init/gitignore`: add the line `drivers/*.jar`.
  - `init/drivers-README.md`: keep the current text; add that driver JARs are per tester and not committed (`.gitignore` has `drivers/*.jar`), because a driver runs code on every run and a committed one would run on every tester's machine after a pull; a JAR Git tracks is not loaded. Must contain the phrases `not committed` and `drivers/*.jar`.
  - `runner.md`: the starter-files line says `.gitignore` lists `secrets.env`, `reports/` and `drivers/*.jar`; "Other databases" gets the same per-tester explanation, the skip rule, and the note that a workspace made before this change needs `drivers/*.jar` added to its `.gitignore` by hand; a Troubleshooting row for the `runner.drivers.tracked` text (as a warning: run `git rm --cached drivers/<name>.jar`, commit, run again). Check whether the Troubleshooting intro ("Each message below stops the run with exit code 2") fits a warning; if not, put the row where the `secrets.env is tracked` row is and match its wording.
  - `workbench.md`: one sentence that **Test connection** for a database also leaves out driver JARs Git tracks and names them.

- [ ] **Step 4: Run the test, then the runner module**

Run: `./mvnw test -pl idm-test-runner -am`
Expected: PASS (BUILD SUCCESS).

- [ ] **Step 5: Commit**

```bash
git add idm-test-runner/src/main/resources/com/idm/test/runner/init/gitignore \
  idm-test-runner/src/main/resources/com/idm/test/runner/init/drivers-README.md \
  idm-test-runner/src/test/java/com/idm/test/runner/InitCommandTest.java \
  docs/guides/runner.md docs/guides/workbench.md
git commit -m "feat(init): ignore driver JARs in new workspaces; document per-tester drivers

ITF-103

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Finish

Full suite `./mvnw test` green (ERROR log lines from failure-path tests are expected), then merge `feat/itf-103-drivers-out-of-git` into main with `--no-ff`. Do not push.
