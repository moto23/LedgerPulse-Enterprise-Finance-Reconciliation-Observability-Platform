import { lazy, Suspense, useCallback, useEffect, useMemo, useState, useSyncExternalStore } from 'react';
import { Activity, ArrowUpRight, ChevronLeft, ChevronRight, ListFilter, Scale, Search } from 'lucide-react';
import { motion } from 'motion/react';
import { ApiError, type UserSession } from '../api';
import TimeMachine from './TimeMachine';
import ScenarioLab from './ScenarioLab';
import AiBrief from './AiBrief';
import ResolutionSandbox from './ResolutionSandbox';
import CaseActivity from './CaseActivity';
import { evidenceEntry, packetPath, type EvidencePacket } from './aiApi';
import { casePath, readTimeline, type CaseRecord, type EvidenceGraph, type EvidenceNode, type Page,
  type Reference, type TimelineEvent } from './studioApi';
import { label, money, navigateStudio, time, useResource, useStudioLocation } from './studioState';
import './studio.css';

const EvidenceCanvas = lazy(() => import('./EvidenceCanvas'));
const caseRoute = '/studio/cases';
const noEvents: TimelineEvent[] = [];
const motionPreference = '(prefers-reduced-motion: reduce)';
function subscribeToMotionPreference(onChange: () => void) {
  const query = window.matchMedia(motionPreference);
  query.addEventListener('change', onChange);
  return () => query.removeEventListener('change', onChange);
}
function getMotionPreference() {
  return window.matchMedia(motionPreference).matches;
}
function relatedEvent(events: TimelineEvent[], evidence: string) {
  return events.find(event => event.id === 'observed:' + evidence)
    ?? events.find(event => event.provenance !== 'DERIVED' && event.evidenceIds.includes(evidence))
    ?? events.find(event => event.evidenceIds.includes(evidence));
}

function visit(event: React.MouseEvent<HTMLAnchorElement>, path: string) {
  if (event.button === 0 && !event.defaultPrevented && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) {
    event.preventDefault();
    navigateStudio(path);
  }
}

function Problem({ error, retry }: { error: Error; retry: () => void }) {
  const status = error instanceof ApiError ? error.status : null;
  return <div role="alert" className="lp-warning">
    <p>{status === 404 ? 'Case or resource unavailable.' : status === 403 ? 'Your session cannot access this resource.' : error.message}</p>
    {status !== 404 && status !== 403 && <button type="button" onClick={retry}>Retry</button>}
  </div>;
}

type SessionProps = {
  user: UserSession;
  onSignOut: () => void;
  sessionBusy: boolean;
  sessionMessage: string;
};

