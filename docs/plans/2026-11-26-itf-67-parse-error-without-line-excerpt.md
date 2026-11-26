# YAML Parse Errors Without the Offending Line: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** No YAML parse error a scenario produces (in `validate`, `run`, the workbench or the JUnit runners) quotes the offending line, so a plain-text password on that line is never printed.

**Architecture:** `ScenarioLoader` builds the `validation.load.parse` message itself from the parser's context and problem text plus its line and column, and throws without chaining the parser exception. `ScenarioProblems` reads the position from the message arguments. `ValidateCommand` also masks values under secret-looking keys, as `/api/validate` does.

**Tech Stack:** Java 25, Jackson 3 `jackson-dataformat-yaml` (SnakeYAML Engine 3.0.1 underneath), JUnit 5, AssertJ.

**Spec:** `docs/specs/2026-11-26-parse-error-without-line-excerpt-design.md`

**Ticket:** ITF-67. Every commit message carries `ITF-67` on its own line before the trailers.

**Branch:** `fix/itf-67-parse-error-excerpt` off `main`, merged back locally with `--no-ff`.

## Global Constraints

- The engine stays Spring-free. Use only `tools.jackson.*` and `org.snakeyaml.engine.*`, which it already has.
- English keys (`messages.properties`, next to line 349):
  - `validation.load.parse=could not parse YAML at line {1}, column {2}: {0}`
  - `validation.load.parseNoPosition=could not parse YAML: {0}`
- Both keys also get a Spanish text in `messages_es.properties`. `CatalogTest` checks that the two files have the same keys.
- Line and column are 1-based ints. `{0}` is a single line with no `\n`.
- Every other line of `idmtest validate` output is unchanged.
- No secret value in any response, event, log, report or DOM.

## Review Focus

1. **Flow-style password on a broken line** (`{userPassword: "s3cret}`): masking by value can't find it there, so only the engine fix protects it. The engine test covers this case.
2. **Jackson-side error with no SnakeYAML mark** (a root that is a list, e.g. `- a`): the description must be Jackson's original message, without `[Source: …]` location text or later lines. The engine test covers this case.
3. **Error at end of file** (an unclosed quote on the last line): the workbench still clamps the line to the file's last line. The existing `ValidationControllerTest.testParseErrorDoesNotEchoSecret` line-5 assertion pins this.
4. **`validate --locale es`**: the Spanish rendering is masked too. The `ValidateCommandTest` case runs in both locales.
5. **A tab used as indentation**: position stays line 3, column 1, and the message still says `TAB`. The existing `ValidationControllerTest.testParseErrorPosition` pins this.

---

### Task 1: Engine builds a safe parse message

**Files:**
- Modify: `idm-test-engine/src/main/java/com/idm/test/engine/ScenarioLoader.java:41-46`
- Modify: `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages.properties:349`
- Modify: `idm-test-engine/src/main/resources/com/idm/test/engine/i18n/messages_es.properties:349`
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/ScenarioLoaderTest.java`

**Interfaces:**
- Produces: a `ValidationException` from `ScenarioLoader.load` for a parse error with:
  - `getCause() == null`
  - `detail()` = `validation.frame.file(sourceName, inner)`
  - `inner` = `validation.load.parse(String description, int line, int column)` or `validation.load.parseNoPosition(String description)`
- Task 2 reads `inner.args().get(1)` and `inner.args().get(2)`.

- [ ] **Step 1: Write the failing tests** in `ScenarioLoaderTest`:

```java
private static final String PASSWORD = "s3cret-probe";

@Test
@DisplayName("Should name the line and column of a YAML error and never quote the line")
void testParseErrorDoesNotQuoteLine() {
    String block = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      userPassword: \"" + PASSWORD + "\n";
    String flow = "name: x\nsteps:\n  - ldap.create: {dn: a, attributes: {userPassword: \"" + PASSWORD + "}}\n";
    for (String yaml : List.of(block, flow)) {
        ValidationException e = catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.load(stream(yaml), "x.yaml"));
        assertThat(e.getCause()).isNull();
        assertThat(e.getMessage()).startsWith("x.yaml: could not parse YAML at line ").doesNotContain("\n");
        Message inner = (Message) e.detail().args().getLast();
        assertThat(inner.key()).isEqualTo("validation.load.parse");
        assertThat(inner.args().get(1)).isInstanceOf(Integer.class);
        StringWriter trace = new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        assertThat(trace.toString()).doesNotContain(PASSWORD);
        assertThat(Messages.render(e.detail(), Locale.forLanguageTag("es"))).doesNotContain(PASSWORD);
    }
}

