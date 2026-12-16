import { useEffect, useId, useRef, useState, type DragEvent } from 'react';
import { api, ApiProblem, withQuery } from '../api/client';
import { Badge, type BadgeStatus } from '../components/Badge';
import { t } from '../i18n';
import { DeleteDialog } from './DeleteDialog';
import { NewScenarioDialog } from './NewScenarioDialog';
import { scenarioTemplate } from './scenarioTemplate';
import type { DeletePrep } from './store';
import type { TreeNode } from './types';
import { WorkspaceIcon } from './WorkspaceIcon';

const RESULT_BADGE: Record<'passed' | 'finding' | 'setup', BadgeStatus> = {
  passed: 'ok',
  finding: 'finding',
  setup: 'error',
};

interface Props {
  tree: TreeNode | null;
  active: string | null;
  dirty: ReadonlySet<string>;
  readOnly: boolean;
  onCollapse?(): void;
  /** Open and focus this root folder after a shortcut expands the Workspace rail. */
  revealFolder?: 'config' | 'scenarios' | null;
  /** The folder selected for Run folder (workspace-relative), marked as the selected row. */
  selectedFolder?: string | null;
  /** The scenarios of the current run still to finish, by workspace-relative path. */
  runStates?: ReadonlyMap<string, 'running' | 'waiting'>;
  /** The registered commands each scenario runs, by its name under scenarios/ (a ⚙ marker on its row). */
  commands?: ReadonlyMap<string, readonly string[]>;
  onOpen(path: string): void;
  /** Runs one test case of a group file, by its test key (`scenarios/<path>#<case name>`). */
  onRunCase?(key: string): void;
  /** A folder row was clicked (it also folds or unfolds). */
  onSelectFolder?(path: string): void;
  onAdded(added: string[]): void;
  /** Where New scenario creates the file (workspace-relative, scenarios/ or below it). */
  newFolder?: string;
  /** The text the editor shows for an open file (unsaved edits included); undefined when it is not open. */
  textOf?(path: string): string | undefined;
  /** New scenario or Duplicate created this file. */
  onCreated?(path: string): void;
  /**
   * Deletes a scenario (after the user confirmed): resolves to null when done, else to the reason it
   * was refused. Scenario rows offer Delete only when this is given.
   */
  onDelete?(path: string, version: string | null): Promise<string | null>;
  /**
   * Asked when the delete dialog opens: the version to delete a file not open here at (null: the
   * open tab's), and whether a draft of it is stored (said as unsaved edits).
   */
  prepareDelete?(path: string): Promise<DeletePrep>;
}

/** What the name dialog is for: a new scenario, or a copy of `source`. */
type Creating = { kind: 'new' } | { kind: 'duplicate'; source: string };

const folderOf = (path: string) => path.slice(0, path.lastIndexOf('/'));
const nameOf = (path: string) => path.slice(path.lastIndexOf('/') + 1);
/** `a.yaml` → `a-copy.yaml`, keeping the extension. */
const copyName = (name: string) => name.replace(/(\.ya?ml)?$/, (ext) => `-copy${ext}`);

const NO_RUN: ReadonlyMap<string, 'running' | 'waiting'> = new Map();
const NO_COMMANDS: ReadonlyMap<string, readonly string[]> = new Map();

const isYaml = (name: string) => /\.ya?ml$/i.test(name);

/** Folders under scenarios/ start unfolded; the others (config/, reports/…) folded. */
const startsOpen = (path: string) => path === 'scenarios' || path.startsWith('scenarios/');

/**
 * The workspace's files (spec §4.3): scenario badges for the last run, ● for unsaved files,
 * secrets.env locked and never opened, a JAR of functions/lib/ listed but not opened. "Add files"
 * and dropping .yaml/.yml files on the tree copy them into scenarios/ through `POST /api/files/add`.
 * "New scenario" (in `newFolder`, from the template) and Duplicate on a scenario row (in its folder,
 * copying what the editor shows) create a file through `POST /api/files/new`, which never overwrites
 * one. Delete on a scenario row asks first ({@link DeleteDialog}) and then calls `onDelete`.
 */
