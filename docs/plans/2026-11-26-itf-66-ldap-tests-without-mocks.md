# LDAP Tests Without Mocks: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `LdapStepsTest` and `LdapDirectoriesTest` run against real connectors with no Mockito, and every test still proves what it proves today.

**Architecture:** `EmbeddedLdapServer` gains an always-on request counter. Mocked cases move to the class's embedded server, a second embedded server, or a connector on a closed port.

**Tech Stack:** Java 25, UnboundID LDAP SDK `InMemoryOperationInterceptor`, Spring LDAP, JUnit 5, AssertJ.

**Spec:** `docs/specs/2026-11-26-ldap-tests-without-mocks-design.md`

**Ticket:** ITF-66. Each commit message carries `ITF-66` on its own line before the trailers.

**Branch:** `test/itf-66-ldap-tests-without-mocks` off `main`, merged back locally with `--no-ff`.

## Global Constraints

- No production code changes outside `idm-test-utils`. `EmbeddedLdapServer` is a test-support class there.
- No `org.mockito` import is left in either test class.
- Test count: `LdapStepsTest` keeps all 59 tests, under the same names and display names. Assertions on step messages stay as exact as they are today, unless the text comes from a real server; then the frame is exact and the rest must equal the connector's own text.
- Stage files by name.

## Review Focus

1. **Shared-server counts.** The class's server is shared by all tests in the class. The counter is read as a before/after difference inside one test, never as an absolute value. JUnit runs a class's methods sequentially by default; confirm no parallel config is set.
2. **"No requests" must include binds.** A step that opened a connection and then failed validation is still I/O. `requests()` counts binds.
3. **Entries created in a test are removed**, even when an assertion fails (`try/finally`, or unique DNs per test), so later tests in the shared server aren't affected.
4. **A closed port tells us which step wording to check, not the server's wording.** Asserting the exact text of a connection error would tie the test to the JDK. Assert the frame, and that the rest equals the connector's text.
5. **The second server's lifecycle.** It is started and closed within the test (or the class), and no port is reused.

---

### Task 1: Request counter in EmbeddedLdapServer

**Files:**
- Modify: `idm-test-utils/src/main/java/com/idm/test/utils/ldap/EmbeddedLdapServer.java`
- Test: `idm-test-utils/src/test/java/com/idm/test/utils/ldap/EmbeddedLdapServerTest.java`

**Interfaces:**
- Produces:
  - `public long requests()`: every request the server received, binds included.
  - `public long searches()`: search requests only.
  - Both are monotonic and never reset.

- [ ] **Step 1: Write the failing test** `testCountsRequests` in `EmbeddedLdapServerTest`.
  - Start a server.
  - Read `requests()` and `searches()`.
  - Over one `LDAPConnection`, bind as the bind DN and search the base DN (base scope).
  - Assert `searches()` delta == 1 and `requests()` delta == 2 (the bind plus the search).

- [ ] **Step 2: Run it and check it fails**

  Run: `./mvnw test -pl idm-test-utils -am -Dtest=EmbeddedLdapServerTest -Dsurefire.failIfNoSpecifiedTests=false`

  Expected: compile failure, because `requests()` doesn't exist.

- [ ] **Step 3: Implement.**
  - In `start(...)`, call `config.addInMemoryOperationInterceptor(...)` with an interceptor that increments `AtomicLong`s.
  - Every `process*Request` override adds to `requests`. Cover add, bind, compare, delete, extended, modify, modify DN and search.
  - `processSearchRequest` also adds to `searches`.
  - Pass the counters into the private constructor.
  - Javadoc: always on, because UnboundID accepts interceptors only before the server starts; read the counters as differences.

- [ ] **Step 4: Run it and check it passes.** Same command. Expected: PASS, the whole `EmbeddedLdapServerTest`.

- [ ] **Step 5: Commit** `test(utils): count the requests EmbeddedLdapServer receives`, with `ITF-66`.

### Task 2: Rewrite the mocked cases

**Files:**
- Modify: `idm-test-engine/src/test/java/com/idm/test/engine/steps/LdapStepsTest.java`
- Modify: `idm-connector-ldap/src/test/java/com/idm/test/connector/ldap/client/LdapDirectoriesTest.java`

**Interfaces:**
- Consumes: `EmbeddedLdapServer.requests()`, `EmbeddedLdapServer.searches()` (Task 1).

Work each group below and run the class after each group. Several tests already pass against real connectors, so RED here means this: before each group's rewrite, confirm the new assertion would catch the fault the mock caught. To do that, temporarily point one test in the group at a deliberately wrong setup (for example, the "no requests" assertion with a step that does I/O, or the selection test with the entry on the other server), watch it fail, then restore it. Record each such check in the ledger.

- [ ] **Step 1: Shared setup.**
  - Start the class's server with the custom-schema overload: `Schema.mergeSchemas(Schema.getDefaultStandardSchema(), <a cn=schema entry with attributeTypes: ( 1.3.6.1.4.1.32473.1.1 NAME 'secretAnswer' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )>)`.
  - Add helpers:
    - `noRequests(Runnable)`: asserts `server.requests()` did not change.
    - `addEntry(String dn, String... attributeLines)`: adds through `server.getServer().add(...)` and returns the DN.
    - `removeEntry(String dn)`.
  - Use unique DNs per test (`cn=itf66.<test>,ou=users`), and remove them in `finally`.