@Test
@DisplayName("Should give Jackson's message alone when the YAML parser has no position")
void testNonMapRootParseError() {
    ValidationException e = catchThrowableOfType(ValidationException.class,
            () -> ScenarioLoader.load(stream("- a\n- b\n"), "list.yaml"));
    assertThat(e.getCause()).isNull();
    assertThat(e.getMessage()).contains("could not parse YAML").doesNotContain("Source:").doesNotContain("\n");
}
```

  Keep `testRejectsMalformedYaml` as it is.

- [ ] **Step 2: Run the tests and check they fail**

  Run: `./mvnw test -pl idm-test-engine -Dtest=ScenarioLoaderTest`

  Expected: the two new tests FAIL (the cause is not null, and the message lacks "at line").

- [ ] **Step 3: Implement `private static ValidationException parseError(String sourceName, Exception e)` in `ScenarioLoader`** and throw it from the existing catch.
  - Move the cause-walk from `ScenarioProblems.parseError` (lines 109-128) into this method.
  - Description: the first `MarkedYamlEngineException`'s `getContext()` and `getProblem()`, stripped and joined with `": "`. If there is none, the first line of the first `JacksonException`'s `getOriginalMessage()`. If that is blank, `e.getClass().getSimpleName()`.
  - Position: `getProblemMark().or(getContextMark)`, plus 1 on line and column. Failing that, Jackson's `getLocation()` when `getLineNr() > 0`.
  - Use `parse` with ints when a position is known, else `parseNoPosition`. Use the `ValidationException(String, Message)` constructor, which takes no cause.

- [ ] **Step 4: Add both keys to `messages.properties` and `messages_es.properties`**, with the English texts from Global Constraints. Spanish: `no se pudo interpretar el YAML en la línea {1}, columna {2}: {0}` and `no se pudo interpretar el YAML: {0}`.

- [ ] **Step 5: Run the engine tests and check they pass**

  Run: `./mvnw test -pl idm-test-engine`

  Expected: BUILD SUCCESS, including `ScenarioLoaderTest` and `CatalogTest`.

- [ ] **Step 6: Commit**

  `git commit -m "fix(engine): YAML parse errors name line and column, never quote the line"`, with `ITF-67` before the trailers.

### Task 2: Workbench reads the position from the message

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ui/ScenarioProblems.java:52-57, 100-149`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ui/api/ValidationControllerTest.java:180-210`

**Interfaces:**
- Consumes: the `validation.load.parse` / `validation.load.parseNoPosition` args from Task 1.

- [ ] **Step 1: Update the tests in `testParseErrorDoesNotEchoSecret`**
  - The prefix assertion becomes `startsWith("x.yaml: could not parse YAML at line ")`.
  - Delete the assertion that the engine's own message `hasMessageContaining(FAKE)`, and its `.as(...)`. It is no longer true.
  - The line-5 and flow-style assertions stay.

- [ ] **Step 2: Run the tests and check they fail**

  Run: `./mvnw test -pl idm-test-runner -am -Dtest=ValidationControllerTest -Dsurefire.failIfNoSpecifiedTests=false`

  Expected: the line-5 assertion FAILs. The cause chain is now empty, so the position falls back to line 1.

- [ ] **Step 3: Replace `parseError` in `ScenarioProblems`**
  - For `validation.load.parse`, the position is `new Position(number(args.get(1)), number(args.get(2)))`, clamped to the file's line count as today. For `validation.load.parseNoPosition`, it is `Position.START`.
  - The problem is `error(at, problem.key(), framed)`.
  - Remove `firstLine`, the cause walk and the now-unused imports (`MarkedYamlEngineException`, `JacksonException`).
  - Update the Javadoc to say the engine message never holds the line.

- [ ] **Step 4: Run the tests and check they pass**

  Run: same command as Step 2, then with `-Dtest='ValidationControllerTest,WorkbenchSmokeTest,FilesControllerTest'`.

  Expected: PASS. `testParseErrorPosition` still gives line 3, column 1, and the message still contains `TAB`.

- [ ] **Step 5: Commit**

  `git commit -m "refactor(ui): place parse errors from the engine's line and column"`, with `ITF-67`.

### Task 3: `validate` masks secrets, and the CLI regression tests

**Files:**
- Modify: `idm-test-runner/src/main/java/com/idm/test/runner/ValidateCommand.java:68-85`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/ValidateCommandTest.java`
- Test: `idm-test-runner/src/test/java/com/idm/test/runner/RunCommandTest.java`

