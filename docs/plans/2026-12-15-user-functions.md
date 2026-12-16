# User Functions Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended)
> or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`)
> syntax for tracking. Work one task at a time; each task ends with its own tests green and a commit.

**Goal:** Let authors keep their own JavaScript functions in a workspace's `functions/` folder.

- Any `js:{ }` can call them as **pure** functions (sandboxed, as today).
- A new `function.call` step, and `js:{ }` in action fields, call them as **trusted** functions: allow-listed
  Java classes, the workspace's own JARs and `settings` are available.
- Trusted functions run only once the library is approved on this machine.

**Architecture:**

- **Engine (Spring-free):** loads and validates the library (`functions/FunctionLibrary`) and defines it in
  every pure evaluation. It runs trusted code on a worker thread with a deadline (`TrustedEvaluator`), adds
  `function.call`, and records `FunctionEvidence`.
- **Wiring:** registers the step, tells the guards which scenarios need the library, and refuses an
  unapproved one.
- **Runner:** reads `functions/` and `functions/lib/*.jar` and binds `idm.test.functions.*`. It hashes the
  library as written, stores approvals in `~/.idmtest/function-approvals.json`, adds `idmtest functions`, and
  shows a Functions panel in the workbench.

**Tech Stack:** Java 25, Rhino 1.8.0 (interpreted mode, `ClassShutter`, AST `Parser`), `URLClassLoader`,
Spring Boot 4.1.1 (runner and wiring only), JUnit 5, AssertJ, Maven; React + TypeScript + Vitest.

**Spec:** `docs/specs/2026-12-15-user-functions-design.md` (approved). **ADRs:** 0006 (restricted
expressions), 0008 (machine approval); this plan adds 0011.

**Ticket:** epic ITF-92; Tasks 1–9 are ITF-93 … ITF-101 (Task N is ITF-(92+N)).
Commit messages put the id on its own line before the trailers.

## Global Constraints

- **Approval is the only wall.** No trusted code runs unless the current library hash is approved for
  this workspace (real path) and profile. Pure evaluation never needs an approval and never sees Java,
  `settings`, or a JAR class.
- **The hash covers the library as written:**
  - every `functions/**/*.js` (path and bytes);
  - every `functions/lib/*.jar` (path and bytes);
  - the effective `idm.test.functions.java-classes`;
  - `idm.test.functions.settings` as written: literals, and `${NAME}` by name, never resolved values.
- **The default allow-list, exactly:**
  - `java.lang.String`, `java.lang.Math`, `java.lang.Integer`, `java.lang.Long`, `java.lang.Double`,
    `java.lang.Boolean`, `java.lang.StringBuilder`;
  - `java.util.*`, `java.text.*`, `java.time.*`, `java.time.format.*`, `java.math.*`, `java.util.regex.*`,
    `java.nio.charset.*`, `java.security.MessageDigest`, `javax.naming.*`, `javax.naming.directory.*`,
    `java.net.http.*`.

  `*` matches exactly one package level. Setting the list replaces it.
- **Default function timeout is `60s`** (`idm.test.functions.timeout`). It is overridable per step with
  `timeout:` (`s`, `m` or `h`, as `wait:`).
- **Reserved names:** `containsAll`, `excludesAll`, `sameMembers`, `encrypt`, `settings`, `console`.
- **Pure behaviour is unchanged** for any expression that names no library function. It keeps the
  100,000-instruction budget and 700-frame limit, and is evaluated in the calling thread.
- **Trusted evaluation happens only in `set:` values and the parameters of non-retryable steps.** It
  never happens in assertions, deferred checks or descriptions. Fixtures never evaluate expressions.
- **At most one abandoned trusted call per process.** While it lives, every new trusted call fails at
  once. A JAR class loader is never closed under a running thread.
- **No secret value in any response, event, log, report, results file or DOM.** Resolved
  `settings` secrets go into the run's `SecretValues`. Args are masked by parameter name with the
  `EvidenceMasking` rule.
- The engine stays Spring-free; `StepType.execute` never throws.
- Every new message has an English and a Spanish entry. The workbench strings go in `en.json` and
  `es.json`.
- Tests run real Rhino, real JARs (built at test time) and real files; there are no mocks of our own code.

## Lessons carried over (from ITF-74/75 plans)

- `StepRegistry.of` has a caller the compiler doesn't find: `ScenarioSupportIsolationTest` calls it by
  reflection.
- `ScenarioReferenceTest` fails until every registered step has a section in
  `docs/reference/writing-scenarios.md` with a matching parameter table.
- `CatalogTest` fails on a catalog key no code uses: add keys with the code that uses them.
- `Evidence` is sealed. `EvidenceHtml` and the runner's `SecretMask` switch over it, so handle
  `FunctionEvidence` in both in the same task.
- `StepResult` has 74 constructor calls, almost all in tests. Add the new component **and** a
  constructor with the old 16 parameters that passes `List.of()`, so those calls are left alone.
- Use ordered maps in tests that check order (YAML is ordered; `Map.of` is not).

## Review Focus

- **Library files as people save them:** a UTF-8 BOM and CRLF endings load fine. A file that is not
  valid UTF-8 is a validation error naming the file, not a stack trace (Task 1).
- **Internal implementation objects:** an allowed API that returns a JDK-internal class keeps working
  through its allowed interface. For example, `java.util.List.of(1,2)` returns
  `ImmutableCollections$ListN`, and `.size()` and `.get(0)` still work (Task 3).
- **A secret inside a Java exception message:** a JAR throws `new RuntimeException("login failed for
  " + settings.pw)`. Both the step message and the evidence show `***` (Tasks 4 and 7).
- **Workspace paths:** spaces and non-ASCII characters in the workspace path (`/tmp/my tests/Ñu`) still
  load JARs and approve (Task 7).
- **Broken JARs:** a `functions/lib/x.jar` that is not a zip is a validation error naming the JAR. An
  empty or missing `functions/lib/` is fine (Task 7).

---

## File map

- `idm-test-engine`:
  - `functions/`: `FunctionSource`, `FunctionLibrary`, `JavaClassList`, `FunctionEnvironment`,
    `TrustedEvaluator`, `TrustedResult`, `AbandonedCalls`, `TrustedFields`;
  - `spi/FunctionApproval.java`, `spi/FunctionEvidence.java`, `spi/Evidence.java`;
  - `expr/ExpressionEvaluator.java`, `expr/JsReferences.java`, `Interpolator.java`,
    `ScenarioValidator.java`, `ScenarioEngine.java`, `steps/FunctionCallStep.java`;
  - `result/StepResult.java`, `result/EvidenceHtml.java`;
  - both `i18n/messages*.properties`.
- `idm-test-wiring`: `StepRegistry`, `EngineFactory`, `ScenarioNeeds`, `RealEnvironmentGuards`, and a new
  `FunctionSources` (from a directory or from the classpath).
- `idm-test-scenarios`:
  - `src/test/resources/functions/` (corpus library);
  - `scenarios/functions-pure-and-call.yaml`;
  - test-runner approvals;
  - `ScenarioSupportIsolationTest`.
- `idm-test-runner`:
  - `Workspace.java` (`functions()`, `functionJars()`);
  - `functions/`: `FunctionSettings`, `LibraryHash`, `FunctionApprovals`, `FunctionJars`,
    `FunctionsCommand`;
  - `IdmTest.java`, `CommandLine.java`, `InitCommand.java` (+ `functions-README.md` resource),
    `ValidateCommand.java`, `run/RunService.java`, `SecretMask.java`;
  - `ui/WorkspaceFiles.java`, `ui/api/FunctionsController.java`;
  - front end: `lab/FunctionsPanel.tsx`, `run/types.ts`, `run/functionEvidence.ts`,
    `workbench/FileTree.tsx`, `i18n/en.json` and `es.json`.
- Docs: `docs/architecture/decisions/0011-user-functions.md`, the authoring guide and reference,
  configuration, runner and workbench guides, the capability matrix, the README and `CLAUDE.md`.

---

### Task 1: The function library (load, names, validation)

**Files:**
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/functions/FunctionSource.java`
- Create: `idm-test-engine/src/main/java/com/idm/test/engine/functions/FunctionLibrary.java`
- Modify: both message catalogs
- Test: `idm-test-engine/src/test/java/com/idm/test/engine/functions/FunctionLibraryTest.java`

**Interfaces:**
- Produces:
  ```java
  public record FunctionSource(String name, byte[] bytes) {}   // name: path under functions/, '/' separators
  public final class FunctionLibrary {
      public static FunctionLibrary empty();
      public static FunctionLibrary load(List<FunctionSource> sources);   // throws ValidationException
      public Set<String> functionNames();                  // sorted
      public Optional<String> fileOf(String function);     // "hr/ids.js"
      public List<String> parameterNames(String function); // declared order
      public List<FunctionSource> sources();               // sorted by name
      public void defineIn(Context cx, Scriptable scope);  // runs the cached compiled scripts in scope
  }
  ```
- Message keys: `validation.functions.syntax` (file, line, detail), `validation.functions.encoding` (file),
  `validation.functions.duplicate` (name, file1, file2), `validation.functions.reserved` (name, file).

- [ ] **Step 1: Failing tests** in `FunctionLibraryTest`:
  - `exportsOnlyTopLevelFunctionDeclarations`: `function a(){}`, a nested `function b(){}` inside `a`, and
    `const c = () => 1` give `functionNames() == [a]`.
  - `parameterNamesInOrder`: `function f(user, password){}` gives `[user, password]`.
  - `syntaxErrorNamesFileAndLine`: `"\n\nfunction (" ` in `bad.js` gives `ValidationException` with key
    `validation.functions.syntax` and args containing `bad.js` and `3`.
  - `duplicateAcrossFilesNamesBoth`: `f` defined in both `a.js` and `b/c.js`; the args contain both names.
  - `reservedNamesRefused`: one case each for `encrypt`, `settings` and `console`.
  - `loadExecutesNothing`: a top-level `while(true){}` and a top-level `throw 1` both load within 1s.
  - `bomAndCrlfLoad` and `invalidUtf8Refused` (Review Focus).
  - `sourcesSortedByName`.
- [ ] **Step 2: Run** `./mvnw test -pl idm-test-engine -Dtest=FunctionLibraryTest` and confirm it fails to
  compile.
- [ ] **Step 3: Implement.**
  - Collect names with `org.mozilla.javascript.Parser` (ES6 `CompilerEnvirons`). Take `AstRoot` children
    that are `FunctionNode` with `getFunctionType() == FunctionNode.FUNCTION_STATEMENT`.
  - Decode strictly as UTF-8 (`CodingErrorAction.REPORT`) and strip a leading BOM.
  - Compile each file once, in interpreted mode, into a `Script` for `defineIn`. The source name is
    `functions/<name>`, so stack traces carry the file.
- [ ] **Step 4: Run** the same command and confirm it passes.
- [ ] **Step 5: Commit** `feat(engine): load and validate the function library (ITF-93)`.

### Task 2: Pure use: library functions in every `js:{ }`

**Files:**
- Modify: `expr/ExpressionEvaluator.java`, `expr/JsReferences.java`, `ScenarioValidator.java`, catalogs
- Test: `expr/ExpressionEvaluatorLibraryTest.java`, `ScenarioValidatorFunctionsTest.java` (engine module)

**Interfaces:**
- Consumes: `FunctionLibrary` (Task 1).
- Produces:
  - `ExpressionEvaluator(EncryptionKeys keys, SecretValues secrets, FunctionLibrary library)`; the existing
    constructors pass `FunctionLibrary.empty()`.
  - `ExpressionEvaluator.library()`.
  - `ScenarioValidator(Map<String, StepType> registry, Set<String> generators, FunctionLibrary library)`;
    the old constructor delegates with `empty()`.
  - `JsReferences.freeNames(String expression, Set<String> extraKnown)`.
- Message keys:
  - `engine.expr.functionNeedsTrusted` (function, what: `Java` | `settings`): *"`{0}` uses {1}, which an
    expression cannot. Call it with a `function.call` step or in an action field."*
  - `validation.binding.functionName` (keyword, name).

- [ ] **Step 1: Failing tests** in `ExpressionEvaluatorLibraryTest`:
  - `callsLibraryFunction`: `samAccountName('Ann','O Neil')` gives `"aoneil"`.
  - `topLevelConstSharedAcrossFiles`.
  - `noStateBetweenEvaluations`: `var n = 0; function inc(){ return ++n; }` gives `1` on two evaluations.
  - `libraryTopLevelCountsInBudget`: a top-level loop of 10⁶ iterations gives the existing `engine.expr.tooLong`.
  - `javaUseNamesFunction`: `function f(){ return new java.io.File('x'); }` gives `ExpressionException`
    with key `engine.expr.functionNeedsTrusted`, args `[f, Java]`.
  - `settingsUseNamesFunction`: args `[f, settings]`.
  - `consoleLogIsDiscarded`: `console.log('x'); 1` gives `1`.
  - `scenarioNameCannotShadowLibrary`: covered by the validator test below.
- [ ] **Step 2: Failing tests** in `ScenarioValidatorFunctionsTest`:
  - an `as:`, `set:` or fixture name equal to a library function gives `validation.binding.functionName`;
  - the same inside a group case fixture gives the same error (Review Focus);
  - `js:{ samAccountName(user.firstName, user.lastName) }` validates with no fixture named
    `samAccountName`.
- [ ] **Step 3: Implement.**
  - Scope order: `library.defineIn` first, then variables, then helpers.
  - `console` is a native object whose `log` does nothing.
  - **Detecting a Java refusal:** when evaluation fails on a denied class or `Packages` path, or on a
    `settings` ReferenceError, walk `RhinoException.getScriptStack()`. The innermost frame whose file
    starts with `functions/` names the function, via `FunctionLibrary.fileOf` plus the line. Rethrow with
    the new key. With no library frame, the old message stands.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-engine` and confirm all tests pass, the existing expression
  tests included.
- [ ] **Step 5: Commit** `feat(engine): library functions in expressions (ITF-94)`.

### Task 3: Trusted runtime (allow-list, JARs, settings, timeout, abandoned calls)

**Files:**
- Create: `functions/JavaClassList.java`, `functions/FunctionEnvironment.java`,
  `functions/TrustedEvaluator.java`, `functions/TrustedResult.java`, `functions/AbandonedCalls.java`,
  `spi/FunctionApproval.java`
- Test: `functions/JavaClassListTest.java`, `functions/TrustedEvaluatorTest.java`,
  `functions/AbandonedCallsTest.java`, and the helper `functions/TestJars.java` (builds a JAR from
  compiled test classes into a temp folder)

**Interfaces:**
- Consumes: `FunctionLibrary`, `JsValues`.
- Produces:
  ```java
  public final class JavaClassList {
      public static final List<String> DEFAULT_PATTERNS;            // the Global Constraints list, in that order
      public static JavaClassList of(List<String> patterns);        // throws IllegalArgumentException on a bad pattern
      public boolean allows(String classOrPackageName);             // packages on the way to an allowed class are allowed
      public List<String> patterns();
  }
  @FunctionalInterface public interface FunctionApproval {
      FunctionApproval NONE = hash -> false;
      boolean approved(String libraryHash);
  }
  public record FunctionEnvironment(FunctionLibrary library, JavaClassList javaClasses, ClassLoader jars,
          Map<String, String> settings, Duration timeout, String libraryHash, FunctionApproval approval,
          String runLabel) {
      public static FunctionEnvironment pureOnly(FunctionLibrary library);   // approval NONE, no jars
      public boolean approved();                                             // approval.approved(libraryHash)
  }
  public record TrustedResult(Object value, boolean returnedNothing, String log, long durationMillis,
          boolean timedOut, Message error, String location) {               // location "functions/hr/ids.js:3"
      public boolean success();
  }
  public final class TrustedEvaluator {
      public TrustedEvaluator(FunctionEnvironment environment);
      public TrustedResult call(String function, List<Object> args, Duration timeout);
  }
  public final class AbandonedCalls {               // one per process
      public record Abandoned(String function, String runLabel, Instant since) {}
      public static Optional<Abandoned> current();
      public static void closeWhenFree(AutoCloseable resource);   // closes now, or once the holder's thread ends
  }
  ```
- Message keys: `engine.function.classNotAllowed` (class), `engine.function.javaObject` (class),
  `engine.function.timedOut` (function, duration), `engine.function.earlierStillRunning` (function, run),
  `engine.function.threw` (function, detail, location).

- [ ] **Step 1: Failing tests**, `JavaClassListTest`:
  - `DEFAULT_PATTERNS` equals the Global Constraints list exactly;
  - `java.util.*` allows `java.util.UUID`, but not `java.util.concurrent.Executors` and not `java.utilx.Y`;
  - the package `java` is allowed (so `Packages.java.util` can be walked), and `java.io.File` is not;
  - a bad pattern (`java.**`, empty) throws.
- [ ] **Step 2: Failing tests**, `TrustedEvaluatorTest`:
  - `callConvertsArgs`;
  - `returnsPlainValues`;
  - `convertsBoxedCharSequenceMapList`;
  - `otherJavaObjectRefused` (`engine.function.javaObject`);
  - `undefinedIsReturnedNothing`;
  - `allowedClassWorks` (`java.time.LocalDate.of(2026,1,1).getYear()` gives `2026`);
  - `unlistedClassRefused` (`java.io.File` gives `engine.function.classNotAllowed`);
  - `internalImplementationUsableThroughInterface` (Review Focus);
  - `jarClassReachable` (`TestJars` with `IdGen`);
  - `frameworkClassesInvisibleToJars`: inside the JAR, `Class.forName("com.idm.test.engine.ScenarioEngine")`
    throws `ClassNotFoundException`, because the loader's parent is the platform loader;
  - `settingsReadOnly`: assigning `settings.x` has no effect;
  - `consoleLogCaptured`, cut at `Evidence.MAX_BODY_CHARS`;
  - `throwGivesLocation` (`functions/hr/ids.js:3`);
  - `runawayJsStoppedAtDeadline`: `while(true){}` with 200ms gives `timedOut` and is **not** abandoned
    (the instruction observer throws past the deadline);
  - `blockingJavaAbandoned`: with the allow-list `[java.lang.Thread]`, `Thread.sleep(2000)` and a timeout of
    100ms give `timedOut`, and `AbandonedCalls.current()` is present; the next call fails at once with
    `earlierStillRunning`; once the sleep ends, `current()` is empty.
- [ ] **Step 3: Failing test**, `AbandonedCallsTest`: `closeWhenFree` on a resource held by a live
  abandoned thread is not closed until that thread ends, and a free resource is closed at once.
- [ ] **Step 4: Implement.**
  - Each trusted call or evaluation runs in a fresh Rhino `Context` from its own `ContextFactory`, on a
    new platform thread named `idmtest-function-<name>`.
  - `ClassShutter`: `javaClasses.allows(name) || jarDefines(name)`.
  - `cx.setApplicationClassLoader(jars)` when the `jars` loader is not null.
  - `settings` is a sealed, read-only `NativeObject`.
  - The instruction observer throws once past the deadline. The caller waits with `Future.get(timeout)`.
    On timeout it interrupts the thread, and registers it with `AbandonedCalls` if it is still alive
    after 100ms.
- [ ] **Step 5: Run** `./mvnw test -pl idm-test-engine` and confirm it passes.
- [ ] **Step 6: Commit** `feat(engine): trusted function runtime (ITF-95)`.

### Task 4: The `function.call` step and `FunctionEvidence`

**Files:**
- Create: `steps/FunctionCallStep.java`, `spi/FunctionEvidence.java`
- Modify: `spi/Evidence.java` (permits), `result/EvidenceHtml.java`, `ScenarioValidator.java`, catalogs,
  `idm-test-runner/.../SecretMask.java`
- Test: `steps/FunctionCallStepTest.java`, `result/EvidenceHtmlTest.java` (add cases),
  `ScenarioValidatorFunctionsTest.java` (add cases), `SecretMaskTest.java` (add a case)

**Interfaces:**
- Consumes: `TrustedEvaluator`, `FunctionEnvironment`, `TrustedResult` (Task 3).
- Produces:
  ```java
  public record FunctionEvidence(String function, String file, String field, String expression,
          List<Object> args, Object result, String log, long durationMillis, boolean timedOut,
          String error, String location, String libraryHash) implements Evidence {}
  // field and expression are null for function.call; args is empty for a field evaluation
  public final class FunctionCallStep implements StepType {
      public static final String NAME = "function.call";
      public FunctionCallStep(FunctionEnvironment environment);   // null only in forValidation
  }
  ```
  - `requiredParams` is `{function}`; `acceptedParams` is `{function, args, timeout}`.
  - It is not retryable.
- Outcomes:
  - success gives SUCCEEDED, with `value()` set to the result;
  - a throw gives FAILED, kind `FINDING`, key `engine.function.threw`;
  - a timeout, an earlier call still running, a refused class or a Java object returned gives FAILED,
    kind `SETUP`;
  - not approved gives FAILED, kind `SETUP`, key `engine.function.notApproved`;
  - `as:` with nothing returned gives FAILED, key `engine.function.nothingToCapture`.
- Validator keys: `validation.function.unknown` (name, known names), `validation.function.argsNotList`,
  `validation.function.badTimeout`.

- [ ] **Step 1: Failing tests** in `FunctionCallStepTest`: one test per outcome above, plus:
  - `argsMaskedBySecretParameterName`: `function login(user, password)` called with `["ann","s3cret"]`
    gives evidence args `["ann","***"]`;
  - `exceptionMessageSecretMaskedInMessage` (Review Focus; the runner mask is applied in `SecretMaskTest`).
- [ ] **Step 2: Failing validator tests:**
  - an unknown function lists the known names;
  - `args: x` (not a list) is refused;
  - `timeout: 5` (no unit) is refused;
  - `wait:` on `function.call` is refused as for every action;
  - `function.call` with `as:` in `cleanup:` is refused, as for every cleanup entry.
- [ ] **Step 3: Failing render test:** `EvidenceHtmlTest` shows the function, the file, args, the
  result, the log, the duration and the location. `SecretMaskTest` masks a known secret in
  `FunctionEvidence.log`, `result` and `error`.
- [ ] **Step 4: Implement** until green. Parse `timeout` with the parser `wait:` uses.
- [ ] **Step 5: Run** `./mvnw test -pl idm-test-engine,idm-test-runner -am` and confirm it passes.
- [ ] **Step 6: Commit** `feat(engine): function.call step and evidence (ITF-96)`.

### Task 5: Trusted evaluation in action fields

**Files:**
- Create: `functions/TrustedFields.java`
- Modify: `Interpolator.java`, `ScenarioEngine.java`, `result/StepResult.java`, `result/EvidenceHtml.java`,
  catalogs
- Test: `ScenarioEngineFunctionsTest.java` (engine module; test steps defined in the test, as the existing
  engine tests do)

**Interfaces:**
- Consumes: `TrustedEvaluator`, `FunctionEnvironment`, `FunctionEvidence`, `JsReferences.freeNames`.
- Produces:
  ```java
  public record TrustedFields(TrustedEvaluator evaluator, FunctionEnvironment environment,
                              List<FunctionEvidence> calls) {}
  // null trusted = pure
  public static Object resolve(Object value, Map<String, Object> scope, ExpressionEvaluator evaluator,
                               TrustedFields trusted, String fieldPath);
  ```
  - `StepResult` gains a last component, `@JsonInclude(NON_EMPTY) List<FunctionEvidence> functionCalls`,
    plus a constructor with the old 16 parameters.
  - `ScenarioEngine` gains a constructor parameter `FunctionEnvironment functions` (old constructors pass
    `FunctionEnvironment.pureOnly(evaluator.library())`).
- **Rule (Ruling 8: the trust boundary passes plain data only):**
  - Every `js:{ }` is evaluated by the pure `ExpressionEvaluator`, with its helpers, `encrypt`, instruction
    budget and recursion limit, in every place.
  - In a trusted place, when `environment.approved()`, each library function name in the expression's scope
    is bound to a **bridge** instead of its pure definition. Calling a bridge does four things:
    1. it converts the JS arguments with `JsValues.fromJs` (plain data);
    2. it calls `TrustedEvaluator.call(name, args, environment.timeout())`;
    3. it records one `FunctionEvidence` (field path, the expression as written, function, args masked by
       parameter name, result, log, duration, error, location);
    4. it returns the result through `JsValues.toJs`.

    A failed call throws an `ExpressionException` carrying the call's message, so the field fails.
    Expression code itself never runs in the trusted Context.
  - `ExpressionEvaluator` gains an overload that takes a `Map<String, Function>`-style set of bridges, or
    an equivalent hook; it is the implementer's choice, but it must stay Spring-free and leave pure use
    unchanged.
  - An unapproved library, or a pure place, keeps the pure definitions. That is exactly today's behaviour.
  - In a trusted place with an unapproved library, a Java refusal is rethrown with
    `engine.expr.functionNotApproved` (function): *"`{0}` uses Java; the function library is not approved
    on this machine (`idmtest functions approve`)"*.
  - In a pure place (any parameter of a retryable step, deferred parameters, descriptions), a Java refusal
    is rethrown with `engine.expr.functionInCheck` (function): *"`{0}` uses Java, which an assertion cannot
    call. Call it in `set:` or `function.call` before this step and check the captured value."*
- Field paths: `dn`, `attributes.mail`, `args[2]` for list items, and `set: employeeId` for set entries.

- [ ] **Step 1: Failing tests** in `ScenarioEngineFunctionsTest`. The library comes from a temp folder
  with a test JAR whose `Counter.next()` appends a line to a temp file:
  - `setValueCallsJavaFunctionOnce`: the variable is bound; `functionCalls` has one entry with field
    `set: employeeId`; the temp file has one line;
  - `actionFieldCallsOnce`: the same, for a test action step's `dn`;
  - `assertionFieldRefused`: a retryable test step gives FAILED with `engine.expr.functionInCheck`, and the
    temp file stays empty;
  - `descriptionNeverCallsJava`: the description shows as written, and the temp file stays empty;
  - `unapprovedFallsBackToPure`: a pure function in `set:` works, and a Java one gives
    `engine.expr.functionNotApproved`;
  - `expressionWithoutLibraryKeepsBudget`: `js:{ while(true){} }` in an action field gives
    `engine.expr.tooLong`, not a timeout;
  - `helpersStillWorkBesideBridges`: `js:{ containsAll(list, [nextId()]) }` and `encrypt` with a bridged
    call in an action field both work (Ruling 5);
  - `expressionCannotReachSettingsOrJava`: in an approved action field, `js:{ settings }` and
    `js:{ java.time.LocalDate.now() }` fail as in pure mode, and passing a callback to a bridged function
    gives `engine.function.argNotPlain`;
  - `failedFieldStopsBeforeAction`: the action's test step is never invoked, and the message names the
    field;
  - `resultsJsonOmitsEmptyFunctionCalls`.
- [ ] **Step 2: Implement.** `ScenarioEngine` decides the place: it passes `TrustedFields` for `set:` and
  for non-retryable steps, and `null` everywhere else. It appends `calls` to the `StepResult`, and
  `EvidenceHtml` renders them under the step, each as *"field ← expression"*.
- [ ] **Step 3: Run** `./mvnw test -pl idm-test-engine` and confirm it passes.
- [ ] **Step 4: Commit** `feat(engine): trusted function calls in action fields (ITF-97)`.

### Task 6: Wiring, guards, the corpus and the step reference

**Files:**
- Create: `idm-test-wiring/.../FunctionSources.java`
- Modify: `StepRegistry.java`, `EngineFactory.java`, `ScenarioNeeds.java`, `RealEnvironmentGuards.java`,
  `ScenarioSupportIsolationTest`, every other `StepRegistry.of` caller, `YamlScenarioTest` and its siblings
  (a library and an approval), `docs/reference/writing-scenarios.md` (`function.call` section),
  `CLAUDE.md` (20 step types)
- Create: `idm-test-scenarios/src/test/resources/functions/naming.js` (pure),
  `functions/dates.js` (uses `java.time`), `scenarios/functions-pure-and-call.yaml`
- Test: `FunctionSourcesTest`, `RealEnvironmentGuardsTest` (add cases), the corpus through
  `YamlScenarioTest`

**Interfaces:**
- Consumes: everything above.
- Produces:
  - `FunctionSources.fromDirectory(Path functionsDir)`: a `List<FunctionSource>` with `.js` files only,
    recursive, skipping dot-files and `lib/`.
  - `FunctionSources.fromClasspath(String root)`.
  - `StepRegistry.of(..., FunctionEnvironment functions)`.
  - `EngineFactory.validator(registry, FunctionLibrary)`.
  - `EngineFactory.engine(..., FunctionEnvironment)`.
  - `ScenarioNeeds.functionCalls()` (boolean: any `function.call`).
  - `RealEnvironmentGuards.requireFunctions(boolean needed, FunctionEnvironment env, Locale)`, which throws
    a refusal with `runner.guard.functionsNotApproved` (hash).

- [ ] **Step 1: Failing tests:**
  - `FunctionSourcesTest`: ordering, sub-folders, dot-files skipped, `lib/` skipped;
  - the guard refuses unapproved when `function.call` is used, and passes when unused or approved;
  - `ScenarioReferenceTest` fails until the reference section exists.
- [ ] **Step 2: Corpus scenario** `functions-pure-and-call.yaml`:
  - `set:` with a pure function;
  - `function.call` of the `java.time` function with `as:`;
  - an `ldap.verify` against the embedded server using both values.

  The test runners approve via `FunctionApproval` with the hash the test computes (the runners have no
  user approvals, as with commands).
- [ ] **Step 3: Implement** until green. Write the reference section; its parameter table is `function`,
  `args` and `timeout`.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-scenarios -am -Dtest='YamlScenarioTest,ScenarioReferenceTest,ScenarioSupportIsolationTest,RealEnvironmentGuardsTest,FunctionSourcesTest' -Dsurefire.failIfNoSpecifiedTests=false`
  and confirm it passes.
- [ ] **Step 5: Commit** `feat(wiring): register function.call and guard the library (ITF-98)`.

### Task 7: Runner: workspace library, JARs, settings, hash, approvals, `idmtest functions`

**Files:**
- Create in `idm-test-runner/.../functions/`: `FunctionSettings.java`, `LibraryHash.java`,
  `FunctionApprovals.java`, `FunctionJars.java`, `FunctionsCommand.java`
- Create: the resource `functions-README.md`
- Modify: `Workspace.java`, `InitCommand.java`, `IdmTest.java`, `CommandLine.java`, `ValidateCommand.java`,
  `run/RunService.java`
- Test: `LibraryHashTest`, `FunctionApprovalsTest`, `FunctionJarsTest`, `FunctionsCommandTest`,
  `RunServiceFunctionsTest`, `InitCommandTest` (add a case)

**Interfaces:**
- Consumes: `FunctionSources`, `FunctionEnvironment`, `JavaClassList`, `AbandonedCalls`, `ApprovalStore`.
- Produces:
  ```java
  public record FunctionSettings(List<String> javaClasses, Duration timeout,
          Map<String, String> settingsAsWritten, Map<String, String> settingsResolved) {
      public static FunctionSettings from(Environment environment);   // raw binder, as CommandProperties.CommandText
  }
  public final class LibraryHash {
      public static String of(Path functionsDir, FunctionSettings settings);   // SHA-256 hex
  }
  public final class FunctionApprovals {   // wraps ApprovalStore over ~/.idmtest/function-approvals.json, entry name "library"
      public static FunctionApprovals inUserHome();
      public FunctionApproval forWorkspace(Path root, String profile);
      public void approve(Path root, String profile, String hash);
      public void revoke(Path root, String profile);
  }
  public final class FunctionJars implements AutoCloseable {
      public static FunctionJars open(Path libDir);   // throws UsageException naming a bad JAR; parent = platform loader
      public ClassLoader loader();                     // null when there are no JARs
      public void close();                             // via AbandonedCalls.closeWhenFree
  }
  ```
  - `Workspace.functions()` is `<root>/functions`; `Workspace.functionJars()` is `<root>/functions/lib`.
  - `idmtest functions [list]` prints the files (size), the JARs (size), the allow-list, the settings as
    written, the hash and `approved` / `not approved`.
  - `idmtest functions approve [--yes]` asks unless `--yes`; `idmtest functions revoke` removes it. The
    exit codes are those of `idmtest commands`.
- `RunService`, in order:
  1. load the library (a problem gives exit `2`);
  2. open the JARs;
  3. `FunctionSettings.from`, adding every resolved `${NAME}` value to `mask.live()`;
  4. build the `FunctionEnvironment` (`runLabel` = run id);
  5. call `RealEnvironmentGuards.requireFunctions`;
  6. build the registry and engine;
  7. at the end, call `FunctionJars.close()`.

  `ValidateCommand` loads the library and passes it to the validator.

- [ ] **Step 1: Failing tests**, `LibraryHashTest`:
  - the hash is stable;
  - it changes with: a `.js` byte, a `.js` rename, a JAR byte, an allow-list entry, a literal setting, and
    a `${A}` changed to `${B}`;
  - it is unchanged when only the value of `${A}` changes.
- [ ] **Step 2: Failing tests:**
  - `FunctionApprovalsTest`: other profile, other workspace, and a symlinked workspace are not approved; a
    corrupt file approves nothing;
  - `FunctionJarsTest`: a non-zip gives a `UsageException` naming it (Review Focus); empty or missing is
    fine; a path with spaces and `Ñ` works (Review Focus);
  - `InitCommandTest` writes `functions/README.md`.
- [ ] **Step 3: Failing tests**, `RunServiceFunctionsTest` (temp workspace, embedded LDAP as other runner
  tests use):
  - an unapproved library with `function.call` gives a refusal, exit `2`, and a message naming
    `idmtest functions approve`;
  - an approved run with a JAR function passes, and the report shows `FunctionEvidence`;
  - a secret from `settings` thrown in an exception message is `***` in `results.json`, `report.html` and
    `run.log` (Review Focus);
  - a library syntax error gives exit `2`, naming the file.
- [ ] **Step 4: Implement** until green, then `FunctionsCommandTest` (list output and approve with
  `--yes`).
- [ ] **Step 5: Run** `./mvnw test -pl idm-test-runner -am` and confirm it passes (this also runs the
  front-end tests).
- [ ] **Step 6: Commit** `feat(runner): workspace function library and approvals (ITF-99)`.

### Task 8: Workbench: files, Functions panel, evidence

**Files:**
- Create: `ui/api/FunctionsController.java`, `frontend/src/lab/FunctionsPanel.tsx` and its `.test.tsx`,
  `frontend/src/run/functionEvidence.ts` and its `.test.ts`
- Modify: `ui/WorkspaceFiles.java` (the tree includes `functions/`), `frontend/src/run/types.ts`, the
  evidence renderer that handles `CommandEvidence`, `workbench/FileTree.tsx`, `i18n/en.json`, `es.json`,
  `docs/guides/workbench.md`
- Test: `WorkspaceFilesTest`, `FunctionsControllerTest` (Java), and the Vitest tests above

**Interfaces:**
- Consumes: `LibraryHash`, `FunctionApprovals`, `FunctionSettings`, `AbandonedCalls.current()`.
- Produces:
  - `GET /api/functions` gives `{files:[{name,size}], jars:[{name,size}], javaClasses:[...],
    settings:{name: asWritten}, hash, approved, abandoned:{function, run, since}|null}`.
  - `POST /api/functions/approve {hash}` returns 409 when `hash` is not the current hash.
  - Both carry `X-Idmtest-Workspace` and the profile, as the lab endpoints do.
  - Files: `functions/**/*.js` are kind `function`. They are editable, saved with versioning, and validated
    as Task 1 does (the problems panel shows the file and line). The JARs are listed with kind `jar`,
    read-only.

- [ ] **Step 1: Failing Java tests:**
  - the tree lists `functions/` and its JARs;
  - a save of a `.js` file on a stale version gives 409;
  - `GET` never contains a resolved secret value;
  - `approve` with an old hash gives 409, and with the current hash gives approved.
- [ ] **Step 2: Failing Vitest tests:**
  - `FunctionsPanel` shows the files, JARs, allow-list, settings as written and the hash;
  - the **Approve on this machine** button posts exactly the shown hash;
  - the abandoned-call warning shows the function and the run;
  - `functionEvidence` renders the args, result, log and location;
  - field calls render as *"dn ← js:{…}"*.
- [ ] **Step 3: Implement** until green, and update `workbench.md`.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-runner -am` and confirm it passes.
- [ ] **Step 5: Commit** `feat(workbench): functions panel and evidence (ITF-100)`.

