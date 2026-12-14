# ITF-90: test-group leftovers — design

**Ticket:** ITF-90, the leftovers from ITF-79 (test groups) and ITF-89 (its follow-ups).
**Size:** a small change. These are ten items, mostly tidy-ups. Two of them change what a person sees: items 6 and 3.

## Intent

Close the small debts that ITF-79 and ITF-89 left behind:

- one contract the code breaks;
- two places where rules could drift apart;
- wording that miscounts;
- a few test and doc gaps.

That way, test groups are finished properly. You asked to measure first for the tree's speed (item 9) and handed me the calls on the rest.

## Goals, item by item

1. **Close the stream on the `#` check.** `ScenarioLoader.loadDocument` closes `yaml` (when it is not null) before refusing a source name with `#`, as its Javadoc promises.
2. **Match a file's own cases only.** In `LastRuns.lastOutcomes`, a wanted key is treated as a case of source `S` only when it is `S#<name>` and `<name>` has no `/` and does not end in `.yaml` or `.yml`. A case name can contain neither of those; a file path can.
3. **Document existing `#` files in the run panel.** Add a note to the Compatibility paragraph in `docs/guides/runner.md`, and a matching line in `docs/guides/workbench.md`. The note says that a file that still has `#` in its name, which no longer loads, can appear in a run as `name › rest`, and that you should rename it. No code change.
4. **Test and doc gaps.**
   - Add `a#b.yaml` to the refusals in `FilesControllerTest.testCreateRefusals`.
   - Wrap the over-long lines in `docs/guides/runner.md` (about lines 52-53) and `docs/guides/workbench.md` (about lines 139-140).
5. **One copy of the binding rules.**
   - `ScenarioValidator` gains a public static method that returns the names a list of steps binds: every `as:` and every `set:` key except `description`.
   - `ScenarioFiles` uses it instead of its own `bindings`.
   - The validator's own check uses the same method wherever it collects those names today. It must not end up with two copies inside itself.
6. **Count tests, not "scenarios".**
   - The `idmtest run` and `idmtest validate` summary lines say `N tests` (`1 test` for one), in English and Spanish:
     - `runner.console.summary`
     - `runner.console.validated`
   - The workbench's run count changes the same way: `ui.run.scenarios.one` and `ui.run.scenarios.other` in `en.json` and `es.json`. Spanish uses `prueba` / `pruebas`.
   - The keys keep their names.
   - Update the tests that assert the old text, and the docs that quote it: `docs/guides/runner.md` (about lines 257 and 273) and `docs/guides/workbench.md` (about line 458).
7. **Pattern order lives in one place.** Move `ValidateCommand.inPatternOrder` into `ScenarioSelection.load`. Both `idmtest validate` and `idmtest run` already use this order, because `RunService` calls `ValidateCommand.select`, so nothing visible changes. The JUnit runners take a single pattern, so the order is the same for them.
8. **The HTML report groups a file by any of its results.** `HtmlReportWriter` shows a file's results as a group when any of them has a `group`, not only the first.
9. **Close the tree speed item with numbers.** No cache. A throwaway timing run, not committed, refreshed the tree with copies of the corpus group file (4 cases each). It used the slowest case, where no case had a result, so every results file is read:

   | Scenario files | Past runs | Refresh, median |
   |---|---|---|
   | 20 | 10 / 100 | 24 / 32 ms |
   | 100 | 10 / 100 | 38 / 53 ms |
   | 500 | 10 / 100 | 96 / 139 ms |

   This is not noticeable, so a cache would add risk (stale cases after an edit) for no gain. Record the numbers in the ticket when closing it.
10. **Tidiness.**
    - `ScenarioSupportIsolationTest` goes through scenario selection again, as before ITF-79.
    - Drop the unused `java.util.List` import in `ScenarioFilesTest`.
    - Import `java.util.Collections` in `ScenarioProblems` instead of writing it in full.
    - Add a test pinning the `TestCase` rule for an invalid single-test file: it has no scenario, `caseCleanupSize` is 0, and it carries its problem.

## Non-goals

- A cache for the tree (item 9).
- Sending the file and the case as separate fields in run events (item 3). This stays an ITF-89 non-goal.
- Renaming the message keys in item 6.

## Anti-goals

- A single-test file's results, reports or messages change in anything but the summary word.
- The order of selected tests changes for any command.

## Approaches

There is one sensible way for each item, so this design records the calls rather than choosing between alternatives:

- **Item 9:** measure, and skip the cache unless a refresh is slow. You chose this.
- **Item 6:** "tests" rather than "test cases". "Test cases" would read wrongly for a single-test file, and "1 test cases" would also be bad grammar.
- **Item 7:** move the code rather than only document it. Both commands already depend on it, so it belongs to the shared selection code.
- **Item 3:** document it rather than change the event format. The event change was ruled out in ITF-89.

## Left to the builder

- The method's name in item 5.
- The message format for the singular in item 6: a `choice` pattern, or a separate key if the catalogue's existing plural handling does it differently.
- Test names.
