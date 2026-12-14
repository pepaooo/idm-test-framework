# ITF-89 Test-Group Follow-ups Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stop old results of renamed or removed cases from showing on a group file. Make the workbench stop reading old runs once it has every answer. Reject a `#` in a scenario file's path.

**Architecture:**
- `LastRuns.lastOutcomes` changes so that a file's own key means "a whole-file result, newer than every wanted case's result". It also stops reading results files once every wanted key is settled.
- The tree (`WorkspaceFiles`) and "Run findings" (`RunsController`) already fall back to that key when no case shows a result, so they need no logic change.
- `ScenarioLoader.loadDocument` refuses a source name that contains `#`. Every reader goes through it: `ScenarioFiles.read`, the tree, run requests and lab settings.

**Tech Stack:** Java 25, JUnit 5, AssertJ, Maven. There is no front-end change.

**Spec:** `docs/specs/2026-12-13-itf-89-group-followups-design.md`

## Global Constraints

- **Single-test files are unchanged:** their status, history, results and messages stay as they are.
- **A file that loads today still loads**, unless its path under `scenarios/` contains `#`.
- **The engine stays Spring-free.**
- **New messages need both catalogues:** `messages.properties` and `messages_es.properties`.
- **Branch:** code goes on `feat/itf-89-group-followups`, off main.
- **Staging:** stage files by name, never `git add -A` or a directory. Never read anything under `idm-test-scenarios/src/test/resources/scenarios-real/`.
- **Commit messages** end with a line `ITF-89`, a blank line, then `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **A renamed case's old failure, with no current case run yet.** The file shows no badge, and "Run findings" has nothing to run for it. (Task 1)
2. **One case was run after a whole-file failure.** That case shows its own result. Other cases show their own older results, as today. The file key gets no entry. (Task 1)
3. **A wanted case that never ran.** Reading may go through every file, but the answers are still correct. Early stopping must never drop an answer. (Task 1)
4. **A stopped record.** It is still skipped as today, and it never settles a key. (Task 1)
5. **A folder with `#` in its name** (for example `x#y/app.yaml`). The whole file is rejected, not only file names with `#`. (Task 2)

---

### Task 1: The bare file key means "whole-file result", and reading stops early

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/LastRuns.java` (`lastOutcomes`, about lines 90-140, and its Javadoc)
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/WorkspaceFiles.java`, the comment in `withResults` only, if its wording no longer fits
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/LastRunsTest.java`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/WorkspaceFilesTest.java`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/api/RunsControllerTest.java`

**Interfaces:**
- **Unchanged:** `public static Map<String, Outcome> lastOutcomes(Path workspace, Set<String> wanted)`.
- **New, package-private, for tests:** `static Map<String, Outcome> lastOutcomes(Path workspace, Set<String> wanted, Consumer<Path> onRead)`.
  - `onRead` is called with each results file just before it is parsed.
  - The public method delegates to it with `path -> {}`.

**The rule** (replaces the current `wholeFileNewest` / `cases` aggregate logic):
- Group the wanted keys by source name. A wanted key `S#c` is a wanted case of `S`. A wanted key `S` is the file key of `S`.
- Walk the results files newest first, as today, skipping records with no `sourceName` or with outcome `STOPPED`.
- For each source `S`, the first deciding record is the first record that is either a whole-file record (key == `S`) or a record of a **wanted** case of `S`. Records of unwanted cases are ignored entirely, since they may be of renamed or removed cases.
  - **If it is a whole-file record:**
    - wanted `S` gets that outcome;
    - every wanted case of `S` is settled with **no entry**, because a newer whole-file failure hides older case results.
  - **If it is a case record:**
    - wanted `S` is settled with **no entry**;
    - from then on, each wanted case of `S` takes the first record with its own key, and later whole-file records of `S` are ignored.
- A key is *settled* when it has an outcome or is decided to have none. Stop reading files when every wanted key is settled.
- Remove the worst-of-cases aggregate for a file key. The tree already computes a group file's badge from its case rows.

- [ ] **Step 1: Update the existing tests that assert the old aggregate**

