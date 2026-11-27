# Active Directory accounts in the ldap.* steps: implementation plan (ITF-33)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** the `ldap.*` steps find entries by attribute, and on AD directories set passwords,
enable and disable accounts, and check logins without locking accounts out. Passwords are masked
by value everywhere.

**Architecture:** a directory gains `type: active-directory`. The LDAP connector learns the
directory's type, URL and base:
- it finds entries with a two-entry search;
- it encodes `unicodePwd`;
- it flips only the disabled bit of `userAccountControl`;
- it checks a login with its own, unpooled bind.

The engine's steps validate before I/O, and count wrong-password refusals in per-step memory that
outlives `wait:` retries. A per-run `SecretValues` set, filled from generated fixtures and from
resolved parameters under secret-looking keys, masks those values in the engine's results and in
the runner's `SecretMask`.

**Tech Stack:** Java 25, Spring LDAP/JNDI (connector), UnboundID in-memory server (embedded tests),
Testcontainers with `smblds/smblds` (Samba AD, optional), React+TS+Vitest (workbench).

**Spec:** `docs/specs/2026-11-27-active-directory-accounts-design.md`

## Global Constraints

- **Spring-free engine:** `idm-test-engine` main sources import no Spring (`NoSpringDependencyTest`).
- **No password in any output:** a password never appears in:
  - a step message, evidence, a check, a wait-history message;
  - the results file, the HTML or PDF report, `run.log`;
  - a workbench event or response;
  - a log line, an exception message, or `OperationResult.message`.
- **Unchanged directories:** a directory without `type` behaves exactly as today. Its referrals
  are still followed, and `find:` and `login:` add behaviour only when used.
- **Accepted values:** `type` accepts only `active-directory`. Any other value names the
  directory and the accepted values.
- **Disabled bit:** `0x2` in `userAccountControl`. Normal enabled account `512`, disabled `514`.
- **`unicodePwd`:** the password in double quotes, encoded UTF-16LE.
- **Lockout limit:** at most 3 wrong-password refusals per step occurrence, across its `wait:`
  retries.
- **Value masking:** applies to values of 4 characters or more (`SecretMask.MIN_LENGTH`), and the
  mask is `****`.
- **`random-user` `password`:** 16 characters, with at least one upper case letter, lower case
  letter, digit and symbol each, from `SecureRandom`.
- **Samba image:** `smblds/smblds@sha256:7505040ac156d968f58b6ad55633cfc0abbee21521405fc8a66b77999f165492`.
  Tests skip without Docker. No `--privileged`.
- **Messages:** English and Spanish for every new key. `CatalogTest` must pass: Spanish differs
  from English unless the key is in `SAME_IN_BOTH`.
- **Committing:** stage files by name, never `git add <dir>` or `-A`. Commit messages carry
  `ITF-33` on its own line before `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Password characters.** A password with `"`, non-ASCII letters or a symbol outside Latin-1
   (`Pä"ss€1x`) must encode to exactly `"` + value + `"` in UTF-16LE, with no escaping. This is
   pinned in Task 3's `AdPasswordTest`.
2. **`find:` values with filter characters.** A value with `*`, `(`, `)`, `\` or non-ASCII must be
   literal: `jo*hn` never matches `john`. This is pinned in Task 2's `testFindEscapesFilterCharacters`.
3. **Login DN escaping.** A DN with an escaped comma (`CN=Doe\, John,OU=Joiners`) must reach the
   login bind as a correct full DN under the base. This is pinned in Task 4's
   `testLoginDnKeepsEscapes`.
4. **Masking of embedded passwords.** A generated password inside a longer text (a JSON body
   under `newValue`, a wait-history message, a connector log line in `run.log`) must be masked.
   This is pinned in Task 5's `testGeneratedPasswordMaskedUnderAnyKey` and Task 6's
   `testRunLogMasksPasswordAddedDuringRun`.
5. **Odd `userAccountControl` values.** `enabled:` on an entry whose `userAccountControl` is
   missing, not a number, or multi-valued must fail with a message that names the attribute, not
   crash or write `2`. This is pinned in Task 3's `testEnabledWithUnreadableAccountControl`.

---

### Task 1: Directory type and connector settings

**Files:**
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/DirectoryType.java`
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/DirectorySettings.java`
- Modify: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/config/LdapProperties.java`
- Modify: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/config/LdapConfiguration.java`
- Modify: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/LdapDirectories.java`
- Modify: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/EdirectoryConnector.java`
- Test: `idm-connector-ldap/src/test/java/com/idm/test/connector/ldap/config/LdapConfigurationTest.java`, `.../client/LdapDirectoriesTest.java`

**Interfaces:**
- Produces:
  - `enum DirectoryType { LDAP, ACTIVE_DIRECTORY }` with:
    - `static DirectoryType parse(String directory, String value)`: null or blank gives `LDAP`;
      `active-directory`, case-insensitive, gives `ACTIVE_DIRECTORY`; anything else throws
      `IllegalStateException("idm.test.directories.<directory>.type '<value>' is not supported; use active-directory or leave it out")`;
    - `String settingValue()`.
  - `record DirectorySettings(DirectoryType type, String url, String baseDn)` with:
    - `boolean ldaps()`: the URL starts with `ldaps://`, ignoring case;
    - `static DirectorySettings plain()`: LDAP type, null URL and base.
  - `LdapProperties.getType()` / `setType(String)`.
  - `EdirectoryConnector(LdapTemplate, DirectorySettings)` and `DirectorySettings settings()`. The
    existing one-argument constructor delegates with `DirectorySettings.plain()`.
  - `LdapDirectories.of(Map<String, LdapTemplate>, Map<String, DirectorySettings>, String)`. The
    old `of(templates, default)` keeps working, with `plain()` settings.

