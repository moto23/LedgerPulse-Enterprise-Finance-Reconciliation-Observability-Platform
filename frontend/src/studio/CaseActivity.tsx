import { useEffect, useRef, useState } from 'react';
import { motion } from 'motion/react';
import { ApiError, request } from '../api';
import { readResolution, resolutionList, resolutionPath, type ResolutionSummary } from './resolutionApi';
import { casePath, type CaseRecord } from './studioApi';
import { label, time, useResource } from './studioState';
import './case-activity.css';

type ProjectedEvent = { eventId: string; resolutionId: string; action: string; occurredAt: string };
type ReportReceipt = { reportId: string; sha256: string; created: boolean; provider?: string; schemaVersion?: number };
const pageSize = 20;

export default function CaseActivity({ item, requestId, reduced, onSelect, onReview, onEvidence }: {
  item: CaseRecord; requestId: string | null; reduced: boolean;
  onSelect: (id: string) => void; onReview: (id: string) => void; onEvidence: (id: string) => void;
}) {
  const [page, setPage] = useState(0);
  const base = casePath(item.id);
  const projection = useResource<ProjectedEvent[]>(base + '/activity?size=' + pageSize + '&page=' + page);
  const history = useResource<ResolutionSummary[]>(resolutionList(item.id) + '?size=' + pageSize + '&page=' + page);
  const selection = requestId ?? item.verifiedResolutionId ?? history.data?.[0]?.id;
  const id = selection && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(selection) ? selection : null;
  const detail = useResource(id ? resolutionPath(id) : null, readResolution);
  const chosen = detail.data?.caseId === item.id ? detail.data : null;
  const verified = chosen?.status === 'EXECUTED' && chosen.id === item.verifiedResolutionId;
  const awaitingProjection = Boolean(item.verifiedResolutionId
    && !projection.data?.some(event => event.resolutionId === item.verifiedResolutionId));
  useEffect(() => {
    if (!awaitingProjection || page !== 0) return;
    const timers = [1500, 3500, 7000].map(delay => window.setTimeout(projection.refresh, delay));
    return () => timers.forEach(timer => window.clearTimeout(timer));
  }, [awaitingProjection, item.verifiedResolutionId, page, projection.refresh]);

  return <motion.section className="lp-resolution lp-activity" id="lp-activity" aria-labelledby="lp-activity-title"
    initial={reduced ? false : { opacity: .65, y: 4 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: reduced ? 0 : .16 }}>
    <header>
      <div><h2 id="lp-activity-title">Case activity</h2><p>Operational history. The Financial Time Machine shows transaction chronology.</p></div>
      <button type="button" disabled={projection.loading || history.loading} onClick={() => {
        projection.retry(); history.retry(); detail.refresh();
      }}>Refresh activity</button>
    </header>
    <section aria-label="Kafka activity" className="lp-activity-track">
      <h3>Kafka activity</h3>
      {projection.loading && <p role="status">Loading consumer activity…</p>}
      {projection.error && <p role="alert">Consumer activity is unavailable. Refresh to try again.</p>}
      {projection.data?.length === 0 && <p>No consumed events on this page. Delivery status is unavailable here.
        Projection may be delayed or processing may be disabled.</p>}
      <ul>{projection.data?.map(event => <li key={event.eventId}>
        <strong>Consumed correction event</strong><p>{label(event.action)} on {time(event.occurredAt)}</p>
        <p>Event <code>{event.eventId}</code></p>
        <button type="button" onClick={() => onSelect(event.resolutionId)}>Inspect event’s resolution</button>
      </li>)}</ul>
    </section>
    <section aria-label="Resolution decisions" className="lp-activity-track">
      <h3>Resolution decisions</h3>
      {history.loading && <p role="status">Loading requests…</p>}
      {history.error && <p role="alert">Resolution history unavailable.</p>}
      {history.data?.length === 0 && <p>No requests on this page.</p>}
      <ul>{history.data?.map(row => <li key={row.id}>
        <button type="button" aria-pressed={id === row.id} onClick={() => onSelect(row.id)}>{label(row.status)} <code>{row.id.slice(0, 8)}</code></button>
        <p>{row.requester} on {time(row.createdAt)}</p>
      </li>)}</ul>
      {detail.loading && <p role="status">Loading decision history…</p>}
      {(requestId && !chosen && !detail.loading || detail.error) && <p role="alert">Resolution details unavailable for this case.</p>}
      {chosen && <div className="lp-activity-details">
        <h4>Request <code>{chosen.id}</code></h4>
        <button type="button" onClick={() => onReview(chosen.id)}>View immutable proposal</button>
        <ol>{chosen.history.map((event, index) => <li key={index}><strong>{label(event.status)}</strong>
          <p>{event.actor} on {time(event.at)}</p>{event.reason && <p>{event.reason}</p>}</li>)}</ol>
        {chosen.proposal.evidenceIds.length > 0 && <details>
          <summary>Linked evidence ({chosen.proposal.evidenceIds.length})</summary>
          <div className="lp-resolution-evidence">{chosen.proposal.evidenceIds.map(ref =>
            <button type="button" key={ref} onClick={() => onEvidence(ref)}><code>{ref}</code></button>)}</div>
        </details>}
        {verified && <ReportExport key={chosen.id} caseId={item.id} resolutionId={chosen.id} />}
      </div>}
    </section>
    {(page > 0 || projection.data?.length === pageSize || history.data?.length === pageSize) && <div className="lp-resolution-controls">
      <button type="button" disabled={!page} onClick={() => setPage(page - 1)}>Previous activity page</button>
      <button type="button" disabled={projection.data?.length !== pageSize && history.data?.length !== pageSize}
        onClick={() => setPage(page + 1)}>Next activity page</button>
    </div>}
  </motion.section>;
}

