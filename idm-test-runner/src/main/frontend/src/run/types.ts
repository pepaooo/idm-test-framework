/**
 * What the runs API sends (RunsController / RunSessions): the events of `GET /api/runs/current/events`
 * and the history of `GET /api/runs/history`. Every text in them is masked by the server.
 */

/** One comparison a verify step made on its last try (engine `Check`). */
export interface Check {
  name: string;
  expected: string | null;
  found: string | null;
  matched: boolean;
}

/** A try under `wait:` whose observation differed from the try before (the first always counts). */
export interface WaitObservation {
  attempt: number;
  elapsedMillis: number;
  message: string | null;
}

export interface HttpEvidence {
  kind: 'http';
  method: string;
  url: string;
  requestHeaders: Record<string, string[]> | null;
  requestBody: unknown;
  status: number | null;
  responseHeaders: Record<string, string[]> | null;
  responseBody: unknown;
  durationMillis: number;
  error: string | null;
}

export interface SqlEvidence {
  kind: 'sql';
  database: string;
  sql: string;
  params: unknown[];
  rows: Record<string, unknown>[] | null;
  totalRows: number | null;
  updateCount: number | null;
}

export interface LdapEvidence {
  kind: 'ldap';
  directory: string | null;
  /** Null when a `find:` search matched nothing. */
  dn: string | null;
  operation: string;
  attributes: Record<string, unknown>;
  present: boolean | null;
  /** The `find:` search that located the entry (`sAMAccountName=jdoe`), or null when the step gave a dn. */
  find?: string | null;
}

/** One row of a delimited file, as the step kept it (engine `FileEvidence.Row`). */
export interface FileRow {
  /** From 1, among the data rows (the header is not counted). */
  number: number;
  /** Whether `where:` selected it. */
  selected: boolean;
  values: Record<string, unknown>;
}

/** A delimited file a `file.*` step wrote, read or deleted: the folder by name, never its path. */
export interface FileEvidence {
  kind: 'file';
  folder: string;
  /** The file name; for a read that found no file, the pattern it looked for. */
  file: string;
  operation: 'write' | 'read' | 'delete';
  present: boolean | null;
  size: number | null;
  header: string[];
  rows: FileRow[];
  totalRows: number | null;
  selectedRows: number | null;
}

/**
 * A registered command an `exec.*` step ran (engine `CommandEvidence`): the command line it started,
 * masked; null fields and an empty `argv` when it never started (not approved, unknown, cannot start).
 */
export interface CommandEvidence {
  kind: 'command';
  command: string;
  argv: string[];
  /** -1 when it was stopped at its timeout. */
  exitCode: number | null;
  durationMillis: number | null;
  timedOut: boolean | null;
  stdout: string | null;
  stderr: string | null;
  stdoutBytes: number | null;
  stderrBytes: number | null;
  /** The host it ran on over SSH (its settings name, never its address); absent or null when it ran here. */
  host?: string | null;
}

/**
 * One call of a library function (engine `FunctionEvidence`): a `function.call` step's evidence, or a
 * call made from a `js:{ }` value of an action field (`field` and `expression` then set). Arguments,
 * result and log are masked by the server.
 */
export interface FunctionEvidence {
  kind: 'function';
  function: string;
  /** The library file that declares it (`hr/ids.js`); null when unknown. */
  file: string | null;
  /** The action field it was evaluated for (`dn`, `set: employeeId`); null for `function.call`. */
  field: string | null;
  /** The expression as written; null for `function.call`. */
  expression: string | null;
  args: unknown[];
  /** Null when nothing was returned or the call failed. */
  result: unknown;
  /** The `console.log` lines, cut. */
  log: string | null;
  durationMillis: number;
  timedOut: boolean;
  error: string | null;
  /** Where it failed in the library, e.g. `functions/hr/ids.js:3`. */
  location: string | null;
  libraryHash: string;
}

export type Evidence = HttpEvidence | SqlEvidence | LdapEvidence | FileEvidence | CommandEvidence | FunctionEvidence;

/** What one step did (engine `StepResult`, as in results.json). */
export interface StepResult {
  /** From 0. */
  index: number;
  type: string;
  resolvedParams: Record<string, unknown>;
  success: boolean;
  durationMillis: number;
  message: string | null;
  attempts: number | null;
  waitedMillis: number | null;
  description: string | null;
  evidence?: Evidence;
  /** The library functions its `js:{ }` values called before it ran (absent when none). */
  functionCalls?: FunctionEvidence[];
  messageKey?: string;
  messageArgs?: unknown[];
  failureKind?: 'FINDING' | 'SETUP';
  waitHistory?: WaitObservation[];
  checks?: Check[];
  /** Which part of a group's test case the step belongs to; absent for a single-test file. */
  section?: 'setup' | 'steps';
}

export interface CleanupResult {
  index: number;
  type: string;
  resolvedParams: Record<string, unknown>;
  status: 'SUCCEEDED' | 'FAILED' | 'SKIPPED';
  durationMillis: number;
  message: string | null;
  description: string | null;
  messageKey?: string;
  failureKind?: 'FINDING';
  /** The library functions its `js:{ }` values called before it ran (absent when none). */
  functionCalls?: FunctionEvidence[];
}