In `LastRunsTest`:
- `testKeysByCase`: the `lastOutcomes` map no longer contains `"a/app.yaml"`. Assert `containsOnly` of the three case entries.
- `testFileResultIsWorstCase`: rename it to `testNoFileEntryWhenCasesRan`, with display name `"Should give a group file no entry of its own when its cases ran"`.
  - Expect the case entries only (`a/app.yaml#create` PASSED, `a/app.yaml#modify` FINDING).
  - Expect `lastOutcomes(ws, Set.of("a/app.yaml"))` to be empty. No wanted case means no deciding case record, and no whole-file record exists.
- `testWholeFileFailureHidesOlderCases`, last block: expect `containsOnly(a/app.yaml#create FINDING, a/app.yaml#modify PASSED)`, with no `a/app.yaml` entry.
- The `history(...)` assertions are unchanged.

- [ ] **Step 2: Write the new failing tests in `LastRunsTest`** (use the existing `writeResults`, `inCase`, `passed`, `finding` and `setup` helpers)

```java
@Test
@DisplayName("Should not give a group file the result of a case that is no longer wanted")
void testRenamedCaseDoesNotMarkFile() throws Exception {
    writeResults("20261020-090000-lab", Instant.parse("2026-10-20T07:00:00Z"), "["
            + inCase(finding("a/app.yaml"), "old") + "]");
    assertThat(LastRuns.lastOutcomes(ws, Set.of("a/app.yaml", "a/app.yaml#create"))).isEmpty();
    assertThat(LastRuns.lastOutcomes(ws, Set.of("a/app.yaml"))).isEmpty();
}

@Test
@DisplayName("Should give a whole-file failure to the file when it is newer than every wanted case, despite a newer unwanted case")
void testWholeFileWinsOverUnwantedNewerCase() throws Exception {
    writeResults("20261020-090000-lab", Instant.parse("2026-10-20T07:00:00Z"), "[" + setup("a/app.yaml") + "]");
    writeResults("20261021-090000-lab", Instant.parse("2026-10-21T07:00:00Z"), "["
            + inCase(passed("a/app.yaml"), "old") + "]");
    assertThat(LastRuns.lastOutcomes(ws, Set.of("a/app.yaml", "a/app.yaml#create")))
            .containsOnly(Map.entry("a/app.yaml", Outcome.SETUP));
}

@Test
@DisplayName("Should stop reading results files once every wanted test is settled")
void testStopsReadingOnceSettled() throws Exception {
    writeResults("20261019-090000-lab", Instant.parse("2026-10-19T07:00:00Z"), "[" + finding("b.yaml") + "]");
    writeResults("20261020-090000-lab", Instant.parse("2026-10-20T07:00:00Z"), "[" + setup("a/app.yaml") + "]");
    writeResults("20261021-090000-lab", Instant.parse("2026-10-21T07:00:00Z"), "["
            + inCase(passed("a/app.yaml"), "create") + "," + passed("b.yaml") + "]");
    List<Path> read = new ArrayList<>();
    assertThat(LastRuns.lastOutcomes(ws, Set.of("a/app.yaml", "a/app.yaml#create", "b.yaml"), read::add))
            .containsOnly(Map.entry("a/app.yaml#create", Outcome.PASSED), Map.entry("b.yaml", Outcome.PASSED));
    assertThat(read).hasSize(1);
}

@Test
@DisplayName("Should stop reading once a newer whole-file result settles a group file and its cases")
void testStopsAfterWholeFileResult() throws Exception {
    writeResults("20261020-090000-lab", Instant.parse("2026-10-20T07:00:00Z"), "["
            + inCase(passed("a/app.yaml"), "create") + "]");
    writeResults("20261021-090000-lab", Instant.parse("2026-10-21T07:00:00Z"), "[" + setup("a/app.yaml") + "]");
    List<Path> read = new ArrayList<>();
    assertThat(LastRuns.lastOutcomes(ws, Set.of("a/app.yaml", "a/app.yaml#create"), read::add))
            .containsOnly(Map.entry("a/app.yaml", Outcome.SETUP));
    assertThat(read).hasSize(1);
}

@Test
@DisplayName("Should not let a stopped record settle a test")
void testStoppedDoesNotSettle() throws Exception {
    writeResults("20261020-090000-lab", Instant.parse("2026-10-20T07:00:00Z"), "["
            + inCase(finding("a/app.yaml"), "create") + "]");
    writeResults("20261021-090000-lab", Instant.parse("2026-10-21T07:00:00Z"), "["
            + inCase(stopped("a/app.yaml"), "create") + "]");
    assertThat(LastRuns.lastOutcomes(ws, Set.of("a/app.yaml", "a/app.yaml#create")))
            .containsOnly(Map.entry("a/app.yaml#create", Outcome.FINDING));
}
```

