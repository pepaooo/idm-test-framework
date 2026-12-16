import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiProblem, withQuery } from '../api/client';
import { Badge } from '../components/Badge';
import { t } from '../i18n';
import type { FunctionsView, LabSystem } from './types';

interface Props {
  profile: string;
  readOnly: boolean;
  hidden: boolean;
  panelId: string;
  /** The tab's status: `ready` once approved here, `missing` while not, `untested` before the first read. */
  onStatus(status: LabSystem['status']): void;
}

/**
 * The workspace's function library in the lab panel (ADR 0008's rule, applied to functions): the library
 * files and JARs with their sizes, the allow-list, the settings as written and the hash, read-only (they
 * are shared through Git), and whether this machine approved that hash for the profile. **Approve on this
 * machine** approves exactly the hash shown: if the library changed meanwhile, the server refuses (409)
 * and the panel reads it again. The workbench never approves on its own. Read when the panel opens and
 * each time the tab is shown.
 */
export function FunctionsPanel({ profile, readOnly, hidden, panelId, onStatus }: Props) {
  const [view, setView] = useState<FunctionsView | null>(null);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const live = useRef(true);
  const statusRef = useRef(onStatus);
  statusRef.current = onStatus;

  const show = useCallback((next: FunctionsView) => {
    if (!live.current) return;
    setView(next);
    setProblem(null);
    statusRef.current(next.approved ? 'ready' : 'missing');
  }, []);

  const read = useCallback(async () => {
    try {
      show(await api.get<FunctionsView>(withQuery('/api/functions', { profile })));
    } catch (e) {
      if (live.current) setProblem(e instanceof ApiProblem ? e.message : String(e));
    }
  }, [profile, show]);

  useEffect(() => {
    live.current = true;
    return () => {
      live.current = false;
    };
  }, []);

  // read once at first (for the tab's badge), then each time the tab is shown
  const readOnce = useRef(false);
  useEffect(() => {
    if (!hidden || !readOnce.current) {
      readOnce.current = true;
      void read();
    }
  }, [hidden, read]);

  const approve = async () => {
    if (!view) return;
    setBusy(true);
    setProblem(null);
    try {
      show(await api.post<FunctionsView>(withQuery('/api/functions/approve', { profile }), { hash: view.hash }));
    } catch (e) {
      if (!live.current) return;
      // after reading again, so the read's success does not clear why the approval failed
      if (e instanceof ApiProblem && e.status === 409) await read();
      if (live.current) setProblem(e instanceof ApiProblem ? e.message : String(e));
    } finally {
      if (live.current) setBusy(false);
    }
  };

  const files = (list: FunctionsView['files']) =>
    list.length === 0 ? (
      <span className="muted">{t('ui.functions.none')}</span>
    ) : (
      <ul className="lab-functions-files">
        {list.map((file) => (
          <li key={file.name}>
            <code>{file.name}</code> <span className="muted">{t('ui.functions.size', { n: file.size })}</span>
          </li>
        ))}
      </ul>
    );

  const settings = view ? Object.entries(view.settings) : [];

  return (
    <div role="tabpanel" id={panelId} aria-label={t('ui.functions.title')} hidden={hidden} className="lab-form-panel lab-command lab-functions">
      {view === null ? (
        !problem && <p className="muted lab-loading">{t('ui.loading')}</p>
      ) : (
        <>
          <p className="lab-command-state" role="status">
            <Badge status={view.approved ? 'ok' : 'missing'} /> {t(view.approved ? 'ui.functions.state.approved' : 'ui.functions.state.notApproved')}
          </p>
          {view.abandoned && (
            <p className="notice lab-functions-abandoned" role="status" aria-label={t('ui.functions.abandoned.label')}>
              <Badge status="warn" />{' '}
              {t('ui.functions.abandoned', {
                function: view.abandoned.function,
                run: view.abandoned.run,
                since: new Date(view.abandoned.since).toLocaleString(),
              })}
            </p>
          )}
          <dl className="lab-form lab-command-definition">
            <div className="lab-row">
              <dt>{t('ui.functions.files')}</dt>
              <dd className="lab-cell">{files(view.files)}</dd>
            </div>
            <div className="lab-row">
              <dt>{t('ui.functions.jars')}</dt>
              <dd className="lab-cell">{files(view.jars)}</dd>
            </div>
            <div className="lab-row">
              <dt>{t('ui.functions.javaClasses')}</dt>
              <dd className="lab-cell">
                <code>{view.javaClasses.join(', ')}</code>
              </dd>
            </div>
            <div className="lab-row">
              <dt>{t('ui.functions.settings')}</dt>
              <dd className="lab-cell">
                {settings.length === 0 ? (
                  <span className="muted">{t('ui.functions.none')}</span>
                ) : (
                  <dl className="lab-functions-settings">
                    {settings.map(([name, value]) => (
                      <div key={name}>
                        <dt>
                          <code>{name}</code>
                        </dt>
                        <dd>
                          <code>{value}</code>
                        </dd>
                      </div>
                    ))}
                  </dl>
                )}
              </dd>
            </div>
            <div className="lab-row">
              <dt>{t('ui.functions.hash')}</dt>
              <dd className="lab-cell">
                <code>{view.hash}</code>
              </dd>
            </div>
          </dl>
          <p className="lab-where">{t('ui.functions.readOnly')}</p>
          {!view.approved && (
            <div className="lab-actions">
              <p className="lab-note">{t('ui.functions.approveHint')}</p>
              <span className="spacer" />
              <button type="button" className="primary" disabled={readOnly || busy} onClick={() => void approve()}>
                {busy ? t('ui.lab.command.approving') : t('ui.lab.command.approve')}
              </button>
            </div>
          )}
        </>
      )}
      {problem && (
        <p role="alert" className="lab-error">
          <Badge status="error" /> {problem}
        </p>
      )}
    </div>
  );
}
