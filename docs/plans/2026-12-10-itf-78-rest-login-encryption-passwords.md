# REST login tokens, field encryption and password rules — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A REST target can authenticate by logging in at an endpoint and reusing the token it returns; scenarios can call `encrypt('<key>', text)` (AES-GCM) in any expression; the `random-user` fixture generates passwords to inline or named rules.

**Architecture:** Login is a third kind inside `RestAuthenticator` (connector module, JDK HTTP client, per-run token cache with proven/refused state); the steps' shared send path asks the authenticator after each response whether to log in again. `encrypt` is a Java function object defined into each expression scope beside the list helpers, fed by an engine-side `EncryptionKeys`. Password rules are a `PasswordRules` record in `idm-test-utils`; fixtures carry an optional `password:` map; named policies and keys are bound from the settings in the wiring module and handed to the Spring-free engine through `EngineFactory`.

**Tech Stack:** Java 25, Spring Boot 4.1.1, Jackson 3, Rhino, WireMock, JUnit 5/AssertJ, React+TS+Vitest.

**Spec:** `docs/specs/2026-12-10-rest-login-encryption-passwords-design.md` (ITF-78)

## Global Constraints

- No secret (login password, token, AES key, plain or encrypted generated password) in any response, event, log, report, results file or DOM.
- No customer application, host or setting name anywhere in the repository: examples use `usermgmt` and `api.example.com`.
- The engine stays Spring-free; JDK crypto only (no new dependency).
- Tests run against real HTTP (WireMock) and real code, never mocks of our own code.
- Code on branch `feat/itf-78-rest-login-encryption-passwords` off main, merged locally `--no-ff`; nothing pushed.
- Commit messages carry `ITF-78` on its own line before `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Stage files by name; never `git add <dir>`/`-A`.
- New user-facing messages get an English and a Spanish text (`messages.properties` / `messages_es.properties` in the module that owns them).
- Login defaults: `username-field: username`, `password-field: password`, `token-from: header:Authorization`, `token-prefix: Bearer`, `relogin-on: [401]`.
- Encryption defaults: `nonce-length: 12`, `tag-length: 128` (allowed 96, 104, 112, 120, 128); key Base64 of 16/24/32 bytes; output `Base64(nonce ‖ ciphertext ‖ tag)`.
- Password defaults: `length 16, upper 1, lower 1, digits 1, symbols 1, symbolSet "!#$%&*@^"`; `length` 4–128.

## Review Focus

1. A login password or username containing `"`, `\` or non-ASCII — the login body must be real JSON (Jackson), never string-built. Test in Task 5.
2. A token header that comes back as `bearer xyz` (lower case) or with trailing spaces — sent as-is (prefix check ignores case; value stripped). Test in Task 5.
3. Two requests on the same target getting `403`/`401` at once on a proven token — exactly one re-login. Test in Task 5.
4. `encrypt('k', 42)` or `encrypt('k', true)` — the text is JavaScript `String(value)`; only `null`/`undefined` fail. Test in Task 3.
5. A `symbolSet` with `"` and `\` — the generated password survives a JSON body and `encrypt` round-trip. Test in Task 1 (generation) and Task 3 (encrypt round-trip).

---

### Task 1: `PasswordRules` and rule-driven generation (idm-test-utils)

**Files:**
- Create: `idm-test-utils/src/main/java/com/idm/test/utils/data/PasswordRules.java`
- Modify: `idm-test-utils/src/main/java/com/idm/test/utils/data/TestDataGenerator.java` (`generatePassword`)
- Test: `idm-test-utils/src/test/java/com/idm/test/utils/data/PasswordRulesTest.java`

**Interfaces:**
- Produces:
  - `public record PasswordRules(int length, int upper, int lower, int digits, int symbols, String symbolSet)`
  - `public static final PasswordRules DEFAULT` = `(16, 1, 1, 1, 1, "!#$%&*@^")`
  - `public enum Problem { LENGTH_OUT_OF_RANGE, NEGATIVE_MINIMUM, MINIMUMS_EXCEED_LENGTH, SYMBOL_SET_EMPTY, SYMBOL_SET_INVALID }`
  - `public Optional<Problem> problem()` — first problem in that enum order, empty when valid
  - `TestDataGenerator.generatePassword(PasswordRules rules)` (throws `IllegalArgumentException` on an invalid rule set); `generatePassword()` = `generatePassword(PasswordRules.DEFAULT)`

- [ ] **Step 1: Write the failing tests** — `PasswordRulesTest`:
  - `testDefaultMatchesTodaysPassword`: 200 passwords from `generatePassword()` are 16 long, each has upper, lower, digit and a char from `!#$%&*@^`, and nothing else.
  - `testMinimumsAreMet`: rules `(12, 2, 0, 3, 2, "@#")` → 200 passwords of length 12, ≥2 upper, ≥3 digits, ≥2 of `@#`, no other symbol.
  - `testZeroSymbolsMeansNone`: `(20, 1, 1, 1, 0, "!#")` → no char outside `[A-Za-z0-9]`.
  - `testQuoteAndBackslashSymbols`: `(8, 0, 0, 0, 8, "\"\\")` → every char is `"` or `\`.
  - `testProblems`: `length 3` → `LENGTH_OUT_OF_RANGE`; `length 129` → same; `upper -1` → `NEGATIVE_MINIMUM`; `(4, 2, 2, 1, 0, "!")` → `MINIMUMS_EXCEED_LENGTH`; `symbols 1, symbolSet ""` → `SYMBOL_SET_EMPTY`; `symbolSet "a!"`, `"1!"`, `" !"`, `"é"` → `SYMBOL_SET_INVALID`; `symbols 0, symbolSet ""` → empty.
  - `testInvalidRulesRefuseToGenerate`: `generatePassword(new PasswordRules(3, …))` throws `IllegalArgumentException`.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-utils -Dtest=PasswordRulesTest` — Expected: compilation failure (`PasswordRules` missing).
