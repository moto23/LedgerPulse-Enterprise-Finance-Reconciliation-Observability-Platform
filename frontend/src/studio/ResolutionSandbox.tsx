import { useEffect, useRef, useState } from 'react';
import { motion } from 'motion/react';
import { ApiError, request, type ExceptionWorkflowEvent, type ReconciliationRun, type UserSession } from '../api';
import { decide, readResolution, resolutionList, resolutionPath, simulate, submitProposal, waive, workflowPath,
  type AvailableActions, type Balance, type Decision, type Proposal, type Resolution, type ResolutionSummary } from './resolutionApi';
import { casePath, type CaseRecord } from './studioApi';
import { label, money, time, useResource } from './studioState';
import './resolution.css';

const rows = [['ordered', 'Ordered'], ['paid', 'Captured'], ['refunded', 'Refunded'], ['settled', 'Settled'],
  ['netCaptured', 'Net captured']] as const;
const verbs = { submit: 'Submit proposal', approve: 'Approve proposal', reject: 'Reject proposal',
  cancel: 'Cancel request', execute: 'Execute approved correction', waive: 'Waive exception' };
type Intent = keyof typeof verbs;

function ProposalSheet({ proposal, verified, saved, mismatch, currency, onEvidence }: {
  proposal: Proposal; verified: boolean; saved: boolean; mismatch: string | null; currency: string | null;
  onEvidence: (id: string) => void;
}) {
  function amount(state: Balance | null, field: typeof rows[number][0]) {
    return money(state?.[field] ?? null, state?.currency ?? null);
  }
  const discrepancy = proposal.discrepancy;
  return <section className="lp-resolution-sheet" aria-label={saved ? 'Immutable proposal' : 'Financial simulation'}>
    <h3>{proposal.action ? label(proposal.action) : 'No corrective proposal'}</h3>
    <p>{proposal.validation}</p>
    {proposal.before && <table className="lp-resolution-balances">
      <caption>{saved ? 'Immutable proposal' : 'Financial comparison'}</caption>
      <thead><tr><th scope="col">Balance</th><th scope="col">{saved ? 'Submitted basis' : 'Current state'}</th>
        {proposal.after && <th scope="col">{verified ? 'Verified at execution' : 'Projected state'}</th>}</tr></thead>
      <tbody>
        {rows.map(([field, title]) => <tr key={field}><th scope="row">{title}</th><td>{amount(proposal.before, field)}</td>
          {proposal.after && <td>{amount(proposal.after, field)}</td>}</tr>)}
        <tr><th scope="row">Reconciliation</th><td>{label(proposal.before.classification)}</td>
          {proposal.after && <td>{label(proposal.after.classification)}</td>}</tr>
      </tbody>
    </table>}
    {discrepancy?.status === 'AVAILABLE' ? <section className="lp-discrepancy" aria-label="Monetary discrepancy">
      <h4>Monetary discrepancy</h4>
      <dl>
        <div><dt>Before correction</dt><dd>{money(discrepancy.currentAmount, discrepancy.currency)}</dd></div>
        <div><dt>{verified ? 'Verified at execution' : 'Projected after correction'}</dt><dd>{money(discrepancy.projectedAmount, discrepancy.currency)}</dd></div>
        <div><dt>Reduction</dt><dd>{money(discrepancy.absoluteReduction, discrepancy.currency)}
          {discrepancy.percentageReduction !== null && <span>{discrepancy.percentageReduction}%</span>}</dd></div>
      </dl>
      <p>{discrepancy.basis === 'CAPTURED_MINUS_ORDERED' ? 'Capture amount versus order amount.'
        : 'Refund amount above the captured payment.'} The reconciliation classification is shown above.</p>
      {discrepancy.limitation && <p>{discrepancy.limitation}</p>}
    </section> : <section className="lp-discrepancy" aria-label="Monetary discrepancy">
      <h4>{discrepancy?.status === 'NOT_APPLICABLE' ? 'Monetary projection does not apply' : 'Monetary projection unavailable'}</h4>
      <p>{discrepancy?.limitation ?? 'This response does not include a comparable discrepancy amount.'}</p>
      {proposal.before?.classification !== 'SETTLEMENT_DELAYED' && mismatch !== null &&
        <p>Historical recorded mismatch <strong className="lp-resolution-number">{money(mismatch, currency)}</strong></p>}
    </section>}
    {proposal.postings.length > 0 && <section aria-label="Corrective postings">
      <h4>{verified ? 'Verified corrective postings' : 'Proposed corrective postings'}</h4>
      <ul>{proposal.postings.map(posting => <li key={posting.evidenceId} className="lp-resolution-posting">
        <strong>{money(posting.amount, posting.currency)}</strong>
        <button type="button" onClick={() => onEvidence(posting.evidenceId)} aria-label={'Inspect posting evidence ' + posting.evidenceId}>
          {label(posting.kind)} <code>{posting.evidenceId}</code>
        </button>
      </li>)}</ul>
    </section>}
    {proposal.evidenceIds.length > 0 && <details><summary>Proposal evidence ({proposal.evidenceIds.length})</summary>
      <div className="lp-resolution-evidence">{proposal.evidenceIds.map(ref =>
        <button key={ref} type="button" onClick={() => onEvidence(ref)}><code>{ref}</code></button>)}</div>
    </details>}
    {proposal.version && <details><summary>Simulation version</summary><code className="lp-resolution-version">{proposal.version}</code></details>}
  </section>;
}

