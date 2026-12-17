# Close the Remaining Secret-Masking Gaps (ITF-104) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every secret value a run meets — inside an `as:` capture, under any secret-looking `set:`/parameter/fixture key, as a number, or behind a `${NAME}` inside a function setting — is masked by value for the rest of the run.

**Architecture:** One new rule, `Secrets.holdsSecretValue(key)` (lower-cased key ends with a secret word), replaces the engine's exact-`password` check in `collectSecrets`/`collectLiteralSecrets`, which also learn to register numbers. `ScenarioEngine.bind` walks every structured capture through `collectSecrets`. `FunctionSettings` keeps the resolved values of each `${NAME}` reference so the run masks them too.

**Tech Stack:** Java 25, JUnit 5, AssertJ; engine stays Spring-free; runner uses Spring `Environment`.

**Spec:** `docs/specs/2026-12-16-itf-104-secret-masking-gaps-design.md`

## Global Constraints

- No secret value in any response, event, log, report or DOM.
- The engine (`idm-test-engine`) stays Spring-free.
- Secret words, verbatim: `password`, `passwd`, `pwd`, `secret`, `token`, `authorization`, `credential`, `apikey`, `api_key`, `api-key`, `cookie` (plus plurals for "ends with").
- `SecretValues.MIN_LENGTH` (4) still applies; booleans are never registered.
- `Secrets.isSecret` (substring) stays unchanged: it is the masking-by-name rule where a value is written.
- `function.call` keeps judging its `as:` name with `Secrets.isSecret`; its evidence result shows `Secrets.MASK`.
- Branch `feat/itf-104-secret-masking-gaps` off main; merge locally with `--no-ff`; never push. Stage files by name only (never `git add -A` or a directory).
- Commit messages: ticket id `ITF-104` on its own line before the trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- No customer names in examples.

## Review Focus

1. eDirectory flags in an `ldap.verify` capture (`passwordRequired: TRUE`, `pwdChangedTime`) must not register `TRUE`/dates — pinned in Task 2.
2. `tokenType: Bearer` beside `access_token` in a REST body: the token is masked, `Bearer` is not — pinned in Task 2.
3. A `db.verify` row list with an upper-case `PASSWORD` column — pinned in Task 2.
4. A numeric secret (`pin: 123456` under `apiToken`) and a short one (`123`) — pinned in Task 1.
5. A header value that is a list (`Set-Cookie: [a, b]`) — pinned in Task 2.

---

### Task 1: The "ends with" rule, numbers, and the engine's registration

**Files:**
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/result/Secrets.java`
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioEngine.java` (`collectSecrets` ~243, `collectLiteralSecrets` ~264, `passwordKey` ~281 and their Javadoc)
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/result/SecretsTest.java` (create if absent), `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioEngineTest.java` (beside `testOnlyPasswordKeysMaskedByValue` ~1808)

**Interfaces:**
- Produces: `public static boolean Secrets.holdsSecretValue(String name)` — null → false; lower-cased (`Locale.ROOT`) name ends with any entry of `NAMES` or its plural (`passwords`, `secrets`, `tokens`, `credentials`, `cookies`, …: entry + `"s"`).
- Produces: `ScenarioEngine.collectSecrets(String key, Object value)` registers `Number`s under a holding key: `BigDecimal` → `toPlainString()`, any other `Number` → `String.valueOf`. Booleans ignored.

- [ ] **Step 1: Write the failing tests**

`SecretsTest#testHoldsSecretValueByEnding`:
```java
assertThat(List.of("token", "accessToken", "access_token", "apiToken", "userPassword", "clientSecret",
        "Authorization", "X-Api-Key", "Set-Cookie", "credentials", "PASSWORD"))
        .allMatch(Secrets::holdsSecretValue);
assertThat(List.of("passwordRequired", "pwdChangedTime", "passwordPolicy", "tokenType", "token_type",
        "note", "newValue")).noneMatch(Secrets::holdsSecretValue);
assertThat(Secrets.holdsSecretValue(null)).isFalse();
```

