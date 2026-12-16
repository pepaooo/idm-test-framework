/** What `GET /api/lab?profile=` answers (LabSettings.View): a secret's value is always null. */
export interface LabField {
  key: string;
  label: string;
  value: string | null;
  secret: boolean;
  required: boolean;
  state: 'set' | 'not set' | 'environment' | 'application.yml';
}

export interface TestResult {
  ok: boolean;
  message: string;
  millis: number;
}

/**
 * A registered command (LabSettings.CommandView, ADR 0008) as written: a secret by its `${NAME}`, the
 * environment by variable name only. Read-only in the lab panel; `hash` is what Approve approves. For
 * `not-registered` (a scenario names a command the settings do not define) every other field is null.
 */
export interface CommandInfo {
  executable: string | null;
  args: string[] | null;
  /** Parameter name → the pattern its value must match in full. */
  params: Record<string, string> | null;
  /** The names of the variables it sets, never their values. */
  env: string[] | null;
  /** Null: the workspace folder. */
  workingDir: string | null;
  timeoutSeconds: number | null;
  maxOutputBytes: number | null;
  exitCodes: number[] | null;
  encoding: string | null;
  approval: 'approved' | 'changed' | 'not-approved' | 'not-registered';
  hash: string | null;
  /** The host it runs on over SSH (ADR 0009), or null when it runs on this machine. */
  host?: string | null;
  /** That host's settings as its approval covers them: approving the command approves the host too. */
  hostSettings?: HostInfo | null;
}

/**
 * A host (LabSettings.HostView, ADR 0009) as approval covers it: the settings as written, the key by type
 * and fingerprint, the credential by its reference. `hash` is what Approve approves; Test connection logs
 * in only while `approval` is `approved`. Null fields when the settings do not bind.
 */
export interface HostInfo {
  approval: 'approved' | 'changed' | 'not-approved';
  hash: string | null;
  address: string | null;
  port: number | null;
  user: string | null;
  keyType: string | null;
  fingerprint: string | null;
  credential: string | null;
  /** The commands that run on it, sorted. */
  commands: string[];
  /** How many of them are not approved here as they are now. */
  commandsNeedingApproval: number;
  /** Why the host is not usable (a broken rule), or null. */
  problem: string | null;
}

export interface LabSystem {
  /** `ldap`, `soap`, `directory:<name>`, `database:<name>`, `rest:<name>`, `folder:<name>`, `host:<name>` or `command:<name>`. */
  id: string;
  kind: 'ldap' | 'database' | 'rest' | 'soap' | 'folder' | 'host' | 'key' | 'command';
  name: string;
  usedByScenarios: string[];
  fields: LabField[];
  status: 'ready' | 'untested' | 'missing';
  lastTest: TestResult | null;
  deletion?: { allowed: boolean; reason: string | null; files: string[] };
  /** Only for a `command` system. */
  command?: CommandInfo | null;
  /** Only for a `host` system. */
  host?: HostInfo | null;
}

/**
 * Steps without `directory:` that `idmtest run` cannot place (LabSettings.DefaultDirectory): several
 * directories and no `default-directory`, or one that names none of them. Null in the view otherwise.
 */
export interface DefaultDirectory {
  usedByScenarios: string[];
  /** The directories the runner knows, sorted. */
  choices: string[];
  /** The configured `idm.test.default-directory`, or null when unset. */
  value: string | null;
  /** Where `value` comes from (null when unset). */
  source: 'profile' | 'application.yml' | 'environment' | null;
  state: 'missing' | 'invalid';
}

/** The kinds "+ add" offers: a registered command is read-only (CommandPanel). */
export type LabKind = Exclude<LabSystem['kind'], 'command'>;

export interface LabView {
  systems: LabSystem[];
  /** Absent or null when steps without `directory:` have a directory. */
  defaultDirectory?: DefaultDirectory | null;
  /**
   * The form of a new system of each kind (LabSettings.templates): the server's field list, labels
   * in the request's language, no values, and what an empty form requires.
   */
  templates: Record<LabKind, LabField[]>;
}

/**
 * The lab's overall readiness, for the chip and for Run (Task 14): `missing` blocks a run, with
 * `missingSystemId` the system to open the lab panel on; `message` is the chip's text.
 */
export interface LabState {
  state: 'ready' | 'untested' | 'missing';
  missingSystemId?: string;
  message: string;
  /** Why the last reload failed, while the state shown is the last good one; absent otherwise. */
  error?: string;
}

/** A file of the function library: its name under `functions/` (a JAR's under `functions/lib/`) and size in bytes. */
export interface FunctionFile {
  name: string;
  size: number;
}

/**
 * `GET /api/functions?profile=` (FunctionsController): the workspace's function library as one approval
 * covers it. Settings are as written — a secret by its `${NAME}`, a literal under a secret-looking key as
 * `***` — never a resolved value.
 */
export interface FunctionsView {
  files: FunctionFile[];
  jars: FunctionFile[];
  /** The allow-list (`idm.test.functions.java-classes`). */
  javaClasses: string[];
  settings: Record<string, string>;
  /** What **Approve on this machine** approves: exactly this, or 409 when the library changed since. */
  hash: string;
  approved: boolean;
  /** A call an earlier run left running at its timeout: every new trusted call fails until it ends. */
  abandoned: { function: string; run: string; since: string } | null;
}
