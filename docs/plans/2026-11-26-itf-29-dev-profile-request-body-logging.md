# Dev Profile Request-Body Logging: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** No committed `idm-test-scenarios` profile logs REST request bodies, so a `client_secret_post` client secret can never reach the dev logs.

**Architecture:** One configuration change in `application-dev.yml`, pinned by a test in `ProfileConfigurationTest`. The test checks the resolved level and also scans the profile files' text.

**Tech Stack:** Spring Boot 4.1 configuration, JUnit 5, AssertJ.

**Spec:** `docs/specs/2026-11-26-dev-profile-request-body-logging-design.md`

**Ticket:** ITF-29. The commit message carries `ITF-29` on its own line before the trailers.

**Branch:** `fix/itf-29-dev-request-body-logging` off `main`, merged back locally with `--no-ff`.

## Global Constraints

- The resolved `logging.level.org.springframework.web.client` is `INFO` for `default`, `dev`, `test` and `prod`.
- No other setting in any profile file changes.

## Review Focus

1. **A child logger set directly.** For example, `org.springframework.web.client.DefaultRestClient: DEBUG` gets past a check on the parent key. The text scan in Step 1 catches it.
2. **A level written in lower case** (`debug`). The text scan ignores case.
3. **A profile added later** (`application-qa.yml`). The text scan reads every `application*.yml` file in `src/test/resources`, so a new file is covered without a code change.

---

### Task 1: Lower the dev logger and pin it

**Files:**
- Modify: `idm-test-scenarios/src/test/resources/application-dev.yml:31-35`
- Test: `idm-test-scenarios/src/test/java/com/idm/test/scenarios/config/ProfileConfigurationTest.java`

**Interfaces:** none shared.

- [ ] **Step 1: Write the failing test** in `ProfileConfigurationTest`:

```java
private static final Pattern BODY_LOGGING = Pattern.compile(
        "(?im)^\\s*org\\.springframework\\.web\\.client[\\w.]*\\s*:\\s*(debug|trace)\\b");

@Test
@DisplayName("No committed profile logs REST request bodies, which can carry a client_secret_post secret")
void noProfileLogsRequestBodies() throws IOException {
    for (String profile : new String[]{"default", "dev", "test", "prod"}) {
        assertProperties(profile, Map.of("logging.level.org.springframework.web.client", "INFO"));
    }
    try (Stream<Path> files = Files.list(RESOURCES)) {
        for (Path file : files.filter(f -> f.getFileName().toString().matches("application.*\\.ya?ml.*")).toList()) {
            assertThat(Files.readString(file)).as(file.toString()).doesNotContainPattern(BODY_LOGGING);
        }
    }
}
```

  Add the imports this needs: `DisplayName`, `Pattern`, `Stream`.

- [ ] **Step 2: Run the test and check it fails**

  Run: `./mvnw test -pl idm-test-scenarios -am -Dtest=ProfileConfigurationTest -Dsurefire.failIfNoSpecifiedTests=false`

  Expected: `noProfileLogsRequestBodies` FAILs with `dev logging.level.org.springframework.web.client` expected `INFO` but was `DEBUG`.

- [ ] **Step 3: Edit `application-dev.yml`**
  - Set `org.springframework.web.client: INFO`.
  - Add this comment above it: `# Not DEBUG: Spring's RestClient logs every request body at DEBUG, including the client_secret of a client_secret_post token request (ITF-29). Raise it for a session only: -Dlogging.level.org.springframework.web.client=DEBUG`.

- [ ] **Step 4: Run the tests and check they pass**

  Run: same command as Step 2.

  Expected: PASS, all `ProfileConfigurationTest` tests.

- [ ] **Step 5: Run the module's suite**

  Run: `./mvnw test -pl idm-test-scenarios -am`

  Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit, then merge**

  `git commit -m "fix(config): dev profile no longer logs REST request bodies"`, with `ITF-29`. Merge into `main` with `--no-ff`, then set ITF-29 to Done after a fresh review.
