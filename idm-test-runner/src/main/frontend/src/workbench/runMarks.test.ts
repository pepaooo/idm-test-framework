import { describe, expect, it } from 'vitest';
import { runMarks } from './runMarks';

describe('runMarks', () => {
  it('marks a single-test file by its path', () => {
    expect(runMarks([{ name: 'a.yaml', state: 'running' }, { name: 'b.yaml', state: 'passed' }])).toEqual(
      new Map([['scenarios/a.yaml', 'running']]),
    );
  });

  it('marks each test case and its group file; running wins over waiting on the file', () => {
    const marks = runMarks([
      { name: 'g.yaml#create', state: 'passed' },
      { name: 'g.yaml#modify', state: 'running' },
      { name: 'g.yaml#delete', state: 'waiting' },
      { name: 'h.yaml#one', state: 'waiting' },
    ]);
    expect(marks.get('scenarios/g.yaml')).toBe('running');
    expect(marks.get('scenarios/g.yaml#modify')).toBe('running');
    expect(marks.get('scenarios/g.yaml#delete')).toBe('waiting');
    expect(marks.has('scenarios/g.yaml#create')).toBe(false);
    expect(marks.get('scenarios/h.yaml')).toBe('waiting');
  });

  it('a running case after a waiting one still marks the file running', () => {
    const marks = runMarks([
      { name: 'g.yaml#a', state: 'waiting' },
      { name: 'g.yaml#b', state: 'running' },
    ]);
    expect(marks.get('scenarios/g.yaml')).toBe('running');
  });
});
