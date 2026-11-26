# Variable Hints for Dashed Names: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A property whose map key contains `-` is hinted with the environment variable that sets that key and adds no stray entry.

**Architecture:** One rule in `RealEnvironmentGuards.variableFor`, which the guards and the workbench's `LabSettings` already share. Guard 4's two hand-built hints switch to it. A binder test pins Spring's behaviour.

**Tech Stack:** Java 25, Spring Boot 4.1.1 `Binder`, JUnit 5, AssertJ.

**Spec:** `docs/specs/2026-11-26-dashed-name-variable-hint-design.md`

**Ticket:** ITF-28. The commit message carries `ITF-28` on its own line before the trailers.

**Branch:** `fix/itf-28-dashed-name-variable-hint` off `main`, merged back locally with `--no-ff`.

## Global Constraints

- A property with `-` in any segment except the last → upper case, every `-` and `.` to `_`.
- Every other property → today's form (upper case, `-` removed, `.` to `_`).
- Messages name properties and variables, never values.

## Review Focus

1. **Dash only in the last segment** (`idm.test.ldap.user-dn`): must keep `IDM_TEST_LDAP_USERDN`. Pinned in Step 1.
2. **Dashed key with an undashed leaf** (`idm.test.directories.my-ad.url` → `IDM_TEST_DIRECTORIES_MY_AD_URL`). Pinned in Step 1.
3. **Workbench lookups** (`LabSettings.resolve`, `variableOf`, the `${…}` name it writes): they follow `variableFor`, so a dashed key's env check and generated name change too. No dashed key appears in the runner's tests; check the runner suite stays green.
4. **A dashed OAuth registration** named by a target with an undashed name: the client-id and client-secret hints use the registration's name, not the target's.

---

### Task 1: One rule for dashed keys

**Files:**
- Modify: `idm-test-wiring/src/main/java/com/idm/test/wiring/RealEnvironmentGuards.java` (`variableFor` ~465, `requireNamedDirectory` ~257, `requireRestTargets` ~315)
- Test: `idm-test-wiring/src/test/java/com/idm/test/wiring/RealEnvironmentGuardsTest.java`
- Test (create): `idm-test-wiring/src/test/java/com/idm/test/wiring/VariableForBindingTest.java`
- Modify: `idm-test-scenarios/src/test/resources/scenarios-real/README.md` (~line 106)

**Interfaces:** `public static String variableFor(String property)` keeps its signature.

- [ ] **Step 1: Write the failing tests** in `RealEnvironmentGuardsTest`:

  - `testVariableForDashedKey`, a `@DisplayName`, asserting:
    - `idm.test.ldap.user-dn` → `IDM_TEST_LDAP_USERDN`
    - `idm.test.rest.idm.base-url` → `IDM_TEST_REST_IDM_BASEURL`
    - `idm.test.databases.oracle-hr.jdbc-url` → `IDM_TEST_DATABASES_ORACLE_HR_JDBC_URL`
    - `idm.test.directories.my-ad.url` → `IDM_TEST_DIRECTORIES_MY_AD_URL`
    - `spring.security.oauth2.client.registration.my-app.client-id` → `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_MY_APP_CLIENT_ID`
  - In the existing `my-api` test (~line 464), change the expected text to `IDM_TEST_REST_MY_API_BASE_URL`.
  - `testDashedNamesHintBindingVariable`: the in-memory refusal for database `oracle-hr` names `IDM_TEST_DATABASES_ORACLE_HR_JDBC_URL`. Directory `my-ad` without a url (via `directoriesTarget` and `new ScenarioNeeds(Set.of("my-ad"), …)`) names `IDM_TEST_DIRECTORIES_MY_AD_URL`. Target `sap`, with `use-oauth` and client name `my-app` and an empty `MockEnvironment`, names `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_MY_APP_CLIENT_ID`. The same with only a client-id set names `…_MY_APP_CLIENT_SECRET`.

  Create `VariableForBindingTest` (plain JUnit, no Spring context). For each of `idm.test.rest.my-app.base-url` and `spring.security.oauth2.client.registration.my-app.client-id`, build a `StandardEnvironment` with no system sources. Add a `SystemEnvironmentPropertySource` holding only `variableFor(property) = "real"`, a `MapPropertySource` "yaml" holding `property = "placeholder"`, then `ConfigurationPropertySources.attach`. Bind the parent map (`idm.test.rest` or `spring.security.oauth2.client.registration`) with `Bindable.mapOf(String.class, Map.class)`, as a map of maps, and assert:
  - its keys are exactly `{"my-app"}`;
  - the leaf (`base-url` or `client-id`) is `"real"`.

- [ ] **Step 2: Run the tests and check they fail**

  Run: `./mvnw test -pl idm-test-wiring -am -Dtest='RealEnvironmentGuardsTest,VariableForBindingTest' -Dsurefire.failIfNoSpecifiedTests=false`

  Expected: FAIL. `testVariableForDashedKey` fails with `ORACLEHR_JDBCURL`. `VariableForBindingTest` fails with keys `[my-app, myapp]`.

- [ ] **Step 3: Implement**

  `variableFor`: if the text before the last `.` contains `-` (a property with no `.` has none), return `property.toUpperCase(Locale.ROOT).replace('-', '_').replace('.', '_')`. Otherwise keep the current body. Update the Javadoc to give both forms and the reason: Spring maps the all-underscores form exactly, while the dash-free form adds a second map entry. `requireNamedDirectory` passes `variableFor(prefix + "url")`. `requireRestTargets` passes `variableFor("idm.test.rest." + target + ".base-url")`.

- [ ] **Step 4: Run the tests and check they pass**

  Run: same as Step 2. Expected: PASS.

- [ ] **Step 5: README.** After the sentence ending `IDM_TEST_REST_IDM_BASEURL`; …` (~line 106), add: `When a name in the property contains a dash (database oracle-hr, a target my-app), every dash and dot becomes an underscore, for example IDM_TEST_DATABASES_ORACLE_HR_JDBC_URL; the dash-free form would add a second entry.`, with code formatting on the names.

- [ ] **Step 6: Run the affected suites**

  Run: `./mvnw test -pl idm-test-wiring,idm-test-scenarios,idm-test-runner -am`

  Expected: BUILD SUCCESS.

- [ ] **Step 7: Commit** by name: the two test files, `RealEnvironmentGuards.java`, and `README.md`. Message `fix(guards): hint the binding variable for names with a dash`, with `ITF-28`.