export default function ResolutionSandbox({ item, user, requestId, suggested, mismatch, currency, reduced,
  onEvidence, onRoute, onActivity, onRefresh }: {
  item: CaseRecord; user: UserSession; requestId: string | null; suggested: string | null; mismatch: string | null;
  currency: string | null; reduced: boolean; onEvidence: (id: string) => void;
  onRoute: (id: string | null) => void; onActivity: (id: string) => void; onRefresh: () => void;
}) {
  const [page, setPage] = useState(0);
  const base = casePath(item.id);
  const actions = useResource<AvailableActions>(base + '/resolution-actions');
  const list = useResource<ResolutionSummary[]>(resolutionList(item.id) + '?size=20&page=' + page);
  const validId = requestId && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(requestId) ? requestId : null;
  const detail = useResource(validId ? resolutionPath(validId) : null, readResolution);
  const closed = item.status === 'WAIVED' || item.status === 'RESOLVED' || Boolean(item.verifiedResolutionId);
  const administrative = useResource<ExceptionWorkflowEvent[]>(item.status === 'WAIVED' ? workflowPath(item.sourceResultId) : null);
  const [simulation, setSimulation] = useState<Proposal | null>(null);
  const [updated, setUpdated] = useState<Resolution | null>(null);
  const [intent, setIntent] = useState<Intent | null>(null);
  const [reason, setReason] = useState('');
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState<string | null>(null);
  const [stale, setStale] = useState(false);
  const pending = useRef<AbortController | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const confirmation = useRef<HTMLHeadingElement>(null);
  const saved = updated ?? detail.data;
  const selected = saved?.caseId === item.id ? saved : null;
  const verified = selected?.status === 'EXECUTED';
  const sourceRun = useResource<ReconciliationRun>(verified ? '/api/reconciliation-runs/' + item.runId : null);
  const manager = user.role === 'MANAGER' && !user.demo;
  const separateReviewer = manager && selected?.requester !== user.username;
  const action = actions.data?.actions[0];
  const proposal = selected?.proposal ?? simulation;
  useEffect(() => () => pending.current?.abort(), []);
  useEffect(() => {
    if (intent) confirmation.current?.focus();
  }, [intent]);

  async function run(description: string, operation: (signal: AbortSignal) => Promise<void>) {
    if (pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setBusy(description);
    setMessage('');
    try {
      await operation(AbortSignal.any([controller.signal, AbortSignal.timeout(40_000)]));
    } catch (error) {
      if (controller.signal.aborted) return;
      if (error instanceof ApiError && error.status === 409) {
        setMessage(error.message);
        if (/stale proposal|proposal has changed/i.test(error.message)) {
          setStale(true);
          if (!selected) setSimulation(null);
        }
      } else if (error instanceof ApiError && [400, 403, 404, 422].includes(error.status)) {
        setMessage(error.status === 404 ? 'Resolution resource unavailable.' : error.message);
      } else {
        setMessage('No new outcome was confirmed. Review the current request or history before retrying.');
      }
      // Reconcile ambiguous results with the server before enabling another action.
      setUpdated(null);
      detail.retry();
      list.refresh();
    } finally {
      pending.current = null;
      if (!controller.signal.aborted) {
        setIntent(null);
        setBusy(null);
        heading.current?.focus({ preventScroll: true });
      }
    }
  }

  function runSimulation() {
    setSimulation(null);
    setStale(false);
    void run('Running read-only simulation…', async signal => {
      const result = await simulate(item.id, signal);
      if (signal.aborted) return;
      if (result.caseId !== item.id) throw new Error('Unexpected case.');
      setSimulation(result);
      actions.refresh();
    });
  }

  function confirm(event: React.FormEvent) {
    event.preventDefault();
    if (!intent || (intent !== 'submit' && intent !== 'execute' && !reason.trim())) return;
    void run(verbs[intent] + ' in progress…', async signal => {
      if (intent === 'waive') {
        await waive(item.sourceResultId, item.assignee, reason.trim(), signal);
        if (!signal.aborted) onRefresh();
        return;
      }
      let result: Resolution;
      if (intent === 'submit') {
        if (!simulation?.supported || !simulation.version || simulation.action !== action || stale || closed) return;
        const attempt = ['ledgerpulse-proposal', user.workspaceId, user.username, item.id, simulation.version].join(':');
        const key = sessionStorage.getItem(attempt) ?? crypto.randomUUID();
        sessionStorage.setItem(attempt, key);
        result = await submitProposal(item.id, simulation.version, key, signal);
        if (result.caseId !== item.id || result.proposal.version !== simulation.version) throw new Error('Unexpected proposal.');
        sessionStorage.removeItem(attempt);
        if (!signal.aborted) onRoute(result.id);
      } else {
        if (!selected) return;
        result = await decide(selected.id, intent, reason.trim(), signal);
        if (result.caseId !== item.id || result.id !== selected.id) throw new Error('Unexpected request.');
      }
      if (signal.aborted) return;
      setUpdated(result);
      setStale(false);
      list.refresh();
      if (intent === 'execute' && result.status === 'EXECUTED') {
        actions.refresh();
        onRefresh();
      }
    });
  }

  function choose(next: Intent) {
    setReason('');
    setIntent(next);
  }

  return <motion.section className="lp-resolution" aria-labelledby="lp-resolution-title" id="lp-resolution"
    initial={reduced ? false : { opacity: .65, y: 4 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: reduced ? 0 : .16 }}>
    <header>
      <div><h2 id="lp-resolution-title" tabIndex={-1} ref={heading}>Resolution Sandbox</h2>
        <p>Synthetic ledger correction and independent review</p></div>
      {requestId && <button type="button" disabled={Boolean(busy)} onClick={() => onRoute(null)}>Back to simulation</button>}
    </header>
    {busy && <p role="status">{busy}</p>}
    {message && <p className="lp-warning" role="alert">{message}</p>}
    {item.verifiedResolutionId && <p className="lp-resolution-state">Financial resolution verified. Historical evidence remains below.</p>}
    {item.status === 'WAIVED' && <section className="lp-resolution-state" aria-label="Administrative outcome">
      <strong>Administratively waived</strong><p>The financial discrepancy remains unresolved. No corrective posting was made.</p>
      {administrative.data?.filter(event => event.toStatus === 'WAIVED').slice(0, 1).map(event =>
        <p key={event.id}>{event.actor} · {time(event.createdAt)} · {event.resolutionReason}</p>)}
    </section>}
    {!requestId && <div className="lp-resolution-actions">
      <h3>Available corrective action</h3>
      {actions.loading && <p role="status">Checking supported actions…</p>}
      {actions.error && <p role="alert">Available actions could not be read. <button type="button" onClick={actions.retry}>Retry</button></p>}
      {actions.data && <p>{action ? label(action) : actions.data.validation}</p>}
      {suggested && <p>AI suggestion: {label(suggested)}. {action === suggested
        ? 'Run a fresh simulation to review the proposal.' : 'The current simulator does not offer this suggestion.'}</p>}
      {actions.data && !closed && <button type="button" disabled={Boolean(busy)} onClick={runSimulation}>
        {action ? 'Run simulation' : 'Inspect unsupported simulation'}
      </button>}
    </div>}
    {requestId && (detail.loading ? <p role="status">Loading review request…</p>
      : !selected && <p role="alert">Resolution request unavailable for this case.</p>)}
    {selected && <section className="lp-resolution-state" aria-label="Request status" aria-live="polite">
      <strong>{verified ? 'Verified correction executed' : label(selected.status)}</strong>
      <p>Requested by {selected.requester}</p>
      {verified && <p>Effective ledger outcome: {label(selected.proposal.after?.classification)}.
        {sourceRun.data && ' Historical source run #' + sourceRun.data.id + ' · ' + label(sourceRun.data.status) + '.'}</p>}
      {verified && <button type="button" onClick={() => onActivity(selected.id)}>View activity and report</button>}
      {stale && <p>This request requires a fresh simulation and independent review before execution.</p>}
    </section>}
    {proposal && <motion.div key={proposal.version ?? proposal.validation} initial={reduced ? false : { opacity: .6 }}
      animate={{ opacity: 1 }} transition={{ duration: reduced ? 0 : .16 }}>
      <ProposalSheet {...{ proposal, mismatch, currency, onEvidence }} saved={Boolean(selected)} verified={verified} />
    </motion.div>}
    {selected && <section className="lp-resolution-history" aria-label="Decision history"><h3>Decision history</h3>
      <ol>{selected.history.map((event, index) => <li key={index}><strong>{label(event.status)}</strong>
        <p>{event.actor} · {time(event.at)}</p>{event.reason && <p>{event.reason}</p>}</li>)}</ol>
    </section>}
    {!intent && <div className="lp-resolution-controls">
      {!requestId && simulation?.supported && simulation.version && simulation.action === action && !stale && !closed &&
        <button type="button" className="lp-primary" disabled={Boolean(busy)} onClick={() => choose('submit')}>Review proposal submission</button>}
      {selected?.status === 'SUBMITTED' && separateReviewer && <>
        <button type="button" className="lp-primary" disabled={Boolean(busy) || stale} onClick={() => choose('approve')}>Review approval</button>
        <button type="button" disabled={Boolean(busy)} onClick={() => choose('reject')}>Review rejection</button>
      </>}
      {selected?.status === 'SUBMITTED' && !separateReviewer && <p>Approval requires a different manager account.</p>}
      {selected && ['SUBMITTED', 'APPROVED'].includes(selected.status) && selected.requester === user.username &&
        <button type="button" disabled={Boolean(busy)} onClick={() => choose('cancel')}>Review cancellation</button>}
      {selected?.status === 'APPROVED' && manager &&
        <button type="button" className="lp-primary" disabled={Boolean(busy) || stale} onClick={() => choose('execute')}>Review execution</button>}
      {!requestId && manager && !closed && item.type === 'SETTLEMENT_DELAYED' && actions.data && !action &&
        <button type="button" disabled={Boolean(busy)} onClick={() => choose('waive')}>Review administrative waiver</button>}
    </div>}
    {intent && <form className="lp-resolution-confirm" onSubmit={confirm}>
      <h3 ref={confirmation} tabIndex={-1}>Confirm {verbs[intent].toLowerCase()}</h3>
      <p>{intent === 'execute' ? 'Apply the approved signed postings and verify the resulting synthetic ledger.'
        : intent === 'submit' ? 'Bind this immutable simulation version to a request for independent manager review.'
          : intent === 'waive' ? 'Close the exception administratively. The financial discrepancy remains unresolved.'
            : 'Record this decision and its reason in the request history.'}</p>
      {intent !== 'submit' && intent !== 'execute' &&
        <label>Decision reason <textarea required maxLength={500} value={reason} onChange={event => setReason(event.target.value)} disabled={Boolean(busy)} /></label>}
      <div className="lp-resolution-controls">
        <button type="submit" className="lp-primary" disabled={Boolean(busy)}>{verbs[intent]}</button>
        <button type="button" disabled={Boolean(busy)} onClick={() => { setIntent(null); heading.current?.focus(); }}>Back</button>
      </div>
    </form>}
    <section className="lp-resolution-history" aria-label="Requests for this case">
      <h3>Requests for this case</h3>
      {list.loading && <p role="status">Loading request history…</p>}
      {list.error && <p role="alert">Request history unavailable. <button type="button" onClick={list.retry}>Retry</button></p>}
      {list.data?.length === 0 && <p>No requests on this page.</p>}
      <ul>{list.data?.map(row => <li key={row.id}><button type="button" disabled={Boolean(busy)} aria-pressed={row.id === requestId}
        onClick={() => onRoute(row.id)}>{label(row.status)} <code>{row.id.slice(0, 8)}</code></button>
        <p>{row.requester} · {time(row.createdAt)}</p></li>)}</ul>
      {(page > 0 || list.data?.length === 20) && <div className="lp-resolution-controls">
        <button type="button" disabled={!page || Boolean(busy)} onClick={() => setPage(page - 1)}>Previous requests</button>
        <button type="button" disabled={list.data?.length !== 20 || Boolean(busy)} onClick={() => setPage(page + 1)}>Next requests</button>
      </div>}
    </section>
  </motion.section>;
}
