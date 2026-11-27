import { describe, expect, it } from 'vitest';
import { evidenceText } from './FindingPanel';
import type { LdapEvidence } from './types';

describe('LDAP evidence text', () => {
  const read: LdapEvidence = { kind: 'ldap', directory: null, dn: 'cn=jdoe,ou=users', operation: 'read', attributes: {}, present: null, find: null };

  it('shows the dn as before when the step gave one', () => {
    expect(evidenceText(read)).toBe('read cn=jdoe,ou=users');
  });

  it('shows the search that found the entry', () => {
    expect(evidenceText({ ...read, find: 'sAMAccountName=jdoe' })).toBe('read cn=jdoe,ou=users · found by sAMAccountName=jdoe');
  });

  it('shows the search alone when nothing matched', () => {
    expect(evidenceText({ ...read, dn: null, operation: 'find', present: false, find: 'uid=nobody' }))
      .toBe('find · found by uid=nobody · (no entry)');
  });
});
