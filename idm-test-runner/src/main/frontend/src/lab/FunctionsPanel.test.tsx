import { afterEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Workbench } from '../workbench/Workbench';
import { setLanguage } from '../i18n';
import type { Answer } from '../test/fakeServer';
import { WORKSPACE, workbenchServer } from '../test/workbenchServer';
import { directory, labRoutes } from '../test/labServer';
import type { FunctionsView } from './types';

vi.mock('../workbench/monaco/CodeEditor', async () => ({ default: (await import('../test/fakeCodeEditor')).FakeCodeEditor }));
vi.mock('../workbench/monaco/DiffView', async () => ({ default: (await import('../test/fakeCodeEditor')).FakeDiffView }));

const HASH = 'c0ffee'.repeat(10) + 'beef';
const FILES = {
  'scenarios/a.yaml': 'name: A\n',
  'functions/naming.js': 'function loginName(a, b) { return a + b; }\n',
  'functions/lib/acme-idgen.jar': 'PK',
  'functions/lib/helper.js': 'function helper() { return 1; }\n',
};

function library(extra: Partial<FunctionsView> = {}): FunctionsView {
  return {
    files: [{ name: 'hr/ids.js', size: 120 }, { name: 'naming.js', size: 43 }],
    jars: [{ name: 'acme-idgen.jar', size: 2048 }],
    javaClasses: ['java.util.*', 'com.acme.idgen.IdGenerator'],
    settings: { idgenPassword: '${IDGEN_PASSWORD}', idgenUrl: 'https://idgen.example.test', adminPassword: '***' },
    hash: HASH,
    approved: false,
    abandoned: null,
    ...extra,
  };
}

function start(read: () => Answer, approve?: (body: unknown) => Answer, files: Record<string, string> = FILES) {
  return workbenchServer({
    files,
    routes: {
      ...labRoutes({ views: { lab: { systems: [directory('ready')] } } }),
      'GET /api/functions': () => read(),
      'POST /api/functions/approve': (request) => (approve ? approve(request.body) : { status: 500 }),
    },
  });
}

async function openFunctions() {
  render(<Workbench workspace={WORKSPACE} lockWait={10} />);
  const chip = await screen.findByRole('button', { name: /^Lab[: ]/ });
  await waitFor(() => expect(chip).not.toHaveTextContent('checking'));
  await userEvent.click(chip);
  const panel = await screen.findByRole('dialog', { name: /Lab connection/ });
  await userEvent.click(await within(panel).findByRole('tab', { name: /Functions/ }));
  return within(panel).getByRole('tabpanel', { name: 'Functions' });
}

const reads = (server: ReturnType<typeof start>) => server.sent.filter((r) => r.method === 'GET' && r.url.startsWith('/api/functions'));
const approvals = (server: ReturnType<typeof start>) => server.sent.filter((r) => r.url.startsWith('/api/functions/approve'));

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  setLanguage('en', false);
});

