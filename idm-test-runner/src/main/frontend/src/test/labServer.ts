import type { Answer } from './fakeServer';
import type { CommandInfo, DefaultDirectory, HostInfo, LabField, LabKind, LabSystem, LabView, TestResult } from '../lab/types';

/** Lab fixtures and the `/api/lab` routes of a fake server (secret values never in a view, as on the server). */

export function field(key: string, label: string, value: string | null, state: LabField['state'], extra: Partial<LabField> = {}): LabField {
  return { key, label, value, secret: false, required: false, state, ...extra };
}

export function secret(key: string, label: string, state: LabField['state'], required = true): LabField {
  return { key, label, value: null, secret: true, required, state };
}

export function directory(status: LabSystem['status'] = 'ready'): LabSystem {
  return {
    id: 'ldap',
    kind: 'ldap',
    name: 'eDirectory',
    usedByScenarios: ['create-user.yaml'],
    fields: [
      field('label', 'Label', null, 'not set'),
      field('url', 'URL', 'ldaps://edir.lab:636', 'set', { required: true }),
      field('base-dn', 'Base DN', 'o=data', 'application.yml'),
      field('user-dn', 'Bind DN', 'cn=admin,o=system', 'environment'),
      secret('password', 'Password', 'set'),
      field('type', 'Type (active-directory, or empty for LDAP)', null, 'not set'),
    ],
    status,
    lastTest: null,
  };
}

/** The login fields of a REST target (ITF-78): key, label, secret. */
const LOGIN_FIELDS: [string, string, boolean][] = [
  ['login.path', 'Login path', false],
  ['login.username', 'Login username', false],
  ['login.password', 'Login password', true],
  ['login.username-field', 'Login body: username field', false],
  ['login.password-field', 'Login body: password field', false],
  ['login.token-from', 'Token from (header:<name> or body:<path>)', false],
  ['login.token-prefix', 'Token prefix', false],
  ['login.relogin-on', 'Log in again on (statuses)', false],
];

export function rest(status: LabSystem['status'] = 'untested'): LabSystem {
  return {
    id: 'rest:idm',
    kind: 'rest',
    name: 'IdM REST',
    usedByScenarios: ['create-user.yaml'],
    fields: [
      field('label', 'Label', null, 'not set'),
      field('base-url', 'Base URL', 'https://idm.lab/api', 'set', { required: true }),
      field('username', 'Username', null, 'not set'),
      secret('password', 'Password', 'not set', false),
      field('use-oauth', 'Use OAuth', null, 'not set'),
      field('oauth-client-name', 'OAuth client', null, 'not set'),
      field('client-id', 'Client ID', null, 'not set'),
      secret('client-secret', 'Client secret', 'not set', false),
      field('token-uri', 'Token URL', null, 'not set'),
      field('scope', 'Scope', null, 'not set'),
      ...LOGIN_FIELDS.map(([key, label, isSecret]) => (isSecret ? secret(key, label, 'not set', false) : field(key, label, null, 'not set'))),
    ],
    status,
    lastTest: null,
  };
}

/** A folder for the file steps whose path is not set yet; nothing in it is secret. */
export function hrOutFolder(status: LabSystem['status'] = 'missing'): LabSystem {
  return {
    id: 'folder:hr-out',
    kind: 'folder',
    name: 'Folder hr-out',
    usedByScenarios: ['hr-sync.yaml'],
    fields: [
      field('label', 'Label', null, 'not set'),
      field('path', 'Path', null, 'not set', { required: true }),
      field('access', 'Access (read, write or read-write)', null, 'not set'),
      field('delimiter', 'Delimiter', null, 'not set'),
      field('quote', 'Quote character', null, 'not set'),
      field('encoding', 'Encoding', null, 'not set'),
      field('line-ending', 'Line ending (CRLF or LF)', null, 'not set'),
      field('header', 'Header row (true or false)', null, 'not set'),
      field('temp-suffix', 'Temporary suffix', null, 'not set'),
      field('clock-skew', 'Clock skew', null, 'not set'),
    ],
    status,
    lastTest: null,
  };
}

export function hrDatabase(status: LabSystem['status'] = 'missing'): LabSystem {
  return {
    id: 'database:hr',
    kind: 'database',
    name: 'HR database',
    usedByScenarios: ['hr-sync.yaml'],
    fields: [
      field('label', 'Label', null, 'not set'),
      field('jdbc-url', 'JDBC URL', 'jdbc:postgresql://hr.lab/hr', 'set', { required: true }),
      field('username', 'Username', 'hr_reader', 'set'),
      secret('password', 'Password', status === 'missing' ? 'not set' : 'set'),
      field('driver-class-name', 'Driver class', null, 'not set'),
    ],
    status,
    lastTest: null,
  };
}

/** The reported setup: example.yaml has steps without directory:, two directories, no default. */
export function defaultDirectoryNeeded(extra: Partial<DefaultDirectory> = {}): DefaultDirectory {
  return { usedByScenarios: ['example.yaml'], choices: ['ad', 'edirectory'], value: null, source: null, state: 'missing', ...extra };
}

