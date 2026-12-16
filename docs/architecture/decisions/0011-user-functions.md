# 0011 — User functions: a shared JavaScript library, approved on each machine

**Status:** Accepted direction (ITF-92). Design:
[user functions](../../specs/2026-12-15-user-functions-design.md). Implemented by ITF-93 to ITF-101.

**Recorded:** 2026-12-16, decided with jangulo (ITF-92).

**Provenance:** ITF-92 brainstorm and builder checks. Builds on
[ADR 0006](0006-restricted-expressions.md) (expressions, which stay sandboxed) and
[ADR 0008](0008-registered-commands-and-machine-approval.md) (approval on each machine).

## Context

Authors want their own functions: a naming rule, the next free id, a date in a site's format. Today a
function lives inside one `js:{ }` expression and is gone by the next one, and an expression can reach
no Java class at all (ADR 0006). Some functions also need to do things: call a service, read a
database, use a company JAR. OpenText Identity Validator has a suite-level JavaScript library whose
functions any test can call, and that library can reach custom Java classes. Karate and JMeter also give
scripts the JVM. Postman and k6 keep scripts sandboxed.

A workspace is shared through Git. Code that arrives through a `git pull` must not run on a machine
before the person there has approved it (ADR 0008). A function library is code of exactly that kind.

## Decision

1. **One library, loaded automatically.** Every `.js` file under the workspace's `functions/` folder is
   available to every scenario. Each top-level `function` declaration is a library function. There is
   no per-scenario list of libraries. Duplicate names, clashes with built-in names or scenario names,
   and syntax errors are found when the scenarios load, before anything runs.
2. **Two places to call it.**
   - **Pure.** Every `js:{ }` runs in the restricted evaluator of ADR 0006: no Java, no `settings`, an
     instruction budget. A library function that only computes works anywhere and needs no approval.
   - **Trusted.** A new `function.call` step, and the `js:{ }` values in action fields, may call
     library functions that use Java. Library functions then run with the allow-listed Java classes,
     the classes of the workspace's own JARs (`functions/lib/*.jar`), a read-only `settings` object and
     `console`, on a worker thread under a timeout.
3. **Expression code never gets Java.** The `js:{ }` text itself always runs in the restricted
   evaluator, even in a trusted place. In a trusted place with an approved library, a call to a library
   function is handed through a bridge: the arguments must be plain data (text, numbers, true/false,
   null, lists and maps of those), and the result is plain data too. A returned Java object fails the
   step.
4. **Trusted places are the ones that run once.** `set:` values and the parameters of action
   (non-retryable) steps, in `setup:`, `steps:` and `cleanup:`, evaluate once, before the action. Every
   parameter of an assertion (retryable) step, deferred checks that run on every `wait` poll, and step
   descriptions are pure places. A library function that uses Java fails there with a message that says
   so and points to `set:` or `function.call`. A description that would need a trusted call fails its
   step and never runs the function.
5. **Approval on each machine.** Nothing in `functions/` runs as trusted code until the library, as it
   is now, is approved on this machine for the workspace (real path) and profile.
   - The approval is a SHA-256 over the `.js` files (names and bytes), the JARs (names and bytes), the
     allow-list (`idm.test.functions.java-classes`) and `idm.test.functions.settings` as written (a
     `${NAME}` by its text, not its value). Any change to `functions/` or to those settings needs a new
     approval.
   - Approvals live in `~/.idmtest/function-approvals.json`. A missing or corrupt file approves
     nothing.
   - `idmtest functions approve [--yes]` and **Approve on this machine** in the workbench approve
     exactly the hash they showed. The workbench never approves on its own.
   - With an unapproved library, action fields fall back to pure evaluation, so a function that uses
     Java fails there with "not approved". A run whose scenarios contain `function.call` is refused
     before anything runs (exit code 2, naming `idmtest functions approve`).