- [ ] **Step 3: Write the tree and "Run findings" tests** (modelled on `WorkspaceFilesTest.testGroupWholeFileFailureWins` and `RunsControllerTest.testOnlyFindingsWholeFileFailure`)
  - **`WorkspaceFilesTest.testRenamedCaseLeavesNoBadge`**, display name `"Should show no result on a group file whose only results belong to a renamed case"`.
    - Setup: a group file `g.yaml` with cases `create` and `modify`, and one results file whose only record is case `old` of `g.yaml` with a finding.
    - Expect the file node's result to be null, and both case nodes' results to be null.
  - **`RunsControllerTest.testOnlyFindingsIgnoresRenamedCase`**, same setup.
    - `POST /api/runs` with `onlyFindings: true` for `scenarios/g.yaml` returns 400 with `runner.ui.run.noFindings`.

- [ ] **Step 4: Run and see the new tests fail**

Run: `./mvnw -q test -pl idm-test-runner -am -Dtest='LastRunsTest,WorkspaceFilesTest,RunsControllerTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: the new and updated tests FAIL. The `onRead` overload doesn't compile until Step 5, which counts as the RED for those two tests.

- [ ] **Step 5: Implement the rule above in `LastRuns.lastOutcomes`, with the `onRead` overload, and rewrite its Javadoc to state the rule**

- [ ] **Step 6: Run the runner module's tests**

Run: `./mvnw -q test -pl idm-test-runner -am`
Expected: BUILD SUCCESS, 0 failures. This also builds and tests the front end, which has no change.

- [ ] **Step 7: Commit**

```bash
git add idm-test-runner/src/main/java/com/idm/test/runner/ui/LastRuns.java idm-test-runner/src/test/java/com/idm/test/runner/ui/LastRunsTest.java idm-test-runner/src/test/java/com/idm/test/runner/ui/WorkspaceFilesTest.java idm-test-runner/src/test/java/com/idm/test/runner/ui/api/RunsControllerTest.java
git commit -m "fix(workbench): a group file's own result is a whole-file result only; stop reading runs once settled (ITF-89)"
```

Add `WorkspaceFiles.java` to the `git add` line if its comment changed.

---

### Task 2: Reject `#` in a scenario file's path; docs

**Files:**
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioLoader.java` (`loadDocument`, first check, before the `yaml == null` check)
- Modify: `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties` and `messages_es.properties` (beside `validation.load.*`)
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioLoaderTest.java`
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioFilesTest.java`
- Modify test: `idm-test-wiring/src/test/java/com/idm/test/wiring/ScenarioSelectionTest.java:181-184`. It currently expects `a#b.yaml` to load as a test.
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ValidateCommandTest.java`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/api/ValidationControllerTest.java`
- Docs:
  - `docs/guides/runner.md` (about lines 305-316)
  - `docs/guides/scenario-authoring.md` (about line 310, plus the "Rules" list of the "Test groups" section)
  - `docs/reference/running-tests.md` (about line 64)

**Interfaces:**
- **Produces:** message key `validation.load.hashInName`, no arguments. The exception is `new ValidationException(sourceName, Message.of("validation.load.hashInName"))`, a whole-file problem.
- **English text, exact:** `validation.load.hashInName=the path of a scenario file may not contain "#" ("#" selects a test case); rename the file`
- **Spanish text, exact:** `validation.load.hashInName=la ruta de un archivo de escenario no puede contener "#" ("#" selecciona un caso de prueba); cambie el nombre del archivo`

