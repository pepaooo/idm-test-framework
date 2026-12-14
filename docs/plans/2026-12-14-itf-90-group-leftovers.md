# ITF-90 Test-Group Leftovers Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close the ten small leftovers of ITF-79 and ITF-89: one broken contract, two duplicated rules, a miscounting summary word, and test and doc gaps.

**Architecture:** Four tasks, each with its own test cycle:
- **Task 1, engine:** stream close, a shared binding rule, the HTML grouping, and a `TestCase` test.
- **Task 2, selection and last results:** pattern order moves into `ScenarioSelection`, case-key matching in `LastRuns`, and small tidies.
- **Task 3, wording:** "tests" instead of "scenarios" in the console and the workbench.
- **Task 4, scenarios module and docs:** the isolation test and doc notes.

**Tech Stack:** Java 25, JUnit 5, AssertJ, Maven; React + TypeScript with Vitest for the workbench strings.

**Spec:** `docs/specs/2026-12-14-itf-90-group-leftovers-design.md`

## Global Constraints

- **Single-test files unchanged:** their results, reports or messages change in nothing but the summary word.
- **Order unchanged:** the order of the selected tests does not change for any command.
- **Message keys:** keep their names (`runner.console.summary`, `runner.console.validated`, `ui.run.scenarios.one`, `ui.run.scenarios.other`).
- **Both languages:** every changed message changes in English and Spanish.
- **Engine:** stays Spring-free.
- **Branch:** code goes on `feat/itf-90-group-leftovers`, off main.
- **Staging:** stage files by name, never `git add -A` or a directory. Never read anything under `idm-test-scenarios/src/test/resources/scenarios-real/`.
- **Commit messages** end with a line `ITF-90`, a blank line, then `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Zero tests.** A summary with zero tests reads "0 tests", never "0 test". (Task 3)
2. **Overlapping patterns.** `--scenario 'b*' --scenario 'a*' --scenario 'b*'` (a repeated or overlapping pattern) orders each file by the **first** pattern that names it. (Task 2)
3. **A case name that looks like a path.** In `LastRuns`, a case name containing `.yaml` in its middle, like `create.yaml copy`, is still treated as a case. Only a name ending in `.yaml` or `.yml`, or containing `/`, is treated as a file. (Task 2)
4. **A group whose first result has no group.** The HTML group heading shows the group's name from whichever result carries it. (Task 1)
5. **A null stream.** `loadDocument(null, "a#b.yaml")` throws the `#` problem and does not fail on the close. (Task 1)

---

### Task 1: Engine — stream close, one binding rule, HTML grouping, `TestCase` test

**Files:**
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioLoader.java` (`loadDocument`, the `#` check)
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioValidator.java` (the `set` branch around lines 133-150; the `as` branch around lines 232-240)
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioFiles.java` (delete `bindings`, around line 199; use the new method at line 117)
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/result/HtmlReportWriter.java` (around lines 143 and 157)
- Test: `ScenarioLoaderTest`, `ScenarioValidatorTest`, `HtmlReportWriterTest`, `ScenarioFilesTest` (and drop its unused `import java.util.List;`)

**Interfaces:**
- Produces `public static Set<String> boundNames(List<StepSpec> steps)` on `ScenarioValidator`.
  - It returns, in order: every `set:` key except `description`, and every `as:` value (`String.valueOf`).
  - It also has a private per-step form, `boundNames(StepSpec step)`, that the validator's `set` and `as` branches iterate. The validator gets a step's names only from that form; it still reads each value through `step.params().get(name)` for its checks. Behaviour and messages are unchanged.

- [ ] **Step 1: Write the failing tests**
  - **`ScenarioLoaderTest.testHashCheckClosesStream`**, display name `"Should close the stream when it refuses a path with #"`.
    - Use a `ByteArrayInputStream` subclass that records `close()`.
    - `loadDocument(stream, "a#b.yaml")` throws `ValidationException`, and the stream is closed.
    - Then `loadDocument(null, "a#b.yaml")` also throws `ValidationException`, whose framed reason key is `validation.load.hashInName`, read as `((Message) e.detail().args().getLast()).key()`.
  - **`ScenarioValidatorTest.testBoundNames`:**
    - Steps: `set: {description: x, a: 1, b: 2}`, then `ldap.read` with `as: r`, then `ldap.verify` with no `as`.
    - `ScenarioValidator.boundNames(steps)` contains exactly `a`, `b`, `r`, in that order.
  - **`HtmlReportWriterTest.testGroupFromAnyResult`**, display name `"Should group a file's results when any of them belongs to a group"`.
    - Two results of `g.yaml`: the first with no `group`, then one with `group: "G"` and `testCase: "two"`.
    - The HTML contains exactly one `<section class="group">`, and the heading contains `G`.
  - **`ScenarioFilesTest.testInvalidSingleFileCase`**, display name `"Should give an invalid single-test file one case with no scenario, its problem, and no cleanup of its own"`.
    - Read a single-test file whose step type is unknown.
    - `cases()` has one case, with `valid()` false, `scenario()` null, `problem()` not null, `caseCleanupSize()` 0, and `key()` `"g.yaml"`.
    - This test pins existing behaviour, so it may pass at once. Say so in the commit message.

- [ ] **Step 2: Run, and see the first three fail**

Run: `./mvnw -q test -pl idm-test-engine -am -Dtest='ScenarioLoaderTest,ScenarioValidatorTest,HtmlReportWriterTest,ScenarioFilesTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected:
- `testHashCheckClosesStream` fails on the closed assertion.
- `testBoundNames` fails to compile.
- `testGroupFromAnyResult` fails.

