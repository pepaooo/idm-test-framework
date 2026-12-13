# Several test cases in one scenario file — design

**Ticket:** ITF-79 (tasks ITF-80 to ITF-88). **Decided with:** jangulo, 2026-12-13.

## Why

The framework exists to check what Identity Manager provisions. When a new application is connected,
a consultant wants to cover its whole account lifecycle: create, change, disable, delete, each with
its success and error variants. Today one YAML file is one test, so covering an application means
twenty or more files that mostly repeat the same opening: build a user, create it, wait until IdM has
provisioned it. The three local `provisioning-user-to-idm-*` files show the pattern: an identical
create-and-check, then different operations.

OpenText Identity Validator keeps a whole group of tests in one bundle. We take the idea of a group
per application, not its model of tests that depend on each other.

**Success:** one file per application holds all of that application's test cases. The common
preparation is written once. Each test case can still be run alone, fails alone and shows up as its own
result in the report.

## Goals

1. A scenario file may be a **group**: a name, optional shared `fixtures`, `setup` and `cleanup`, and
   a list of named **test cases** under `tests:`.
2. Each test case is **independent**. It gets its own freshly built fixtures, runs the group setup (or
   its own setup), then its own steps, its own cleanup and the group cleanup. No test case reads
   anything another one left behind.
3. A test case may **override** the group setup by writing its own `setup:`.
4. The user runs **one test case, several or all** of a group, in file order, from the CLI, the JUnit
   runners and the workbench.
5. Reports show **each test case as its own result**, grouped under its file with a per-group summary.
6. **Every existing scenario file keeps working unchanged.** A file with top-level `steps:` is a single
   test, exactly as today.

## Non-goals

- Test cases that depend on each other, or values passed from one test case to the next.
- A setup that runs once for the whole group (each test case runs it again).
- Data-driven tables ("same steps, these five rows of data"). Test cases in a group differ in their
  operations and their data, so each one is written out.
- Including steps from another file.
- Running test cases in parallel.

## Anti-goals

These would make it a failure even if it technically worked:

- A test case's result depends on whether another test case ran or passed.
- Re-running one failed test case is not possible without running the whole group.
- An existing file has to be rewritten, or behaves differently.
- A validation error in a group says "step 3" without saying which test case and which section.
- A secret reaches a report, an event or the DOM through a test case's name or the new structure.

## Approaches

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | **Expand the group into ordinary scenarios when the file is read.** The loader turns each test case into a `Scenario` made of the effective setup, the case's steps, its cleanup and the group cleanup. The engine runs each one exactly as today. | The engine, the 19 step types, retry, cleanup and stop rules, evidence and masking stay untouched. The work is in reading and validating the file, naming tests (file + case), selection, reports and the workbench. Messages must be mapped back to the test case and section. |
| B | Make the group a first-class engine concept: a group model, setup/case/cleanup phases in the engine, nested results. | Leaves room for "setup once per group", but changes the most-tested core, every result writer and the workbench's live events. It also invites state shared between cases, which is ruled out. Far more work for the same behaviour today. |
| C | Several YAML documents in one file, separated by `---`. | Cheapest, but has no shared setup and no override, so it does not meet the goals. |

jangulo chose **A** on 2026-12-13. B stays possible later: A's output is ordinary scenarios, which a
future group-aware engine could still run.

## The file format

```yaml
name: AppA accounts
description: Account lifecycle of AppA as provisioned by Identity Manager

fixtures:                     # shared; built fresh for every test case
  user:
    generate: random-user

setup:                        # runs before each test case's steps, unless the case overrides it
  - ldap.create:
      dn: "cn=${user.userId},ou=users,o=data"
      attributes: { … }
  - db.verify:
      database: appa
      query: "SELECT username FROM accounts WHERE username = ?"
      params: ["${user.userId}"]
      expect: { rowCount: 1 }
      wait: { timeout: 2m, poll: 5s }

cleanup:                      # runs after each test case's own cleanup
  - ldap.delete:
      dn: "cn=${user.userId},ou=users,o=data"

tests:
  - name: create - success
    steps:
      - db.verify: { … }

  - name: modify - department
    description: A department change reaches AppA
    steps:
      - ldap.update: { … }
      - db.verify: { … wait: … }

  - name: create - missing email
    fixtures:                 # replaces the shared fixture of the same name
      user:
        generate: random-user
        values: { mail: "" }
    setup:                    # replaces the group setup
      - ldap.create: { … }
    steps:
      - db.verify: { … expect: { rowCount: 0 }, wait: … }
```

