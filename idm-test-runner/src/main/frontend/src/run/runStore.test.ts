import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api } from '../api/client';
import { RunStore } from './runStore';
import { keyFile, keyLabel, resultKey, resultLabel, scenarioPath, testPath, type ScenarioResult } from './types';

function result(sourceName: string, testCase?: string): ScenarioResult {
  return {
    name: testCase ?? sourceName,
    sourceName,
    ...(testCase ? { group: 'g', testCase } : {}),
    success: true,
    durationMillis: 10,
    steps: [],
    cleanup: [],
    failureDetail: null,
    description: null,
  };
}

describe('test keys', () => {
  it('keys and labels a single test by its file and a test case by file and case', () => {
    expect(resultKey(result('a/app.yaml'))).toBe('a/app.yaml');
    expect(resultKey(result('a/app.yaml', 'create'))).toBe('a/app.yaml#create');
    expect(resultLabel(result('a/app.yaml'))).toBe('a/app.yaml');
    expect(resultLabel(result('a/app.yaml', 'create'))).toBe('a/app.yaml › create');
    expect(keyLabel('a/app.yaml#create')).toBe('a/app.yaml › create');
  });

  it('maps a key to the file path, dropping the case', () => {
    expect(scenarioPath('a/app.yaml#modify - department')).toBe('scenarios/a/app.yaml');
    expect(scenarioPath('a/app.yaml')).toBe('scenarios/a/app.yaml');
    expect(keyFile('a/app.yaml#x')).toBe('a/app.yaml');
    expect(keyFile('a#b/app.yaml#create')).toBe('a#b/app.yaml');
    expect(scenarioPath('a#b/app.yaml#create')).toBe('scenarios/a#b/app.yaml');
    expect(keyLabel('a#b/app.yaml#create')).toBe('a#b/app.yaml › create');
    expect(testPath('a/app.yaml#x')).toBe('scenarios/a/app.yaml#x');
  });
});

describe('RunStore with test cases', () => {
  let emit: (name: string, data: unknown) => void;

  beforeEach(() => {
    vi.stubGlobal('EventSource', class {});
    vi.spyOn(api, 'events').mockImplementation((_path, onEvent) => {
      emit = onEvent;
      return () => undefined;
    });
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('keeps one row per test key, so two files with a case of the same name stay apart', () => {
    const store = new RunStore();
    store.connect();
    emit('runStarted', { runId: 'r', scenarios: ['a/app.yaml#create', 'b/app.yaml#create'], locale: 'en' });
    expect(store.getState().scenarios.map((s) => s.name)).toEqual(['a/app.yaml#create', 'b/app.yaml#create']);
    emit('scenarioStarted', { name: 'b/app.yaml#create' });
    expect(store.getState().scenarios.map((s) => s.state)).toEqual(['waiting', 'running']);
    emit('scenarioFinished', { result: result('b/app.yaml', 'create'), failureLine: null });
    expect(store.getState().scenarios.map((s) => s.state)).toEqual(['waiting', 'passed']);
    expect(store.getState().scenarios).toHaveLength(2);
  });

  it('tells the workbench the file of a started test case', () => {
    const scenarioStarted = vi.fn();
    const store = new RunStore({ scenarioStarted });
    store.connect();
    emit('runStarted', { runId: 'r', scenarios: ['a/app.yaml#create'], locale: 'en' });
    emit('scenarioStarted', { name: 'a/app.yaml#create' });
    expect(scenarioStarted).toHaveBeenCalledWith('scenarios/a/app.yaml');
  });

  it('asks for a test case with its test key', async () => {
    const post = vi.spyOn(api, 'post').mockResolvedValue({ runId: 'r' });
    const store = new RunStore();
    await store.start({ kind: 'scenario', path: 'scenarios/g.yaml#modify - department' }, 'lab', 'en');
    expect(post).toHaveBeenCalledWith('/api/runs', expect.objectContaining({ scenarios: ['scenarios/g.yaml#modify - department'] }));
  });
});
