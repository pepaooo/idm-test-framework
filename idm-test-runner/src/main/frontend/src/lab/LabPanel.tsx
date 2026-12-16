import { useCallback, useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react';
import { Badge, type BadgeStatus } from '../components/Badge';
import { t } from '../i18n';
import { useWorkbench } from '../workbench/context';
import { CommandPanel } from './CommandPanel';
import { DefaultDirectoryForm } from './DefaultDirectoryForm';
import { FunctionsPanel } from './FunctionsPanel';
import { DEFAULT_DIRECTORY_TAB } from './labState';
import { SystemForm } from './SystemForm';
import type { LabSystem, LabView } from './types';

interface Props {
  view: LabView | null;
  error: string | null;
  profile: string;
  readOnly: boolean;
  /** The tab to show (a system id), or null for the first. */
  selected: string | null;
  onSelect(systemId: string | null): void;
  /** Closes the panel (after asking, when something typed is not saved). */
  onClose(): void;
  onSaved(view: LabView): void;
  onTested(): void;
  /** Whether anything typed is not saved (so the chip can ask before it closes the panel). */
  onDirtyChange(dirty: boolean): void;
}

const STATUS_BADGE: Record<LabSystem['status'], BadgeStatus> = { ready: 'ok', untested: 'warn', missing: 'missing' };
const ADD = '+add';
/** The Functions tab's id: no system id starts with '+'. */
const FUNCTIONS = '+functions';

/** An id usable in the DOM for a system id (which may hold ':'). */
function domId(systemId: string) {
  return systemId.replace(/[^A-Za-z0-9_-]/g, '-');
}

/**
 * The lab panel (spec §4.5, mockup "lab connection"): one tab per system, each its own form, all
 * kept mounted while the panel is open so switching tabs keeps what was typed; "+ add" for a
 * system no scenario uses yet. When steps without `directory:` have no directory, a first
 * "Default directory" tab asks which one they use. When the workspace has a `functions/` folder, a
 * last "Functions" tab shows its function library and its approval here (FunctionsPanel). Closing
 * (✕ or Escape) asks first when something is not saved.
 */
export function LabPanel({ view, error, profile, readOnly, selected, onSelect, onClose, onSaved, onTested, onDirtyChange }: Props) {
  const { refreshTree, tree } = useWorkbench();
  const hasFunctions = tree?.children?.some((node) => node.dir && node.path === 'functions') ?? false;
  const [functionsStatus, setFunctionsStatus] = useState<LabSystem['status']>('untested');
  const panelRef = useRef<HTMLDivElement>(null);
  const systems = view?.systems ?? [];
  const defaultDirectory = view?.defaultDirectory ?? null;
  /** The tabs in order: the default directory's (when asked for), then the systems'. */
  const tabs: { id: string; name: string; status: LabSystem['status'] }[] = [
    ...(defaultDirectory ? [{ id: DEFAULT_DIRECTORY_TAB, name: t('ui.lab.defaultDirectory.title'), status: 'missing' as const }] : []),
    ...systems.map((system) => ({ id: system.id, name: system.name, status: system.status })),
    ...(hasFunctions ? [{ id: FUNCTIONS, name: t('ui.functions.title'), status: functionsStatus }] : []),
  ];
  const adding = selected === ADD;
  const current = adding ? ADD : (tabs.find((tab) => tab.id === selected)?.id ?? tabs[0]?.id ?? (view ? ADD : null));
  const tabRefs = useRef(new Map<string, HTMLButtonElement>());
  const focusAfterDelete = useRef<string | null>(null);
  const dirty = useRef(new Set<string>());
  const [addKey, setAddKey] = useState(0);
  const [search, setSearch] = useState('');
  useLayoutEffect(() => {
    const placePanel = () => {
      const panel = panelRef.current;
      if (!panel) return;
      panel.style.left = '';
      if (window.innerWidth <= 760) return;
      const overflow = panel.getBoundingClientRect().right - (window.innerWidth - 16);
      if (overflow > 0) panel.style.left = `-${Math.ceil(overflow)}px`;
    };
    placePanel();
    window.addEventListener('resize', placePanel);
    return () => window.removeEventListener('resize', placePanel);
  }, []);
  const filteredTabs = tabs.filter((tab) => {
    const system = systems.find((item) => item.id === tab.id);
    const query = search.trim().toLocaleLowerCase();
    return !query || [tab.name, tab.id, system?.kind ?? ''].some((value) => value.toLocaleLowerCase().includes(query));
  });

  const markDirty = useCallback(
    (id: string, isDirty: boolean) => {
      if (isDirty) dirty.current.add(id);
      else dirty.current.delete(id);
      onDirtyChange(dirty.current.size > 0);
    },
    [onDirtyChange],
  );
  const dirtyHandlers = useRef(new Map<string, (d: boolean) => void>());
  const onDirtyFor = (id: string) => {
    let handler = dirtyHandlers.current.get(id);
    if (!handler) {
      handler = (d: boolean) => markDirty(id, d);
      dirtyHandlers.current.set(id, handler);
    }
    return handler;
  };

  const close = () => {
    if (dirty.current.size > 0 && !window.confirm(t('ui.lab.confirmClose'))) {
      return;
    }
    onClose();
  };

  useEffect(() => {
    if (current && current !== ADD) {
      tabRefs.current.get(current)?.focus();
    }
  }, []); // only when the panel opens: focus starts on its tab

  useEffect(() => {
    if (focusAfterDelete.current) {
      const target = focusAfterDelete.current;
      focusAfterDelete.current = null;
      if (target === ADD) document.getElementById('lab-tab-add')?.focus();
      else tabRefs.current.get(target)?.focus();
    }
  }, [view, selected]);

  const deleted = (nextView: LabView, systemId: string) => {
    markDirty(systemId, false);
    const index = systems.findIndex((system) => system.id === systemId);
    const next = nextView.systems[Math.min(index, nextView.systems.length - 1)]?.id ?? ADD;
    if (next === ADD && addKey === 0) setAddKey(1);
    setSearch('');
    focusAfterDelete.current = next;
    onSaved(nextView);
    onSelect(next);
    void refreshTree();
  };

  const onTabKey = (event: KeyboardEvent<HTMLButtonElement>, index: number) => {
    let next = -1;
    if (event.key === 'ArrowDown' || event.key === 'ArrowRight') next = (index + 1) % filteredTabs.length;
    else if (event.key === 'ArrowUp' || event.key === 'ArrowLeft') next = (index - 1 + filteredTabs.length) % filteredTabs.length;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = filteredTabs.length - 1;
    if (next >= 0) {
      event.preventDefault();
      onSelect(filteredTabs[next].id);
      tabRefs.current.get(filteredTabs[next].id)?.focus();
    }
  };

  return (
    <div
      ref={panelRef}
      id="lab-panel"
      className="lab-panel"
      role="dialog"
      aria-modal="false"
      aria-labelledby="lab-panel-title"
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          event.stopPropagation();
          close();
        }
      }}
    >
      <div className="lab-head">
        <h2 id="lab-panel-title">
          {t('ui.lab.title')} · {t('ui.lab.profile')} <span className="lab-profile">{profile}</span>
        </h2>
        <button type="button" className="link lab-close" aria-label={t('ui.lab.close')} onClick={close}>
          ✕
        </button>
      </div>
      {readOnly && (
        <p className="notice lab-readonly">
          <Badge status="warn" /> {t('ui.lab.readOnly')}
        </p>
      )}
      {error && (
        <p role="alert" className="lab-error">
          <Badge status="error" /> {error}
        </p>
      )}
      {!view && !error && <p className="muted lab-loading">{t('ui.loading')}</p>}
      {view && (
        <>
          <div className="lab-body">
          <div className="lab-navigator">
            <div className="lab-navigator-head">
              <strong>{t('ui.lab.systems')}</strong>
              <button
                type="button"
                id="lab-tab-add"
                className={adding ? 'lab-add on' : 'lab-add'}
                aria-pressed={adding}
                aria-controls="lab-tabpanel-add"
                disabled={readOnly}
                title={readOnly ? t('ui.lab.readOnly') : t('ui.lab.add.hint')}
                onClick={() => {
                  if (addKey === 0) setAddKey(1);
                  onSelect(ADD);
                }}
              >
                {t('ui.lab.add')}
              </button>
            </div>
            <label className="lab-search">
              <input type="search" value={search} aria-label={t('ui.lab.search')} placeholder={t('ui.lab.search')} onChange={(event) => setSearch(event.target.value)} />
            </label>
            <div className="lab-list-scroll">
            <div role="tablist" aria-orientation="vertical" aria-label={t('ui.lab.systems')}>
              {filteredTabs.map((tab, index) => (
                <button
                  key={tab.id}
                  ref={(button) => {
                    if (button) tabRefs.current.set(tab.id, button);
                    else tabRefs.current.delete(tab.id);
                  }}
                  type="button"
                  role="tab"
                  id={`lab-tab-${domId(tab.id)}`}
                  aria-selected={current === tab.id}
                  aria-controls={`lab-tabpanel-${domId(tab.id)}`}
                  tabIndex={current === tab.id ? 0 : -1}
                  className={current === tab.id ? 'lab-tab on' : 'lab-tab'}
                  onClick={() => onSelect(tab.id)}
                  onKeyDown={(event) => onTabKey(event, index)}
                >
                  <Badge status={STATUS_BADGE[tab.status]} label={t(`ui.lab.status.${tab.status}`)} /> {tab.name}
                </button>
              ))}
            </div>
            {filteredTabs.length === 0 && <p className="muted lab-empty-search">{t('ui.lab.search.empty')}</p>}
            </div>
          </div>
          <div className="lab-detail">
          {tabs.length === 0 && !adding && <p className="muted lab-loading">{t('ui.lab.none')}</p>}
          {defaultDirectory && (
            <DefaultDirectoryForm
              block={defaultDirectory}
              profile={profile}
              readOnly={readOnly}
              hidden={current !== DEFAULT_DIRECTORY_TAB}
              panelId={`lab-tabpanel-${domId(DEFAULT_DIRECTORY_TAB)}`}
              onSaved={onSaved}
              onDirty={onDirtyFor(DEFAULT_DIRECTORY_TAB)}
            />
          )}
          {systems.map((system) =>
            system.kind === 'command' ? (
              <CommandPanel
                key={system.id}
                system={system}
                profile={profile}
                readOnly={readOnly}
                hidden={current !== system.id}
                panelId={`lab-tabpanel-${domId(system.id)}`}
                onSaved={onSaved}
                onStale={onTested}
              />
            ) : (
            <SystemForm
              key={system.id}
              system={system}
              existingIds={systems.map((s) => s.id)}
              templates={view.templates}
              profile={profile}
              readOnly={readOnly}
              hidden={current !== system.id}
              label={system.name}
              panelId={`lab-tabpanel-${domId(system.id)}`}
              onSaved={onSaved}
              onDeleted={deleted}
              onTested={onTested}
              onDirty={onDirtyFor(system.id)}
            />
            ),
          )}
          {hasFunctions && (
            <FunctionsPanel
              profile={profile}
              readOnly={readOnly}
              hidden={current !== FUNCTIONS}
              panelId={`lab-tabpanel-${domId(FUNCTIONS)}`}
              onStatus={setFunctionsStatus}
            />
          )}
          {addKey > 0 && (
            <SystemForm
              key={`add-${addKey}`}
              system={null}
              existingIds={systems.map((s) => s.id)}
              templates={view.templates}
              profile={profile}
              readOnly={readOnly}
              hidden={!adding}
              label={t('ui.lab.add.title')}
              panelId="lab-tabpanel-add"
              onSaved={(saved, systemId) => {
                markDirty(ADD, false);
                onSaved(saved);
                onSelect(systemId);
                setAddKey((k) => k + 1); // the next "+ add" starts empty
              }}
              onDeleted={deleted}
              onTested={onTested}
              onDirty={onDirtyFor(ADD)}
            />
          )}
          </div>
          </div>
        </>
      )}
    </div>
  );
}
