import { describe, expect, it } from 'vitest';
import { newSystemId, requiredForNew, restAuthOf, shownFor } from './fieldTemplates';
import type { LabField } from './types';

const field = (key: string, value: string | null, secret = false, state: LabField['state'] = 'not set'): LabField => ({
  key,
  label: key,
  value,
  secret,
  required: false,
  state,
});

describe('field templates (ITF-78)', () => {
  it('a login REST target needs its path, username and password', () => {
    expect([...requiredForNew('rest', () => '', 'login')]).toEqual(['base-url', 'login.path', 'login.username', 'login.password']);
    expect([...requiredForNew('rest', (key) => (key === 'login.path' ? '/auth' : ''))]).toContain('login.password');
  });

  it('an encryption key needs its key and is named key:<name>', () => {
    expect([...requiredForNew('key', () => '')]).toEqual(['key']);
    expect(newSystemId('key', 'usermgmt')).toBe('key:usermgmt');
  });

  it('a target reads as OAuth2, Login or basic from its settings', () => {
    const value = (f: LabField) => f.value ?? '';
    expect(restAuthOf([field('use-oauth', 'true'), field('login.path', '/x')], value)).toBe('oauth');
    expect(restAuthOf([field('use-oauth', null), field('login.path', '/auth')], value)).toBe('login');
    // a saved login password alone is left over from a switch to basic: not a login target
    expect(restAuthOf([field('use-oauth', null), field('login.password', null, true, 'set')], value)).toBe('basic');
    expect(restAuthOf([field('use-oauth', 'false'), field('username', 'svc')], value)).toBe('basic');
  });

  it('only the chosen kind of authentication shows its fields', () => {
    expect(shownFor('login.token-from', 'login')).toBe(true);
    expect(shownFor('login.token-from', 'basic')).toBe(false);
    expect(shownFor('username', 'login')).toBe(false);
    expect(shownFor('client-id', 'oauth')).toBe(true);
    expect(shownFor('base-url', 'login')).toBe(true);
  });
});
