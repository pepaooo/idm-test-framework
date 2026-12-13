# Several test cases in one scenario file — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A scenario file may be a group: shared `fixtures`/`setup`/`cleanup` and named test cases under `tests:`. Each test case runs, fails and reports on its own, and can be selected alone with `file#case`.

**Architecture:** The loader reads a file into a `ScenarioDocument` (single or group). `ScenarioFiles.read` expands a group into one ordinary `Scenario` per test case (effective setup + steps, case cleanup + group cleanup) and validates each one, so `ScenarioEngine` does not change. A `TestCase` carries the file, group name, case name and section sizes. It labels results afterwards: `group` and `testCase` on `ScenarioResult`, `section` on `StepResult`. Every place that loads files today goes through `ScenarioFiles` and the shared `ScenarioSelection` (wiring module).

**Tech Stack:** Java 25, Spring Boot 4.1.1, Jackson 3 YAML, JUnit 5/AssertJ, React+TS+Vitest.

**Spec:** `docs/specs/2026-12-13-test-groups-in-one-file-design.md` (ITF-79; plan tasks 1–9 are ITF-80 to ITF-88)

## Global Constraints

- `ScenarioEngine` run semantics do not change; the engine module stays Spring-free (`NoSpringDependencyTest`).
- A single-test file (top-level `steps:`) behaves and serialises exactly as today: no `group`, `testCase` or `section` in its JSON.
- Test key: `sourceName` for a single-test file, `sourceName + "#" + caseName` for a test case. Used for events, last results, run rows and selection.
- Selection pattern: `file-glob` or `file-glob#case-glob`, split at the **first** `#`. The case glob matches the case name exactly as written (glob syntax, case-sensitive).
- Case names: non-blank, unique within the file, no `#`, no line break.
- No secret value in any response, event, log, report or DOM. Masking and rebuilding results (`ResultText.result`, `SecretMask.result`, `LastRuns.outline`, the PDF rebuild) must carry `group`, `testCase` and `section` through unchanged.
- Every new user-facing message gets English and Spanish text (`messages.properties` / `messages_es.properties` of the owning module).
- Examples use generic names only (`appa`, `usermgmt`, `o=data`), never customer names.
- Code goes on branch `feat/itf-79-test-groups` off `main`, merged locally with `--no-ff`; nothing is pushed. Each commit message has `ITF-79` (or the task's subtask id) on its own line before `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Stage files by name, never `git add <dir>` or `-A`.

## Review Focus

1. **Case names with glob characters or spaces** (`create [admin]`, `a*b`, `modify - department`): running that one case from the workbench or with an escaped pattern runs exactly it. Test in Task 4 (`ScenarioGlob`) and Task 7 (`RunsController`).
2. **The same case name in two files, including subfolders** (`a/app.yaml#create`, `b/app.yaml#create`): keys, last results and run rows don't collide. Test in Task 7 (`LastRunsTest`) and Task 8 (`runStore`).
3. **`results.json` written before this change** (no `group`, `testCase` or `section`): read by `LastRuns`, the PDF rebuild and the runs view without error. A single-test result is byte-identical. Test in Task 3.
4. **Stop pressed in the middle of a group:** the running case stops as today, its cleanup is skipped, and later cases are not run and are counted as never reached. Test in Task 6.
5. **The group setup is invalid and one case overrides it:** the overriding case still loads and runs, and the others fail with the group problem, which `idmtest validate` prints once. Test in Task 2 and Task 6.

---

### Task 1: Group model and loader (idm-test-engine)

**Files:**
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/model/ScenarioDocument.java`, `ScenarioGroup.java`, `TestCaseSpec.java`
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioLoader.java`; both engine message catalogs
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioLoaderTest.java`

**Interfaces:**
- Produces:
  - `public sealed interface ScenarioDocument permits ScenarioDocument.Single, ScenarioGroup` with `record Single(Scenario scenario) implements ScenarioDocument`
  - `public record ScenarioGroup(String name, String description, Map<String, FixtureSpec> fixtures, List<StepSpec> setup, List<StepSpec> cleanup, List<TestCaseSpec> tests) implements ScenarioDocument`. `setup`/`cleanup` are never null (empty list).
  - `public record TestCaseSpec(String name, String description, Map<String, FixtureSpec> fixtures, List<StepSpec> setup, List<StepSpec> steps, List<StepSpec> cleanup)`. `setup == null` means "inherit"; an empty list means "no setup".
  - `ScenarioLoader.loadDocument(InputStream yaml, String sourceName): ScenarioDocument`
  - `ScenarioLoader.load(...)` keeps its signature. For a group file it throws `ValidationException` with `validation.load.isGroup` (callers migrate in later tasks).

- [ ] **Step 1: Write the failing tests** in `ScenarioLoaderTest`:
  - `testLoadDocumentSingleFile`: an existing single file gives `Single` with the same `Scenario` as `load`.
  - `testLoadDocumentGroup`: a group with `fixtures`, `setup` (2 steps), `cleanup` (1) and three tests gives `ScenarioGroup`. The tests are in file order. Test 2 has `setup: []`, so its `setup()` is an empty list; test 1 has none, so its `setup()` is null.
  - `testGroupStructureErrors`, one assertion per message key:
    - `steps` and `tests` both present → `validation.load.stepsAndTests`
    - `tests` not a list, or an empty list → `validation.load.testsNotList` / `validation.load.testsEmpty`
    - a test that is not a map → `validation.load.testNotMap` (arg: 1-based position)
    - a missing or blank `name` → `validation.load.testNameRequired` (arg: position)
    - a duplicate name → `validation.load.testNameDuplicate` (arg: name)
    - a name with `#` or a line break → `validation.load.testNameInvalid`
    - an unknown key in a test → `validation.load.testUnknownKey` (args: name, key)
    - an unknown top-level key in a group → `validation.load.groupUnknownKey`
  - `testLoadRefusesGroup`: `load` on a group throws with `validation.load.isGroup`.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -Dtest=ScenarioLoaderTest`. Expected: compilation failure.
- [ ] **Step 3: Implement.** Read sections and fixtures with the existing `readSteps` and `readFixtures`. The `section` argument names the path for messages (`tests[2].steps`). Group top-level keys: `name, description, fixtures, setup, cleanup, tests`. Test keys: `name, description, fixtures, setup, steps, cleanup`. Add the new keys to both catalogs, with Spanish wording in the existing tone.
- [ ] **Step 4: Run** the same command, then `./mvnw test -pl idm-test-engine`. Expected: PASS, including the catalog tests.
- [ ] **Step 5: Commit** `feat(engine): load scenario groups`.

### Task 2: Expansion and per-case validation (idm-test-engine)

**Files:**
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioFiles.java`, `idm-test-engine/src/main/java/com/idm/test/engine/model/TestCase.java`, `ScenarioFile.java`
- Modify: `ValidationException.java` (structured location), `ScenarioValidator.java` (a cleanup-only check), both catalogs
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioFilesTest.java`

**Interfaces:**
- Consumes: Task 1 types.
- Produces:
  - `public record TestCase(String sourceName, String group, String name, Scenario scenario, ValidationException problem, int setupSize, int caseCleanupSize)`. Exactly one of `scenario` and `problem` is non-null. `group` and `name` are null for a single-test file.
    - `String key()`: the test key from Global Constraints.
    - `String label()`: `sourceName` or `sourceName + " › " + name`.
    - `boolean valid()`
  - `public record ScenarioFile(String sourceName, String group, List<TestCase> cases, List<ValidationException> problems)`. `problems` holds the distinct problems, group level first, then one per invalid case. A broken file (load or structure error) has no cases and exactly one problem.
  - `ScenarioFiles.read(InputStream yaml, String sourceName, ScenarioValidator validator): ScenarioFile`. It never throws `ValidationException`.
  - `ValidationException.where(): Optional<Where>`, with `public record Where(Section section, int index, String stepType, Message problem)` and `enum Section { FILE, STEP, CLEANUP }`. It is filled by every `Message` constructor and `forCleanup`.
  - Factory: `ValidationException.inTestCase(String sourceName, String testCase, String part, Where where)`, where `part` is one of `group-setup`, `group-cleanup`, `setup`, `steps`, `cleanup`, `fixtures`. The new frame keys are `validation.frame.case` (`{0}, test case "{1}": {2}`), `validation.frame.caseStep` (`{0}, test case "{1}", {2} step {3} ({4}): {5}`), `validation.frame.groupStep` (`{0}, group {1} step {2} ({3}): {4}`) and `validation.frame.groupCleanup` (`{0}, group cleanup entry {1} ({2}): {3}`). The `{2}` in `caseStep` is the part in words: "setup", "steps" or "cleanup", each from the catalog.
  - `ScenarioValidator.validateCleanup(List<StepSpec> cleanup, Set<String> known, String sourceName)`: public. It runs the existing `validateCleanupEntry` over the list.
- Expansion rules: as in the spec's "Rules" section. Validation order:
  1. **Group level, once:** build `Scenario(group.name, …, group.fixtures, group.setup, List.of())`. If the setup is non-empty, validate that scenario with `validate`; if it is empty, skip this check (each case's validation checks the fixtures it uses). Then check `group.cleanup` with `validateCleanup` against the group fixtures plus every `as:`/`set:` name the group setup binds. A failure here is the group problem.
  2. **Each case:** build the expanded scenario. A case that inherits the setup while the group setup is invalid gets the group problem without further checks. Otherwise, validate it with `validate`, using `Scenario(…, effectiveSetup + steps, caseCleanup)` so the group cleanup is left out. Map the thrown `Where` back with `setupSize` (an index below `setupSize` is `setup` or `group-setup`, the rest is `steps`).
  3. A case's `TestCase.scenario` is the full expansion, with the group cleanup appended after it passes.
  4. A single file goes through `validate` as today; its problem keeps today's frame unchanged.

- [ ] **Step 1: Write the failing tests** in `ScenarioFilesTest`, using `EngineFactory.validator(StepRegistry…)` or the registry the existing `ScenarioValidatorTest` uses:
  - `testSingleFileIsOneCase`: `key()` is the file name, and `group`, `name` and `problem` are null.
  - `testExpansion`: the case scenario's steps are the group setup followed by the case steps, and its cleanup is the case cleanup followed by the group cleanup. `setupSize` and `caseCleanupSize` are right. The description falls back to the group's.
  - `testSetupOverrideAndEmptySetup`: an override replaces the group setup, and `setup: []` leaves no setup steps.
  - `testCaseFixtureReplacesWhole`: a case `user` fixture with only `values` drops the group's `generate`.
  - `testGroupCleanupNotRevalidatedPerCase`: the group setup has `as: created` and the group cleanup uses `${created}`. A case overrides the setup without binding `created`, and that case is valid.
  - `testOneBadCaseDoesNotBlockOthers`: case 2 has an unknown step type. Case 1 and case 3 are valid. `problems` has one entry, with frame key `validation.frame.caseStep` and args `(file, "case 2", "steps", 1, type, …)`.
  - `testBadGroupSetupReportedOnce`: the group setup has an unknown step. Two inheriting cases get the same problem instance, and a case that overrides the setup is valid. `problems` has size 1 and frame key `validation.frame.groupStep`.
  - `testStructureErrorIsOneFileProblem`: a duplicate case name gives no cases and one problem.
  - `testSetupStepIndexMapping`: a bad parameter in the second case step, with a 2-step group setup, reports "steps step 2", not "step 4".
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -Dtest=ScenarioFilesTest`. Expected: compilation failure.
- [ ] **Step 3: Implement** as described above. Existing `ValidationException` messages and keys stay unchanged.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-engine`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(engine): expand groups into test cases, validated per case`.

### Task 3: Results and reports carry the group (idm-test-engine)

**Files:**
- Modify: `result/ScenarioResult.java`, `result/StepResult.java`, `result/ResultText.java`, `result/HtmlReportWriter.java`, `result/PdfReportWriter.java`, `result/EvidencePdf.java` (title only), `model/TestCase.java`, both catalogs
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/result/ScenarioResultTest.java`, `HtmlReportWriterTest.java`, `PdfReportWriterTest.java`, `JsonResultWriterTest.java`

**Interfaces:**
- Produces:
  - `ScenarioResult`: two new trailing components, `@JsonInclude(NON_NULL) String group` and `@JsonInclude(NON_NULL) String testCase`. Existing constructors keep their meaning and pass null.
    - `withTestCase(String group, String testCase): ScenarioResult`
    - `key()`: same rule as `TestCase.key()`
    - `label()`: `sourceName` or `sourceName + " › " + testCase`
    - `failureSummary` uses `label()` where it used `sourceName`.
  - `StepResult`: new trailing component `@JsonInclude(NON_NULL) String section`, either `"setup"` or `"steps"`, null for single-test files. Add `withSection(String)`.
  - `TestCase.label(ScenarioResult r): ScenarioResult` sets `group` and `testCase` (for a group case) and `section` on each step: `"setup"` when `index < setupSize`, else `"steps"`. `TestCase.label(StepResult s): StepResult` is for live events. Both return the input unchanged for a single-test file.
- [ ] **Step 1: Write the failing tests:**
  - `testSingleResultJsonUnchanged`: serialising a single-test result gives exactly the JSON from before. Compare against a literal written now from the current code.
  - `testOldJsonReadsBack`: a `results.json` without the new fields deserialises, with `group` and `testCase` null.
  - `testLabelSetsSections`: with `setupSize` 2 and 4 steps, the sections are `setup, setup, steps, steps`, and `testCase` and `group` are set.
  - `testFailureSummaryNamesCase`: the summary starts with `app.yaml › modify`.
  - `testResultTextKeepsGroupFields`: `ResultText.result` preserves `group`, `testCase` and each `section`.
  - HTML: results from two files are grouped by `sourceName` in run order. A group file shows a header with the group name and `passed/failed/total` (`report.group.summary`), then a `<details class="scenario">` per case with the case name in `span.name`. Each step from setup has a `report.step.setup` marker. A single-test file renders as today.
  - PDF: the scenario title is `sourceName · group › case` for a case, and unchanged otherwise.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -Dtest='ScenarioResultTest,HtmlReportWriterTest,PdfReportWriterTest,JsonResultWriterTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Fix every canonical-constructor call the compiler flags, keeping the new fields.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-engine`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(engine): results and reports name the test case and group`.

### Task 4: Shared selection and guards (idm-test-wiring)

**Files:**
- Modify: `idm-test-wiring/src/main/java/com/idm/test/wiring/ScenarioGlob.java`, `RealEnvironmentGuards.java`
- Create: `idm-test-wiring/src/main/java/com/idm/test/wiring/ScenarioSelection.java`
- Test: `idm-test-wiring/src/test/java/com/idm/test/wiring/ScenarioGlobTest.java`, `ScenarioSelectionTest.java` (new), `RealEnvironmentGuardsTest.java`

**Interfaces:**
- Consumes: `ScenarioFiles.read`, `ScenarioFile`, `TestCase`.
- Produces:
  - `public record ScenarioPattern(String file, String testCase)` (`testCase` null when there's no `#`), with `static ScenarioPattern parse(String pattern)`. The parse splits at the first `#`; an empty case part is an invalid pattern.
  - `ScenarioGlob.matchesCase(String caseGlob, String caseName): boolean`. It throws `InvalidPatternException` on a bad glob. `ScenarioGlob.select(names, pattern)` matches the file part only.
  - `ScenarioGlob.escape(String text): String`: escapes `\ * ? [ ] { } #`. It moves here from `RunsController.escapeGlob`, which is then deleted.
  - `ScenarioSelection.load(ScenarioSource source, List<String> patterns, ScenarioValidator validator): Selection` with `public record Selection(List<ScenarioFile> files, List<String> unmatched)`.
    - With no patterns, it takes every file and every case.
    - A file selected by a pattern with a case part keeps only the matching cases. A broken file stays as is, with its one problem.
    - Each case appears once, in file and then case order.
    - `unmatched` lists the patterns that matched no file, or (with a case part) no case in any loadable file.
  - `Selection.cases(): List<TestCase>` (all, in order), `Selection.runnable(): List<Scenario>` (the valid cases' scenarios).
  - `RealEnvironmentGuards.check(Environment, ScenarioSource, List<Scenario> selected, Locale, …same tail…)`: the overload computes needs from `selected`. The existing `List<String>` overload stays for `RealEnvironmentScenarios`; it loads every case of those files through `ScenarioFiles` (`loadForGuards`).
- [ ] **Step 1: Write the failing tests:**
  - `ScenarioGlobTest.testPatternSplit`: `"app*.yaml#mod*"` → `("app*.yaml","mod*")`; `"app.yaml"` → `("app.yaml", null)`; `"a#b#c"` → `("a","b#c")`; `"app.yaml#"` → invalid.
  - `testEscapedCaseMatchesExactly`: `matchesCase(escape("create [admin]"), "create [admin]")` is true; the same pattern against `"create a"` is false; `escape("a*b")` matches only `"a*b"`.
  - `ScenarioSelectionTest`, on a temp-dir `DirectoryScenarioSource` with one group file (3 cases) and one single file:
    - no pattern → 4 cases
    - `group.yaml#c*` → only the matching cases
    - `group.yaml#zzz` → `unmatched` = `["group.yaml#zzz"]`
    - a broken group file selected with a case pattern → one `ScenarioFile` with one problem and no `unmatched`
  - `RealEnvironmentGuardsTest` (existing): with a selection of one case that needs only LDAP, from a file whose other case needs database `appa`, the check is not refused for the missing database.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-wiring -am -Dtest='ScenarioGlobTest,ScenarioSelectionTest,RealEnvironmentGuardsTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-wiring -am`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(wiring): file#case selection; guards check only the selected cases`.

### Task 5: JUnit runners and the embedded corpus (idm-test-scenarios)

**Files:**
- Modify: `idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ScenarioSupport.java`, `YamlScenarioTest.java`, `ContainerScenarios.java`, `RealEnvironmentScenarios.java`, `ScenarioFilterTest.java`
- Create: `idm-test-scenarios/src/test/resources/scenarios/group-user-lifecycle-in-ldap.yaml`
- Test: `ScenarioFilterTest`, `YamlScenarioValidationTest`, `YamlScenarioTest` (runs the corpus)

**Interfaces:**
- Consumes: `ScenarioSelection`, `TestCase.label`, `ScenarioResult.key/label`.
- Produces: `ScenarioSupport.buildTests(...)` returns `List<DynamicNode>`. A group file becomes a `DynamicContainer` named after the file, with one `DynamicTest` per case, named after the case. A single file stays one `DynamicTest`. A broken file is one failing `DynamicTest` named after the file. An invalid case is a failing `DynamicTest` carrying its problem. `-Dscenario` accepts `file#case`; an unmatched pattern throws as today, naming the pattern.
- The corpus file uses the embedded LDAP only:
  - group fixture `user` (`random-user`)
  - group setup: `ldap.create` + `ldap.verify exists`
  - group cleanup: `ldap.delete`
  - cases: `create - attributes` (verify attributes); `modify - department` (`ldap.update` + verify); `override - no setup` (`setup: []`, its own `ldap.create` of a second DN bound with `as:`, and its own cleanup deleting it); `fixture override` (a case `user` fixture with a fixed `department`, verified)
- [ ] **Step 1: Write the failing tests:**
  - `ScenarioFilterTest.testCasePatternSelectsCases`: `group-user-lifecycle-in-ldap.yaml#modify*` builds one container holding one test.
  - `testUnknownCaseFails`: `…#nope` throws, naming the pattern.
  - `YamlScenarioValidationTest`: the corpus group file validates, with 4 valid cases.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-scenarios -am -Dtest='ScenarioFilterTest,YamlScenarioValidationTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: FAIL.
- [ ] **Step 3: Implement.** Label every result with its `TestCase` before `RunRecorder.write`.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-scenarios -am -Dtest=YamlScenarioTest -Dsurefire.failIfNoSpecifiedTests=false -Dscenario='group-*'`. Expected: 4 tests pass. Then run the whole `YamlScenarioTest`. Expected: PASS. `target/scenario-results.html` shows the group with `4/0/4`.
- [ ] **Step 5: Commit** `feat(scenarios): JUnit runners run groups as one test per case; example group`.

### Task 6: `idmtest run` and `idmtest validate` (idm-test-runner)

**Files:**
- Modify: `run/RunService.java` (`select`, `load`/`Loaded`, `checkDrivers`, guards call, `runAll`, `Tally`, the listener wrapper), `RunCommand.java`, `ValidateCommand.java`, `ConsoleProgress.java` if needed, `DriverCheck` callers
- Test: `RunCommandTest`, `ValidateCommandTest`, `run/RunServiceTest`

**Interfaces:**
- Consumes: `ScenarioSelection.load`, `Selection.cases()/runnable()`, `TestCase.label(...)`, `ScenarioResult.key()/label()`.
- Produces:
  - `RunEvents.runStarted(runId, keys, locale)`: the list holds **test keys**. `scenarioStarted(String key)` gets the test key too. The events of `stepFinished` carry `TestCase.label(step)`.
  - `Loaded` holds `List<TestCase>`: the valid cases run, and each invalid case or broken file becomes one failed result, which `Tally` counts.
  - `RunOutcome.total()` counts test cases.
  - Console: one line per test case, labelled `label()`.
  - `idmtest validate`: one `invalid` line per entry in each `ScenarioFile.problems()`, then `validated` per valid case (`label()`). The summary totals count test cases, plus one for each broken file.
  - Unmatched patterns → `UsageException` `runner.scenario.noMatch` (unchanged key; the pattern names the case part).
- [ ] **Step 1: Write the failing tests** on a temp workspace with the Task 5 group file copied in, plus an `ldap`-only profile already used by these tests:
  - `RunCommandTest.testGroupRunPrintsOneLinePerCase`: 4 lines like `group-user-lifecycle-in-ldap.yaml › modify - department`, and the summary total is 4.
  - `testRunOneCase`: `--scenario 'group-user-lifecycle-in-ldap.yaml#modify*'` → 1 line, total 1.
  - `testStopMidGroup`: stop after the first `scenarioFinished`. The outcome has passed=1, a stopped count of at most 1, and total 4; later cases are not run.
  - `ValidateCommandTest.testGroupProblemsListedOnce`: a file whose group setup has an unknown step and has 3 cases, one overriding setup. The group problem is printed once, there is 1 `validated` line, and the exit code is FAILED.
  - `testValidateBrokenGroupCountsOnce`: a duplicate case name gives one invalid line and a total of 1.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-runner -am -Dtest='RunCommandTest,ValidateCommandTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: FAIL.
- [ ] **Step 3: Implement.** Call `RealEnvironmentGuards.check` with `selection.runnable()`, and give `checkDrivers` the same list.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-runner -am`. Expected: PASS (the front-end build runs too).
- [ ] **Step 5: Commit** `feat(runner): run and validate test cases; counts per case`.

### Task 7: Workbench server (idm-test-runner `ui/`)

**Files:**
- Modify: `ui/ScenarioProblems.java`, `ui/api/ValidationController.java`, `ui/LastRuns.java`, `ui/WorkspaceFiles.java`, `ui/api/RunsController.java`, `ui/lab/LabSettings.java`
- Test: `ui/LastRunsTest`, `ui/WorkspaceFilesTest`, `ui/api/ValidationControllerTest`, `ui/api/RunsControllerTest`, the lab readiness test under `ui/lab/`

**Interfaces:**
- Produces:
  - `ScenarioProblems.check(String yaml, String sourceName, ScenarioValidator v): List<Problem>`, built from `ScenarioFiles.read(...).problems()`. The YAML locator reads the paths `setup[i]`, `cleanup[i]`, `tests[n]`, `tests[n].name`, `tests[n].steps[i]`, `tests[n].setup[i]`, `tests[n].cleanup[i]` and their `.param`, and `tests[n].fixtures.x`. The new frame keys map to these paths, using the case's position found by its name.
  - `LastRuns.lastOutcomes(workspace, wanted)`: unchanged signature, keyed by **test key**. A wanted plain file name also gets the worst outcome of its cases from the newest run containing any of them. `HistoryEntry` lookups accept a test key.
  - `WorkspaceFiles.Node` gains `List<CaseNode> testCases` (null for non-groups), with `public record CaseNode(String name, String lastResult)`. The tree reads each scenario with `ScenarioLoader.loadDocument` (no validation). An unreadable file gives no cases.
  - `RunsController`: an entry in `scenarios` may be `"scenarios/<path>#<case name>"`; it is turned into `escape(path) + "#" + escape(case)`. An unknown case → 404 `runner.ui.run.noSuchScenario`. `onlyFindings` filters by test key.
  - `LabSettings`: `scenarios(...)` returns `Map<String, List<Scenario>>` (all of a file's cases). `usedByScenarios` still names files.
- [ ] **Step 1: Write the failing tests:**
  - `LastRunsTest.testKeysByCase`: `a/app.yaml#create` failed and `b/app.yaml#create` passed come back as separate keys. The file `a/app.yaml` is `finding`.
  - `testOldResultsFile`: a results file without the new fields is still read.
  - `WorkspaceFilesTest.testGroupNodeListsCases`: case names come back in order, each with its last result.
  - Validation controller: a group file with problems in case 2 and case 3 returns two problems, each on the line of the offending step.
  - Runs controller: `{"scenarios":["scenarios/g.yaml#create [admin]"]}` starts a run whose `runStarted` keys are exactly `["g.yaml#create [admin]"]`.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-runner -am -Dtest='LastRunsTest,WorkspaceFilesTest,ValidationControllerTest,RunsControllerTest' -Dsurefire.failIfNoSpecifiedTests=false`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-runner -am`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(workbench): server side of test groups`.

### Task 8: Workbench front end (`idm-test-runner/src/main/frontend`)

**Files:**
- Modify: `src/run/types.ts`, `src/run/runStore.ts`, `src/run/RunPanel.tsx`, `src/run/RunButton.tsx`, `src/workbench/types.ts`, `src/workbench/FileTree.tsx`, the i18n catalogs under `src/i18n`
- Test: `runStore` tests in `src/run/*.test.ts*`, `FileTree.test.tsx`, `RunPanel.test.tsx`

**Interfaces:**
- Consumes: the Task 6/7 JSON: `ScenarioResult.group?`, `testCase?`, `StepResult.section?`, `TreeNode.testCases?: {name: string; lastResult: string | null}[]`, and `runStarted.scenarios` holding test keys.
- Produces:
  - `resultKey(r: ScenarioResult): string`: same rule as Java `key()`.
  - `resultLabel(r)`: `sourceName` or `sourceName › testCase`.
  - The run rows and selection in `runStore` are keyed by `resultKey`.
  - `scenarioPath(key)`: strips `#case` before mapping to the file path.
  - FileTree: a group file can be unfolded to show its case rows, each with its last-result marker and a run action that sends `scenarios/<path>#<case>`. Running the file row runs all cases.
  - RunPanel: shows `resultLabel`, and a "setup" tag on steps with `section === 'setup'`.
- [ ] **Step 1: Write the failing tests:**
  - runStore: two results `a/app.yaml#create` and `b/app.yaml#create` make two rows; a `scenarioStarted` of a key marks only that row.
  - FileTree: a node with `testCases` shows the case rows; clicking a case's run sends `["scenarios/g.yaml#modify - department"]`.
  - RunPanel: a setup step shows the setup tag; a single-test result shows no tag.
- [ ] **Step 2: Run** `npm test` in the front-end folder (Node on `PATH` as in CLAUDE.md). Expected: FAIL.
- [ ] **Step 3: Implement.** Add the English and Spanish strings.
- [ ] **Step 4: Run** `npm test && npm run build`, then `./mvnw test -pl idm-test-runner -am`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(workbench): test cases in the tree, runs and results`.

### Task 9: Docs

**Files:**
- Modify: `docs/guides/scenario-authoring.md` (a "Test groups" section: format, override, fixture replacement, cleanup order, selection), `docs/guides/runner.md` (`--scenario file#case`, counts), `docs/guides/workbench.md` (case rows, run one case), `docs/architecture/capabilities.md`, `docs/reference/specification.md` (file = group or single test), `README.md`, `CLAUDE.md` (the `-Dscenario='file#case'` example)
- Create: `docs/architecture/decisions/0010-test-groups-expand-at-load.md` (context, decision A, rejected B and C, consequences), and add it to `decisions/README.md`

- [ ] **Step 1:** Write the docs. Every YAML example is checked by hand against the Task 5 corpus file.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-scenarios -am -Dtest='ShippedExamplesTest,ScenarioReferenceTest' -Dsurefire.failIfNoSpecifiedTests=false` (the tests that check documented examples). Expected: PASS.
- [ ] **Step 3: Commit** `docs: test groups (ITF-79)`.
- [ ] **Step 4: Full build** `./mvnw clean install`. Expected: BUILD SUCCESS. Then merge `feat/itf-79-test-groups` into `main` with `--no-ff`.