- [ ] **Step 3: Implement**
  - **`loadDocument`:** before throwing the `#` problem, close `yaml` when it is not null, ignoring an `IOException` from the close.
  - **`boundNames`:** add it, use it in the validator branches, and replace `ScenarioFiles.bindings` with it.
  - **`HtmlReportWriter`:**
    - group when `ofFile.stream().anyMatch(r -> r.group() != null)`;
    - `appendGroup` takes the name from the first result whose `group()` is not null.

- [ ] **Step 4: Run the engine module**

Run: `./mvnw -q test -pl idm-test-engine -am`
Expected: BUILD SUCCESS, 0 failures.

- [ ] **Step 5: Commit** the five main and test files by name, as `fix(engine): close the stream on the # check; one binding rule; group a file by any result (ITF-90)`.

---

### Task 2: Selection order and last results

**Files:**
- Modify: `idm-test-wiring/src/main/java/com/idm/test/wiring/ScenarioSelection.java` (`load`)
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ValidateCommand.java` (delete `inPatternOrder`, around lines 79-104, and its call)
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/LastRuns.java` (the `startsWith(source + "#")` in `lastOutcomes`)
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/ScenarioProblems.java` (around line 288: import `java.util.Collections`)
- Test: `ScenarioSelectionTest`, `LastRunsTest`, `FilesControllerTest`

**Interfaces:**
- `ScenarioSelection.load(ScenarioSource, List<String>, ScenarioValidator)` keeps its signature.
  - Its `files()` now come in the order of the first pattern that names each file, with folder order among the files of one pattern. Each file's cases keep their order.
  - With no pattern or one pattern, the order is unchanged.
- In `LastRuns`, a new private static helper `boolean caseOf(String key, String source)` returns true when `key` starts with `source + "#"` and the rest has no `/` and does not end in `.yaml` or `.yml`.

- [ ] **Step 1: Write the failing tests**
  - **`ScenarioSelectionTest.testPatternOrder`**, display name `"Should take files in the order of the first pattern that names each"`.
    - Files `a.yaml`, `b1.yaml`, `b2.yaml`.
    - Patterns `["b*", "a*", "b1*"]` give `files()` source names `b1.yaml`, `b2.yaml`, `a.yaml`.
    - Patterns `["a*"]` give `a.yaml`.
  - **`LastRunsTest.testOtherFileWithHashIsNotACase`**, display name `"Should not take another file's key, whose name holds #, for a case"`.
    - Newer run: `setup("app.yaml")`. Older run: `finding("app.yaml#2.yaml")`.
    - `lastOutcomes(ws, Set.of("app.yaml", "app.yaml#2.yaml"))` contains only `app.yaml` → SETUP and `app.yaml#2.yaml` → FINDING.
  - **`LastRunsTest.testCaseNameWithYamlInside`:**
    - Newer run: `setup("app.yaml")`. Older run: `inCase(passed("app.yaml"), "create.yaml copy")`.
    - `lastOutcomes(ws, Set.of("app.yaml", "app.yaml#create.yaml copy"))` contains only `app.yaml` → SETUP. The case is still a case, hidden by the newer whole-file result.
  - **`FilesControllerTest.testCreateRefusals`:** add `refusals.put("scenarios/a#b.yaml", "ui.file.badName");`. It passes at once; this is coverage of the HTTP path.

- [ ] **Step 2: Run, and see the first two fail**

Run: `./mvnw -q test -pl idm-test-runner -am -Dtest='ScenarioSelectionTest,LastRunsTest,FilesControllerTest' -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.test.failure.ignore=true`
Expected:
- `testPatternOrder` fails, because the files come in folder order.
- `testOtherFileWithHashIsNotACase` fails, because the `app.yaml#2.yaml` entry is missing.

- [ ] **Step 3: Implement**
  - Move the ordering from `ValidateCommand.inPatternOrder` into `ScenarioSelection.load` (a stable sort by first-pattern index), and delete it from `ValidateCommand`.
  - Add `caseOf` in `LastRuns` and use it where `startsWith(source + "#")` is used today.
  - Import `Collections` in `ScenarioProblems`.