`ScenarioEngineTest`:
- `testSecretLookingSetKeyMaskedByValue` — `set: apiToken: "Tok-12345678"`, then `echo note: "${apiToken}"`: `engine.secretValues().values()` contains `"Tok-12345678"`; step message is `"sent ****"`.
- `testNumberUnderSecretKeyMaskedByValue` — `set: apiToken: 98765432` (an `Integer`) and `set: pin: { secret: 123 }`: secret values contain `"98765432"`, do not contain `"123"`.
- `testLiteralSecretLookingParamMaskedByValue` — `echo` with literal `Map.of("clientSecret", "Cs-abcdef", "note", "Cs-abcdef")` (add `clientSecret` to the echo's `acceptedParams`): message `"sent ****"`.
- Keep `testOnlyPasswordKeysMaskedByValue` passing; rename its DisplayName to "Only keys that end with a secret word are masked by value: passwordRequired: TRUE is not (ITF-33, ITF-104)".

- [ ] **Step 2: Run to verify they fail**

Run: `./mvnw test -pl idm-test-engine -Dtest='SecretsTest,ScenarioEngineTest' -Dsurefire.failIfNoSpecifiedTests=false -q`
Expected: compile failure on `holdsSecretValue`, then (after a stub) the three new engine tests fail.

- [ ] **Step 3: Implement**

Add `Secrets.holdsSecretValue`. In `ScenarioEngine`, delete `passwordKey`, use `Secrets.holdsSecretValue` in both collectors, add a `case Number number` branch to both (registers only when the key holds a secret value; `collectLiteralSecrets` treats a literal number as literal). Rewrite the `collectSecrets` Javadoc: values under a key that ends with a secret word; `passwordRequired: TRUE` stays unmasked by value.

- [ ] **Step 4: Run to verify they pass**

Run: `./mvnw test -pl idm-test-engine -q`
Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit**

`git add` the four files by name; message `feat(engine): mask by value under every key that ends with a secret word, numbers too`.

### Task 2: Register what every `as:` capture holds

**Files:**
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioEngine.java` (`bind` ~672-690 and its Javadoc)
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioEngineTest.java` (use the existing `valueProducing(name, value)` helper, ~378)

**Interfaces:**
- Consumes: `collectSecrets(String, Object)` with the Task 1 rule.
- Produces: after a successful bind, a `Map` or `Collection` capture is walked with `collectSecrets(null, value)`; any other non-function scalar with `collectSecrets(asName, value)`. The existing `FunctionEvidence` branch is unchanged.

- [ ] **Step 1: Write the failing tests**

Each binds with `as: login` (neutral name) from `valueProducing("probe", …)`, then an `echo` whose `note` carries the value plainly (not through the reference, so it proves by-value masking):
- `testCapturedBodyTokenMaskedByValue` — value `Map.of("status", 200, "body", Map.of("access_token", "Tok-abcdef12", "token_type", "Bearer"))`; echo `note: "Tok-abcdef12 Bearer"` → message `"sent **** Bearer"`.
- `testCapturedLdapFlagsNotMasked` — value `Map.of("dn", "cn=x", "passwordRequired", "TRUE", "pwdChangedTime", "20261216000000Z")`; secret values contain neither.
- `testCapturedRowsPasswordColumnMasked` — value `List.of(Map.of("ID", 1, "PASSWORD", "Row-Pass-1"))`; secret values contain `"Row-Pass-1"`.
- `testCapturedHeaderListMasked` — value `Map.of("headers", Map.of("Set-Cookie", List.of("sid=abc12345", "csrf=xyz98765")))`; both registered.
- `testCapturedNeutralScalarNotMasked` — value `"plain-value"` under `as: login`; not registered.

- [ ] **Step 2: Run to verify they fail**

Run: `./mvnw test -pl idm-test-engine -Dtest=ScenarioEngineTest -q`
Expected: the token, rows and header tests fail; the flags and scalar tests pass already.

- [ ] **Step 3: Implement in `bind`**

After `scope.put`, before the `FunctionEvidence` branch: walk the capture as stated in Interfaces (skip the scalar walk when the evidence is `FunctionEvidence`; that branch decides). Update the Javadoc's last sentence.

- [ ] **Step 4: Run to verify they pass**

Run: `./mvnw test -pl idm-test-engine -q`
Expected: BUILD SUCCESS, including `ScenarioEngineFunctionsTest#functionCallCapturedAsSecretMasked` and `#functionCallCapturedPlainShown` unchanged.

- [ ] **Step 5: Commit**

Message `feat(engine): mask by value the secrets inside every as: capture`.

### Task 3: A function that logs its secret result

**Files:**
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioEngineFunctionsTest.java` (beside `functionCallCapturedAsSecretMasked` ~461)
- Modify only if the test fails: `ScenarioEngine.java` (register before the evidence and events are produced)

**Interfaces:**
- Consumes: the `approvedEngine()` and `scenario(...)` helpers; add to `LIBRARY`: `function genLogged() { var p = 'Gen-' + 'L0ggedXyz'; console.log('made ' + p); return p; }`.

- [ ] **Step 1: Write the test** `functionCallLoggedSecretMasked`: `function.call function: genLogged as: password`, with a `RunListener` that records `stepStarted` descriptions, `attempt` messages and `stepFinished` results. Assert `"L0ggedXyz"` appears in none of: `FunctionEvidence.log()` of step 0 (it shows `made ****`), the step message, `JsonMappers.builder().build().writeValueAsString(result)`, the recorded events serialized the same way, and the file written by `HtmlReportWriter.write(run, List.of(result), tempFile)` (build a `RunInfo` as `HtmlReportWriterTest` does).

- [ ] **Step 2: Run it**

Run: `./mvnw test -pl idm-test-engine -Dtest=ScenarioEngineFunctionsTest#functionCallLoggedSecretMasked -q`
Expected: PASS (the design expects it already holds) or FAIL naming where the value leaked.

- [ ] **Step 3: If it failed, fix and rerun** — register the result in `bind` before `masked.step` and listener events see it; rerun Step 2 to PASS. If it passed in Step 2, note "already masked" in the commit body.

- [ ] **Step 4: Commit**

Message `test(engine): a function's console.log of its secret result is masked everywhere`.

### Task 4: Mask each `${NAME}` a function setting references

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/functions/FunctionSettings.java`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/functions/FunctionSettingsTest.java` (create)

**Interfaces:**
- Produces: record component `List<String> referenceValues` added last: `FunctionSettings(List<String> javaClasses, Duration timeout, Map<String,String> settingsAsWritten, Map<String,String> settingsResolved, List<String> referenceValues)`; plus a 4-argument constructor delegating with `List.of()` so `LibraryHashTest` and `FunctionJarsTest` compile unchanged. `referenceValues` is excluded from `toString` and from the approval hash (`LibraryHash` reads only the written settings; check it stays so).
- `from(Environment)` fills `referenceValues`: for each written value, every `${NAME}` or `${NAME:default}` (regex `\$\{([^}:]+)(?::[^}]*)?}`), `environment.getProperty(NAME)`; non-null values kept in order, duplicates removed.
- `secretValues()` returns its current list followed by `referenceValues`.

- [ ] **Step 1: Write the failing test** `FunctionSettingsTest#testReferenceInsideLongerValueMasked`: environment as in `LibraryHashTest.bound` with `idm.test.functions.settings.authHeader = "Bearer ${IDGEN_TOKEN}"` and secrets source `IDGEN_TOKEN = "tok-0123456789"`; assert `secretValues()` contains both `"Bearer tok-0123456789"` and `"tok-0123456789"`. Second test `testUnresolvedReferenceContributesNothing`: `"Bearer ${MISSING}"` with no source → `secretValues()` is empty. Third: `toString()` does not contain `"tok-0123456789"`.

- [ ] **Step 2: Run to verify it fails**

Run: `./mvnw test -pl idm-test-runner -am -Dtest=FunctionSettingsTest -Dsurefire.failIfNoSpecifiedTests=false -q`
Expected: first test FAILS (missing `"tok-0123456789"`).

- [ ] **Step 3: Implement** as in Interfaces; update the `secretValues()` and record Javadoc.

- [ ] **Step 4: Run to verify it passes**

Run: `./mvnw test -pl idm-test-runner -am -Dtest='FunctionSettingsTest,LibraryHashTest,FunctionJarsTest,RunServiceFunctionsTest' -Dsurefire.failIfNoSpecifiedTests=false -q`
Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit**

Message `feat(runner): mask the value of each reference inside a function setting`.

### Task 5: Docs, and the full suite

**Files:**
- Modify: `docs/reference/writing-scenarios.md` (~122-126 and ~1418-1423)
- Modify: `docs/guides/login-token-apis.md` (~116) only if it says what keys are masked by value

**Interfaces:** none.

- [ ] **Step 1: Edit** `writing-scenarios.md` §~122: "A value given under a key that **ends with** a secret word (`password`, `accessToken`, `clientSecret`, …, not `passwordRequired` or `tokenType`), anywhere in `set:`, a step, a fixture or a step's `as:` capture (`${login.body.access_token}`), and every `random-user` password, is also masked by value (`****`)…". Same change in the report paragraph ~1418 ("every value given under such a key" → "every value under a key that ends with one of these words, including inside a captured response"). Add a sentence under functions settings docs if they list what is masked (search `git grep -n "secretValues\|masked" docs/guides/functions*`): each `${NAME}` inside a longer setting is masked too.

- [ ] **Step 2: Full suite**

Run: `./mvnw test > /private/tmp/claude-501/s/158826824875/scratchpad/itf104-suite.log 2>&1; tail -30 /private/tmp/claude-501/s/158826824875/scratchpad/itf104-suite.log`
Expected: BUILD SUCCESS.

- [ ] **Step 3: Commit**

Message `docs: what is masked by value after ITF-104`.