/** A named directory (`directory:<name>`). */
export function namedDirectory(name: string, status: LabSystem['status'] = 'ready', usedByScenarios: string[] = []): LabSystem {
  return { ...directory(status), id: `directory:${name}`, name: `Directory ${name}`, usedByScenarios };
}

/** The registered command `java-version` (`command:java-version`), as GET /api/lab shows it. */
export function javaCommand(approval: CommandInfo['approval'] = 'not-approved', usedByScenarios: string[] = ['java.yaml']): LabSystem {
  const registered = approval !== 'not-registered';
  return {
    id: 'command:java-version',
    kind: 'command',
    name: 'Command java-version',
    usedByScenarios,
    fields: [],
    status: approval === 'approved' ? 'ready' : 'missing',
    lastTest: null,
    deletion: { allowed: false, reason: 'command', files: [] },
    command: {
      executable: registered ? '/opt/java/bin/java' : null,
      args: registered ? ['-version', 'two words'] : null,
      params: registered ? { driver: '[a-z]+' } : null,
      env: registered ? ['CMD_TOKEN'] : null,
      workingDir: null,
      timeoutSeconds: registered ? 60 : null,
      maxOutputBytes: registered ? 65536 : null,
      exitCodes: registered ? [0] : null,
      encoding: null,
      approval,
      hash: registered ? 'a'.repeat(64) : null,
    },
  };
}

/** The host `idm-server` (`host:idm-server`), as GET /api/lab shows it; two commands run on it. */
export function idmHost(approval: HostInfo['approval'] = 'not-approved', extra: Partial<HostInfo> = {}): LabSystem {
  return {
    id: 'host:idm-server',
    kind: 'host',
    name: 'Host idm-server',
    usedByScenarios: [],
    fields: [
      field('label', 'Label', null, 'not set'),
      field('address', 'Address', 'idm.lab.example.org', 'set', { required: true }),
      field('port', 'Port', null, 'not set'),
      field('user', 'User', 'idmtest', 'set', { required: true }),
      field('host-key', 'Host key (as ssh-keyscan prints it)', 'ssh-ed25519 AAAAC3Nza fixture', 'set', { required: true }),
      secret('password', 'Password', 'set', false),
      field('private-key-file', 'Private key file', null, 'not set'),
      secret('private-key-passphrase', 'Key passphrase', 'not set', false),
    ],
    status: approval === 'approved' ? 'untested' : 'untested',
    lastTest: null,
    deletion: { allowed: false, reason: 'referenced', files: ['start', 'state'] },
    host: {
      approval,
      hash: 'b'.repeat(64),
      address: 'idm.lab.example.org',
      port: 22,
      user: 'idmtest',
      keyType: 'ssh-ed25519',
      fingerprint: 'SHA256:qEJXrtUDM2Tp1vROnkyqBu+6e/X+wQbrJv/AipOJygU',
      credential: 'password ${IDM_SSH_PASSWORD}',
      commands: ['start', 'state'],
      commandsNeedingApproval: 2,
      problem: null,
      ...extra,
    },
  };
}

/** A template field as the server sends it (LabSettings.templates): no value, not set. */
function templateField(key: string, label: string, secret: boolean, required: boolean): LabField {
  return { key, label, value: null, secret, required, state: 'not set' };
}

/**
 * The "+ add" templates as `GET /api/lab` sends them, with the server's English labels. Test data
 * only: the real lists live in LabSettings (its FieldSpec lists), which serves them.
 */