- [ ] **Step 4: Run the wiring and runner modules**

Run: `./mvnw -q test -pl idm-test-wiring,idm-test-runner -am`
Expected: BUILD SUCCESS, 0 failures. The existing `ValidateCommandTest` and `RunCommandTest` order assertions still pass.

- [ ] **Step 5: Commit** the changed files by name, as `refactor: pattern order in ScenarioSelection; a case key never another file's (ITF-90)`.

---

### Task 3: "tests", not "scenarios"

**Files:**
- Modify: `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties` and `messages_es.properties` (`runner.console.summary`, `runner.console.validated`, around line 700)
- Modify: `idm-test-runner/src/main/frontend/src/i18n/en.json` and `es.json` (`ui.run.scenarios.one` and `.other`, around line 339)
- Modify the tests asserting the old text: `ConsoleProgressTest`, `RunCommandTest`, `ValidateCommandTest` (Java), and `RunPanel.test.tsx` (front end)
- Docs: `docs/guides/runner.md` (around lines 257 and 273) and `docs/guides/workbench.md` (around line 458)

**Exact texts:**
- `runner.console.summary={0,choice,0#0 tests|1#1 test|1<{0,number,integer} tests}: {1} passed, {2} failed`
- `runner.console.validated={0,choice,0#0 tests|1#1 test|1<{0,number,integer} tests}: {1} valid, {2} invalid`
- Spanish: the same patterns with `pruebas` and `prueba`, followed by the existing `: {1} superados, {2} fallidos` and `: {1} válidos, {2} no válidos`.
- `ui.run.scenarios.one`: `"{count} test"`. `ui.run.scenarios.other`: `"{count} tests"`. Spanish: `"{count} prueba"` and `"{count} pruebas"`.

- [ ] **Step 1: Write the failing tests.**
  - Change every Java assertion of `N scenarios:` to `N tests:`, and `1 scenarios:` to `1 test:`.
  - In `ConsoleProgressTest`, add `testZeroTests`: the summary for 0 tests reads `0 tests: 0 passed, 0 failed`.
  - In `RunPanel.test.tsx`, change `5 scenarios:` to `5 tests:`, including in the two test titles.

- [ ] **Step 2: Run and see them fail**

Run: `./mvnw -q test -pl idm-test-runner -am -Dtest='ConsoleProgressTest,RunCommandTest,ValidateCommandTest' -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.test.failure.ignore=true`
Then, with the front end's Node on `PATH` (see CLAUDE.md), run `npx vitest run src/run/RunPanel.test.tsx` inside `idm-test-runner/src/main/frontend`.
Expected: the changed assertions fail.

- [ ] **Step 3: Change the four catalogue entries and the two docs pages to the exact texts above**

- [ ] **Step 4: Run the runner module (Java and front end)**

Run: `./mvnw -q test -pl idm-test-runner -am`
Expected: BUILD SUCCESS, 0 failures.

- [ ] **Step 5: Commit** the changed files by name, as `fix: summaries count tests, not scenarios (ITF-90)`.

---

### Task 4: Isolation test through selection; doc notes

**Files:**
- Modify: `idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ScenarioSupportIsolationTest.java` (around line 69)
- Docs:
  - `docs/guides/runner.md`: the Compatibility paragraph, plus wrapping lines 52-53
  - `docs/guides/workbench.md`: the run panel paragraph, plus wrapping lines 139-140

- [ ] **Step 1: Restore selection in the isolation test**
  - After `scenarioFiles`, build a validator in the isolated loader: `Class.forName("com.idm.test.engine.ScenarioValidator", true, loader)` with the `(Map, Set)` constructor, given `Map.of()` and `Set.of()`.
  - Then `invoke(support, "select", new Class<?>[]{String.class, String.class, validatorClass}, "scenarios", null, validator)`.
  - The test's existing assertion (no embedded base class loaded) must still hold.

- [ ] **Step 2: Run it**

Run: `./mvnw -q test -pl idm-test-scenarios -am -Dtest=ScenarioSupportIsolationTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS. This puts back coverage, so there is no RED.

- [ ] **Step 3: Docs**
  - **`runner.md`, Compatibility paragraph:** add that a file that still has `#` in its name no longer loads, and that in a run it may appear as `name › rest`; rename it.
  - **`workbench.md`, run panel:** add one line saying the same.
  - **Both files:** wrap the over-long lines to the file's width (about 100 characters).

- [ ] **Step 4: Run the modules that check docs**

Run: `./mvnw -q test -pl idm-test-scenarios -am`
Expected: BUILD SUCCESS, including `ShippedExamplesTest` and `ScenarioReferenceTest`.

- [ ] **Step 5: Commit** the test and the two docs by name, as `test, docs: isolation test goes through selection; note on old # files (ITF-90)`.