### Rules

- **Single or group.** A file has either top-level `steps:` (a single test, as today) or `tests:` (a
  group), never both. A group has no top-level `steps:`.
- **Group keys:** `name` (required), `description`, `fixtures`, `setup`, `cleanup`, `tests`
  (required, non-empty list).
- **Test case keys:** `name` (required, non-blank, unique within the file), `description`,
  `fixtures`, `setup`, `steps` (required, non-empty), `cleanup`. Any other key is an error.
- **Fixtures:** the group's fixtures, then the case's. A case fixture with the same name **replaces**
  the group's fixture of that name as a whole (no merging of `values`). All of them are built fresh for
  each test case, as fixtures already are for each scenario run.
- **Setup:** if the case has `setup:`, it replaces the group setup; `setup: []` means "no setup". If
  not, the group setup is used. Setup entries are ordinary steps: same step types, `as:`, `wait:`, and
  the same "stop at the first failure" rule.
- **Cleanup:** the case's cleanup entries, then the group's. The group cleanup is kept even when the
  case overrides setup. *(Our call, after review.)* Validation checks the group cleanup **once**,
  against the group fixtures and the names the **group setup** binds (`as:`, `set:`), whatever each
  case does. A case's own cleanup is checked against everything that case can bind. At run time, a
  group cleanup entry whose names a case never bound (because it overrode the setup) is SKIPPED by the
  engine's existing rule ("what it would tear down never happened"), so the override needs no extra
  syntax. Today `ScenarioValidator` rejects such a name (`validation.cleanup.unknownRef`); for the
  group cleanup, the known names come from the group setup instead of the expanded scenario.
- **The expanded test case** is one `Scenario`: name = the case name, description = the case's or
  else the group's, fixtures as above, steps = effective setup + case steps, cleanup = case cleanup +
  group cleanup. From here on the engine sees nothing new.
- **Fixture-only groups** (no `setup`, no `cleanup`) are valid; a group is just shared fixtures and
  names then.

## Identity and selection

- A test is identified by **file + test case name**. A single-test file has no case name, exactly as
  today.
- `ScenarioResult` keeps `sourceName` = the file. *(Our call, after review.)* `name` becomes the
  **test case's name** (it is what passed or failed). Two new fields are written to the JSON only for
  group files: `group`, the group's `name`, so the HTML and the PDF (rebuilt from `results.json`)
  can show it; and `testCase`, the case name used for selection, identical to `name`. A single-test
  file's result is unchanged byte for byte, so existing readers and old `results.json` files keep
  working. Everything that keys results today by `sourceName` (the workbench's last result
  per file, `LastRuns`, the run tally) keys them by the pair; a file's status in the tree is its
  worst test case.
- **Selection patterns** (`-Dscenario`, `idmtest run --scenario`, `idmtest validate`, the workbench's
  run request) accept `file-glob` as today, which selects every test case in the matched files, or
  `file-glob#case-glob`, which selects matching test cases only. `#` is the separator; a pattern that
  selects nothing still fails, as today.
- **Counts:** a run's totals count test cases, not files. A group of five test cases is five tests.
  Exit codes keep their meaning.
- **Validation is per test case where it can be.** *(Our call, after review, from the anti-goals.)*
  - A YAML syntax error, or a broken group structure (both `steps` and `tests`, missing or duplicate
    case names, an unknown key, a bad group fixture), gives **one failed result for the file**: its
    test cases are unknown or unusable.
  - A problem in the **group setup or group cleanup** fails every test case that uses it. It is
    reported once by `idmtest validate` and the workbench; each affected case's result carries it.
  - A problem in **one test case** (its fixtures, setup, steps or cleanup) fails **that case only**.
    The other cases load and run, so a typo in case 7 never blocks running case 2.
  - Validation of a file therefore reports up to one problem per test case plus one for the group
    level, not only the first. Within one test case, the first problem is enough, as today.
  - Load failures are keyed by file + case, so the run tally counts a half-broken group as its passed
    and failed cases.
  - A run that selected `app-a.yaml#modify*` reports the file's failure the same way when the file
    itself is broken. When only unselected cases are broken, it runs the selected ones and says
    nothing of the others.

