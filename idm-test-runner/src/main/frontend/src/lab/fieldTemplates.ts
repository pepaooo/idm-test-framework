import type { LabField, LabKind } from './types';

/**
 * The fields a new system needs as values are typed. This mirrors LabSettings.required, which also
 * decides the template's markers for an empty form; the server checks again on save. Its URL; with
 * a user (bind DN, username), the password; with Use OAuth on, the OAuth client, its id, secret and
 * token URL instead. SOAP needs the role service URL (the resource service URL only once a scenario
 * uses resources, which a new system has none of).
 */
export function requiredForNew(kind: LabKind, valueOf: (key: string) => string): Set<string> {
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
      if (valueOf('use-oauth').trim().toLowerCase() === 'true') {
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
  }
  return required;
}

/**
 * The form of a new system of `kind`: the server's template for it (LabView.templates), with the
 * required markers for `valueOf`, the plain values typed so far.
 */
export function templateFields(template: LabField[], kind: LabKind, valueOf: (key: string) => string = () => ''): LabField[] {
  const required = requiredForNew(kind, valueOf);
  return template.map((field) => ({ ...field, required: required.has(field.key) }));
}

/** The REST fields that belong to its OAuth client: shown only while "Use OAuth" is on. */
export const OAUTH_KEYS = new Set(['oauth-client-name', 'client-id', 'client-secret', 'token-uri', 'scope']);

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
  }
}