6. **Limits and evidence.** A call has a timeout (default 60 s) that applies on its worker thread. A
   call that outlives its timeout is abandoned, and no further function call runs in that process until
   it ends. The JARs are read once per run into a private snapshot that is both hashed and loaded, so a
   JAR changed during a run does not take effect. A JAR whose manifest names other JARs in `Class-Path`
   is refused, because the approval would not cover them. The JAR class loader's parent is the platform
   class loader, so JAR code does not see the framework's classes. Every call, from a step or from a
   field, is recorded in the report: the function, its file, arguments, result, `console.log` lines,
   duration and error with file and line.
7. **Masking.** Resolved `${NAME}` setting values, and literal settings under secret-looking keys, are
   masked in every output. A `function.call` argument is masked by the library parameter's name (for
   example `password`), and the evidence of a field call is masked when the field's name looks secret.
8. **Functions bring their own connections.** A function does not use the framework's configured
   targets or credentials. Credentials for its own connections go in `idm.test.functions.settings`,
   by `${NAME}` reference to `secrets.env`.

## Alternatives recorded

- **A. A `function.call` step only.** Visible in the step list, runs once, has its own evidence. A result
  needs `as:` and then `${…}`, two lines for what Validator does in one. Chosen for actions, and
  combined with B.
- **B. Library functions with Java callable from any `js:{ }`** (Validator style). Shortest to write, but
  actions hide in field values, run again on every `wait` poll, and reports cannot attribute them. Kept
  for pure functions everywhere, and for Java-using functions only in the fields that evaluate once
  (decision 4). Refused in assertions and descriptions.
- **C. Wrap functions as registered commands** (`exec.run` with `java -jar …`). It works today with no
  engine work, but it starts a process per call, arguments are strings, results are parsed from output,
  and it does nothing for JavaScript. Not chosen; it remains a workaround that exists today.
- **D. Java plugins that add step types.** Typed and validated, but functions would have to be written in
  Java, and the step interface would become a public API. Deferred.

## Consequences

- **The allow-list is a guardrail. Approval is the wall.** The allow-list says what a library is meant
  to reach, it is shown when approving, and a script naming a class outside it fails with a clear
  message. It is not a sandbox. An approved JAR is ordinary Java and can already reach anything;
  reflection or JNDI routes past the list are not defects. The only sandbox is pure `js:{ }`.
- **An approved library may expose Java on purpose.** A library function can deliberately return or
  pass on Java objects or behaviour; that is the approver's choice.
- **A string compiled by a function runs with trusted powers.** A library function that compiles or
  evaluates a string it received (`eval`, `new Function`) runs that string as trusted code. Authors
  should not do this, and approvers should look for it.
- **Every edit to `functions/` needs a new approval**, on every machine. A teammate's change to a library
  file, a JAR, the allow-list or the function settings stops working on other machines until each
  person approves it. This is intended: it is code that will run there.
- A pipeline must approve explicitly (`idmtest functions approve --yes`) after its operator has
  reviewed the library.
- A function that cannot be stopped (Rhino honours no interrupt; a blocking Java call may not either)
  keeps running after its timeout. The step fails with "the function may still be running", and the
  process refuses further calls until that one ends. Restarting `idmtest ui` clears it. Stop does not
  interrupt a running call either: it takes effect when the call returns or reaches its timeout.
- Values cross the boundary as JavaScript values, so a Java `long` above 2^53 loses precision; a function
  returns such a number as text.
- Functions keep no state between calls: each evaluation and call starts from a fresh scope in which the
  library is run again.

## Not yet supported

- **Expressions and function calls in fixture values.** Fixtures stay a generator plus literals. Use
  `setup: set:` and reference the variable, for example
  `set: { employeeId: "js:{ nextEmployeeId('HR', user.lastName) }" }`.
- **Approval for a workspace's `drivers/` JARs.** They load without approval today. This is a separate
  gap, left for its own ticket.
- A `function.verify` step that polls on a function's result, ES modules and npm packages, and running
  functions on a remote host.