- [ ] **Step 3: Implement** `PasswordRules` and `generatePassword(PasswordRules)`: required chars first, fill from upper+lower+digits(+symbolSet when `symbols > 0`), shuffle with the existing `SecureRandom`. `symbolSet` valid = printable ASCII 0x21–0x7E without letters and digits.
- [ ] **Step 4: Run** the same command plus `-Dtest='PasswordRulesTest,TestDataGeneratorTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(utils): password rules for generated passwords`.

### Task 2: Fixture `password:` (idm-test-engine)

**Files:**
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/model/FixtureSpec.java`, `ScenarioLoader.java` (`readFixtures`), `ScenarioValidator.java`, `FixtureFactory.java`
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/PasswordRuleSpec.java`
- Modify: `idm-test-engine/src/main/resources/messages.properties`, `messages_es.properties`
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/FixtureFactoryTest.java`, `ScenarioValidatorTest.java` (or the loader/validator test that covers fixtures)

**Interfaces:**
- Consumes: Task 1 `PasswordRules`, `problem()`, `generatePassword(PasswordRules)`.
- Produces:
  - `record FixtureSpec(String generate, Map<String, Object> values, Map<String, Object> password)`; the 2-arg constructor stays (`password` null).
  - `final class PasswordRuleSpec`: `static final Set<String> KEYS = {length, upper, lower, digits, symbols, symbolSet, policy}`; `static PasswordRules resolve(String fixture, Map<String, Object> spec, Map<String, PasswordRules> policies)` — the policy (or `DEFAULT`) with the given properties overriding it; throws `KeyedArgumentException` (`engine.fixture.password.*`) on unknown key, non-integer number, unknown policy, or an invalid result.
  - `FixtureFactory(TestDataGenerator generator, Map<String, PasswordRules> policies)`; the 1-arg constructor = empty policies.
  - `Set<String> FixtureSpec`-level helper not needed; Task 4 reads `spec.password().get("policy")`.

- [ ] **Step 1: Write the failing tests:**
  - Loader: `password: "x"` → `ValidationException` with key `validation.load.fixturePasswordNotMap`.
  - Validator: `password:` without `generate: random-user` → `validation.fixture.passwordWithoutGenerator`; `password: { size: 3 }` → unknown key listing `PasswordRuleSpec.KEYS`; `password: { length: "x" }` → not an integer; inline `password: { length: 3 }` → invalid rules naming the fixture; `password: { policy: usermgmt }` passes validation (policies are checked before the run, Task 4).
  - `FixtureFactoryTest.testInlineRules`: `password: {length: 12, symbols: 0}` → `user.password` 12 chars, alphanumeric.
  - `testNamedPolicyWithOverride`: policies `{usermgmt: (12,1,1,1,1,"@#$")}`, spec `{policy: usermgmt, length: 14}` → 14 chars, symbols only from `@#$`.
  - `testValuesPasswordStillWins`: `values: {password: Fixed-1234}` beside `password: {length: 12}` → `Fixed-1234`.
  - `testUnknownPolicyFails`: `{policy: nope}` with no policies → `KeyedArgumentException` key `engine.fixture.password.unknownPolicy`.
  - `testGeneratedPasswordIsSecret` (engine test): a run with `password: {length: 10}` adds the value to the engine's `SecretValues`.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -am -Dtest='FixtureFactoryTest,ScenarioValidatorTest,ScenarioLoaderTest' -Dsurefire.failIfNoSpecifiedTests=false` — Expected: compile failure / FAIL.
