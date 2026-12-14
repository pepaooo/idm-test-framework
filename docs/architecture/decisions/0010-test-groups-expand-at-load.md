# 0010 — Test groups: one file may hold several tests, expanded when it is read

**Status:** Accepted direction (ITF-79). Design:
[several test cases in one scenario file](../../specs/2026-12-13-test-groups-in-one-file-design.md).

**Recorded:** 2026-12-13, decided with jangulo (ITF-79, tasks ITF-80 to ITF-88).

**Provenance:** ITF-79 brainstorm. Extends [ADR 0001](0001-two-authoring-tiers.md) (the YAML tier) and
keeps [ADR 0002](0002-purpose-built-engine.md) and [ADR 0003](0003-engine-runtime-independence.md)
intact.

## Context

One YAML file was one test. Covering a connected application's lifecycle (create, change, disable,
delete, each with success and error variants) meant twenty or more files that repeat the same opening:
build a user, create it, wait until IdM has provisioned it. Consultants want one file per application,
with the common preparation written once, while each test case still runs alone, fails alone and shows
as its own result.

## Decision

1. **A file is a single test or a group.** Top-level `steps:` is a single test, exactly as before.
   Top-level `tests:` is a group: a name, optional shared `fixtures`, `setup` and `cleanup`, and named
   test cases. A file has one or the other, never both. Existing files are unchanged.
2. **Groups expand when the file is read (approach A).** The loader turns each test case into an
   ordinary `Scenario`: effective fixtures (the case's replace the group's by name), effective setup
   (the case's own `setup:` replaces the group's; `[]`, or `setup:` with no value, means none) plus
   the case's steps, and the case's cleanup followed by the group's. The engine, the 19 step types, retry, cleanup and stop
   rules, evidence and masking are untouched.
3. **Test cases are independent.** Fresh fixtures and a fresh setup for every case; nothing is passed
   from one case to the next; a case's result never depends on another case.
4. **Validation is per test case.** A YAML error or a broken group structure (including a bad group
   fixture) invalidates the file. A problem in one case fails that case only; a problem in the group
   setup or cleanup fails the cases that use it and is reported once. The group cleanup is checked once,
   against the group fixtures and the names the group setup binds; a case that overrides the setup
   skips the group cleanup entries whose names it never bound, by the engine's existing rule.
5. **A test is file plus case name.** Selection is `file-glob#case-glob`, split at the first unescaped
   `#`; the case glob matches the name as plain text. A pattern that matches nothing fails the run.
   Counts are per test case. Pre-run guards cover only the selected cases.
6. **Results name the case.** For group cases, `name` is the case name, `sourceName` the file, and
   `group`, `testCase` and a step `section` (`setup` or `steps`) are added to `results.json`. HTML and
   PDF reports group results by file with a passed / failed / total summary; the workbench shows the
   cases under the file and runs one alone. Single-test results are unchanged byte for byte.

## Alternatives recorded

- **B: a group-aware engine** (group model, setup/case/cleanup phases, nested results). Rejected. It
  changes the most-tested core, every result writer and the workbench's live events, and invites state
  shared between cases. It would allow a setup that runs once per group; that is not needed today. A's
  output is ordinary scenarios, so a group-aware engine can still be added later.
- **C: several YAML documents in one file, separated by `---`.** Rejected. It is the cheapest, but it
  has no shared setup and no override, so it does not meet the goal.
- **OpenText Identity Validator's model of tests that depend on each other.** Rejected. We take the idea
  of a bundle per application, not its dependencies between tests.

## Consequences

- The setup runs again for every test case: a group of twenty cases creates twenty users. This is the
  price of independence.
- Validation reports up to one problem per test case plus one for the group level, and every message
  names the test case and the section.
- Everything that keyed results by file now keys them by file and case (the workbench's last result,
  the run tally); a file's status is the worst of its cases.
- No test case may depend on another, share values with it, or run in parallel with it; data-driven
  tables and including steps from another file stay out of scope.
- Case names must not contain `#` or a line break, because `#` separates the case part of a pattern.