## Messages and the step numbering

- Validation errors in a group name the **test case and section**: "test case *modify - department*,
  steps, step 2: …", "group setup, step 1: …", "group cleanup, entry 1: …". A problem in the group
  setup or cleanup is reported once, not once per test case.
- The workbench's `ScenarioProblems` puts the problem on the right line of the editor; for a group it
  must find the line through `tests[i].steps[j]` (or `setup`, `cleanup`, at group or case level).
- In results and reports, each step says whether it came from **setup** or from the **test case's
  steps**, so a reader sees where the case's own work starts. Numbering may stay one sequence per
  test case; the section label is what matters.

## Runners, reports and workbench

- **JUnit runners** (`YamlScenarioTest`, `ContainerScenarios`, `RealEnvironmentScenarios`): a group
  file becomes a dynamic container named after the file, holding one dynamic test per test case. A
  single-test file stays one dynamic test.
- **`idmtest run`:** one progress line per test case (`app-a.yaml › modify - department`), the
  summary counting test cases.
- **HTML and PDF reports:** results grouped by file. A group shows its name, a summary (passed /
  failed / total) and its test cases, each rendered as a scenario is today. The JSON results carry
  the new field; existing readers ignore it.
- **Workbench:** the editor still opens and saves the whole file (versioned saves unchanged). The
  file tree shows a group's test cases under the file, each with its last result. The user can run the
  whole file or a single test case. Lab readiness (`usedByScenarios`) still names files.
- **Guards and needs** (`RealEnvironmentGuards`, `ScenarioNeeds`, driver checks): *(Our call, after
  review.)* they get the **selected** expanded test cases only, so running one case is never refused
  because an unselected case needs a system or a JDBC driver this lab lacks. Selection therefore
  happens before the guards. With no `#case` pattern, a group uses everything any of its test cases
  uses. The workbench's lab readiness (`usedByScenarios`) still names files: it describes what a file
  can need, not one run.

## Where it lives

- A new engine-level reader (beside `ScenarioLoader`, Spring-free) turns a file into an ordered list of
  test cases, each an ordinary `Scenario` plus its case name. Every place that loads files today
  (`ScenarioSupport`, `RunService`, `ValidateCommand`, `ScenarioProblems`,
  `RealEnvironmentGuards`) goes through it, so the expansion rules exist once.
- `ScenarioValidator` validates the expanded scenarios and the group structure. Group-level setup and
  cleanup are checked once.

## Constraints

- The engine stays Spring-free; no change to `ScenarioEngine`'s run semantics.
- No secret value in names, events, reports, logs or the DOM; test case names go through the same
  masking as scenario names.
- Saves never overwrite a changed file silently (unchanged: the file stays the unit of editing).
- Example files in the repository use generic names only (`appa`, `usermgmt`), never customer names.
- Docs updated with the behaviour: scenario authoring guide, runner and workbench guides, capability
  matrix, README, `docs/reference/specification.md`, and an ADR recording that a file may hold
  several tests (and why groups expand rather than run in the engine).
- At least one group file in the embedded corpus (`scenarios/`), exercising shared setup, an override,
  a case-level fixture and the group cleanup, plus tests for the reader's rules and for selection.

## Left to the builder

- How the case name and the section travel with each step (a field on `StepSpec`, a side map, a
  wrapper around `Scenario`), as long as messages and reports can say "setup" or "steps" and name the
  test case.
- The exact rendering of the group summary in HTML and PDF, following the current report styles.
- How the workbench tree shows test cases and the run control for one test case, following the current
  components.
- Whether the HTML report's per-file grouping also applies to single-test files (a group of one) or
  only to groups.
- The wording of the new messages, in every report language the catalogs carry.