describe('Functions panel', () => {
  it('shows the files, JARs, allow-list, settings as written and the hash, for the profile and workspace', async () => {
    const server = start(() => ({ body: library() }));
    const form = await openFunctions();
    await waitFor(() => expect(form).toHaveTextContent(HASH));
    expect(form).toHaveTextContent('Not approved on this machine');
    expect(form).toHaveTextContent('hr/ids.js 120 bytes');
    expect(form).toHaveTextContent('naming.js 43 bytes');
    expect(form).toHaveTextContent('acme-idgen.jar 2048 bytes');
    expect(form).toHaveTextContent('java.util.*, com.acme.idgen.IdGenerator');
    expect(form).toHaveTextContent('idgenPassword${IDGEN_PASSWORD}');
    expect(form).toHaveTextContent('idgenUrlhttps://idgen.example.test');
    expect(form).toHaveTextContent('adminPassword***');
    expect(within(form).queryByRole('textbox')).not.toBeInTheDocument();
    expect(reads(server)[0].url).toBe('/api/functions?profile=lab');
    expect(reads(server)[0].headers['x-idmtest-workspace']).toBe(encodeURIComponent(WORKSPACE.path));
  });

  it('Approve on this machine posts exactly the hash shown, and then shows it approved', async () => {
    let approved = false;
    const server = start(
      () => ({ body: library({ approved }) }),
      () => {
        approved = true;
        return { body: library({ approved: true }) };
      },
    );
    const form = await openFunctions();
    await userEvent.click(await within(form).findByRole('button', { name: 'Approve on this machine' }));
    await waitFor(() => expect(approvals(server)).toHaveLength(1));
    expect(approvals(server)[0].url).toBe('/api/functions/approve?profile=lab');
    expect(approvals(server)[0].body).toEqual({ hash: HASH });
    await waitFor(() => expect(form).toHaveTextContent('Approved on this machine'));
    expect(within(form).queryByRole('button', { name: 'Approve on this machine' })).not.toBeInTheDocument();
  });

  it('says why when the library changed since it was shown, and reads it again', async () => {
    const server = start(
      () => ({ body: library() }),
      () => ({ status: 409, body: { key: 'ui.functions.changed', message: 'The function library changed since the panel showed it' } }),
    );
    const form = await openFunctions();
    await within(form).findByRole('button', { name: 'Approve on this machine' });
    const before = reads(server).length;
    await userEvent.click(within(form).getByRole('button', { name: 'Approve on this machine' }));
    expect(await within(form).findByRole('alert')).toHaveTextContent('changed since the panel showed it');
    await waitFor(() => expect(reads(server).length).toBeGreaterThan(before));
  });

  it('clears a failed read once a later read succeeds', async () => {
    let failing = true;
    const server = start(() =>
      failing ? { status: 400, body: { key: 'runner.functions.badSettings', message: 'The function settings are broken' } } : { body: library() },
    );
    const form = await openFunctions();
    expect(await within(form).findByRole('alert')).toHaveTextContent('The function settings are broken');
    failing = false;
    const panel = screen.getByRole('dialog', { name: /Lab connection/ });
    const before = reads(server).length;
    await userEvent.click(within(panel).getByRole('tab', { name: /eDirectory/ }));
    await userEvent.click(within(panel).getByRole('tab', { name: /Functions/ }));
    await waitFor(() => expect(reads(server).length).toBeGreaterThan(before));
    await waitFor(() => expect(form).toHaveTextContent(HASH));
    expect(within(form).queryByRole('alert')).not.toBeInTheDocument();
  });

  it('warns about a call an earlier run left running, naming the function and the run', async () => {
    start(() => ({ body: library({ approved: true, abandoned: { function: 'nextEmployeeId', run: '20261215-101500-lab', since: '2026-12-15T10:16:00Z' } }) }));
    const form = await openFunctions();
    const warning = await within(form).findByRole('status', { name: 'Call still running' });
    expect(warning).toHaveTextContent('nextEmployeeId');
    expect(warning).toHaveTextContent('20261215-101500-lab');
  });

  it('a workspace without a functions folder has no Functions tab', async () => {
    const server = start(() => ({ body: library() }), undefined, { 'scenarios/a.yaml': 'name: A\n' });
    render(<Workbench workspace={WORKSPACE} lockWait={10} />);
    const chip = await screen.findByRole('button', { name: /^Lab[: ]/ });
    await waitFor(() => expect(chip).not.toHaveTextContent('checking'));
    await userEvent.click(chip);
    const panel = await screen.findByRole('dialog', { name: /Lab connection/ });
    await within(panel).findByRole('tab', { name: /eDirectory/ });
    expect(within(panel).queryByRole('tab', { name: /Functions/ })).not.toBeInTheDocument();
    expect(reads(server)).toHaveLength(0);
  });
});

describe('Function files in the tree', () => {
  it('opens a library file in the editor, and lists a JAR without opening it', async () => {
    const server = start(() => ({ body: library() }));
    render(<Workbench workspace={WORKSPACE} lockWait={10} />);
    await userEvent.click(await screen.findByRole('button', { name: 'functions' }));
    await userEvent.click(await screen.findByRole('button', { name: 'naming.js' }));
    await waitFor(() => expect((screen.getByLabelText('Edit functions/naming.js') as HTMLTextAreaElement).value).toContain('loginName'));
    await userEvent.click(screen.getByRole('button', { name: 'lib' }));
    const jar = await screen.findByRole('button', { name: /acme-idgen\.jar/ });
    expect(jar).toHaveAttribute('aria-disabled', 'true');
    await userEvent.click(jar);
    expect(server.sent.some((r) => r.url.includes('acme-idgen.jar'))).toBe(false);
    // a .js file in functions/lib/ is a library file: it opens
    await userEvent.click(screen.getByRole('button', { name: 'helper.js' }));
    await waitFor(() => expect((screen.getByLabelText('Edit functions/lib/helper.js') as HTMLTextAreaElement).value).toContain('helper'));
    await waitFor(() =>
      expect(server.sent.some((r) => r.url === '/api/validate' && (r.body as { path: string }).path === 'functions/lib/helper.js')).toBe(true),
    );
  });
});