- [ ] **Step 3: Implement** the loader read, validator checks (inline rules validated via `PasswordRuleSpec.resolve` with an empty policy map when `policy` is absent), `FixtureFactory` passing the resolved rules to `generatePassword`. Messages in both languages.
- [ ] **Step 4: Run** the Step 2 command, then `./mvnw test -pl idm-test-engine` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(engine): fixture password rules, inline or a named policy`.

### Task 3: `encrypt(keyName, text)` (idm-test-engine)

**Files:**
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/expr/EncryptionKeys.java`, `EncryptHelper.java`
- Modify: `ExpressionEvaluator.java` (constructor, `HELPERS`, scope setup), `ScenarioEngine.java` only if the evaluator is built there, messages files
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/expr/EncryptHelperTest.java`

**Interfaces:**
- Produces:
  - `public final class EncryptionKeys`: `public record Key(byte[] key, int nonceLength, int tagBits)`; `public static EncryptionKeys of(Map<String, Key> keys)`; `public static EncryptionKeys empty()`; `public Set<String> names()`; `public static Optional<String> problem(String base64, Integer nonceLength, Integer tagBits)` returning a message key (`engine.expr.encrypt.keyNotBase64`, `keyLength`, `nonceLength`, `tagLength`) or empty; `public static Key key(String base64, Integer nonceLength, Integer tagBits)` (nulls → defaults; throws `IllegalArgumentException` when `problem` is present).
  - `ExpressionEvaluator(EncryptionKeys keys, SecretValues secrets)`; `ExpressionEvaluator()` = `(EncryptionKeys.empty(), new SecretValues())`; `HELPERS` gains `"encrypt"`.
  - `encrypt` in JS: 2 arguments; result `Base64(nonce ‖ ciphertext ‖ tag)`; adds both text and result to `secrets`.

- [ ] **Step 1: Write the failing tests** — `EncryptHelperTest` (via `ExpressionEvaluator.evaluate`):
  - `testRoundTrip`: 32-byte key; `js:{ encrypt('usermgmt', 'S3cret!') }` → Base64-decode, first 12 bytes as nonce, `Cipher AES/GCM/NoPadding` decrypt with `GCMParameterSpec(128, nonce)` → `S3cret!`.
  - `testFreshNoncePerCall`: two calls on the same text differ.
  - `testCustomLengths`: `nonce 16, tag 96` round-trips with those lengths.
  - `testNonStringTextIsStringified`: `encrypt('usermgmt', 42)` decrypts to `42`; `true` → `true`.
  - `testQuoteAndBackslashText`: text `a"b\c` round-trips.
  - `testUnknownKey`: `encrypt('nope', 'x')` → `ExpressionException` whose message names `nope` and lists `usermgmt`, and never contains the key's Base64.
  - `testNullText`: `encrypt('usermgmt', null)` and `undefined` → error, wrong argument count → error.
  - `testSecretsCollected`: after a call, the evaluator's `SecretValues.values()` holds the text and the result.
  - `testKeyProblems`: `problem("not base64!", null, null)` → `keyNotBase64`; 20 bytes → `keyLength`; nonce 0 → `nonceLength`; tag 100 → `tagLength`.
  - `testEncryptIsReserved`: a fixture named `encrypt` is rejected by the validator (as `containsAll` is).
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -Dtest='EncryptHelperTest'` — Expected: compile failure.
- [ ] **Step 3: Implement** `EncryptHelper` as a Rhino `BaseFunction` defined into the scope after `ListHelpers.defineIn` (same pattern: no Java object exposed); `SecureRandom` held statically. The engine's `EngineFactory` (Task 4) passes keys and the run's `SecretValues`.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-engine` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(engine): encrypt() expression function, AES-GCM`.

### Task 4: Settings to the engine, and pre-run checks (idm-test-wiring, idm-test-runner)

**Files:**
- Create: `idm-test-wiring/src/main/java/com/idm/test/wiring/EngineSettings.java`
- Modify: `EngineFactory.java`, `ScenarioNeeds.java`, `RealEnvironmentGuards.java`, wiring messages; `idm-test-runner/.../run/RunService.java` (`engine()` and the guard call near line 439); `idm-test-scenarios/.../RealEnvironmentScenarios` engine construction if it builds its own
- Test: `idm-test-wiring/src/test/java/com/idm/test/wiring/EngineSettingsTest.java`, `ScenarioNeedsTest.java`, `RealEnvironmentGuardsTest.java`

**Interfaces:**
- Consumes: Task 1 `PasswordRules`, Task 2 `FixtureFactory(generator, policies)`, Task 3 `EncryptionKeys`, `ExpressionEvaluator(keys, secrets)`.
- Produces:
  - `EngineSettings.passwordPolicies(Environment env) -> Map<String, PasswordRules>` (binds `idm.test.password-policies.<name>.{length,upper,lower,digits,symbols,symbol-set}` over `DEFAULT`; relaxed binding accepts `symbolSet` too).
  - `EngineSettings.encryptionKeys(Environment env) -> EncryptionKeys` (binds `idm.test.encryption.<name>.{key,nonce-length,tag-length}`; an invalid key is left out, Task 4's guard reports it).
  - `EngineFactory.engine(registry, generator, executor, properties, SecretValues secrets, Map<String, PasswordRules> policies, EncryptionKeys keys)`; the existing overloads pass empty ones.
  - `ScenarioNeeds` gains `Set<String> passwordPolicies` (fixture `password.policy` values) and `Set<String> encryptionKeys` (literal first arguments of `encrypt('…'` / `encrypt("…"` in any `js:{…}` string anywhere in the scenario's steps, cleanup, `set:` values); existing constructors pass empty sets.
  - `RealEnvironmentGuards.requirePasswordPolicies(Set<String>, Environment, Locale)` — unknown name or invalid rules → refusal naming the policy and the problem.
  - `RealEnvironmentGuards.requireEncryptionKeys(Set<String>, Environment, Locale)` — unknown name, placeholder (`${…}` unresolved) or `EncryptionKeys.problem` → refusal naming the key, never its value.
- [ ] **Step 1: Write the failing tests:**
  - `EngineSettingsTest`: a `MockEnvironment` with `idm.test.password-policies.usermgmt.length=12`, `symbol-set=@#` → rules `(12,1,1,1,1,"@#")`; `idm.test.encryption.usermgmt.key=<base64 32 bytes>` → `names() == {usermgmt}`.
  - `ScenarioNeedsTest`: a scenario with `password: {policy: usermgmt}` and a body `"js:{ encrypt('usermgmt', user.password) }"` and `"js:{ encrypt(\"other\", x) }"` → `passwordPolicies == {usermgmt}`, `encryptionKeys == {usermgmt, other}`.
  - `RealEnvironmentGuardsTest`: unknown policy refused; policy with `length: 3` refused; unknown key refused; key `abc` refused with a message not containing `abc`; valid ones pass.
  - Runner: `RunServiceTest` (existing style) — a workspace profile with a policy and a key, a scenario using both against WireMock: the request body's `password` field decrypts (test holds the key) to the generated password of the policy's length; `run.log`, results and report contain neither the password nor the ciphertext.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-wiring -am -Dtest='EngineSettingsTest,ScenarioNeedsTest,RealEnvironmentGuardsTest' -Dsurefire.failIfNoSpecifiedTests=false` — Expected: FAIL.
- [ ] **Step 3: Implement**; in `RunService.engine()` pass `EngineSettings.passwordPolicies(env)`, `EngineSettings.encryptionKeys(env)`; call both guards with the other guards.
- [ ] **Step 4: Run** Step 2 command, then `./mvnw test -pl idm-test-runner -am -Dskip.npm -Dskip.installnodenpm -Dtest='RunServiceTest' -Dsurefire.failIfNoSpecifiedTests=false` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(wiring): password policies and encryption keys from the settings`.

### Task 5: Login authentication in `RestAuthenticator` (idm-connector-rest)

**Files:**
- Modify: `RestProperties.java` (nested `LoginConfig`), `RestAuthenticator.java`, `RestProblem.java` (+ its English text and the engine's `ConnectorProblems` Spanish mapping if kinds are translated there)
- Create: `idm-connector-rest/src/main/java/com/idm/test/connector/rest/client/LoginTokens.java` (cache + proven/refused state per target)
- Test: `idm-connector-rest/src/test/java/com/idm/test/connector/rest/client/RestLoginTest.java` (WireMock)

**Interfaces:**
- Produces:
  - `RestApiConfig.getLogin()/setLogin(LoginConfig)`; `LoginConfig` fields `path, username, password, usernameField="username", passwordField="password", tokenFrom="header:Authorization", tokenPrefix="Bearer", List<Integer> reloginOn=[401]`; `LoginConfig.toString()` masks `password`.
  - `RestAuthenticator.authorize(target, config)` with a `login` block: the cached header, or a login now; failures as `Authorization.failed(...)`.
  - `public enum AfterResponse { KEEP, RELOGIN, REFUSED }`
  - `public AfterResponse afterResponse(String target, RestApiConfig config, String headerSent, int status)`:
    - not a login target, or `headerSent` is null → `KEEP`
    - status not in `reloginOn` → `KEEP`; if `headerSent` is the cached header, that token is now proven
    - status in `reloginOn`, the token behind `headerSent` proven → drop it if it is still the cached one (so concurrent callers share one re-login) → `RELOGIN`
    - status `401`, token unproven → mark target refused → `REFUSED`
    - any other `reloginOn` status, token unproven → `KEEP`
  - `public void onToken(Consumer<String> listener)` — called with each new token value and each header value made from it.
  - `RestProblem.Kind`: `LOGIN_CONFLICT`, `LOGIN_INCOMPLETE` (missing key), `LOGIN_BAD_TOKEN_FROM`, `LOGIN_REJECTED` (target, path, status), `LOGIN_NO_TOKEN` (target, path, where), `LOGIN_FAILED` (target, path, type), `LOGIN_TOKEN_REFUSED` (target).
- [ ] **Step 1: Write the failing tests** — `RestLoginTest` with WireMock:
  - `testLogsInOnceAndReusesHeaderToken`: login stub returns `200` + `Authorization: Bearer t1`; two `authorize` calls → both `Bearer t1`, login called once; the login request body equals JSON `{"username":"svc","password":"p\"w\\é"}` (Review Focus 1).
  - `testTokenFromBodyPath`: `token-from: body:data.accessToken`, body `{"data":{"accessToken":"t2"}}` → `Bearer t2`; `token-prefix: ""` → `t2`.
  - `testPrefixNotDoubled`: header `bearer t3  ` → sent `bearer t3` (Review Focus 2).
  - `testMissingToken`: `200` without the header → failure kind `LOGIN_NO_TOKEN`, `AUTHENTICATION_ERROR`, message has no body text; body token a number → same.
  - `testLoginRejected`: `401` → `LOGIN_REJECTED`, `AUTHENTICATION_ERROR`; a later `authorize` fails `LOGIN_TOKEN_REFUSED` without calling login again.
  - `testLoginServerError`: `503` → `SERVER_ERROR`; next `authorize` logs in again.
  - `testConfigErrors`: `login` + `use-oauth` → `LOGIN_CONFLICT`; `login` + `username` → `LOGIN_CONFLICT`; no `path` → `LOGIN_INCOMPLETE`; `token-from: cookie:x` → `LOGIN_BAD_TOKEN_FROM`; nothing sent (WireMock verifies 0 requests).
  - `testAfterResponse`: unproven + 403 with `reloginOn [401,403]` → `KEEP` (no login); `200` then `403` → `RELOGIN`, next `authorize` logs in again; unproven + 401 → `REFUSED`; status not in `reloginOn` → `KEEP`.
  - `testConcurrentExpiryLogsInOnce`: proven token; 8 threads call `afterResponse(…, 403)` then `authorize` → login stub called exactly twice in total (Review Focus 3).
  - `testOnTokenListener`: listener receives `t1` and `Bearer t1`.
  - `testNoSecretsInMessages`: every failure's `problem().english()` contains neither username, password nor token.
- [ ] **Step 2: Run** `./mvnw test -pl idm-connector-rest -Dtest=RestLoginTest` — Expected: compile failure.
- [ ] **Step 3: Implement** with `java.net.http.HttpClient` using the target's timeouts, Jackson 3 `JsonMapper` for the body and the response; failure typing reuses `tokenFailureType` rules (4xx → `AUTHENTICATION_ERROR`, 5xx → `SERVER_ERROR`, timeout/unreachable as today).
- [ ] **Step 4: Run** `./mvnw test -pl idm-connector-rest` — Expected: PASS (`RestAuthenticatorTest` unchanged and green).
- [ ] **Step 5: Commit** `feat(rest): login-token authentication on a REST target`.

### Task 6: Re-login on the steps' send path (idm-test-engine)

**Files:**
- Modify: `steps/RestAuthorization.java`, `RestExchange.java`, `HttpExchange.java`, `RestRequestStep.java`, `RestVerifyStep.java`, `HttpRequestStep.java`, `HttpVerifyStep.java`, engine messages
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/steps/RestLoginStepsTest.java` (WireMock, stateful scenarios)

**Interfaces:**
- Consumes: Task 5 `authorize`, `AfterResponse`, `afterResponse`.
- Produces:
  - `RestAuthorization.apply(...)` returns `record Applied(StepOutcome failure, String header)` — `header` is the value it added (null when the step set its own or the target is unauthenticated).
  - `RestAuthorization.send(String stepName, String target, RestProperties properties, RestAuthenticator authenticator, Map<String, String> headers, Applied applied, Function<Map<String,String>, R> sendOnce, ToIntFunction<R> statusOf)` → `record Attempt<R>(R sent, Integer reloginStatus, StepOutcome failure)`; `statusOf` returns `-1` when no response. One repeat at most. `REFUSED` → `failure` = final `AUTHENTICATION_ERROR` with message key `step.rest.auth.tokenRefused`.
  - Each of the four steps uses it; when `reloginStatus != null` the step message carries `step.rest.auth.loggedInAgain` ("logged in again after a {status}"); evidence is the last exchange only.
- [ ] **Step 1: Write the failing tests** — `RestLoginStepsTest` (target `usermgmt`, WireMock):
  - `testExpiredTokenWith403`: `relogin-on: [401, 403]`; scenario state: GET → 200 (token t1), then GET → 403 for t1, login returns t2, GET with t2 → 200. A `rest.verify` after a `rest.request` passes; message says "logged in again after a 403"; evidence shows one exchange with `Authorization: ***`.
  - `testUnprovenForbiddenIsAStatus`: first GET → 403 → `rest.verify expect status 200` with `wait: {timeout: 3s, poll: 1s}` fails on timeout; login called exactly once.
  - `testUnproven401IsFinalAndRefusesTarget`: GET → 401 right after login → step fails at once (`AUTHENTICATION_ERROR`, no wait), a following `http.request` on the target fails without a login request.
  - `testStepOwnAuthorizationSkipsLogin`: step sets `Authorization` → no login request, a 401 is just the status.
  - `testHttpVerifyRelogin`: same as the first, for `http.verify`.
  - `testTokenNeverInResult`: `String.valueOf(result)` contains neither `t1` nor `t2`.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -am -Dtest=RestLoginStepsTest -Dsurefire.failIfNoSpecifiedTests=false` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-engine` — Expected: PASS (existing REST/HTTP step tests green).
- [ ] **Step 5: Commit** `feat(engine): log in again when a proven token stops working`.

### Task 7: Runner: guards, masking, Test connection (idm-test-wiring, idm-test-runner)

**Files:**
- Modify: `RealEnvironmentGuards.requireCredentials` (login targets), `RunService.engine()` (register `authenticator.onToken(mask.live()::add)`; add each used target's `login.password` to `live`), `ui/lab/ConnectionTester.java` (login test), runner/wiring messages
- Test: `RealEnvironmentGuardsTest`, `ConnectionTesterTest`, `RunServiceTest`

**Interfaces:**
- Consumes: Task 5 `LoginConfig`, `authorize`, `onToken`.
- Produces: `ConnectionTester` REST outcome for a login target: `runner.ui.lab.connected.login` on success, `credentialsRejected` / `unreachable` / `timeout` / `failed` as for OAuth; never the token.
- [ ] **Step 1: Write the failing tests:**
  - Guards: a used target with `login.path` but a placeholder `login.password` → refused naming `idm.test.rest.usermgmt.login.password`; complete → passes.
  - `ConnectionTesterTest`: WireMock login 200+header → connected; 401 → credentials rejected; result text has no token.
  - `RunServiceTest`: a run against a WireMock login target — `run.log`, events, results JSON and HTML report contain neither the token nor the login password.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-runner -am -Dskip.npm -Dskip.installnodenpm -Dtest='RealEnvironmentGuardsTest,ConnectionTesterTest,RunServiceTest' -Dsurefire.failIfNoSpecifiedTests=false` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the Step 2 command — Expected: PASS.
- [ ] **Step 5: Commit** `feat(runner): login targets checked before a run, tokens masked, Test connection logs in`.

### Task 8: Workbench: login fields and encryption keys (idm-test-runner + front end)

**Files:**
- Modify: `ui/lab/LabSettings.java` (REST `FieldSpec`s `login.path`, `login.username`, `login.password` (secret), `login.username-field`, `login.password-field`, `login.token-from`, `login.token-prefix`, `login.relogin-on`; required rules; save refuses login beside `use-oauth: true` or `username`; new kind `KEY` with id `key:<name>`, prefix `idm.test.encryption.<name>.`, fields `key` (secret), `nonce-length`, `tag-length`; Test connection for a key = `EncryptionKeys.problem`, no network), `ConnectionTester.java`
- Modify front end: `src/lab/types.ts` (`LabKind` gains `'key'`), `fieldTemplates.ts` (`requiredForNew`, `LOGIN_KEYS`, `newSystemId('key')`), `SystemForm.tsx` (an Authentication select: none / basic / OAuth2 / login, showing only that kind's fields), i18n (en, es), `src/test/labServer.ts`
- Test: `LabControllerTest`, `LabPanel.test.tsx`, `fieldTemplates.test.ts`

**Interfaces:**
- Consumes: Task 3 `EncryptionKeys.problem`, Task 7 login Test connection.
- [ ] **Step 1: Write the failing tests:**
  - `LabControllerTest`: saving a REST target with Authentication *login* writes `idm.test.rest.<n>.login.*` to the profile and `login.password` to `secrets.env`; the view never returns the password; login + `use-oauth` → 400; saving a key `key:usermgmt` writes `idm.test.encryption.usermgmt.key` to `secrets.env`, never returned; Test connection on a 20-byte key → the key-length problem.
  - `LabPanel.test.tsx`: choosing *Login* shows the login fields and hides username/password and OAuth fields; required markers on path, username, password; an **Encryption keys** system can be added and shows `key` as a secret field.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-runner -am -Dtest='LabControllerTest' -Dsurefire.failIfNoSpecifiedTests=false` and, with Node on `PATH`, `npm test` in `idm-test-runner/src/main/frontend` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the Step 2 commands — Expected: PASS.
- [ ] **Step 5: Commit** `feat(workbench): login authentication and encryption keys in the lab panel`.

### Task 9: Docs and example

**Files:**
- Modify: `docs/reference/configuration.md` (login block and its 401/403 rules, `idm.test.encryption`, `idm.test.password-policies`), `docs/reference/writing-scenarios.md` (§ fixtures `password:`, `encrypt` beside the list helpers, §9 masking), `docs/architecture/capabilities.md`, `CLAUDE.md` (RestAuthenticator line), `docs/guides/workbench.md` (Authentication select, Encryption keys)
- Create: `docs/guides/login-token-apis.md` with `docs/guides/examples/usermgmt-login.yaml` (generic `usermgmt` target: create a user with an encrypted generated password, read it back)
- Test: `ShippedExamplesTest` (validates shipped examples), `ScenarioReferenceTest`
- [ ] **Step 1:** Add the example to `ShippedExamplesTest`'s list; run `./mvnw test -pl idm-test-scenarios -am -Dtest='ShippedExamplesTest,ScenarioReferenceTest' -Dsurefire.failIfNoSpecifiedTests=false` — Expected: FAIL (file missing).
- [ ] **Step 2:** Write the docs and the example; `grep -ri` the diff for customer names — Expected: none.
- [ ] **Step 3:** Run the Step 1 command — Expected: PASS. Then the full `./mvnw test` — Expected: green (known flakes: `HttpVerifyStepsTest` timing, Vitest timeouts under load; rerun alone).
- [ ] **Step 4: Commit** `docs: login-token APIs, encrypt(), password rules`.