**Interfaces:**
- Consumes:
  - `PlainSecretLint.literals(String yaml): Set<String>` from `com.idm.test.runner.ui`; it stays there because `IdmTest` already imports that package.
  - `SecretMask.ofValues(Collection<String>): SecretMask`, then `.apply(String): String`.

- [ ] **Step 1: Write the failing tests**

  In `ValidateCommandTest`:

```java
@Test
@DisplayName("Should not print a password from a malformed YAML line, in English or Spanish")
void testParseErrorDoesNotPrintPassword() throws Exception {
    String password = "s3cret-probe";
    Files.writeString(ws.resolve("scenarios/broken.yaml"),
            "name: broken\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      userPassword: \"" + password + "\n");
    assertThat(validate("--scenario", "broken.yaml")).isEqualTo(ExitCodes.FAILED);
    assertThat(out()).contains("✖ broken.yaml — ", "could not parse YAML at line ").doesNotContain(password);
    outBytes.reset();
    validate("--scenario", "broken.yaml", "--locale", "es");
    assertThat(out()).contains("no se pudo interpretar el YAML").doesNotContain(password);
}

@Test
@DisplayName("Should mask a password value a validator message quotes")
void testValidatorMessageIsMasked() throws Exception {
    String password = "s3cret-probe";
    Files.writeString(ws.resolve("scenarios/expr.yaml"), "name: expr\nsteps:\n  - ldap.create:\n"
            + "      dn: cn=a,o=lab\n      attributes:\n        userPassword: js:{ " + password + " + }\n");
    validate("--scenario", "expr.yaml");
    assertThat(out()).contains("✖ expr.yaml — ").doesNotContain(password);
}
```

  In `RunCommandTest`, add `testParseErrorDoesNotLeakPassword`:
  - Set up a `workspace("ws")` with a `scenarios/broken.yaml` holding the same broken block-style line, then `run(ws, "--profile", "lab")`.
  - Assert exit `ExitCodes.FAILED`.
  - Assert `out()`, `err()`, `results.json` and `report.html` under `runFolder(ws)` all `doesNotContain(password)`.
  - Assert `out()` contains `"could not parse YAML at line "`.

- [ ] **Step 2: Run the tests and check they fail**

  Run: `./mvnw test -pl idm-test-runner -am -Dtest='ValidateCommandTest,RunCommandTest' -Dsurefire.failIfNoSpecifiedTests=false`

  Expected:
  - `testValidatorMessageIsMasked` FAILs; the validator quotes the expression.
  - The other two may already pass after Task 1. That is fine; they are regression tests.
  - If `testValidatorMessageIsMasked` passes, the validator does not quote the value. Keep the test as a guard and note that in the commit message.

- [ ] **Step 3: In `ValidateCommand.validate`, read each scenario's text once and mask what is printed**
  - Read the text as UTF-8 from `source.open(name)`, and load from a `ByteArrayInputStream` of it.
  - Wrap the `progress.invalid` text in `SecretMask.ofValues(PlainSecretLint.literals(text)).apply(...)`.
  - Nothing else in the output changes.

- [ ] **Step 4: Run the tests and check they pass**

  Run: `./mvnw test -pl idm-test-runner -am`

  Expected: BUILD SUCCESS. This includes the front-end build and Vitest, `ValidateCommandTest`, `RunCommandTest` and `ValidationControllerTest`.

- [ ] **Step 5: Run the full build**

  Run: `./mvnw clean install`

  Expected: BUILD SUCCESS. This also covers `YamlScenarioTest` and the scenario corpus, which must not hit a parse error.

- [ ] **Step 6: Commit, then merge**

  `git commit -m "fix(cli): validate masks secret values and never prints a YAML line"`, with `ITF-67`. Then merge into `main` with `--no-ff` and set ITF-67 to To Verify. Its summary and description should say that the fix also covers `run` (`results.json`, `report.html`, console).