function ReportExport({ caseId, resolutionId }: { caseId: string; resolutionId: string }) {
  const pending = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState(false);
  const [receipt, setReceipt] = useState<ReportReceipt | null>(null);
  const [message, setMessage] = useState('');
  useEffect(() => () => pending.current?.abort(), []);

  async function publish() {
    if (pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    setMessage('');
    setReceipt(null);
    try {
      const result = await request<ReportReceipt>(casePath(caseId) + '/resolutions/' + encodeURIComponent(resolutionId) + '/report',
        { method: 'POST', signal: AbortSignal.any([controller.signal, AbortSignal.timeout(40_000)]) });
      if (!controller.signal.aborted && result.reportId === resolutionId && /^[0-9a-f]{64}$/i.test(result.sha256)) setReceipt(result);
      else if (!controller.signal.aborted) setMessage('Unexpected receipt for this correction.');
    } catch (error) {
      if (controller.signal.aborted) return;
      const status = error instanceof ApiError ? error.status : null;
      setMessage(status === 404 || status === 403 ? 'Report unavailable for this case or session.'
        : status === 409 ? 'Stored report content did not match the verified correction.'
          : status === 503 ? 'Report storage is unavailable. Financial verification remains recorded.'
            : 'No new report receipt was confirmed. Try again to check the stored report.');
    } finally {
      pending.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  return <section className="lp-report-export" aria-label="Investigation report">
    <h4>Investigation report</h4><button type="button" className="lp-primary" disabled={busy} onClick={publish}>
      {busy ? 'Exporting report…' : receipt ? 'Check stored report' : 'Export verified report'}
    </button>
    {busy && <p role="status">Publishing the verified correction report.</p>}
    {message && <p role="alert">{message}</p>}
    {receipt && <div className="lp-report-receipt" role="status" aria-label="Report receipt">
      <strong>{receipt.created ? 'Report created' : 'Existing report verified'}</strong>
      <dl>
        <div><dt>Report ID</dt><dd>{receipt.reportId}</dd></div>
        <div><dt>Storage</dt><dd>{receipt.provider === 'local' ? 'Local storage (offline)'
          : receipt.provider === 's3' ? 'Amazon S3' : 'Provider unavailable in receipt'}</dd></div>
        <div><dt>Report schema</dt><dd>{receipt.schemaVersion ?? 'Unavailable in receipt'}</dd></div>
        <div><dt>SHA-256</dt><dd>{receipt.sha256}</dd></div>
      </dl>
      <p>This receipt confirms storage. Download and Lambda manifest status are unavailable here.</p>
    </div>}
  </section>;
}
