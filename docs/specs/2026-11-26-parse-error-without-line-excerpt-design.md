# YAML parse errors without the offending line (ITF-67)

Small change. Ticket: ITF-67.

## Why

A scenario with broken YAML on a line that holds a plain-text password (`userPassword: s3cret` with a
stray tab or quote) gets the password printed. The YAML parser's message quotes the offending
line, and `ScenarioLoader` passes that message on, in two places:

- the `validation.load.parse` message text (`ScenarioLoader.java:45`), which `idmtest validate`
  prints to the console;
- the parser exception chained as the `ValidationException`'s cause, which `idmtest run` writes
  as the masked stack trace when the run cannot start (`RunService.startFailed`). The mask
  only knows `secrets.env` values and run variables, not a literal typed into the scenario, so
  the line reaches the console, `run.log` and the report.

The workbench's `/api/validate` already avoids it: `ScenarioProblems.parseError` rebuilds the
message from the parser's context and problem text, and the controller masks values found
under secret-looking keys (`PlainSecretLint.literals`).

Rule this protects: no secret value in any response, event, log or report.

## Goals

- No parse-error path prints the offending line: `validate`, `run` (console, `run.log`, report,
  stack trace), the JUnit YAML runners, the workbench.
- `idmtest validate` also masks values under secret-looking keys, as the workbench does.
- Every other line of `validate` output stays the same.

## Non-goals

- Masking plain-text literals in `run` beyond the parse error (the plain-secret lint already
  warns about them in the workbench).
- Changing how config/*.yml errors are reported. Spring reads those, and `validate` does not
  read config files.

## Approaches

- **A. Fix only `ValidateCommand`.** Reuse `ScenarioProblems` and the mask there. Smallest change,
  but `run` and the JUnit runners keep the leak. Rejected.
- **B. Fix at the source, plus masking in `validate`.** Chosen by Jose. The engine builds a safe
  message, so every caller is fixed at once, and the workbench code gets simpler.

## Design

1. **Engine: `ScenarioLoader`** builds the parse problem itself. The description is the
   SnakeYAML `MarkedYamlEngineException`'s context and problem text joined with `": "`.
   If the parser threw no such exception, the description is the first line of Jackson's
   `getOriginalMessage()`, else the exception's simple class name. The position is the problem
   mark (or context mark), 1-based, when known. The message becomes
   `validation.load.parse` = `could not parse YAML at line {1}, column {2}: {0}`, with a separate
   `validation.load.parseNoPosition` = `could not parse YAML: {0}` when no position is known.
   Both get Spanish texts. The extraction logic moves from `ScenarioProblems.parseError` into
   the engine. The engine already depends on `jackson-dataformat-yaml`, which brings
   snakeyaml-engine, and it stays Spring-free.
2. **No raw cause.** The `ValidationException` is thrown **without** the parser exception as its
   cause, so no stack trace can carry the line. The message holds the line and column, so the
   reader loses nothing they need.
3. **Workbench: `ScenarioProblems`** reads line and column from the message arguments rather
   than from the cause chain (the clamping to the file's last line stays). Same output as today.
4. **`ValidateCommand`** reads each file's text once, loads from it, and masks the printed problem
   with `SecretMask.ofValues(PlainSecretLint.literals(text))`. That needs `PlainSecretLint` in a
   package the CLI can use; it stays where it is if `runner` → `runner.ui` imports are already
   accepted, otherwise it moves to `com.idm.test.runner`.

## Tests

- Engine: a malformed scenario with `userPassword: s3cret…` on the broken line. The exception's
  message, rendered message and full stack trace (every cause) do not contain `s3cret`, and the
  message names the line and column.
- `ValidateCommandTest`: the same file prints `✖ name.yaml — could not parse YAML at line …` and
  not the password. Existing output assertions unchanged.
- `RunCommandTest` (or a `RunService` test): the same file. Console, `run.log` and the report do
  not contain the password.
- Existing `ScenarioProblems` / validation-controller tests keep passing with the same positions.

## Left to the builder

- Exact wording of the Spanish texts.
- Whether `PlainSecretLint` moves (item 4).
