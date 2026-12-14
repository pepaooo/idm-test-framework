# ITF-89: follow-ups for test groups — design

**Ticket:** ITF-89, which follows ITF-79 (test groups). **Size:** a small change.

## Intent

Close three gaps that ITF-79 left in the workbench. Each one makes the workbench show something wrong or do needless work:

- A group file shows the result of a case that no longer exists.
- The tree reads every past run on each refresh.
- A `#` in a scenario file name is read as the start of a case name.

## Goals

1. **The file badge shows no stale result.** A group file's badge in the tree, and the "Run findings" choice, only ever use:
   - the results of the file's **current** cases, or
   - a result of the **whole file**: a run where the file failed to load, with no case named.

   A result of a case that was renamed or removed never shows on the file, and never makes "Run findings" re-run it.
2. **The tree stops reading old runs early.** It stops reading results files once every file and case it shows has its latest result. The answers stay the same as today's, except for the fix in goal 1.
3. **A `#` in a file name is an error.** A scenario file whose path under `scenarios/` contains `#` cannot be loaded.
   - The file is broken as a whole, with no test cases.
   - The message says that `#` selects a test case and asks you to rename the file.
   - The message is in English and Spanish.
   - The same error shows in `idmtest validate`, in `idmtest run`, in the JUnit runners and in the workbench.

## Non-goals

- Sending the file and the case as separate fields in run events. That is not needed once a file name cannot contain `#`.
- Removing the `\#` escape from the selection parser. It still works and does no harm. It just no longer matches any loadable file.
- Changing how results files are stored.

## Anti-goals

- A single-test file's status, history or results change.
- A file that loads today stops loading. Only names that contain `#` are affected. No such file exists in this repository, and you know of no one who uses one.

## Approaches

**Chosen: reject `#` in file names.** It is small. It removes the ambiguity everywhere at once: the about 15 places in the front end that split a key at its last `#`, and the server's request parsing.

**Considered: keep `#` working.** The server would send the file and the case separately in every run event, and the workbench would stop splitting keys. This is much bigger, and it serves no one we know of. You confirmed that no one names files with `#`.

## Decided

- **Where the check lives:** `ScenarioLoader.loadDocument`, which every reader calls: `ScenarioFiles.read` (all runners and workbench validation), the tree, run requests and lab settings. It runs on the source name, before the YAML is parsed. `ScenarioFiles.read` turns it into one problem for the whole file.
- **Bare-file result of a group file:** `LastRuns.lastOutcomes` maps a group file's own name to a whole-file result only. That result counts only when it is newer than every result of the file's cases, and it no longer uses an aggregate of case keys from old results.
  - The tree takes a group file's badge from its current case rows (as today). When none of them has a result, it falls back to the whole-file result.
  - "Run findings" uses the same rule.
- **Stopping early:** `lastOutcomes` stops once every wanted key has an answer.
  - A group file's whole-file key counts as answered as soon as any of its cases has a result, because only a newer whole-file result could matter.
  - Files are read newest first, so the first result seen for a key is its latest.
- **Docs:**
  - Remove the `\#` sentences from `docs/guides/runner.md`, `docs/guides/scenario-authoring.md` and `docs/reference/running-tests.md`.
  - Add the file-name rule to the authoring guide.
  - Note the change in `capabilities.md` if it lists the rule.

## Left to the builder

- The message key's name and wording, within the goal above.
- How `lastOutcomes` tracks which keys are answered.
- Test names.
- **Tests that must exist:**
  - a renamed case's old failure does not show on the file, and "Run findings" ignores it;
  - a newer whole-file failure still wins;
  - results files older than the answers are not read;
  - `a#b.yaml` is a file problem in `validate`, `run` and the workbench tree.