- [ ] **Step 1: Write failing tests** in `LdapConfigurationTest`:
  - `testActiveDirectoryTypeIgnoresReferrals`: build a template for a config with
    `type: active-directory` and assert the context source's referral is `ignore`.
  - `testPlainDirectoryStillFollowsReferrals`: no type gives `follow`.
  - `testUnknownTypeNamesDirectory`: `type: openldap` throws with the message above, for directory
    `ad`.
  - `testConnectorKnowsItsSettings`: `ldapDirectories(...)` for `ad` gives a connector whose
    `settings()` equals `(ACTIVE_DIRECTORY, "ldaps://dc:636", "DC=corp,DC=example")`.
  - The legacy `idm.test.ldap` block with `type: active-directory` gives the `default` connector
    AD settings.

  Read the referral from the `LdapContextSource` through its base environment, or expose a
  package-private accessor. That is your call; ledger it.
- [ ] **Step 2: Run** `./mvnw test -pl idm-connector-ldap -Dtest=LdapConfigurationTest`.
  Expected: compile failure (no `DirectoryType`).
- [ ] **Step 3: Implement.** In `buildTemplate`, call `contextSource.setReferral(type == ACTIVE_DIRECTORY ? "ignore" : "follow")`.
  `ldapDirectories(...)` parses each type before building anything, so an unknown type fails at
  startup.
- [ ] **Step 4: Run** the module's tests: `./mvnw test -pl idm-connector-ldap`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(ldap): directory type active-directory, connector knows its type, url and base`.

### Task 2: `find:` on verify, update and delete

**Files:**
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/FindResult.java`
- Modify: `EdirectoryConnector.java` (new `find`)
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/steps/LdapEntry.java`
- Modify: `LdapVerifyStep.java`, `LdapUpdateStep.java`, `LdapDeleteStep.java`, `idm-test-engine/src/main/java/com/idm/test/engine/spi/LdapEvidence.java`, `LdapProblems.java`, `messages.properties`, `messages_es.properties`
- Test: `idm-connector-ldap/.../client/EdirectoryConnectorTest.java`, `idm-test-engine/.../steps/LdapVerifyStepTest.java`, `LdapUpdateStepTest.java`, `LdapDeleteStepTest.java` (whichever exist; otherwise add them, next to the existing step tests and with the same embedded server)

**Interfaces:**
- Produces:
  - `record FindResult(List<String> dns)` with `boolean none()`, `boolean one()` and
    `String dn()` (the single DN).
  - `OperationResult<FindResult> EdirectoryConnector.find(Map<String, String> equalities)`:
    - subtree under the base, `countLimit` 2, returns DNs relative to the base;
    - the filter is an AND of `EqualsFilter`s (Spring LDAP escapes values);
    - `SizeLimitExceededException` with 2 results counts as two matches.
  - `final class LdapEntry` with `static LdapEntry locate(String step, Map<String, Object> params, EdirectoryConnector connector, LdapTarget target)`. Results:
    - `isFailure()` / `failure()`: a `StepOutcome`;
    - `dn()`;
    - `findText()`: `sAMAccountName=jdoe`, or `a=x, b=y` in the map's order; null for `dn:`;
    - `where()`: what messages show.
  - New `LdapEvidence` component `String find` (nullable), shown beside `dn` in the HTML evidence.
    Existing factories pass null.
  - Message keys:
    - `step.ldap.find.dnAndFind` (final);
    - `step.ldap.find.neither` (final);
    - `step.ldap.find.notMap` (final);
    - `step.ldap.find.badValue` (final, names the attribute);
    - `step.ldap.find.none` (retryable failure);
    - `step.ldap.find.many` (final; args: the find text, the first two DNs);
    - `step.ldap.find.found`, for "`<dn>` (found by `<find>`)" in `where`.
