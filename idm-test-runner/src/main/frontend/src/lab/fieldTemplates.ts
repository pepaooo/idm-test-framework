import type { LabField, LabKind } from './types';

/**
 * The fields a new system needs as values are typed. This mirrors LabSettings.required, which also
 * decides the template's markers for an empty form; the server checks again on save. Its URL; with
 * a user (bind DN, username), the password; with Use OAuth on, the OAuth client, its id, secret and
 * token URL instead. SOAP needs the role service URL (the resource service URL only once a scenario
 * uses resources, which a new system has none of).
 */
export function requiredForNew(kind: LabKind, valueOf: (key: string) => string, auth?: RestAuth): Set<string> {
  const filled = (key: string) => valueOf(key).trim() !== '';
  const required = new Set<string>();
  switch (kind) {
    case 'ldap':
      required.add('url');
      if (filled('user-dn')) required.add('password');
      break;
    case 'database':
      required.add('jdbc-url');
      if (filled('username')) required.add('password');
      break;
    case 'rest':
      required.add('base-url');
      if (auth === 'login' || (auth === undefined && [...LOGIN_KEYS].some((key) => key !== 'login.password' && filled(key)))) {
        ['login.path', 'login.username', 'login.password'].forEach((key) => required.add(key));
      } else if (valueOf('use-oauth').trim().toLowerCase() === 'true') {
        ['oauth-client-name', 'client-id', 'client-secret', 'token-uri'].forEach((key) => required.add(key));
      } else if (filled('username')) {
        required.add('password');
      }
      break;
    case 'soap':
      required.add('url');
      if (filled('username')) required.add('password');
      break;
    case 'folder':
      required.add('path');
      break;
    case 'host':
      ['address', 'user', 'host-key'].forEach((key) => required.add(key));
      break;
    case 'key':
      required.add('key');
      break;
  }
  return required;
}

/**
 * The form of a new system of `kind`: the server's template for it (LabView.templates), with the
 * required markers for `valueOf`, the plain values typed so far.
 */
export function templateFields(
  template: LabField[],
  kind: LabKind,
  valueOf: (key: string) => string = () => '',
  auth?: RestAuth,
): LabField[] {
  const required = requiredForNew(kind, valueOf, auth);
  return template.map((field) => ({ ...field, required: required.has(field.key) }));
}

/** The REST fields that belong to its OAuth client: shown only while "Use OAuth" is on. */
export const OAUTH_KEYS = new Set(['oauth-client-name', 'client-id', 'client-secret', 'token-uri', 'scope']);

/** The REST fields of its login block (ITF-78): shown only while Authentication is Login. */
export const LOGIN_KEYS = new Set([
  'login.path',
  'login.username',
  'login.password',
  'login.username-field',
  'login.password-field',
  'login.token-from',
  'login.token-prefix',
  'login.relogin-on',
]);

/** The REST fields of basic authentication: shown only while Authentication is Username and password. */
export const BASIC_KEYS = new Set(['username', 'password']);

/** How a REST target authenticates, as its Authentication select shows it. */
export const REST_AUTHS = ['basic', 'oauth', 'login'] as const;
export type RestAuth = (typeof REST_AUTHS)[number];

/**
 * The authentication a REST target's settings give it: OAuth2 when Use OAuth is on, Login when any
 * plain login setting has a value, otherwise username and password (or none). A saved login password
 * alone is left over from a switch away from Login, as the runner reads it (activeLogin).
 */
export function restAuthOf(fields: LabField[], current: (field: LabField) => string): RestAuth {
  const useOauth = fields.find((field) => field.key === 'use-oauth');
  if (useOauth && current(useOauth).trim().toLowerCase() === 'true') return 'oauth';
  return fields.some((field) => LOGIN_KEYS.has(field.key) && !field.secret && current(field).trim() !== '') ? 'login' : 'basic';
}

/** Whether a REST field belongs on the form while Authentication is `auth`; use-oauth is the select itself. */
export function shownFor(key: string, auth: RestAuth): boolean {
  if (OAUTH_KEYS.has(key)) return auth === 'oauth';
  if (LOGIN_KEYS.has(key)) return auth === 'login';
  if (BASIC_KEYS.has(key)) return auth === 'basic';
  return true;
}

/**
 * A folder's access, as the runner reads it (FolderAccess): the choices of its select. The empty value
 * leaves it unset, which the runner reads as `read`.
 */
export const FOLDER_ACCESS = ['read', 'write', 'read-write'] as const;

/**
 * A directory's type, as the runner reads it (DirectoryType, ITF-33): the choices of its select. The
 * empty value leaves it plain LDAP.
 */
export const DIRECTORY_TYPES = ['active-directory'] as const;

/** Names the server accepts in a system id (LabSettings.NAME). */
export const SYSTEM_NAME = /^[A-Za-z0-9_-]+$/;

/** The id of a new system of `kind` named `name` (the default directory and SOAP have no name). */
export function newSystemId(kind: LabKind, name: string): string {
  switch (kind) {
    case 'ldap':
      return name === '' ? 'ldap' : `directory:${name}`;
    case 'database':
      return `database:${name}`;
    case 'rest':
      return `rest:${name}`;
    case 'soap':
      return 'soap';
    case 'folder':
      return `folder:${name}`;
    case 'host':
      return `host:${name}`;
    case 'key':
      return `key:${name}`;
  }
}
