# Workspace drivers stay out of Git (ITF-103)

## Why

Driver JARs in `<workspace>/drivers/` run code as soon as a run, or a workbench **Test connection**, starts:
`DriverLoader` instantiates every `java.sql.Driver` they declare, on every run, whether or not a scenario
uses a database. Workspaces will be shared through Git, and for now each tester supplies their own drivers.
If a driver JAR were committed, the next `git pull` would make every tester run code that nobody on their
machine chose. Today nothing stops that: the `.gitignore` written by `idmtest init` lists only `secrets.env`
and `reports/`, so a `git add .` commits the drivers too.

## Goals

- A new workspace keeps its driver JARs out of Git by default.
- A JAR that is in Git anyway (an older workspace, a forced add) is never loaded, and the tester is told why
  and how to fix it.
- The docs say drivers are per tester, and why.

## Non-goals

- Approval by hash for driver JARs, as for functions (ADR 0011). That is the answer once drivers should
  travel with the workspace; it stays noted in ITF-103 for then.
- Loading `drivers/` only when the selected scenarios need a database.
- `<install>/lib/drivers/`: the install folder is trusted, as before.

## Approaches

- **A. Keep drivers out of Git** (chosen): an ignore rule in the starter `.gitignore`, a check that refuses
  JARs Git tracks, docs.
- **B. A, plus load drivers only when needed**: less exposure for LDAP/REST/file-only runs, but drivers must
  be loaded before Spring builds the pools, so the run would have to decide from the scenarios first. Guards
  against a mistake A already blocks; more cost than it buys.
- **C. Approval by hash**: the strongest wall, but every tester would approve every driver they copy in or
  upgrade. Only worth it when drivers are committed, which is ruled out for now.

## Design

1. **Starter `.gitignore`** (`init/gitignore`) gains `drivers/*.jar`. `drivers/README.md` stays tracked so the
   folder exists after a clone. `init` still never overwrites an existing `.gitignore`.
2. **A tracked JAR is not loaded.** Before loading, each `*.jar` in `<workspace>/drivers/` is checked with
   `GitTracking.isTracked` (the check `run` already uses for `secrets.env`). A tracked JAR is skipped and a
   warning is shown, once per JAR, naming the file and the fix:
   `drivers/<name>.jar is tracked by Git and was not loaded; remove it with 'git rm --cached drivers/<name>.jar'`.
   The run goes on with the other JARs; if a database then has no driver, the existing "no JDBC driver"
   refusal applies. The same rule applies to the workbench **Test connection** (it calls the same loader),
   whose result names the skipped JAR. Without Git, or outside a repository, nothing is skipped
   (`isTracked` returns false), as today.
3. **Docs:** `init/drivers-README.md`, the runner guide's "Other databases" section, its starter-files list
   (".gitignore lists secrets.env, reports/ and drivers/*.jar") and the Troubleshooting table (the new
   warning). They also tell owners of existing workspaces to add `drivers/*.jar` to their `.gitignore` by
   hand.

## Calls I made (check these)

- **Skip, not just warn**, for a tracked JAR: a warning while the JAR's code still runs protects no one; the
  tester who pulled it is exactly the one at risk. Cost: a tester who committed a driver on purpose must
  untrack it before it loads again.
- Check per JAR, reusing `GitTracking.isTracked` (one `git` process each; a workspace has a handful of
  drivers at most).
- Ignore rule is `drivers/*.jar`, not `drivers/`, so the README survives a clone.

## Left to the builder

Where the tracked-JAR filter lives (inside `DriverLoader.open` or a step both callers run first), the
message keys (English and Spanish, alongside `runner.secrets.tracked`), and how the workbench shows the
warning. Tests: `InitCommandTest` for the ignore line; a `GitTracking`-style test with a temporary repository
for a tracked JAR being skipped and an untracked one loaded.