- Consumes: Task 1's connector.

- [ ] **Step 1: Write failing connector tests** in `EdirectoryConnectorTest`, against the embedded
  server:
  - `testFindOne`
  - `testFindNone`
  - `testFindMany`: two entries share `sn`; returns 2 DNs.
  - `testFindAndOfTwoAttributes`
  - `testFindEscapesFilterCharacters` (Review Focus 2): entries `cn=john` and `cn=jo*hn`. Find
    `{cn: "jo*hn"}` returns only `cn=jo*hn`. Find `{cn: "a(b)\\c"}` returns none and throws
    nothing.
- [ ] **Step 2: Run** `./mvnw test -pl idm-connector-ldap -Dtest=EdirectoryConnectorTest`. Expected: FAIL (no `find`).
- [ ] **Step 3: Implement `find`.** Use `LdapQueryBuilder.query().countLimit(2).where(a).is(v).and(b).is(v)`
  and `ContextMapper` returning `ctx.getNameInNamespace()` made relative to the base. Ledger the
  way you made the DN relative.
- [ ] **Step 4: Write failing step tests:**
  - `testVerifyByFind`: `find: {sAMAccountName or uid: x}` with `expect` passes and captures `dn`.
  - `testFindNoneIsRetryable`: `outcome.isFinal()` is false, and the evidence has `find` set and
    no DN.
  - `testFindManyIsFinal`: the message names both DNs.
  - `testDnAndFindRefusedBeforeIo`: an unreachable directory still gives `step.ldap.find.dnAndFind`.
  - `testNeitherDnNorFind`
  - `testFindEmptyMapOrNonStringValue`: final.
  - `testUpdateByFind`
  - `testDeleteByFind`
  - `testExistsFalseWithFindPassesWhenNoneMatch`
- [ ] **Step 5: Run** `./mvnw test -pl idm-test-engine -Dtest='Ldap*StepTest'`. Expected: FAIL.
- [ ] **Step 6: Implement.**
  - `requiredParams()` becomes:
    - `Set.of()` for verify and delete;
    - `Set.of()` for update, which gets a runtime rule in Task 3. Until then it keeps
      `attributes` required at runtime.
  - `acceptedParams()` adds `find`.
  - Every step calls `LdapEntry.locate` first and then works on `entry.dn()`.
  - `ldap.create` is unchanged: no `find`.
- [ ] **Step 7: Run** `./mvnw test -pl idm-test-engine` and `./mvnw test -pl idm-connector-ldap`. Expected: PASS, `CatalogTest` included.
- [ ] **Step 8: Commit** `feat(ldap): find an entry by attribute on verify, update and delete`.

### Task 3: AD password and account state on create and update

**Files:**
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/AdPassword.java`
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/AccountControl.java`
- Modify: `EdirectoryConnector.java` (`setEnabled`; `unicodePwd` excluded from reads like `userPassword`; byte values passed through untouched on create and update)
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/steps/AdAccountParams.java`
- Modify: `LdapCreateStep.java`, `LdapUpdateStep.java`, `messages*.properties`
- Test: `idm-connector-ldap/.../client/AdPasswordTest.java`, `AccountControlTest.java`, `EdirectoryConnectorTest.java`, step tests

**Interfaces:**
- Produces:
  - `AdPassword.encode(String password) -> byte[]`: `("\"" + password + "\"").getBytes(UTF_16LE)`.
  - `AccountControl`:
    - `static final int NORMAL = 512`, `DISABLED_BIT = 0x2`;
    - `static int withEnabled(int current, boolean enabled)`;
    - `static boolean enabled(int value)`;
    - `static OptionalInt parse(Object attributeValue)`: empty for null, a non-number or a list.
  - `OperationResult<Void> EdirectoryConnector.setEnabled(String dn, boolean enabled)`: reads
    `userAccountControl`, then replaces it with `withEnabled`. A missing or unreadable value fails
    with `LdapProblem` key `ldap.problem.accountControlUnreadable`, naming the attribute and
    the DN, and writes nothing.
  - `AdAccountParams` (engine) with
    `static AdAccountParams read(String step, Map<String, Object> params, DirectorySettings settings, Object where)`:
    - fields `password` (nullable String) and `enabled` (nullable Boolean);
    - `failure()`: a final `StepOutcome` or null.
  - Message keys:
    - `step.ldap.ad.notActiveDirectory` (args: the parameter, the directory);
    - `step.ldap.ad.needsLdaps`;
    - `step.ldap.ad.passwordNotText`;
    - `step.ldap.ad.passwordAttribute` (`attributes:` names `unicodePwd`/`userPassword`);
    - `step.ldap.ad.enabledNotBoolean`;
    - `step.ldap.ad.enabledAndAccountControl`;
    - `step.ldap.ad.enabledNeedsPassword`;
    - `step.ldap.ad.passwordRefused` (args: the AD reason code text, never the value);
    - `step.ldap.update.nothingToChange`, which replaces `noAttributes` for update.
- Consumes: Task 1's `DirectorySettings`, Task 2's `LdapEntry`.

- [ ] **Step 1: Write failing unit tests:**
  - `AdPasswordTest.testEncodesQuotedUtf16le`: `encode("Ab1!")` equals the bytes of
    `"\"Ab1!\""` in UTF-16LE.
  - `testEncodesQuotesAndNonLatin` (Review Focus 1): `Pä"ss€1x`.
  - `AccountControlTest`:
    - `withEnabled(66048, false) == 66050`;
    - `withEnabled(66050, true) == 66048`;
    - `withEnabled(512, true) == 512`;
    - `enabled(514) == false`;
    - `parse("512") == 512`;
    - `parse("x")`, `parse(List.of("1", "2"))` and `parse(null)` are empty.
