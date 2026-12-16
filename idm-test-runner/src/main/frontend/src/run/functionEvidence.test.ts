import { describe, expect, it } from 'vitest';
import { evidenceText } from './FindingPanel';
import { fieldCallsText } from './functionEvidence';
import type { FunctionEvidence } from './types';

const called: FunctionEvidence = {
  kind: 'function',
  function: 'nextEmployeeId',
  file: 'hr/ids.js',
  field: null,
  expression: null,
  args: ['E', 'Doe', '***'],
  result: 'E-0042',
  log: 'asked idgen\ngot 42\n',
  durationMillis: 1200,
  timedOut: false,
  error: null,
  location: null,
  libraryHash: 'a'.repeat(64),
};

describe('Function evidence', () => {
  it('reads as the function, its file and time, then the arguments, the result and what it logged', () => {
    expect(evidenceText(called).split('\n')).toEqual([
      'nextEmployeeId · hr/ids.js · 1.2 s',
      'args: ["E","Doe","***"]',
      'result: "E-0042"',
      'log:',
      'asked idgen',
      'got 42',
    ]);
  });

  it('says when it failed, with the file and line, and when it timed out', () => {
    const failed = { ...called, result: null, log: null, error: 'TypeError: x is undefined', location: 'functions/hr/ids.js:3' };
    expect(evidenceText(failed).split('\n')).toEqual([
      'nextEmployeeId · hr/ids.js · 1.2 s · failed',
      'args: ["E","Doe","***"]',
      'error: TypeError: x is undefined',
      'at functions/hr/ids.js:3',
    ]);
    expect(evidenceText({ ...called, timedOut: true, durationMillis: 60000, result: null, log: '' }).split('\n')[0])
      .toBe('nextEmployeeId · hr/ids.js · timed out after 60 s');
  });

  it('a call without arguments or a known file leaves them out', () => {
    expect(evidenceText({ ...called, file: null, args: [], log: null }).split('\n')).toEqual([
      'nextEmployeeId · 1.2 s',
      'result: "E-0042"',
    ]);
  });

  it('a call from an action field reads as the field ← the expression as written, then the call', () => {
    const inField: FunctionEvidence = {
      ...called,
      field: 'dn',
      expression: "js:{ 'cn=' + nextEmployeeId('E', lastName) + ',ou=users,o=lab' }",
      args: ['E', 'Doe'],
      log: null,
    };
    expect(fieldCallsText([inField, { ...inField, field: 'set: employeeId', expression: "js:{ nextEmployeeId('E', 'X') }" }]).split('\n')).toEqual([
      "dn ← js:{ 'cn=' + nextEmployeeId('E', lastName) + ',ou=users,o=lab' }",
      '  nextEmployeeId · hr/ids.js · 1.2 s',
      '  args: ["E","Doe"]',
      '  result: "E-0042"',
      "set: employeeId ← js:{ nextEmployeeId('E', 'X') }",
      '  nextEmployeeId · hr/ids.js · 1.2 s',
      '  args: ["E","Doe"]',
      '  result: "E-0042"',
    ]);
    expect(fieldCallsText([])).toBe('');
    expect(fieldCallsText(undefined)).toBe('');
  });
});