### Task 9: ADR and user docs

**Files:**
- Create: `docs/architecture/decisions/0011-user-functions.md`
- Modify: `docs/architecture/decisions/README.md`, `0006-restricted-expressions.md` (an amended-by line),
  `0008-…md` (an extended-by line), `docs/guides/scenario-authoring.md`, `docs/guides/runner.md`,
  `docs/reference/configuration.md` (`idm.test.functions.*`), `docs/architecture/capabilities.md`,
  `docs/architecture/README.md`, `README.md`, `CLAUDE.md` (Key Components: functions)

- [ ] **Step 1: Write ADR 0011.** Context, decision, alternatives A–D from the spec, and consequences. The
  consequences say plainly that the allow-list is a guardrail and approval is the wall, and that every
  edit to `functions/` needs a new approval.
- [ ] **Step 2: Update the guides:**
  - the authoring guide: library files, pure versus trusted places, `function.call`, the failure messages,
    and the `setup: set:` idiom in place of expressions in fixtures;
  - the runner guide: `functions/`, `functions/lib/` and `idmtest functions`;
  - the configuration reference: `java-classes`, `timeout`, `settings`, with defaults.
- [ ] **Step 3: Update** the capability matrix rows for expressions and the new step.
- [ ] **Step 4: Run** `./mvnw test -pl idm-test-scenarios -am -Dtest=ScenarioReferenceTest -Dsurefire.failIfNoSpecifiedTests=false`
  (doc-checked tables) and confirm it passes.
- [ ] **Step 5: Commit** `docs: user functions ADR and guides (ITF-101)`.

### Follow-ups (not in this plan)

- Expressions and function calls in fixture values (see the spec's Non-goals).
- Approval for a workspace's `drivers/` JARs (the spec's Related finding).