export default function InvestigationStudio({ user, onSignOut, sessionBusy, sessionMessage }: SessionProps) {
  const location = useStudioLocation();
  const [path, query = ''] = location.split('?');
  const params = new URLSearchParams(query);
  const caseId = path.match(/^\/studio\/cases\/([\da-f-]{36})\/?$/i)?.[1] ?? null;
  const invalidCase = path.startsWith(caseRoute + '/') && !caseId;
  const isLab = path === '/studio/scenarios';
  const canGenerate = user.demo || user.workspaceId === 'synthetic_training';
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const [severity, setSeverity] = useState('');
  const [showCases, setShowCases] = useState(false);
  const cases = useResource<Page<CaseRecord>>('/api/cases?' + new URLSearchParams({
    page: String(page), size: '20', ...(status && { status }), ...(severity && { severity })
  }));
  const refreshCases = useCallback(() => {
    setStatus('');
    setSeverity('');
    setPage(0);
    cases.retry();
  }, [cases.retry]);

  return <div className="lp-studio">
    <a className="lp-skip" href="#lp-main">Skip to case</a>
    <header className="lp-header">
      <a href={caseRoute} className="lp-wordmark" onClick={event => visit(event, caseRoute)}>
        <Activity size={25} aria-hidden="true" /> LedgerPulse
      </a>
      <nav aria-label="Studio navigation">
        <a href={caseRoute} aria-current={!isLab ? 'page' : undefined} onClick={event => visit(event, caseRoute)}>Cases</a>
        {canGenerate && <a href="/studio/scenarios" aria-current={isLab ? 'page' : undefined}
          onClick={event => visit(event, '/studio/scenarios')}>Scenario Lab</a>}
        <a href="/studio/operations" onClick={event => visit(event, '/studio/operations')}>Operations</a>
      </nav>
      <div className="lp-identity">
        <span>{user.demo ? 'Isolated demo' : user.workspaceId === 'synthetic_training' ? 'Private training' : user.username}</span>
        <strong>{label(user.role)}</strong>
        <button type="button" onClick={onSignOut} disabled={sessionBusy}>Sign out</button>
      </div>
    </header>
    {sessionMessage && <p className="lp-session-message" role="alert">{sessionMessage}</p>}
    <div className="lp-workbench">
      <aside className={'lp-inbox' + (showCases ? ' lp-inbox-open' : '')} aria-labelledby="inbox-title">
        <div className="lp-inbox-heading">
          <h2 id="inbox-title">Case inbox</h2>
          <button type="button" className="lp-inbox-toggle" aria-expanded={showCases} aria-controls="lp-inbox-list"
            onClick={() => setShowCases(value => !value)}><ListFilter size={16} aria-hidden="true" /> {showCases ? 'Hide cases' : 'Show cases'}</button>
        </div>
        <div className="lp-inbox-body" id="lp-inbox-list">
          <div className="lp-filters">
            <label>Case status<select value={status} onChange={event => { setStatus(event.target.value); setPage(0); }}>
              <option value="">All statuses</option>
              {['OPEN', 'INVESTIGATING', 'RESOLVED', 'WAIVED'].map(value => <option key={value} value={value}>{label(value)}</option>)}
            </select></label>
            <label>Severity<select value={severity} onChange={event => { setSeverity(event.target.value); setPage(0); }}>
              <option value="">All severities</option><option value="HIGH">High</option><option value="MEDIUM">Medium</option>
            </select></label>
          </div>
          {cases.loading && <p role="status" className="lp-muted">Loading cases…</p>}
          {cases.error && <Problem error={cases.error} retry={cases.retry} />}
          {cases.data?.items.length === 0 && <p className="lp-muted">No cases match these filters.</p>}
          <ul className="lp-case-list">
            {cases.data?.items.map(item => {
              const link = caseRoute + '/' + item.id;
              return <li key={item.id}><a href={link} aria-current={caseId === item.id ? 'page' : undefined}
                onClick={event => { visit(event, link); if (event.defaultPrevented) setShowCases(false); }}>
                <strong>{label(item.type)}</strong>
                <span>{label(item.severity)} severity</span>
                <span>{label(item.status)}</span>
              </a></li>;
            })}
          </ul>
          {cases.data && cases.data.totalPages > 1 && <div className="lp-pages" aria-label="Case inbox pagination">
            <button aria-label="Previous page" disabled={!page} onClick={() => setPage(value => value - 1)}><ChevronLeft size={16} /></button>
            <span>{page + 1} / {cases.data.totalPages}</span>
            <button aria-label="Next page" disabled={page + 1 >= cases.data.totalPages}
              onClick={() => setPage(value => value + 1)}><ChevronRight size={16} /></button>
          </div>}
        </div>
      </aside>

      <main id="lp-main" className={'lp-main' + (caseId && !isLab ? '' : ' lp-main-wide')} tabIndex={-1}>
        {isLab ? (canGenerate
          ? <ScenarioLab executionId={params.get('execution')} preferredScenario={params.get('scenario')} onCreated={refreshCases} />
          : <div className="lp-empty"><h1>Scenario Lab</h1><p>Use an isolated demo or private training workspace to generate scenarios.</p></div>)
          : caseId ? <CaseWorkspace key={caseId} id={caseId} query={query} user={user} onCasesChanged={cases.refresh} />
          : <div className="lp-empty">
            <h1>{invalidCase ? 'Case or resource unavailable' : 'Open an investigation'}</h1>
            <p>Choose a case from the inbox{canGenerate ? ' or generate a synthetic one.' : '.'}</p>
            {canGenerate && <a className="lp-primary" href="/studio/scenarios" onClick={event => visit(event, '/studio/scenarios')}>
              Open Scenario Lab <ArrowUpRight size={15} aria-hidden="true" />
            </a>}
          </div>}
      </main>
    </div>
  </div>;
}