/** The outcome of one scenario (engine `ScenarioResult`). */
export interface ScenarioResult {
  name: string;
  /** The path under scenarios/, e.g. `users/create-user.yaml`. */
  sourceName: string;
  /** The group file's test case this result is of; absent for a single-test file. */
  group?: string;
  testCase?: string;
  success: boolean;
  durationMillis: number;
  steps: StepResult[];
  cleanup: CleanupResult[];
  failureDetail: string | null;
  /** The message key of `failureDetail`, when it has one. */
  failureDetailKey?: string;
  description: string | null;
  stopped?: boolean;
  skippedCleanup?: CleanupResult[];
}

export interface RunStartedEvent {
  runId: string;
  scenarios: string[];
  locale: string;
}

export interface RunFinishedEvent {
  runId: string | null;
  total: number;
  passed: number;
  findings: number;
  /** Not in `setupProblems`; `total` minus every count is the scenarios the run never reached. */
  setupProblems: number;
  /** The scenarios a stop interrupted (older servers leave it out). */
  stoppedScenarios?: number;
  stopped: boolean;
  exitCode: number;
  reportUrl: string | null;
}

/** A `GET /api/runs/history` entry, newest first. `at` is ISO-8601. */
export interface HistoryEntry {
  runId: string;
  at: string;
  profile: string | null;
  /** Null when the run's results.json cannot be read. */
  result: 'passed' | 'finding' | 'setup' | 'stopped' | null;
}

export type Outcome = 'passed' | 'finding' | 'setup';

/** How a scenario ended, as the engine counts it (`ScenarioResult.failureKind`). */
export function outcomeOf(result: ScenarioResult): Outcome {
  if (result.success) {
    return 'passed';
  }
  for (let i = result.steps.length - 1; i >= 0; i--) {
    const step = result.steps[i];
    // the step a stop interrupted says nothing about the lab: an earlier failure decides
    if (!step.success && step.messageKey !== STOPPED_KEY) {
      return step.failureKind === 'SETUP' ? 'setup' : 'finding';
    }
  }
  const cleanupFailed = result.cleanup.some((entry) => entry.status === 'FAILED');
  return result.failureDetail === null && cleanupFailed ? 'finding' : 'setup';
}

/** The engine's message key on the step a stop interrupted. */
export const STOPPED_KEY = 'engine.run.stopped';

/** The step a stop interrupted (its failure is the engine's stop), when the run was stopped there. */
export function interruptedStep(result: ScenarioResult): StepResult | null {
  if (!result.stopped) {
    return null;
  }
  return result.steps.find((s) => !s.success && s.messageKey === STOPPED_KEY) ?? null;
}

/**
 * Whether the stop is all that went wrong, so the scenario counts as stopped — the server's
 * `ScenarioResult.stoppedOnly()`: a stop ended it, and either every step passed, no cleanup entry
 * FAILED and the failure detail is none or the stop's; or exactly one step failed, the one the stop
 * interrupted. Anything else (a step that had already failed, a failed cleanup) counts by its kind.
 */
export function isStopped(result: ScenarioResult): boolean {
  if (!result.stopped) {
    return false;
  }
  const failed = result.steps.filter((s) => !s.success);
  if (failed.length === 0) {
    const cleanupFailed = result.cleanup.some((entry) => entry.status === 'FAILED');
    return !cleanupFailed && (result.failureDetail === null || result.failureDetailKey === STOPPED_KEY);
  }
  return failed.length === 1 && failed[0].messageKey === STOPPED_KEY;
}

/** The test key of a result (engine `ScenarioResult.key()`): the file, or `file#case` for a test case. */
export function resultKey(result: Pick<ScenarioResult, 'sourceName' | 'testCase'>): string {
  return result.testCase == null ? result.sourceName : `${result.sourceName}#${result.testCase}`;
}

/** For people: the file name, or `file › case` (engine `ScenarioResult.label()`). */
export function resultLabel(result: Pick<ScenarioResult, 'sourceName' | 'testCase'>): string {
  return result.testCase == null ? result.sourceName : `${result.sourceName} › ${result.testCase}`;
}

/** The file part of a test key (`users/a.yaml#create` is in `users/a.yaml`): split at the last `#`, as the server does. */
export function keyFile(key: string): string {
  const at = key.lastIndexOf('#');
  return at < 0 ? key : key.slice(0, at);
}

/** The label of a test key, as `resultLabel` makes it. */
export function keyLabel(key: string): string {
  const at = key.lastIndexOf('#');
  return at < 0 ? key : `${key.slice(0, at)} › ${key.slice(at + 1)}`;
}

/** The workspace-relative path of the file of a test key (a `#case` is stripped). */
export function scenarioPath(key: string): string {
  return `scenarios/${keyFile(key)}`;
}

/** The workspace-relative test key (`scenarios/<path>` or `scenarios/<path>#<case>`), as the runs API takes it. */
export function testPath(key: string): string {
  return `scenarios/${key}`;
}
