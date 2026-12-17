# Close the remaining secret-masking gaps (ITF-104)

## Why

No secret value may reach `results.json`, the HTML or PDF report, `run.log`, workbench events or the DOM. The
run masks by value: a value registered in the run's `SecretValues` is replaced by `****` wherever it appears.
The final review of ITF-92 found values that are never registered, so they show wherever they travel after
the place they were first written.

Testers capture whole results under neutral names (`as: login`) and read the secret inside later
(`${login.body.token}`). Every step other than `function.call` captures a structure: `rest.request`
`{status, headers, body}`, `db.verify` rows, `ldap.verify` attributes plus `dn`, `exec.run`
`{exitCode, stdout, stderr, durationMillis}`.

## Goals

1. A value under a secret-looking key inside any `as:` capture is masked by value for the rest of the run,
   whatever the capture is named and whichever step made it.
2. One rule for "holds a secret value" everywhere the engine registers values: the key, lower-cased, **ends
   with** a secret word (`password`, `passwd`, `pwd`, `secret`, `token`, `authorization`, `credential`, `apikey`,
   `api_key`, `api-key`, `cookie`, or a plural of one). `token`, `accessToken`, `access_token`, `userPassword`,
   `clientSecret`, `Authorization`, `X-Api-Key`, `Set-Cookie` qualify; `passwordRequired`, `pwdChangedTime`,
   `passwordPolicy`, `tokenType` do not. Today `set:`, step parameters and fixtures register only under exactly
   `password`, so `set: apiToken: …` is not masked by value.
3. Numbers under a secret-looking key are registered by their text form, like strings.
4. A function setting written with references inside a longer value (`Bearer ${TOKEN}`) also masks each
   reference's own resolved value, not only the whole string.
5. A test proves that a function's `console.log` of a value it returns and that is captured `as: password`
   is masked in the evidence, reports and events; fixed if it is not.

## Non-goals

- Judging the `as:` name for structured captures. `as: token` on a REST call would mask every string in
  the response; `as: login` would mask nothing. Rejected.
- Masking at the point of use (judging `${login.body.token}` when it resolves). Misses values read inside
  `js:{ }` and values that travel without a reference.
- Changing what is masked by key where evidence is written (`Secrets.maskByKey`); it stays as is.

## Approaches

- **A. Judge the keys at capture time** (chosen): when a step binds `as:`, walk the captured value and
  register every string or number under a secret-looking key. Masked from then on everywhere, including in
  `js:` and in later echoes. A substring rule would over-mask neighbours (`tokenType: Bearer`, eDirectory's
  `passwordRequired: TRUE`, which would mask every `TRUE` in the run); the "ends with" rule avoids that.
- **B. Judge the reference when it is used**: precise, but misses `js:` reads and unreferenced echoes.
- **C. Both**: nothing over A but a second place to keep right.

## Design

1. **One rule.** `ScenarioEngine.passwordKey(key)` (exact `password`) becomes a new
   `Secrets.holdsSecretValue(key)` (the "ends with" rule of goal 2) for `collectSecrets` and
   `collectLiteralSecrets`. `Secrets.isSecret` (substring) stays the rule for masking by name where a value is
   written. This covers fixtures, `set:` entries, resolved step
   parameters and literal step parameters. A key that looks secret registers every string and number
   beneath it, as today for `password`.
2. **Captures.** `bind` registers every capture: `collectSecrets(null, value)` for a map or list, so only the
   keys inside are judged. A scalar capture (a string or number, which only `function.call` produces today) is
   judged by its `as:` name. `function.call` keeps its current behaviour: under a secret-looking `as:` name the
   whole result is registered and its evidence result shows `****`.
3. **Numbers.** `collectSecrets` and `collectLiteralSecrets` register a `Number` under a secret key as its
   plain text (`String.valueOf`, no grouping or exponent for integers; `BigDecimal.toPlainString` for
   decimals). `SecretValues.MIN_LENGTH` (4) still applies, so `123` is never masked. Booleans are not
   registered.
4. **Function settings.** `FunctionSettings.secretValues()` also returns, for each `${NAME}` reference in a
   setting written with references, NAME's own resolved value (resolved through the same environment). A
   reference that does not resolve contributes nothing, as today.
5. **Function log.** An engine test: a library function that `console.log`s the value it returns, called
   with `function.call … as: password`; the value must not appear in the step's evidence log, the step
   result, `results.json`, the HTML report or listener events. If it shows anywhere, register the value
   before the evidence and events are produced.

## Calls I made (check these)

- The narrower `password`-only rule for `set:`, parameters and fixtures is widened to the "ends with" rule
  everywhere, so `set: apiToken:` and a fixture `token:` are masked by value. This was not in the ticket.
- "Ends with", not "contains" (decided with the user after the first draft): ITF-33 deliberately kept
  eDirectory's `passwordRequired: TRUE` from masking `TRUE` everywhere. Cost: a secret under a key that only
  starts with a secret word (`tokenValue`, `passwordNew`) is masked by name where written, not by value.
- `function.call` keeps judging its `as:` name for any result, map or not: a function result named
  `password` is the secret.

## Left to the builder

Test placement (engine tests beside the existing ITF-33 masking tests; `FunctionSettingsTest` for item 4),
and updating `docs/guides/scenario-authoring.md` / `docs/guides/runner.md` where they describe what is masked
by value (spec §5.6 wording: "under a `password` key" becomes "under a secret-looking key").