function CaseWorkspace({ id, query, user, onCasesChanged }: { id: string; query: string; user: UserSession; onCasesChanged: () => void }) {
  const item = useResource<CaseRecord>(casePath(id));
  const base = item.data ? casePath(id) : null;
  const graph = useResource<EvidenceGraph>(base && base + '/graph');
  const timeline = useResource(base && base + '/timeline', readTimeline);
  const evidence = useResource<Reference[]>(base && base + '/evidence');
  const [playing, setPlaying] = useState(false);
  const [citedPacket, setCitedPacket] = useState<EvidencePacket | null>(null);
  const reduced = useSyncExternalStore(subscribeToMotionPreference, getMotionPreference);
  const params = new URLSearchParams(query);
  const requestedEvidence = params.get('evidence');
  const activeId = params.get('event');
  const packetCitation = params.get('citation');
  const aiOpen = params.get('tab') === 'ai';
  const resolutionOpen = params.get('tab') === 'resolution';
  const activityOpen = params.get('tab') === 'activity';
  const requestId = params.get('request');
  const suggestedAction = params.get('action');
  const fallbackPacket = useResource<EvidencePacket>(packetCitation && !citedPacket ? base && packetPath(id) : null);
  const packet = citedPacket ?? fallbackPacket.data;
  const packetEntry = packetCitation && packet?.packet.investigation.caseId === id.toLowerCase()
    ? evidenceEntry(packet.packet, packetCitation) : undefined;
  const events = timeline.data?.items ?? noEvents;
  const timed = useMemo(() => events.filter(event => event.timestamp !== null), [events]);
  const active = activeId ? events.find(event => event.id === activeId)
    : requestedEvidence ? relatedEvent(events, requestedEvidence) : undefined;
  const nodes = graph.data?.nodes;
  const mismatched = Boolean(requestedEvidence && active && !active.evidenceIds.includes(requestedEvidence));
  const selectable = active?.evidenceIds.filter(ref => nodes?.some(node => node.evidenceId === ref)) ?? [];
  const selected = mismatched || packetCitation ? null : requestedEvidence ?? (selectable.length === 1 ? selectable[0] : null);
  const focused = nodes?.find(node => node.evidenceId === selected);
  const position = timed.findIndex(event => event.id === active?.id);
  const future = useMemo(() => {
    const result = new Set<string>();
    if (position < 0) return result;
    const observed = new Set<string>();
    timed.forEach((event, index) => {
      if (event.provenance === 'DERIVED') return;
      event.evidenceIds.forEach(ref => {
        if (!observed.has(ref) && index > position) result.add(ref);
        observed.add(ref);
      });
    });
    return result;
  }, [position, timed]);

  const update = useCallback((nextEvidence: string | null, nextEvent: string | null, replace = false) => {
    const values = new URLSearchParams(window.location.search);
    values.delete('citation');
    if (nextEvidence) values.set('evidence', nextEvidence); else values.delete('evidence');
    if (nextEvent) values.set('event', nextEvent); else values.delete('event');
    navigateStudio(caseRoute + '/' + id + (values.size ? '?' + values : ''), replace);
  }, [id]);

  const selectEvidence = useCallback((next: string) => {
    setPlaying(false);
    const related = active?.evidenceIds.includes(next) ? active : relatedEvent(events, next);
    update(next, related?.id ?? null);
  }, [active, events, update]);

  const selectEvent = useCallback((event: TimelineEvent, auto = false) => {
    if (!auto) setPlaying(false);
    const available = event.evidenceIds.filter(ref => nodes?.some(node => node.evidenceId === ref));
    const next = selected && available.includes(selected) ? selected
      : available.length === 1 ? available[0] : null;
    update(next, event.id, auto);
  }, [nodes, selected, update]);

  function inspectCitation(ref: string, source: EvidencePacket) {
    const event = events.find(candidate => candidate.id === ref);
    if (event) selectEvent(event);
    else if (nodes?.some(node => node.evidenceId === ref)) selectEvidence(ref);
    else {
      setPlaying(false);
      setCitedPacket(source);
      const values = new URLSearchParams(window.location.search);
      values.delete('evidence');
      values.delete('event');
      const related = relatedEvent(events, ref);
      if (related) values.set('event', related.id);
      values.set('citation', ref);
      navigateStudio(caseRoute + '/' + id + '?' + values);
    }
  }

  function openPanel(tab: 'ai' | 'resolution' | 'activity' | null, resolutionId?: string | null, action?: string) {
    const values = new URLSearchParams(window.location.search);
    if (tab) values.set('tab', tab); else values.delete('tab');
    if (resolutionId) values.set('request', resolutionId); else values.delete('request');
    if (action) values.set('action', action); else values.delete('action');
    navigateStudio(caseRoute + '/' + id + (values.size ? '?' + values : ''));
  }

  function refreshAfterCorrection() {
    setCitedPacket(null);
    item.refresh();
    graph.refresh();
    timeline.refresh();
    evidence.refresh();
    fallbackPacket.refresh();
    onCasesChanged();
  }

  useEffect(() => {
    if (!playing || reduced || position >= timed.length - 1) return;
    const timer = window.setTimeout(() => selectEvent(timed[position + 1], true), 1250);
    return () => window.clearTimeout(timer);
  }, [playing, position, reduced, selectEvent, timed]);
  useEffect(() => {
    const pause = () => setPlaying(false);
    window.addEventListener('popstate', pause);
    return () => window.removeEventListener('popstate', pause);
  }, []);

  if (item.loading) return <p role="status" className="lp-empty">Loading case…</p>;
  if (item.error) return <Problem error={item.error} retry={item.retry} />;
  if (!item.data) return null;

  const finding = nodes?.find(node => node.type === 'EXCEPTION');
  const related = active?.evidenceIds.map(ref => nodes?.find(node => node.evidenceId === ref))
    .filter((node): node is EvidenceNode => Boolean(node)) ?? [];
  const coverage = graph.data?.coverage ?? timeline.data?.coverage;
  const incomplete = coverage && (coverage.omittedEvidence || coverage.auditTruncated || coverage.unreplayableEvidence);
  const invalidSelection = Boolean(mismatched || (requestedEvidence && graph.data && !focused) || (activeId && timeline.data && !active));
  const links = focused ? graph.data?.edges.filter(edge => edge.source === focused.id || edge.target === focused.id)
    .map(edge => ({ edge, node: nodes?.find(node => node.id === (edge.source === focused.id ? edge.target : edge.source)) }))
    .filter(link => Boolean(link.node)) ?? [] : [];
  const isPlaying = playing && !reduced && position < timed.length - 1;

  return <div className="lp-case-grid">
    <div className="lp-case-heading">
      <h1>{label(item.data.type)}</h1>
      <p><span className="lp-status">{item.data.verifiedResolutionId ? 'Verified resolution'
        : item.data.status === 'WAIVED' ? 'Administrative waiver' : label(item.data.status)}</span>
        {finding?.amount !== null && finding?.amount !== undefined && <span className="lp-case-money">{money(finding.amount, finding.currency)} recorded mismatch</span>}</p>
      <div className="lp-evidence-tab">
        <span>Evidence</span>
        <div className="lp-case-tools">
          <button type="button" aria-expanded={aiOpen} aria-controls={aiOpen ? 'lp-ai-brief' : undefined} onClick={() => openPanel(aiOpen ? null : 'ai')}>
            <Search size={16} aria-hidden="true" /> AI investigation
          </button>
          <button type="button" aria-expanded={resolutionOpen} aria-controls={resolutionOpen ? 'lp-resolution' : undefined}
            onClick={() => resolutionOpen ? openPanel(null) : openPanel('resolution', item.data?.verifiedResolutionId)}>
            <Scale size={16} aria-hidden="true" /> Resolution Sandbox
          </button>
          <button type="button" aria-expanded={activityOpen} aria-controls={activityOpen ? 'lp-activity' : undefined}
            onClick={() => activityOpen ? openPanel(null) : openPanel('activity', requestId)}>
            <Activity size={16} aria-hidden="true" /> Case activity
          </button>
        </div>
      </div>
      <p className="lp-case-reason">{item.data.reason}</p>
      {incomplete ? <p className="lp-warning">Evidence coverage is limited.
        {coverage.omittedEvidence ? ' Omitted records: ' + coverage.omittedEvidence + '.' : ''}
        {coverage.auditTruncated ? ' Audit history was truncated.' : ''}
        {coverage.unreplayableEvidence ? ' Records excluded from replay totals: ' + coverage.unreplayableEvidence + '.' : ''}
      </p> : null}
      {invalidSelection && <p role="status" className="lp-warning">That selection is unavailable in this case. <button type="button"
        onClick={() => { setPlaying(false); update(null, null); }}>Clear selection</button></p>}
    </div>
    <div className="lp-inspector-rail">
      <AiBrief id={id} open={aiOpen} reduced={reduced} limitedEvidence={Boolean(incomplete)}
        activeCitation={ref => ref === selected || ref === active?.id || ref === packetCitation}
        onInspect={inspectCitation} onAction={action => openPanel('resolution', null, action)} />
      <aside className="lp-inspector" id="lp-inspector" tabIndex={-1} aria-labelledby="lp-inspector-title">
      <h2 id="lp-inspector-title">Evidence inspector</h2>
      <div className="lp-announcement" role="status">
        {focused ? label(focused.type) + ' selected.' : active ? 'Event selected. ' + related.length + ' evidence records.' : packetEntry ? 'Packet citation selected.' : ''}
      </div>
      {focused ? <motion.div key={focused.evidenceId} initial={reduced ? false : { opacity: 0, x: 5 }}
        animate={{ opacity: 1, x: 0 }} transition={{ duration: reduced ? 0 : .15 }}>
        <p className="lp-inspector-kind">{label(focused.type)}</p>
        <h3>{focused.label}</h3>
        {focused.amount !== null && <p className="lp-inspector-amount">{money(focused.amount, focused.currency)}</p>}
        <dl className="lp-evidence-fields">
          <div><dt>Reference</dt><dd data-selected-reference>{focused.evidenceId}</dd></div>
          <div><dt>Observed at</dt><dd>{time(focused.timestamp)}</dd></div>
          <div><dt>State</dt><dd>{label(focused.status)}</dd></div>
          {focused.expectedSettlementDate && <div><dt>Expected settlement</dt><dd>{focused.expectedSettlementDate}</dd></div>}
          {evidence.data?.filter(ref => ref.kind + ':' + ref.recordId === selected).map(ref => (
            <div key={ref.recordId}><dt>Ledger record</dt><dd>{ref.identifier}</dd></div>
          ))}
        </dl>
        {evidence.error && <Problem error={evidence.error} retry={evidence.retry} />}
        {focused.anomalies.length > 0 && <p className="lp-inspector-note">{focused.anomalies.map(label).join(', ')}</p>}
        {links.length > 0 && <section className="lp-related" aria-label="Recorded relationships">
          <h3>Recorded relationships</h3><ul>{links.map(({ edge, node }) => node && <li key={edge.id}>
            <button type="button" onClick={() => selectEvidence(node.evidenceId)}>
              <small>{label(edge.type)}</small><br />{label(node.type)} {node.label}
            </button></li>)}</ul>
        </section>}
      </motion.div> : packetEntry ? <div>
        <p className="lp-inspector-kind">{packetEntry.source}</p>
        <h3>{packetEntry.label}</h3>
        <dl className="lp-evidence-fields">
          <div><dt>Reference</dt><dd data-selected-reference>{packetCitation}</dd></div>
          <div><dt>Recorded time</dt><dd>{time(packetEntry.timestamp)}</dd></div>
          {packetEntry.amount !== null && <div><dt>Amount</dt><dd>{money(packetEntry.amount, packetEntry.currency)}</dd></div>}
        </dl>
        <p className="lp-inspector-note">{active
          ? 'This citation links to the selected replay event. No matching graph node was loaded.'
          : 'This citation has no matching node or event in the loaded graph and replay.'}</p>
      </div> : <p className="lp-inspector-note">{packetCitation
        ? fallbackPacket.loading ? 'Loading cited evidence…' : 'This citation is unavailable in the current evidence packet.'
        : active ? related.length ? 'Select one of the event’s evidence records to inspect it.'
          : 'This replay event has no matching graph record.'
        : 'Select a transaction or replay event to inspect its evidence.'}</p>}
      {related.length > 1 && <section className="lp-related" aria-label="Evidence linked to selected event">
        <h3>Linked evidence</h3><ul>{related.map(node => <li key={node.id}><button type="button"
          aria-pressed={node.evidenceId === selected} onClick={() => selectEvidence(node.evidenceId)}>{label(node.type)} {node.label}</button></li>)}</ul>
      </section>}
      </aside>
    </div>
    <div className="lp-case-canvas">
      {resolutionOpen && <ResolutionSandbox key={(requestId ?? '') + ':' + (suggestedAction ?? '')}
        item={item.data} user={user} requestId={requestId} suggested={suggestedAction} reduced={reduced}
        mismatch={finding?.amount ?? null} currency={finding?.currency ?? null} onEvidence={selectEvidence}
        onRoute={next => openPanel('resolution', next)} onActivity={next => openPanel('activity', next)}
        onRefresh={refreshAfterCorrection} />}
      {activityOpen && <CaseActivity item={item.data} requestId={requestId} reduced={reduced}
        onSelect={next => openPanel('activity', next)} onReview={next => openPanel('resolution', next)} onEvidence={selectEvidence} />}
      {graph.loading && <p role="status" className="lp-loading-canvas">Loading transaction evidence…</p>}
      {graph.error && <Problem error={graph.error} retry={graph.retry} />}
      {graph.data && nodes?.length ? <>
        <Suspense fallback={<p role="status" className="lp-loading-canvas">Loading canvas…</p>}>
          <EvidenceCanvas graph={graph.data} selected={selected} future={future} onSelect={selectEvidence} />
        </Suspense>
        <section className="lp-evidence-list" aria-labelledby="lp-evidence-list-title">
          <h2 id="lp-evidence-list-title">Evidence records</h2>
          <ul>{nodes.map(node => <li key={node.id}>
            <button type="button" aria-pressed={selected === node.evidenceId} onClick={() => selectEvidence(node.evidenceId)}>
              <span><strong>{label(node.type)}</strong> {node.label}</span><small>{node.amount === null ? time(node.timestamp) : money(node.amount, node.currency)}</small>
            </button></li>)}</ul>
        </section>
        {!nodes.some(node => ['ORDER', 'PAYMENT', 'REFUND', 'SETTLEMENT'].includes(node.type))
          && <p className="lp-warning">No historical transaction records were captured for this case.</p>}
      </> : graph.data && <p className="lp-muted">No graph evidence is available.</p>}
    </div>
    <div className="lp-case-replay">
      {timeline.loading && <p role="status" className="lp-muted">Loading chronological events…</p>}
      {timeline.error && <Problem error={timeline.error} retry={timeline.retry} />}
      {timeline.data && <TimeMachine timeline={timeline.data} active={active} evidenceId={selected}
        playing={isPlaying} reduced={reduced} onSelect={selectEvent}
        onStep={step => { const next = timed[position + step]; if (next) selectEvent(next); }}
        onPlay={() => {
          if (isPlaying) setPlaying(false);
          else {
            if (position < 0 || position === timed.length - 1) selectEvent(timed[0]);
            setPlaying(true);
          }
        }} />}
    </div>
  </div>;
}