export const TEMPLATES: Record<LabKind, LabField[]> = {
  ldap: [
    templateField('label', 'Label', false, false),
    templateField('url', 'URL', false, true),
    templateField('base-dn', 'Base DN', false, false),
    templateField('user-dn', 'Bind DN', false, false),
    templateField('password', 'Password', true, false),
    templateField('type', 'Type (active-directory, or empty for LDAP)', false, false),
  ],
  database: [
    templateField('label', 'Label', false, false),
    templateField('jdbc-url', 'JDBC URL', false, true),
    templateField('username', 'Username', false, false),
    templateField('password', 'Password', true, false),
    templateField('driver-class-name', 'Driver class', false, false),
  ],
  rest: [
    templateField('label', 'Label', false, false),
    templateField('base-url', 'Base URL', false, true),
    templateField('username', 'Username', false, false),
    templateField('password', 'Password', true, false),
    templateField('use-oauth', 'Use OAuth', false, false),
    templateField('oauth-client-name', 'OAuth client', false, false),
    templateField('client-id', 'Client ID', false, false),
    templateField('client-secret', 'Client secret', true, false),
    templateField('token-uri', 'Token URL', false, false),
    templateField('scope', 'Scope', false, false),
    ...LOGIN_FIELDS.map(([key, label, isSecret]) => templateField(key, label, isSecret, false)),
  ],
  soap: [
    templateField('label', 'Label', false, false),
    templateField('url', 'Role service URL', false, true),
    templateField('resource-url', 'Resource service URL', false, false),
    templateField('username', 'Username', false, false),
    templateField('password', 'Password', true, false),
  ],
  folder: [
    templateField('label', 'Label', false, false),
    templateField('path', 'Path', false, true),
    templateField('access', 'Access (read, write or read-write)', false, false),
    templateField('delimiter', 'Delimiter', false, false),
    templateField('quote', 'Quote character', false, false),
    templateField('encoding', 'Encoding', false, false),
    templateField('line-ending', 'Line ending (CRLF or LF)', false, false),
    templateField('header', 'Header row (true or false)', false, false),
    templateField('temp-suffix', 'Temporary suffix', false, false),
    templateField('clock-skew', 'Clock skew', false, false),
  ],
  host: [
    templateField('label', 'Label', false, false),
    templateField('address', 'Address', false, true),
    templateField('port', 'Port', false, false),
    templateField('user', 'User', false, true),
    templateField('host-key', 'Host key (as ssh-keyscan prints it)', false, true),
    templateField('password', 'Password', true, false),
    templateField('private-key-file', 'Private key file', false, false),
    templateField('private-key-passphrase', 'Key passphrase', true, false),
  ],
  key: [
    templateField('key', 'Key (Base64)', true, true),
    templateField('nonce-length', 'Nonce length (bytes)', false, false),
    templateField('tag-length', 'Tag length (bits)', false, false),
  ],
};

/** A lab view as a test writes it: the templates are filled in (TEMPLATES) unless it gives its own. */
export type LabViewInput = Omit<LabView, 'templates'> & Partial<Pick<LabView, 'templates'>>;

/** Every lab view the server answers carries the templates; a test that gives none gets TEMPLATES. */
function withTemplates(answer: Answer): Answer {
  const body = answer.body as { systems?: unknown; templates?: unknown } | undefined;
  if (body && typeof body === 'object' && Array.isArray(body.systems) && body.templates === undefined) {
    return { ...answer, body: { ...body, templates: TEMPLATES } };
  }
  return answer;
}

export interface LabRoutesOptions {
  /** The view per profile (a function: computed per request). */
  views: Record<string, LabViewInput | (() => LabViewInput)>;
  /** What a save answers: the new view, or an error; default the profile's view as it is. */
  onSave?: (profile: string, body: unknown) => Answer;
  onTest?: (body: unknown) => TestResult | Answer;
  /** What `PUT /api/lab/default-directory` answers; default the profile's view as it is. */
  onSaveDefault?: (profile: string, body: unknown) => Answer;
  onDelete?: (profile: string, systemId: string) => Answer;
  /** What `POST /api/lab/commands/approve` answers; default the profile's view as it is. */
  onApprove?: (profile: string, body: unknown) => Answer;
  /** What `POST /api/lab/hosts/approve` answers; default the profile's view as it is. */
  onApproveHost?: (profile: string, body: unknown) => Answer;
}

function profileOf(url: string) {
  return new URL(url, 'http://127.0.0.1').searchParams.get('profile') ?? '';
}

export function labRoutes({ views, onSave, onTest, onSaveDefault, onDelete, onApprove, onApproveHost }: LabRoutesOptions) {
  const view = (profile: string): Answer => {
    const found = views[profile];
    if (!found) {
      return { status: 400, body: { key: 'runner.ui.lab.badProfile', message: `no profile ${profile}` } };
    }
    return { body: typeof found === 'function' ? found() : found };
  };
  return {
    'GET /api/lab': (request: { url: string }) => withTemplates(view(profileOf(request.url))),
    'PUT /api/lab': (request: { url: string; body: unknown }) =>
      withTemplates(onSave ? onSave(profileOf(request.url), request.body) : view(profileOf(request.url))),
    'PUT /api/lab/default-directory': (request: { url: string; body: unknown }) =>
      withTemplates(onSaveDefault ? onSaveDefault(profileOf(request.url), request.body) : view(profileOf(request.url))),
    'POST /api/lab/test': (request: { body: unknown }) => {
      const answer = onTest ? onTest(request.body) : { ok: true, message: 'Connected · bind OK', millis: 112 };
      return 'ok' in answer ? { body: answer } : answer;
    },
    'POST /api/lab/commands/approve': (request: { url: string; body: unknown }) =>
      withTemplates(onApprove ? onApprove(profileOf(request.url), request.body) : view(profileOf(request.url))),
    'POST /api/lab/hosts/approve': (request: { url: string; body: unknown }) =>
      withTemplates(onApproveHost ? onApproveHost(profileOf(request.url), request.body) : view(profileOf(request.url))),
    'DELETE /api/lab': (request: { url: string }) =>
      withTemplates(onDelete ? onDelete(profileOf(request.url), new URL(request.url, 'http://127.0.0.1').searchParams.get('systemId') ?? '')
        : view(profileOf(request.url))),
  };
}