- [ ] **Step 2: Run** `./mvnw test -pl idm-connector-ldap -Dtest='AdPasswordTest,AccountControlTest'`. Expected: compile FAIL.
- [ ] **Step 3: Implement both.**
- [ ] **Step 4: Write failing connector tests**, embedded server with `userAccountControl` and
  `unicodePwd` added to its schema. How you load the schema additions is your call; ledger it.
  - `testCreateSendsUnicodePwdBytes`: a test-only `InMemoryOperationInterceptor` captures the add
    request. Assert the exact bytes.
  - `testSetEnabledKeepsOtherFlags`: `66048` → disable → `66050` → enable → `66048`.
  - `testEnabledWithUnreadableAccountControl` (Review Focus 5): missing, `"abc"` and two values.
    Each fails with `accountControlUnreadable`, and the attribute is unchanged.
  - `testReadAttributesNeverReturnsUnicodePwd`
- [ ] **Step 5: Run** the connector tests. Expected: FAIL.
- [ ] **Step 6: Implement.** Create puts `unicodePwd` (`byte[]`) and `userAccountControl` into the
  add request's attributes. Update puts `unicodePwd` into the same modify request as
  `attributes:` as a replace. Check that `LdapValueChanges` does not stringify a `byte[]`, and fix
  it if it does.
- [ ] **Step 7: Write failing step tests:**
  - `testPasswordOnPlainDirectoryRefused`
  - `testPasswordOverLdapRefused`: an AD type with an `ldap://` URL.
  - `testPasswordNotText`: a number or an empty string.
  - `testPasswordWithUnicodePwdAttributeRefused`
  - `testEnabledAndAccountControlRefused`
  - `testCreateEnabledTrueWithoutPasswordRefused`
  - `testCreateWithPasswordDefaultsEnabled`: the request carries `userAccountControl=512`.
  - `testCreateEnabledFalseWrites514`
  - `testUpdateEnabledOnlyIsEnough`: no `attributes:`.
  - `testUpdateNothingToChange`

  Every refusal is final and happens before I/O: use an unreachable directory so any I/O would
  surface as a connection error.

  For these tests, the AD type with an `ldaps://` URL is a `DirectorySettings` given to the
  connector over the embedded `ldap://` server. Ledger that the URL check reads settings, not the
  socket.
