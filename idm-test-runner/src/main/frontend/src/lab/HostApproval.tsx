import { useState } from 'react';
import { api, ApiProblem, withQuery } from '../api/client';
import { Badge, type BadgeStatus } from '../components/Badge';
import { t } from '../i18n';
import type { HostInfo, LabView } from './types';

interface Props {
  name: string;
  host: HostInfo;
  profile: string;
  readOnly: boolean;
  /** Approve answered with the lab as it is now. */
  onSaved(view: LabView): void;
  /** The host changed since it was shown: read the lab again. */
  onStale(): void;
}

const APPROVAL_BADGE: Record<HostInfo['approval'], BadgeStatus> = {
  approved: 'ok',
  changed: 'missing',
  'not-approved': 'missing',
};

/**
 * A host's approval on this machine (ADR 0009): its saved settings as approval covers them (address,
 * user, the key by type and fingerprint, the credential by its reference) and **Approve on this machine**,
 * which approves exactly that, by the hash shown. Test connection logs in only once it is approved; the
 * workbench never approves on its own. Also says how many of the commands that run on it need approval.
 */
export function HostApproval({ name, host, profile, readOnly, onSaved, onStale }: Props) {
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);

  const approve = async () => {
    setBusy(true);
    setProblem(null);
    try {
      onSaved(await api.post<LabView>(withQuery('/api/lab/hosts/approve', { profile }), { name, hash: host.hash }));
    } catch (e) {
      setProblem(e instanceof ApiProblem ? e.message : String(e));
      if (e instanceof ApiProblem && e.status === 409) onStale();
    } finally {
      setBusy(false);
    }
  };

  const rows: [string, string][] = [
    [t('ui.lab.host.address'), `${host.address ?? ''}:${host.port ?? 22}`],
    [t('ui.lab.host.user'), host.user ?? ''],
    [t('ui.lab.host.key'), host.keyType && host.fingerprint ? `${host.keyType} ${host.fingerprint}` : '—'],
    [t('ui.lab.host.credential'), host.credential ?? '—'],
  ];
  const needing = host.commandsNeedingApproval;

  return (
    <div className="lab-host-approval">
      <p className="lab-command-state" role="status">
        <Badge status={APPROVAL_BADGE[host.approval]} /> {t(`ui.lab.host.state.${host.approval}`)}
      </p>
      <dl className="lab-form lab-command-definition">
        {rows.map(([label, value]) => (
          <div key={label} className="lab-row">
            <dt>{label}</dt>
            <dd className="lab-cell">
              <code>{value}</code>
            </dd>
          </div>
        ))}
      </dl>
      {host.problem && (
        <p className="lab-error">
          <Badge status="error" /> {host.problem}
        </p>
      )}
      {host.commands.length > 0 && (
        <p className="muted lab-used">{t('ui.lab.host.commands', { names: host.commands.join(', ') })}</p>
      )}
      {needing > 0 && (
        <p className="lab-note">
          {needing === 1 ? t('ui.lab.host.needApproval.one') : t('ui.lab.host.needApproval.many', { count: needing })}
        </p>
      )}
      {host.approval !== 'approved' && (
        <div className="lab-actions">
          <p className="lab-note">{t('ui.lab.host.approveHint')}</p>
          <span className="spacer" />
          <button type="button" className="primary" disabled={readOnly || busy} onClick={() => void approve()}>
            {busy ? t('ui.lab.command.approving') : t('ui.lab.command.approve')}
          </button>
        </div>
      )}
      {problem && (
        <p role="alert" className="lab-error">
          <Badge status="error" /> {problem}
        </p>
      )}
    </div>
  );
}
