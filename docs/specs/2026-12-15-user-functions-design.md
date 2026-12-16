# User functions: a shared JS library and the `function.call` step — design

**Ticket:** none yet (one epic will be filed with the plan).
**Size:** a project. It touches the engine, the wiring, the runner, the workbench and the docs.
**Status:** draft for approval.

## Intent

Scenario authors want to write their **own functions** and use them from scenarios. Today they can only
define a function inside one `js:{ }` expression, where it is gone by the next one, and an expression
can reach no Java class at all (ADR 0006).

A function takes parameters and may return a value. A parameter can be a literal, a `${...}` reference
to a scenario variable or capture, or a `js:{ }` value. A function may:

- use plain JavaScript;
- call standard Java classes (`java.util`, `java.text`, `java.time`, …);
- call the author's own JARs.

The function can **do things**: open its own connection to a system, write something, run custom
logic. Connections are the function's own; it does not use the framework's configured targets.

The comparison point is OpenText Identity Validator. It has a suite-level "Javascript Library" whose
functions any test can call with `js:{myFunc()}`, and that library can instantiate custom Java classes.
Karate (`Java.type`) and JMeter (JSR223 Groovy) also give scripts the JVM. Postman (`pm.require`) and
k6 (local modules) share code but keep scripts sandboxed. k6 gets native power only through compiled
extensions.

## Decided in the conversation

1. **Two ways to call one library.**
   - Any function can be called as an **action**, with a new step, `function.call`.
   - A **pure** use is also allowed: any `js:{ }` expression can call library functions, under
     today's sandbox (no Java, no actions).
   - Both use the same files. The call site decides which rules apply, so authors do not sort their
     functions into two kinds.