- [ ] **Step 8: Write the failing masking test** `testPasswordNeverInOutputs`. With the password
  `Sekr3t-Value-99`, make each path fail and assert the value is absent from:
  - `outcome.message()` rendered in English and Spanish;
  - the evidence's `toString`;
  - `OperationResult.message`;
  - the captured log output (a Logback `ListAppender` on the connector's logger).

  The paths: policy refusal (interceptor returns `CONSTRAINT_VIOLATION` with
  `0000052D: ... password ...`), the `ldap://` refusal, and a dropped connection.
- [ ] **Step 9: Run** `./mvnw test -pl idm-connector-ldap,idm-test-engine`. Expected: FAIL, then
  implement until PASS. A policy refusal maps AD's `0000052D` diagnostic to `passwordRefused`,
  carrying only the text after the code with any quoted value removed.
- [ ] **Step 10: Commit** `feat(ldap): AD passwords and enabled on create and update`.

### Task 4: `enabled:` and `login:` on ldap.verify, with the lockout limit

**Files:**
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/LoginOutcome.java`
- Create: `idm-connector-ldap/src/main/java/com/idm/test/connector/ldap/client/LoginCheck.java`
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/spi/StepMemory.java`
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/spi/StepContext.java`, `ScenarioEngine.java`, `LdapVerifyStep.java`, `messages*.properties`
- Test: `LoginCheckTest.java`, `LdapVerifyStepTest.java`, `ScenarioEngineTest` (or the engine test that covers `wait:`)

**Interfaces:**
- Produces:
  - `enum LoginOutcome { ACCEPTED, ACCEPTED_MUST_CHANGE, ACCEPTED_EXPIRED, WRONG_PASSWORD, DISABLED, LOCKED, ACCOUNT_EXPIRED, OTHER }` with:
    - `boolean passwordRight()`: true for the two ACCEPTED_* values, `DISABLED` and `ACCOUNT_EXPIRED`;
    - `boolean countsTowardLockout()`: only `WRONG_PASSWORD`.
  - `LoginCheck` with:
    - `static LoginOutcome classify(DirectoryType type, NamingException e)`. AD maps the
      `data XXX` codes `52e`, `533`, `775`, `773`, `532` and `701`. On LDAP, an
      `AuthenticationException` gives `WRONG_PASSWORD`. Anything else gives `OTHER`.
    - `static String fullDn(String relativeDn, String baseDn)`, using `LdapName` so escapes
      survive.
  - `OperationResult<LoginOutcome> EdirectoryConnector.login(String dn, String password)`: a
    fresh `InitialDirContext` with:
    - `PROVIDER_URL` = `settings.url()`;
    - simple authentication as `fullDn`;
    - `java.naming.referral=ignore`;
    - connect and read timeouts of 10 s;
    - closed in `finally`.

    `OTHER` carries the directory's message, which never contains the password.
  - `final class StepMemory`: `int increment(String key)` and `int get(String key)`, thread-safe.
  - `record StepContext(Instant scenarioStartedAt, StepMemory memory)`. A one-argument
    constructor gives a fresh memory.
  - The engine creates one `StepContext` per step and per cleanup entry, reused by every `wait:`
    attempt of that step.
  - Verify accepts `enabled`, `login` (map: `password` required, `accepted` boolean, default
    true) and `find`.
  - The new `rejectMalformedAssertion` rule:
    - at least one of `expect`, `exists`, `enabled`, `login`;
    - `exists` excludes the other three.
  - `unicodePwd` in `expect` is refused like `userPassword` (`passwordNotVerifiable`).
  - Message keys `step.ldap.login.*`:
    - `accepted`
    - `acceptedMustChange`
    - `acceptedExpired`
    - `wrongPassword`
    - `disabled`
    - `locked`
    - `accountExpired`
    - `other`
    - `limitReached`, args: the attempts made, 3
    - `notMap`
    - `passwordMissing`
    - `acceptedNotBoolean`
    - `needsLdaps`

    Also `step.ldap.verify.enabledMismatch` and `step.ldap.verify.nothingToCheck`.
- Consumes: Tasks 1–3 (`AccountControl.parse/enabled`, `LdapEntry`).

- [ ] **Step 1: Write failing tests** in `LoginCheckTest`:
  - `classify` for each AD code, using `AuthenticationException` messages copied from the Samba
    check, for example
    `80090308: LdapErr: DSID-0C0903A9, comment: AcceptSecurityContext error, data 52e, v1db1`;
  - LDAP `AuthenticationException` gives `WRONG_PASSWORD`;
  - `testLoginDnKeepsEscapes` (Review Focus 3): `fullDn("CN=Doe\\, John,OU=Joiners", "DC=corp,DC=example")`
    equals `CN=Doe\, John,OU=Joiners,DC=corp,DC=example`;
  - against the embedded server (plain LDAP), `login` with the right password gives `ACCEPTED`
    and with a wrong one `WRONG_PASSWORD`.
- [ ] **Step 2: Run, watch it fail, implement, run** `./mvnw test -pl idm-connector-ldap -Dtest=LoginCheckTest`. Expected: PASS.
- [ ] **Step 3: Write the failing engine test** `testStepMemorySurvivesWaitAttempts`: a test step
  increments `memory("n")` and passes on the third call under `wait:`. Assert it saw 1, 2 and 3.
  A second step occurrence starts again at 1.
- [ ] **Step 4: Implement `StepMemory`, `StepContext` and the engine change. Run** `./mvnw test -pl idm-test-engine`. Expected: PASS.
- [ ] **Step 5: Write failing verify tests.** Use a fake connector only where the embedded server
  can't produce the AD outcome. Otherwise use the embedded server with AD settings.
  - `testEnabledCheckPassesAndShowsCheck`
  - `testEnabledMismatchIsRetryable`
  - `testEnabledOnPlainDirectoryRefused`: final, before I/O, with
    `step.ldap.ad.notActiveDirectory` (spec §5.4: `enabled:` is AD only on verify too).
  - `testLoginAloneIsAnAssertion`
  - `testLoginOnlyAfterOtherChecksPass`: with a failing `expect`, no bind is made. Count binds
    with an interceptor.
  - `testWrongPasswordLimitIsThreeAcrossRetries`: the third refusal is final with `limitReached`,
    and exactly 3 binds were made.
  - `testDisabledDoesNotCount`: five `DISABLED` outcomes under `wait:` stay retryable.
  - `testAcceptedFalsePassesOnWrongPassword`
  - `testAcceptedFalseFailsWhenAccepted`
  - `testMustChangeCountsAsAccepted`
  - `testLockedIsFinal`
  - `testLoginOverLdapOnAdRefused`
  - `testLoginEvidenceHasNoPassword`
  - `testUnicodePwdNotVerifiable`
  - `testNothingToCheck`
- [ ] **Step 6: Run, implement until** `./mvnw test -pl idm-test-engine,idm-connector-ldap` **PASS**.
- [ ] **Step 7: Commit** `feat(ldap): enabled and login checks on ldap.verify, at most three wrong passwords`.

### Task 5: Generated passwords and masking by value in the engine

**Files:**
- Modify: `idm-test-utils/src/main/java/com/idm/test/utils/data/TestDataGenerator.java` (`generatePassword()`)
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/result/SecretValues.java`
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/result/ResultText.java` (the structure walk now inside `SecretMask.result/step/cleanup/message/checks/evidence`, moved here, taking a `UnaryOperator<String>`)
- Modify: `FixtureFactory.java`, `ScenarioEngine.java`, `idm-test-wiring/.../EngineFactory.java`, `idm-test-runner/.../SecretMask.java` (delegates its walk to `ResultText`)
- Test: `TestDataGeneratorTest.java`, `SecretValuesTest.java`, `ResultTextTest.java` (or keep `SecretMaskTest` covering the walk), `ScenarioEngineTest`

**Interfaces:**
- Produces:
  - `String TestDataGenerator.generatePassword()`.
  - `random-user` gains key `password`.
  - `final class SecretValues`, thread-safe:
    - `void add(String value)`: ignores null and values of fewer than 4 characters;
    - `List<String> values()`: longest first;
    - `String mask(String text)`: replaces each value with `****`;
    - `static final int MIN_LENGTH = 4`.
  - `ResultText`:
    - `static ScenarioResult result(ScenarioResult, UnaryOperator<String>)`;
    - `static StepResult step(StepResult, UnaryOperator<String>)`;
    - `static CleanupResult cleanup(...)`;
    - `static Message message(...)`.

    Same coverage as today's `SecretMask.result`.
  - `FixtureFactory(TestDataGenerator, SecretValues)` adds every generated value under a key with
    `Secrets.isSecret(key)`. The old constructor makes its own set.
  - `ScenarioEngine` gains a `SecretValues` constructor argument (old constructor: a fresh set)
    and `SecretValues secretValues()`. Once a step's parameters are resolved, and before
    `execute`, it adds every String value under a secret-looking key, at any depth. It applies
    `ResultText` with `secretValues::mask` to:
    - every `StepResult` and `CleanupResult` it records;
    - the listener's `stepStarted`/`attempt`/`stepFinished`/`cleanupFinished` arguments;
    - the returned `ScenarioResult`.
  - `EngineFactory.engine(registry, generator, executor, properties, SecretValues)`, with the old
    signature delegating to a fresh set.
- Consumes: nothing from Tasks 1–4.

- [ ] **Step 1: Write failing tests:**
  - `TestDataGeneratorTest.testPasswordMeetsAdComplexity`: across 1000 draws, each is 16
    characters with upper, lower, digit and one of `!#$%&*+-=?@^_`, and no two are equal.
  - `SecretValuesTest`:
    - a short value is ignored;
    - the longest value is replaced first;
    - concurrent adds lose nothing.
  - `ScenarioEngineTest.testGeneratedPasswordMaskedUnderAnyKey` (Review Focus 4). A fixture
    `random-user`, then a test step `echo` with `newValue: '{"pw":"${user.password}"}'` that
    returns that text as its message and evidence, and fails once under `wait:`. Assert the
    password is in none of these:
    - the returned result's step message, resolved params, evidence, wait history and failure
      detail;
    - the listener's arguments.
  - `testResolvedSecretKeyValueMaskedElsewhere`: `password: "Lit3ral-Value"` on one step, and the
    same text under `note:` on a later step. The later step's message is masked.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-utils,idm-test-engine`. Expected: FAIL.
- [ ] **Step 3: Implement.** Move the walk out of `SecretMask` without changing what it covers:
  the existing `SecretMaskTest` must stay green unchanged.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-utils,idm-test-engine,idm-test-wiring,idm-test-runner -Dskip.npm -Dskip.installnodenpm`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(engine): generated passwords, masked by value wherever they appear`.

### Task 6: The runner masks values added during the run

**Files:**
- Modify: `idm-test-runner/.../SecretMask.java` (`with(SecretValues)`: `apply` also masks the live set), `run/RunService.java` (one `SecretValues` per run, given to the engine and to the mask), `RunLog.java` if its layout caches values
- Test: `SecretMaskTest.java`, `RunLogTest.java`, `RunServiceTest.java`

**Interfaces:**
- Consumes: Task 5's `SecretValues`, the `EngineFactory.engine(..., SecretValues)` overload.
- Produces: `SecretMask with(SecretValues live)`, a mask that applies its fixed values and then
  `live.values()` at call time.

- [ ] **Step 1: Write failing tests:**
  - `SecretMaskTest.testLiveValuesAddedAfterCreation`.
  - `RunLogTest.testRunLogMasksPasswordAddedDuringRun` (Review Focus 4): start a `RunLog` with
    `SecretMask.of(Map.of(), Map.of()).with(live)`, then `live.add("Gen3rated-Pass!")` after
    the log has started. A Logback event carrying that value is written as `****` in the file.
  - `RunServiceTest.testRunOutputsMaskGeneratedPassword`. A workspace scenario with
    `random-user`, and a step whose `description:` interpolates `${user.password}` under no
    secret-looking key. Assert that the results file, the HTML report and every event the run
    emitted contain no value matching the generated password. Learn it from the run's
    `SecretValues` through a package-private accessor on `RunService`; if you need another way,
    ledger it.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-runner -Dskip.npm -Dskip.installnodenpm -Dtest='SecretMaskTest,RunLogTest,RunServiceTest'`. Expected: FAIL.
- [ ] **Step 3: Implement. Run the same command.** Expected: PASS.
- [ ] **Step 4: Commit** `feat(runner): run log, reports and events mask passwords made during the run`.

### Task 7: Guards and scenario needs

**Files:**
- Modify: `idm-test-wiring/src/main/java/com/idm/test/wiring/ScenarioNeeds.java`, `RealEnvironmentGuards.java`, engine `messages*.properties` (`runner.guard.*` keys live there, as in ITF-75)
- Test: `ScenarioNeedsTest.java`, `RealEnvironmentGuardsTest.java`

**Interfaces:**
- Produces:
  - `ScenarioNeeds` components:
    - `Set<String> passwordDirectories`: directories a step uses `password:` or `login:` on;
    - `Set<String> adOnlyDirectories`: directories a step uses `password:` or `enabled:` on.

    Names are as `directories()` records them, `DEFAULT_DIRECTORY` included. Existing
    constructors pass empty sets.
  - Guard keys:
    - `runner.guard.directoryType` (args: the directory, the value);
    - `runner.guard.adNeedsLdaps` (args: the directory);
    - `runner.guard.notActiveDirectory` (args: the directory, the parameter).
- Consumes: Task 1's `DirectoryType.parse`.

- [ ] **Step 1: Write failing tests:**
  - `ScenarioNeedsTest`:
    - `password:` on create and `login:` on verify record the directory in `passwordDirectories`;
    - `enabled:` records it in `adOnlyDirectories`;
    - a `${…}` directory name is not recorded.
  - `RealEnvironmentGuardsTest`:
    - `testUnknownDirectoryTypeRefused`;
    - `testAdPasswordOverLdapRefused`;
    - `testAdPasswordOverLdapsAllowed`;
    - `testEnabledOnPlainDirectoryRefused`;
    - `testLoginOnPlainLdapAllowed`;
    - no connection is opened in any of them (an unreachable URL).
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-wiring -Dtest='ScenarioNeedsTest,RealEnvironmentGuardsTest'`. Expected: FAIL.
- [ ] **Step 3: Implement. Run** `./mvnw test -pl idm-test-wiring,idm-test-engine`. Expected: PASS.
- [ ] **Step 4: Commit** `feat(wiring): guards refuse AD passwords without LDAPS and AD-only parameters elsewhere`.

### Task 8: Workbench: directory type

**Files:**
- Modify: `idm-test-runner/.../ui/lab/LabSettings.java` (`FieldSpec` gains `List<String> choices`; `LDAP_FIELDS` gains `type` with choices `["", "active-directory"]`), the server-side lab templates (an AD directory template), engine `messages*.properties` (`runner.ui.lab.field.type`)
- Modify (front end): `src/main/frontend/src/lab/types.ts`, `SystemForm.tsx` (a select when `choices` is non-empty: *LDAP* for `""`, *Active Directory*), `fieldTemplates.ts`, `i18n` en/es, `test/labServer.ts`
- Test: `LabControllerTest.java`, `SystemForm.test.tsx` (or the existing form test)

**Interfaces:**
- Produces: the JSON field `choices: string[]` on each field of a system's form. It is empty for
  free text.

- [ ] **Step 1: Write failing tests:**
  - `LabControllerTest.testDirectoryFormOffersType`: the LDAP form's fields include `type` with
    choices `["", "active-directory"]`.
  - Saving `active-directory` writes `type: active-directory` under the directory.
  - Saving `""` removes the key.
  - Vitest:
    - the select renders both labels in English and Spanish;
    - choosing *Active Directory* saves `active-directory`;
    - the AD template pre-fills `type` and an `ldaps://` URL placeholder.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-runner -Dtest=LabControllerTest -Dskip.npm -Dskip.installnodenpm`, and `npm test` in the front end with Node on `PATH`. Expected: FAIL.
- [ ] **Step 3: Implement. Run** `./mvnw test -pl idm-test-runner`, which includes npm. Expected: PASS.
- [ ] **Step 4: Commit** `feat(lab): directory type in the workbench, with an Active Directory template`.

### Task 9: Samba AD container test, running the shipped AD check

**Files:**
- Create: `docs/guides/examples/ad-smoke.yaml`
- Create: `idm-test-scenarios/src/test/java/com/idm/test/scenarios/engine/ActiveDirectoryContainerTest.java`
- Create: test resources it needs: a profile or properties for the container directory, and
  extra scenarios under `idm-test-scenarios/src/test/resources/scenarios-ad/`
- Test: the same file

**Interfaces:**
- Consumes: everything above.

- [ ] **Step 1: Write `ad-smoke.yaml`** as spec §8 describes, working against any directory
  named `ad`:
  - `fixtures: user: generate: random-user`;
  - create `CN=idmtest-${user.userId}` with `sAMAccountName: idmtest-${user.userId}`, the
    `userPrincipalName` from a scenario variable for the domain, and `password: ${user.password}`;
  - find, `enabled: true`, `login:`;
  - update `enabled: false`, then verify `enabled: false`;
  - update `enabled: true` with a second password from a second `random-user` fixture;
  - `login:` with the new password, then the old one with `accepted: false`;
  - cleanup `ldap.delete` by `find:`.

  If the domain suffix can't come from settings, ledger how the scenario gets it.
- [ ] **Step 2: Write the container test,** modelled on `SshCommandContainerTest`
  (`@Testcontainers(disabledWithoutDocker = true)`):
  - start the pinned digest with `REALM`, `DOMAIN` and `ADMINPASS`;
  - wait for `samba version .* started` in the logs;
  - create an OU and a group with the admin;
  - run through the engine:
    - `ad-smoke.yaml` itself;
    - a scenario adding the user to the group and checking `memberOf contains`;
    - a scenario creating with password `abc` and asserting the failure is
      `step.ldap.ad.passwordRefused`, with no `abc` in the results.

  **TLS:** trusting the container's self-signed certificate must stay test-only and must not
  leak into other tests in the same JVM. Main code gains no trust-all option. Choose the
  mechanism and ledger it.
- [ ] **Step 3: Run** `./mvnw test -pl idm-test-scenarios -am -Dtest=ActiveDirectoryContainerTest -Dsurefire.failIfNoSpecifiedTests=false -Dskip.npm -Dskip.installnodenpm`.
  Expected: PASS with Docker, skipped without. Fix the code, not the expectations, if Samba
  disagrees with Tasks 2–4. A real disagreement with the spec is a ruling.
- [ ] **Step 4: Commit** `test(ldap): Samba AD container runs the shipped AD check`.

### Task 10: Documentation

**Files:**
- Modify: `docs/reference/writing-scenarios.md`, `docs/reference/configuration.md`, `docs/architecture/capabilities.md`, `CLAUDE.md` (extend the EdirectoryConnector bullet: `type: active-directory`, `find:`, AD passwords and `enabled:`, `login:` with the 3-refusal limit)
- Create: `docs/guides/active-directory.md`

- [ ] **Step 1: Update the reference pages:**
  - **`writing-scenarios.md`:**
    - `find:`, `password:`, `enabled:` and `login:`, with the spec's examples;
    - the lockout limit, and how to wait for IdM first;
    - the AD reason table;
    - the `random-user` `password` key;
    - replace "not supported yet (ITF-33)";
    - value masking.
  - **`configuration.md`:** `type`, the Global Catalog ports, LDAPS required for passwords and
    logins on AD.
- [ ] **Step 2: Write the guide** `active-directory.md`: what to prepare, the settings, running
  `ad-smoke.yaml` with `idmtest`, reading the evidence, and the limits (Samba isn't Windows; no
  binary attributes until ITF-77).
- [ ] **Step 3: Update `capabilities.md`.**
- [ ] **Step 4: Run** `./mvnw test`. Expected: full suite PASS, so docs that tests read still
  parse.
- [ ] **Step 5: Commit** `docs: Active Directory accounts in the ldap.* steps`.