- [ ] **Step 1: Write the failing tests**
  - **`ScenarioLoaderTest.testHashInPathRejected`**, display name `"Should refuse a scenario file whose path contains #"`.
    - `loadDocument` of a valid single-test YAML with source name `"a#b.yaml"`, and again with `"x#y/app.yaml"`, each throws `ValidationException`.
    - Its message contains `may not contain "#"` and the source name.
    - The Spanish message (same locale switch the existing loader tests use) contains `no puede contener "#"`.
  - **`ScenarioFilesTest.testHashInPathIsFileProblem`**: `ScenarioFiles.read` of a valid group YAML named `"g#1.yaml"` has `cases()` empty and exactly one problem with key `validation.load.hashInName`.
  - **`ScenarioSelectionTest`, lines 181-184:**
    - Keep the escaped selection of `a#b.yaml`.
    - Assert the selected file has no cases and one problem, `validation.load.hashInName`.
    - Rename the test's display name accordingly.
  - **`ValidateCommandTest.testHashInFileName`:**
    - Setup: a workspace with `scenarios/a#b.yaml`, a valid single test.
    - `idmtest validate` exits 1.
    - Its output contains `a#b.yaml` and `may not contain "#"`.
  - **`ValidationControllerTest.testHashInFileName`:** the validation response for `scenarios/a#b.yaml` lists one problem whose message contains `may not contain "#"`.

- [ ] **Step 2: Run and see them fail**

Run: `./mvnw -q test -pl idm-test-engine,idm-test-wiring,idm-test-runner -am -Dtest='ScenarioLoaderTest,ScenarioFilesTest,ScenarioSelectionTest,ValidateCommandTest,ValidationControllerTest' -Dsurefire.failIfNoSpecifiedTests=false`
Expected: the five new or changed tests FAIL.

- [ ] **Step 3: Add the check at the top of `ScenarioLoader.loadDocument` (`sourceName != null && sourceName.indexOf('#') >= 0`) and the two catalogue entries**

- [ ] **Step 4: Update the docs**
  - **`docs/guides/runner.md`:**
    - Delete the sentence `Write \`\\#\` for a literal \`#\` in a file name.`
    - Replace the **Compatibility** paragraph with: a `#` in `--scenario` separates the file from the test case, and a scenario file's path may not contain `#`. Such a file is reported as invalid; rename it.
  - **`docs/guides/scenario-authoring.md`:**
    - Delete `Write \`\\#\` for a literal \`#\` in a file name.`
    - Add a rule to the "Test groups" Rules list: a scenario file's path (its name and its folders under `scenarios/`) may not contain `#`, because `#` selects a test case.
  - **`docs/reference/running-tests.md`:** replace `; write \`\\#\` for a \`#\` that is part of a file name` with `. A scenario file's path may not contain \`#\``.

- [ ] **Step 5: Run the affected modules' tests**

Run: `./mvnw -q test -pl idm-test-engine,idm-test-wiring,idm-test-scenarios,idm-test-runner -am`
Expected: BUILD SUCCESS, 0 failures. This includes `ShippedExamplesTest` and `ScenarioReferenceTest`, which check the docs' examples.

- [ ] **Step 6: Commit**

```bash
git add idm-test-engine/src/main/java/com/idm/test/engine/ScenarioLoader.java idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages_es.properties idm-test-engine/src/test/java/com/idm/test/engine/ScenarioLoaderTest.java idm-test-engine/src/test/java/com/idm/test/engine/ScenarioFilesTest.java idm-test-wiring/src/test/java/com/idm/test/wiring/ScenarioSelectionTest.java idm-test-runner/src/test/java/com/idm/test/runner/ValidateCommandTest.java idm-test-runner/src/test/java/com/idm/test/runner/ui/api/ValidationControllerTest.java docs/guides/runner.md docs/guides/scenario-authoring.md docs/reference/running-tests.md
git commit -m "feat(engine): refuse a scenario file whose path contains # (ITF-89)"
```