2. **Validator-style calls in action fields (the middle ground).** A function that uses Java may also
   be called from `js:{ }` where the value is evaluated exactly once, before an action runs:
   - `set:` values;
   - the parameters of action steps, in `setup:`, `steps:` and `cleanup:`.

   It stays blocked where a value repeats, or is evaluated only to describe something:
   - every parameter of an assertion (retryable) step, including `expect:` and deferred checks that
     run again on every `wait` poll;
   - step descriptions and labels.

   Fixtures are not affected: their values are never evaluated as expressions (a generator plus
   literals), and this design leaves that as it is.

   *(Added after the first draft, at the user's request, for closer parity with Validator.)*
3. **Functions bring their own connections.** The framework hands over arguments and takes back a
   result.
4. **Libraries load automatically.** Every `.js` file under the workspace's `functions/` folder is
   available to every scenario. There is no per-scenario `libraries:` list.

## Goals

- Functions are written once in `functions/*.js` and used by any scenario.
- `function.call` runs a function with arguments and optionally captures its return value with `as:`.
- Functions called by `function.call`, or from `js:{ }` in an action field, can use allow-listed
  standard Java classes and the classes of the workspace's own JARs.
- Every call shows up in the report: the function, its arguments, its result, its log lines, how long
  it took and why it failed. Secret values are masked, as in all evidence.
- Mistakes are caught when a scenario loads, before anything runs:
  - a syntax error in a library file;
  - a duplicate function name;
  - an unknown function in `function.call`;
  - a name clash with a built-in helper or a scenario name.

## Non-goals

- Functions using the framework's configured connections, credentials or connectors.
- A `function.verify` step that polls with `wait:`. It may come later, if authors need to poll on a
  function's result.
- Stand-ins for IdM engine classes (XDS documents, DOM nodes a driver passes to policy).
- ES modules (`import`/`export`), npm packages, or languages other than JavaScript.
- Running functions on a remote host (`host:` as in exec steps).
- The Java test tier. Java tests already call Java directly.
- **Expressions and function calls in fixture values (a follow-up).** Fixtures stay a generator plus
  literals. The same result already works with one line in `setup:`, for example
  `set: { employeeId: "js:{ nextEmployeeId('HR', user.lastName) }" }`, which reads the generated
  fixture and binds `employeeId` for every later step.

  If it is taken up later, it has its own questions:
  - whether a value can refer to its own fixture's generated fields, and in what order;
  - whether one fixture can refer to another;
  - what evidence a failure before any step should leave.
- The existing gap that `drivers/` JARs load without approval. It is noted under *Related finding*
  below and left for its own ticket.

## Anti-goals (a failure even if it works)

- An action that runs more than once by accident, or that leaves no trace. A Java-capable call never
  runs from a value that repeats (assertions, `wait` polls) or that only describes something
  (descriptions, labels). Every call, from a step or from a field, appears in the report.
- Code that arrives through Git and runs on a machine before the person there approves it. ADR 0008
  applies to functions exactly as it does to commands.
- A secret value in a report, log, event, results file or the workbench DOM.
- A hung function that hangs the whole run with no report.
- An engine that depends on Spring.

## Approaches considered

| | Approach | Trade-off | Outcome |
|---|---|---|---|
| A | New `function.call` step | Visible in the step list, runs once in order, has its own evidence. A result needs `as:` and then `${…}`, so two lines. | **Chosen**, for actions |
| B | Library functions with Java callable from any `js:{ }` (Validator style) | Shortest to write. But actions hide in field values, run again on every `wait` poll, and reports can't attribute them. | **Kept for pure functions** everywhere. **Kept for Java-capable functions in action fields only** (the middle ground); rejected in assertions and descriptions |
| C | Wrap functions as registered commands (`exec.run` with `java -jar …`) | Works today with no engine work. But it starts a process per call, arguments are strings, results are parsed from stdout, and it does nothing for JS. | Not chosen; it remains a workaround that exists today |
| D | Java plugins that add step types | Typed and validated. But functions must be written in Java, and our step SPI would become a public API. | Deferred |

Chosen: **A + B, with B limited.** Pure functions can be called anywhere. Java-capable functions can be
called from `function.call` or from action fields.

## Design

### Workspace layout

```
my-tests/
  functions/            library files: *.js, sub-folders allowed
    naming.js
    hr/ids.js
    lib/                the workspace's own JARs for functions: *.jar
      acme-idgen.jar
```

- `idmtest init`, and **Create a workspace** in the workbench, create `functions/README.md`, which
  explains the folder.
- A file's name is its path under `functions/` with `/` separators. Files load sorted by that name.
- `functions/lib/` holds JARs only. A `.js` file inside it is still a library file.

### Library file format

- A library file is a plain script (not a module) in the ES6 subset that Rhino 1.8.0 supports.
- Every top-level `function` declaration is a **library function**, callable by its name.
- Other top-level statements (`const`, `let`, helper objects) are allowed. They are visible to every
  library file and every expression, because all files share one scope per evaluation.
- Top-level code must not perform actions. In pure use it can't, because the sandbox denies all Java.
  In `function.call` this is a documented rule, not something the framework enforces.
- Functions keep no state between evaluations or calls. Each evaluation and each call starts from a
  fresh scope in which the library is re-run (see *Performance*).

```js
// functions/naming.js
function samAccountName(first, last) {
  return (first.charAt(0) + last).toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 20);
}

// functions/hr/ids.js
function nextEmployeeId(prefix, lastName) {
  var Gen = Packages.com.acme.idgen.IdGenerator;     // from functions/lib/acme-idgen.jar
  var gen = new Gen(settings.idgenUrl, settings.idgenUser, settings.idgenPassword);
  return String(gen.next(prefix, lastName));
}
```

### Pure use: library functions in `js:{ }`

This is how every `js:{ }` is evaluated, except trusted evaluations in action fields (next section).

- `ExpressionEvaluator` defines the library in each fresh scope:
  1. before the scenario's names are put in;
  2. then the scenario's names;
  3. then the built-in helpers (as today).
  The validator guarantees there are no clashes between these, so the order only matters for safety.
- Everything else is unchanged:
  - the `ClassShutter` still denies every class;
  - the instruction budget and the recursion limit still apply, and they also count the library's
    own top-level code.
- A library function that touches Java from `js:{ }` fails with a message that names it and points to
  the step, for example: *"`nextEmployeeId` uses Java, which an expression cannot; call it with a
  `function.call` step"*. To recognise this case, the evaluator records which library function was on
  the JS stack when the class shutter or `Packages` refused. The builder chooses how.
- `settings` (below) is **not** defined in pure use. A function that reads it fails the same way, with
  a message pointing to `function.call` or to an action field.

### Java-capable calls in action fields (the middle ground)

```yaml
steps:
  - set:
      employeeId: "js:{ nextEmployeeId('HR', user.lastName) }"       # allowed: set
  - ldap.create:
      dn: "js:{ 'cn=' + nextEmployeeId('HR', user.lastName) + ',ou=users,o=data' }"   # allowed: action
  - ldap.verify:
      dn: cn=${employeeId},ou=users,o=data
      expect:
        employeeNumber: "js:{ nextEmployeeId('HR', user.lastName) }"  # refused: assertion
```

- **Two evaluation modes.** Each `js:{ }` value is evaluated in one of these, depending on where it is:
  - **trusted:** `set:` values and the parameters of non-retryable steps (in `setup:`, `steps:` and
    `cleanup:`);
  - **pure:** everything else, as described above.

  The engine already knows which is which when it resolves parameters (`StepType.retryable()`, and
  whether a value is a description). `Interpolator.resolve` takes the mode as an argument.
- **A trusted evaluation works like a `function.call` body:**
  - the allow-list and the JAR classes are visible;
  - `settings` and captured `console.log` are available;
  - it runs on the function worker thread under the functions timeout;
  - the abandoned-call rule applies;
  - there is no instruction budget.

  An expression that calls no library function behaves the same in both modes, apart from those
  limits.
- **Only an approved library runs trusted.** If the library is not approved on this machine, action
  fields are evaluated in pure mode. A function that only computes still works there. One that
  touches Java fails the step with: *"`nextEmployeeId` uses Java; the function library is not
  approved on this machine (`idmtest functions approve`)"*.

  So pure helpers in `set:` never need an approval. *(My call: requiring approval as soon as a library
  function appears in an action field would put the approval step in front of the main reuse case.)*
- **In a pure place**, a function that touches Java fails with a message naming the place, for example:
  *"`nextEmployeeId` uses Java, which an assertion cannot call. Call it in `set:` or `function.call`
  before this step and check the captured value"*.
- **The run is not refused up front for these.** Whether a function touches Java is only known when it
  runs. The run is refused up front only for `function.call` (see *Approval*).
- **Evaluated once.** Parameters of an action are resolved once, before it runs (`ScenarioEngine`
  already does this), and actions reject `wait:`. So a trusted call runs once per step execution.
  This rule must be kept if action resolution ever changes.

### The `function.call` step

```yaml
steps:
  - function.call:
      function: nextEmployeeId          # required: a library function name
      args:                             # optional: a list, in parameter order
        - "HR"
        - ${user.lastName}
        - "js:{ new Date().getFullYear() }"
      timeout: 2m                       # optional; default from settings, 60s out of the box
      as: employeeId                    # optional: capture the return value

  - ldap.verify:
      dn: cn=${employeeId},ou=users,o=data
```

- It is an **action**: it is not retryable, and it rejects `wait:`.
- It is allowed in `cleanup:` (without `as:`, as for every cleanup entry).
- `args` values are resolved by the engine like any parameter. They reach the function as native JS
  values via `JsValues.toJs`: strings, numbers, booleans, objects, arrays and null.
- **Return value:**
  - `undefined` or `null` means no value. With `as:`, the step fails with *"returned nothing to
    capture"*.
  - Plain JS values convert via `JsValues.fromJs`.
  - A returned Java object converts if it is a boxed primitive, a `CharSequence`, or a
    `java.util.Map`/`List` of those (recursively). Any other Java object fails the step:
    *"returned a Java object (com.acme.X); return a plain value"*.
- **Outcomes:**
  - **SUCCEEDED** when the function returns normally.
  - **FAILED** when it throws. The message is the JS error or Java exception message, plus the library
    file and line.
  - Timeout, an unapproved library and a missing JAR class are setup problems (`FailureKind`, as for
    exec steps).
- **Isolation and time:**
  - Each call runs on its own daemon thread with a fresh scope.
  - At `timeout`, the step fails with *"timed out after 2m; the function may still be running"*, and
    the thread is interrupted and abandoned. Rhino honours no interrupt and a blocking Java call may
    not either, which is why the message says "may still be running".
  - There is no instruction budget in this mode; the timeout replaces it.
  - The run goes on. **Abandoned calls are tracked per process, not per run**, because `idmtest ui`
    lives across many runs. *(Builder-check answer; my call.)*
    - While any abandoned call from this process is still alive, every new `function.call`, in this
      run or a later one, fails at once with *"an earlier function call (`<name>`, run `<id>`) is still
      running"*. So at most one abandoned call exists at a time.
    - The JAR class loader of an abandoned call's run stays open until that thread ends, and is then
      closed. A class loader is never closed under a running thread.
    - The workbench shows a warning while an abandoned call is alive, naming the function and the
      run. Restarting `idmtest ui` clears it.
- **`console.log`:**
  - Available in both modes.
  - In `function.call`, the lines go to the step's evidence, masked and cut like command output
    (`Evidence.MAX_BODY_CHARS`).
  - In a trusted evaluation in an action field, they go to that field's entry in the step's evidence.
  - In pure `js:{ }`, they are discarded.

### Java access in `function.call`

- **Classes visible to the function:**
  - the classes matched by the allow-list `idm.test.functions.java-classes`;
  - every class inside the workspace's `functions/lib/*.jar`.
- **The allow-list** holds exact class names or `package.*` patterns, where `*` matches one package
  level.
- **Default allow-list:**
  - `java.lang.String`, `java.lang.Math`, `java.lang.Integer`, `java.lang.Long`, `java.lang.Double`,
    `java.lang.Boolean`, `java.lang.StringBuilder`
  - `java.util.*`, `java.text.*`, `java.time.*`, `java.time.format.*`, `java.math.*`
  - `java.util.regex.*`, `java.nio.charset.*`, `java.security.MessageDigest`
  - `javax.naming.*` and `javax.naming.directory.*`, so a function can open its own LDAP connection
  - `java.net.http.*`, so it can call its own REST service

  Setting the list replaces the default; it does not add to it.
- **JARs:**
  - All JARs load into one `URLClassLoader` per run.
  - Its parent is the **platform** class loader, so JAR code can't see the framework's classes.
  - It is closed when the run ends.
- **Approval is the only security wall; the allow-list is a guardrail.** *(Decided after the builder
  check.)*
  - Nothing in `functions/` runs from `function.call` until it is approved on this machine (below).
    After that, the library is trusted code, like an approved command. An approved JAR is ordinary
    Java and can already reach anything, so a JavaScript-side wall would add nothing.
  - The allow-list states what a library is meant to reach. It is shown when approving and is part of
    the approved hash.
  - A script that names a class outside the list fails with a clear message: *"`java.io.File` is not
    in idm.test.functions.java-classes"*.
  - It is **not** claimed to be a sandbox. Reflection or JNDI routes past it are not defects. The docs
    and ADR 0011 say so in plain words.
  - Tests cover only the guardrail: a listed class works, an unlisted one fails with that message, and
    a JAR class is reachable.
  - The pure `js:{ }` mode remains the only sandbox, unchanged: every class denied.

### Function settings (credentials for the function's own connections)

- Functions get a read-only `settings` object, filled from `idm.test.functions.settings.<key>` in the
  profile's settings.
- A value may refer to a secret as `${NAME}`, resolved from `secrets.env` or the environment like every
  other setting.
- Each resolved secret value is added to the run's `SecretValues`, so it is masked in every piece of
  evidence, including `console.log` output and return values.
- `settings` exists only in trusted evaluation (`function.call` and action fields), never in pure
  `js:{ }`.

```yaml
idm:
  test:
    functions:
      java-classes: [java.util.*, java.time.*, javax.naming.*, javax.naming.directory.*]
      timeout: 60s
      settings:
        idgenUrl: https://idgen.example.test
        idgenUser: svc-idgen
        idgenPassword: ${IDGEN_PASSWORD}
```

### Approval on this machine

- `function.call` runs only when the workspace's **function library is approved** on this machine,
  for the selected profile.
- Pure use in `js:{ }` needs no approval: it is sandboxed exactly like today's expressions.
- Trusted evaluation in action fields also needs this approval. Without it, those fields fall back to
  pure mode (see *Java-capable calls in action fields*).
- **What one approval covers:** a hash of
  - every `functions/**/*.js` file (path and bytes);
  - every `functions/lib/*.jar` (path and bytes);
  - the effective `idm.test.functions.java-classes` list;
  - `idm.test.functions.settings` **as written**: literal values, and secret references by name
    (`${IDGEN_PASSWORD}`), never resolved secret values. This is ADR 0008's rule for command
    definitions. Without it, a change arriving through Git could point an approved function at another
    host, or hand it a different secret, without a new approval. *(Builder-check answer; my call,
    following ADR 0008.)* The CLI and the workbench panel show these settings as written.

  Any change needs a new approval. This is the same rule as command definitions: changed code is new
  code that will run on this machine.
- **Storage:** `~/.idmtest/function-approvals.json`, keyed by workspace (real path) and profile. It
  follows `ApprovalStore`'s rules: a missing or corrupt file approves nothing, writes are atomic, and
  it is safe for concurrent use.
- **Engine side:** the engine asks through a new SPI, `FunctionApproval` (shaped like
  `CommandApproval`). `FunctionApproval.NONE` refuses.
- **CLI:** `idmtest functions` lists the files, JARs, allow-list and the hash, and says whether that
  hash is approved. `idmtest functions approve [--yes]` approves it, mirroring `idmtest commands`.
- **Before a run:** `idmtest run` refuses (exit `2`) a run whose selected scenarios contain
  `function.call` while the library is unapproved. This is the same check point as unapproved
  commands.
- **Workbench:** a **Functions** panel lists the files and JARs with their sizes, the allow-list and
  the hash, and offers **Approve on this machine** for exactly the hash it showed. The workbench never
  approves on its own.

### Validation (before anything runs)

- **Library files:** each `.js` file must compile (`ExpressionEvaluator.validate`-style compile,
  nothing executed).
- **Function names:** names are collected from top-level `function` declarations by parsing (Rhino's
  AST), not by running the file.
  - A duplicate name across files is an error that names both files.
  - A clash with `ExpressionEvaluator.HELPERS` (`containsAll`, `excludesAll`, `sameMembers`,
    `encrypt`) is an error.
  - So are `settings` and `console`, which are reserved.
- **Scenarios:** a fixture, `set:` name or `as:` capture with the same name as a library function is
  an error (as for helpers today).
- **`function.call`:**
  - `function` must name a library function;
  - `args`, if given, must be a list;
  - `timeout` must be a valid duration;
  - unknown keys are rejected.
- **Expressions:** `JsReferences` treats library function names as known names, so they are not
  reported as unknown variables.

### Evidence

There is a new `FunctionEvidence` record, rendered in the HTML report and the workbench like
`CommandEvidence`. It holds:

- the function name and the library file it came from;
- the arguments (masked), the return value (masked), and the `console.log` output (masked, cut);
- the duration, whether it timed out, and the error message with file and line;
- the library hash it ran under.

**Calls made from action fields** are recorded too. Each trusted evaluation that called a library
function adds a `FunctionEvidence` to the step it belongs to, with:

- the field (`dn`, `set: employeeId`);
- the expression as written;
- the resulting value, masked;
- the captured log output;
- its duration.

So the HTML report shows, under `ldap.create`, *"dn ← `js:{ ... nextEmployeeId(...) }`"*. `StepResult`
needs room for these entries, alongside the step's own evidence.

If a trusted evaluation fails, the step fails before its action runs. The message says which field
failed, and gives the function's file and line.

Masking:

- An argument at a position whose library parameter name looks secret (`password`, `secret`,
  `token`, … with the same rule as `EvidenceMasking`) is masked.
- Known secret values are masked everywhere, as for all evidence.

### Performance

- Library files are compiled once per run into Rhino `Script` objects and cached.
- Each evaluation runs the cached scripts in its fresh scope. That is cheap for definitions, but a
  library with heavy top-level code slows every expression. The authoring guide says so.

### Where the code goes (the engine stays Spring-free)

- **`idm-test-engine`:**
  - `FunctionLibrary`: load, compile, collect names, validate;
  - the pure-mode hookup in `ExpressionEvaluator`;
  - `FunctionCallStep`, `FunctionEvidence`, and the `FunctionApproval` SPI;
  - validator rules and report rendering.
- **`idm-test-wiring`:**
  - register `function.call` in `StepRegistry` (the count in its Javadoc and `CLAUDE.md` becomes 20);
  - `ScenarioNeeds` and `RealEnvironmentGuards` treat `function.call` as reaching an external system.
- **`idm-test-runner`:**
  - workspace `functions/` loading and the JAR class loader;
  - the settings binding and `function-approvals.json` store;
  - `idmtest functions`, the pre-run refusal and `init` files;
  - the workbench: file tree, editing `.js` with versioned saves, validation, the Functions panel and
    approval.
- **`idm-test-scenarios`:** a `functions/` folder for the test corpus, and scenarios that use both
  modes. Test runners supply approvals, as they do for commands.

### Docs

- A new **ADR 0011**: user functions and the `function.call` step. It amends ADR 0006 (expressions stay
  pure and may now call library functions) and extends ADR 0008 (machine approval) to functions.
- Updates:
  - `docs/guides/scenario-authoring.md` and `docs/reference/writing-scenarios.md`;
  - `docs/guides/runner.md` (`functions/`, `idmtest functions`);
  - `docs/guides/workbench.md`;
  - `docs/reference/configuration.md` (`idm.test.functions.*`);
  - `docs/architecture/capabilities.md`;
  - the README and `CLAUDE.md` (step count, connector list).

## Related finding (out of scope)

Today, a workspace's `drivers/` JARs are loaded into the run without any approval
(`DriverLoader.open`). By ADR 0008's own reasoning, that is code arriving through Git that runs on
every machine. It is worth its own ticket.

## Left to the builder

- How the evaluator spots that a Java refusal came from a library function, so the pure-mode message
  can name it.
- Mapping every place `ScenarioEngine` resolves a value to one of the two modes. A place not covered by
  the list in *Java-capable calls in action fields* defaults to **pure**.
- The exact Rhino calls for exposing JAR classes (`Packages`, `importPackage`, `JavaImporter`), and
  whether `importPackage` needs enabling.
- The workbench layout of the Functions panel, within the existing panel conventions.
- Spanish strings for every new message (the engine and workbench are localised).