export function FileTree({
  tree,
  active,
  dirty,
  readOnly,
  onCollapse,
  revealFolder = null,
  selectedFolder = null,
  runStates = NO_RUN,
  commands = NO_COMMANDS,
  onOpen,
  onRunCase,
  onSelectFolder,
  onAdded,
  newFolder = 'scenarios',
  textOf = () => undefined,
  onCreated = () => undefined,
  onDelete,
  prepareDelete = async () => ({ version: null, hasDraft: false }),
}: Props) {
  const [toggled, setToggled] = useState<ReadonlySet<string>>(new Set());
  // the group files unfolded to show their test cases
  const [unfolded, setUnfolded] = useState<ReadonlySet<string>>(new Set());
  const folderButtons = useRef(new Map<string, HTMLButtonElement>());
  const [messages, setMessages] = useState<{ text: string; problem: boolean }[]>([]);
  const [dropping, setDropping] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const [creating, setCreating] = useState<Creating | null>(null);
  // the scenario the delete dialog asks about
  const [deleting, setDeleting] = useState<string | null>(null);
  // what the delete dialog learnt when it opened (the version of a closed file, a stored draft)
  const prep = useRef<Promise<DeletePrep> | null>(null);
  const [hasDraft, setHasDraft] = useState(false);
  // the button that opened the name dialog: it gets the focus back when the dialog closes
  const opener = useRef<HTMLButtonElement | null>(null);
  // a create of the name dialog is on its way
  const sending = useRef(false);
  // the selected folder's description: it is the folder Run folder runs (the active file is current too)
  const runFolderNote = useId();

  const isOpen = (path: string) => startsOpen(path) !== toggled.has(path);
  useEffect(() => {
    if (!revealFolder) return;
    setToggled((current) => {
      const open = startsOpen(revealFolder) !== current.has(revealFolder);
      if (open) return current;
      const next = new Set(current);
      if (startsOpen(revealFolder)) next.delete(revealFolder);
      else next.add(revealFolder);
      return next;
    });
    const button = folderButtons.current.get(revealFolder);
    button?.focus();
    button?.scrollIntoView?.({ block: 'nearest' });
  }, [revealFolder]);
  const toggle = (path: string) =>
    setToggled((current) => {
      const next = new Set(current);
      if (!next.delete(path)) {
        next.add(path);
      }
      return next;
    });

  const add = async (files: File[]) => {
    const yaml = files.filter((file) => isYaml(file.name));
    const left = files.filter((file) => !isYaml(file.name)).map((file) => file.name);
    const leftOut = left.length ? [{ text: t('ui.tree.onlyYaml', { names: left.join(', ') }), problem: true }] : [];
    if (!yaml.length) {
      setMessages(leftOut);
      return;
    }
    const form = new FormData();
    yaml.forEach((file) => form.append('files', file, file.name));
    try {
      const answer = await api.upload<{ added: string[] }>('/api/files/add', form);
      setMessages([{ text: t('ui.tree.added', { count: answer.added.length }), problem: false }, ...leftOut]);
      onAdded(answer.added);
    } catch (e) {
      setMessages([{ text: e instanceof ApiProblem ? e.message : String(e), problem: true }, ...leftOut]);
    }
  };

  const startCreating = (what: Creating, button: HTMLButtonElement) => {
    if (sending.current) {
      return; // the dialog waits for its create; another request would replace it under that create
    }
    opener.current = button;
    setDeleting(null);
    setCreating(what);
  };

  const startDeleting = (path: string, button: HTMLButtonElement) => {
    if (sending.current) {
      return; // a create or delete is on its way: its dialog stays until it answers
    }
    opener.current = button;
    setCreating(null);
    setHasDraft(false);
    const asked = prepareDelete(path).catch(() => ({ version: null, hasDraft: false }));
    prep.current = asked;
    void asked.then((answer) => {
      if (prep.current === asked) {
        setHasDraft(answer.hasDraft);
      }
    });
    setDeleting(path);
  };

  // a tab that turns read-only (another tab took over) creates and deletes nothing: the dialog closes
  useEffect(() => {
    if (readOnly) {
      setCreating(null);
      setDeleting(null);
    }
  }, [readOnly]);

  const stopCreating = () => {
    setCreating(null);
    opener.current?.focus();
  };

  const stopDeleting = () => {
    setDeleting(null);
    opener.current?.focus();
  };

  /** Deletes `path` (confirmed): null when done, else the reason it was refused. */
  const remove = async (path: string): Promise<string | null> => {
    if (!onDelete) {
      return null;
    }
    sending.current = true;
    try {
      // Delete never waits for git, but for the version read when the question was shown
      const version = (await prep.current)?.version ?? null;
      const refused = await onDelete(path, version);
      if (refused === null) {
        // its row is gone: the focus goes back to the tree
        setDeleting(null);
      }
      return refused;
    } finally {
      sending.current = false;
    }
  };

  /** Creates `folder/fileName`: null when done, else the reason it was refused. */
  const create = async (what: Creating, folder: string, fileName: string): Promise<string | null> => {
    const path = `${folder}/${fileName}`;
    sending.current = true;
    try {
      let content: string;
      if (what.kind === 'new') {
        content = scenarioTemplate(fileName.replace(/\.ya?ml$/, ''));
      } else {
        // what the editor shows (unsaved edits too); the original is neither saved nor changed
        content = textOf(what.source) ?? (await api.get<{ content: string }>(withQuery('/api/files', { path: what.source }))).content;
      }
      const created = await api.post<{ path: string; version: string }>('/api/files/new', { path, content });
      // the new file shows in the tree: its folders unfold (selecting a folder also folds it)
      setToggled((current) => {
        const next = new Set(current);
        const parts = created.path.split('/');
        for (let index = 1; index < parts.length; index += 1) {
          const folder = parts.slice(0, index).join('/');
          if (startsOpen(folder)) {
            next.delete(folder);
          } else {
            next.add(folder);
          }
        }
        return next;
      });
      stopCreating();
      onCreated(created.path);
      return null;
    } catch (e) {
      return e instanceof ApiProblem ? e.message : String(e);
    } finally {
      sending.current = false;
    }
  };

  const onDragOver = (event: DragEvent) => {
    if (readOnly || !Array.from(event.dataTransfer?.types ?? []).includes('Files')) {
      return;
    }
    event.preventDefault();
    setDropping(true);
  };

  const onDrop = (event: DragEvent) => {
    setDropping(false);
    if (readOnly) {
      return;
    }
    event.preventDefault();
    void add(Array.from(event.dataTransfer?.files ?? []));
  };

  const renderNode = (node: TreeNode, depth: number) => {
    const indent = { paddingLeft: 10 + depth * 12 };
    if (node.dir) {
      const open = isOpen(node.path);
      const selected = node.path === selectedFolder;
      return (
        <li key={node.path}>
          <button
            type="button"
            ref={(button) => {
              if (button) folderButtons.current.set(node.path, button);
              else folderButtons.current.delete(node.path);
            }}
            className={`tree-row tree-dir${selected ? ' tree-selected' : ''}`}
            style={indent}
            aria-expanded={open}
            aria-current={selected ? 'true' : undefined}
            aria-describedby={selected ? runFolderNote : undefined}
            onClick={() => {
              toggle(node.path);
              onSelectFolder?.(node.path);
            }}
          >
            <span aria-hidden="true" className={`tree-caret${open ? ' tree-caret-open' : ''}`}><WorkspaceIcon name="chevron" /></span>
            {(node.path === 'config' || node.path === 'scenarios') && <WorkspaceIcon name={node.path} />}
            {node.name}
          </button>
          {open && node.children && node.children.length > 0 && (
            <ul role="group">{node.children.map((child) => renderNode(child, depth + 1))}</ul>
          )}
        </li>
      );
    }
    if (node.kind === 'secrets') {
      return (
        <li key={node.path}>
          <button type="button" className="tree-row tree-locked" style={indent} aria-disabled="true" title={t('ui.tree.secrets')}>
            {node.name}{' '}
            <span role="img" aria-label={t('ui.tree.locked')}>
              🔒
            </span>
          </button>
        </li>
      );
    }
    if (node.kind === 'jar') {
      return (
        <li key={node.path}>
          <button type="button" className="tree-row tree-locked" style={indent} aria-disabled="true" title={t('ui.tree.jar')}>
            {node.name}
          </button>
        </li>
      );
    }
    const result = node.kind === 'scenario' && node.lastResult ? node.lastResult : null;
    const runState = runStates.get(node.path);
    const cases = node.kind === 'scenario' && node.testCases && node.testCases.length > 0 ? node.testCases : null;
    const casesOpen = cases !== null && unfolded.has(node.path);
    const runs = node.kind === 'scenario' ? commands.get(node.path.slice('scenarios/'.length)) : undefined;
    return (
      <li key={node.path} className={node.kind === 'scenario' ? 'tree-file' : undefined}>
        <button
          type="button"
          className={`tree-row${node.path === active ? ' tree-active' : ''}`}
          style={indent}
          aria-current={node.path === active ? 'true' : undefined}
          onClick={() => onOpen(node.path)}
        >
          {node.name}
          {dirty.has(node.path) && (
            <span className="unsaved-dot" role="img" aria-label={t('ui.tree.unsaved')}>
              {' ●'}
            </span>
          )}
          {runs && runs.length > 0 && (
            <span className="tree-commands" role="img" aria-label={t('ui.tree.commands', { names: runs.join(', ') })} title={t('ui.tree.commands', { names: runs.join(', ') })}>
              {' ⚙'}
            </span>
          )}
          {runState === 'running' && (
            <span className="tree-badge run-spin" role="img" aria-label={t('ui.run.state.running')}>
              ◌
            </span>
          )}
          {runState === 'waiting' && (
            <span className="tree-badge tree-waiting" role="img" aria-label={t('ui.run.state.waiting')}>
              ○
            </span>
          )}
          {result && runState === undefined && (
            <span className="tree-badge">
              <Badge status={RESULT_BADGE[result]} label={t(`ui.tree.lastResult.${result}`)} />
            </span>
          )}
        </button>
        {cases && (
          <button
            type="button"
            className="tree-caret-button"
            aria-expanded={casesOpen}
            aria-label={t('ui.tree.showCases', { name: node.name })}
            title={t('ui.tree.showCases', { name: node.name })}
            onClick={() =>
              setUnfolded((current) => {
                const next = new Set(current);
                if (!next.delete(node.path)) {
                  next.add(node.path);
                }
                return next;
              })
            }
          >
            <span aria-hidden="true" className={`tree-caret${casesOpen ? ' tree-caret-open' : ''}`}><WorkspaceIcon name="chevron" /></span>
          </button>
        )}
        {node.kind === 'scenario' && (
          <button
            type="button"
            className={`tree-action${onDelete ? ' tree-action-shifted' : ''}`}
            disabled={readOnly}
            aria-label={`${t('ui.tree.duplicate')} ${node.name}`}
            title={t('ui.tree.duplicate')}
            onClick={(event) => startCreating({ kind: 'duplicate', source: node.path }, event.currentTarget)}
          >
            ⧉
          </button>
        )}
        {node.kind === 'scenario' && onDelete && (
          <button
            type="button"
            className="tree-action"
            disabled={readOnly}
            aria-label={`${t('ui.tree.delete')} ${node.name}`}
            title={t('ui.tree.delete')}
            onClick={(event) => startDeleting(node.path, event.currentTarget)}
          >
            🗑
          </button>
        )}
        {casesOpen && cases && (
          <ul role="list" className="tree-cases" aria-label={t('ui.tree.cases', { name: node.name })}>
            {cases.map((testCase) => {
              const outcome = testCase.lastResult === 'passed' || testCase.lastResult === 'finding' || testCase.lastResult === 'setup' ? testCase.lastResult : null;
              const caseRun = runStates.get(`${node.path}#${testCase.name}`);
              return (
                <li key={testCase.name} className="tree-case" style={{ paddingLeft: 22 + depth * 12 }}>
                  <span className="tree-case-name">{testCase.name}</span>
                  {caseRun === 'running' && (
                    <span className="tree-badge run-spin" role="img" aria-label={t('ui.run.state.running')}>
                      ◌
                    </span>
                  )}
                  {caseRun === 'waiting' && (
                    <span className="tree-badge tree-waiting" role="img" aria-label={t('ui.run.state.waiting')}>
                      ○
                    </span>
                  )}
                  {outcome && caseRun === undefined && (
                    <span className="tree-badge">
                      <Badge status={RESULT_BADGE[outcome]} label={t(`ui.tree.lastResult.${outcome}`)} />
                    </span>
                  )}
                  <button
                    type="button"
                    className="tree-case-run"
                    disabled={readOnly || !onRunCase}
                    aria-label={t('ui.tree.runCase', { name: testCase.name })}
                    title={t('ui.tree.runCase', { name: testCase.name })}
                    onClick={() => onRunCase?.(`${node.path}#${testCase.name}`)}
                  >
                    ▶
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </li>
    );
  };

  const targetFolder = creating?.kind === 'duplicate' ? folderOf(creating.source) : newFolder;

  return (
    <>
      <nav
        className={`tree${dropping ? ' tree-dropping' : ''}`}
        aria-label={t('ui.tree.label')}
        onDragOver={onDragOver}
        onDragLeave={() => setDropping(false)}
        onDrop={onDrop}
      >
        <div className="pane-head">
          <span>{t('ui.tree.title')}</span>
          {onCollapse && <button type="button" className="pane-icon workspace-panel-button" aria-label={t('ui.layout.collapseWorkspace')} title={t('ui.layout.collapseWorkspace')} onClick={onCollapse}><WorkspaceIcon name="collapse" /></button>}
        </div>
        <div className="tree-actions">
          <button
            type="button"
            className="tree-action-button"
            disabled={readOnly}
            onClick={(event) => startCreating({ kind: 'new' }, event.currentTarget)}
          >
            <WorkspaceIcon name="new" />{t('ui.tree.new')}
          </button>
          <button type="button" className="tree-action-button" disabled={readOnly} onClick={() => input.current?.click()} title={t('ui.tree.dropHint')}>
            <WorkspaceIcon name="upload" />{t('ui.tree.add')}
          </button>
        </div>
        <input
          ref={input}
          type="file"
          multiple
          accept=".yaml,.yml"
          hidden
          aria-label={t('ui.tree.add')}
          disabled={readOnly}
          onChange={(event) => {
            const files = Array.from(event.target.files ?? []);
            event.target.value = '';
            void add(files);
          }}
        />
        <span id={runFolderNote} hidden>
          {t('ui.tree.runFolder')}
        </span>
        {tree?.children && <ul className="tree-list">{tree.children.map((child) => renderNode(child, 0))}</ul>}
        {messages.map((message) => (
          <p
            key={message.text}
            className={`tree-message${message.problem ? '' : ' muted'}`}
            role={message.problem ? 'alert' : 'status'}
          >
            {message.problem && <Badge status="warn" />} <span>{message.text}</span>
          </p>
        ))}
      </nav>
      {creating && (
        <NewScenarioDialog
          // one dialog per request: a second one (another row's Duplicate) starts afresh
          key={creating.kind === 'new' ? 'new' : `duplicate:${creating.source}`}
          title={t(creating.kind === 'new' ? 'ui.tree.new' : 'ui.tree.duplicate')}
          label={t(creating.kind === 'new' ? 'ui.tree.newName' : 'ui.tree.duplicateName')}
          folder={targetFolder}
          suggested={creating.kind === 'new' ? '' : copyName(nameOf(creating.source))}
          onCreate={(fileName) => create(creating, targetFolder, fileName)}
          onCancel={stopCreating}
        />
      )}
      {deleting && (
        <DeleteDialog
          key={deleting}
          path={deleting}
          unsaved={dirty.has(deleting) || hasDraft}
          onDelete={() => remove(deleting)}
          onCancel={stopDeleting}
        />
      )}
    </>
  );
}