- [ ] **Step 2: Bad input refused before I/O.** Convert these tests to use `directories` (the class's real directory), with the step call wrapped in `noRequests`:
  - `testVerifyRejectsUserPassword`
  - `testWriteStepsRejectMalformedLists`
  - `testVerifyRejectsMalformedMatchers`
  - `testAddRemoveRejectedBeforeIo`
  - `testSecretOverlapNotQuoted`
  - `testVerifyShapeRendersInSpanish`
  - `testUpdateRendersInSpanish`
  - `testListProblemsRenderInSpanish`

  For `testUnknownDirectoryIsFinal` and `testNoDefaultIsFinal`, build two-name `LdapDirectories` from two real connectors on the same server. Message assertions are unchanged.

  RED check: wrap one valid `ldap.verify` (existing entry) in `noRequests` and watch it fail.

- [ ] **Step 3: Directory data.**
  - **`testVerifyChecks`:** entry with `sn: X` and no `groupMembership`. Checks are the same as today. `groupMembership` isn't in the standard schema, so use a standard multi-valued attribute the entry lacks, e.g. `seeAlso`, and adjust the expected `Check` text to match.
  - **`testVerifyChecksRenderValues`:** entry with `mail: a@x.test`, `mail: b@x.test` and `sn: X`. Same expected checks.
  - **`testVerifyChecksMaskSecrets`:** an `inetOrgPerson` + `extensibleObject` entry with `secretAnswer: Actual-Value-1`. Same expected checks, and the userPassword case is unchanged.
  - **`testVerifyMismatchRendersInSpanish`:** entry with `givenName: Ada`. Same exact texts.
  - **`testVerifyReadsOnce`:** entry with `givenName: Ada`.
    - Assert the step succeeds with no value.
    - Assert `searches()` delta == 1.
    - Assert `requests()` delta == searches delta + binds, meaning no modify, add or compare.
    - If the real count differs (say, the lookup is two searches), pin the observed number and ledger a ruling. The test still proves verify does not read twice for compare and capture.

  RED check: call `verifyAttributes` once more inside the counted window and watch the delta assertion fail.

- [ ] **Step 4: Directory failure.**
  - `testVerifyFailsWhenReadFails`, `testVerifyFailureRendersInSpanish` and `testCreateFailureRendersInSpanish` use `directoryAt("ldap://localhost:1", BIND_PASSWORD)`.
  - Assert the English frame (`ldap.verify failed for cn=x,ou=users: `, `ldap.create failed for cn=x,ou=users: `), and its Spanish equivalent (`ldap.verify falló para …: `, `ldap.create falló para …: `).
  - Assert that the text after the frame is identical between English and Spanish, which means the external text is unchanged.
  - `testVerifyFailsWhenReadFails` keeps its no-value and no-evidence assertions.

- [ ] **Step 5: Choosing a directory.** Start a second `EmbeddedLdapServer` (same base DN and LDIF) in `@BeforeAll`, closed in `@AfterAll`. Build `two(defaultName)` = `{a: class server, b: second server}`.
  - **`testDirectorySelectsConnector`:** create in `b`, with the same message as today. The entry exists on `b` and not on `a`, and `a`'s `requests()` delta is 0. Remove it afterwards.
  - **`testDefaultDirectoryUsed`:** add the entry on `b` (the default) and run the delete, with the same message. `a`'s requests delta is 0.
  - **`testDirectorySuffixRendersInSpanish`:** delete a DN absent from `a` (the default). Same texts.

  RED check: put the entry on `a` instead and watch the selection test fail.

- [ ] **Step 6: `testRefusedUpdateReadsEntryOnce`.**
  - Drop `spy`.
  - Count `searches()` across the step and pin the observed value (expected 1).
  - Assert no modify reached the server: the entry still has exactly the one `seeAlso` value. Read it back; don't add a `modifies()` counter for this.

- [ ] **Step 7: `LdapDirectoriesTest.testOfConnectors`:** use `new EdirectoryConnector(new LdapTemplate(new LdapContextSource()))` for `ad` and `edir`. The assertions are the same.

- [ ] **Step 8: No Mockito left.** Remove the Mockito imports.

  Run: `grep -n 'org.mockito' idm-test-engine/src/test/java/com/idm/test/engine/steps/LdapStepsTest.java idm-connector-ldap/src/test/java/com/idm/test/connector/ldap/client/LdapDirectoriesTest.java`

  Expected: no output.

- [ ] **Step 9: Run the affected suites.**

  Run: `./mvnw test -pl idm-test-utils,idm-connector-ldap,idm-test-engine -am`

  Expected: BUILD SUCCESS, with `LdapStepsTest` at 59 tests.

- [ ] **Step 10: Commit** `test(ldap): run the LDAP step tests against real directories, no mocks`, with `ITF-66`. Stage the two test files by name.
