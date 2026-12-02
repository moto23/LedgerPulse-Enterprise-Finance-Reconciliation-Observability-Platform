import { useEffect, useRef, useState } from 'react';
import { motion } from 'motion/react';
import { ApiError, request } from '../api';
import { isBoundToPacket, isValidatedBrief, packetPath, policyKey, runInvestigation, validationCodes,
  type EvidencePacket, type ValidatedBrief } from './aiApi';
import { label } from './studioState';
import './ai-brief.css';

type Notice = { title: string; detail: string };
const stale = { title: 'Stale evidence', detail: 'The case evidence changed. Run a new investigation against the current packet.' };
const invalid = { title: 'Validation failed', detail: 'The response could not be verified against this case. No findings were shown.' };

function failure(error: unknown): Notice {
  if (error instanceof ApiError) {
    if (error.status === 503 && error.message === 'AI_DISABLED') {
      return { title: 'AI is disabled', detail: 'You can continue investigating with the graph, timeline and evidence inspector.' };
    }
    if (error.status === 422) {
      const codes = validationCodes(error.body);
      return codes.includes('PACKET_VERSION_MISMATCH') ? stale : {
        ...invalid, detail: invalid.detail + (codes.length ? ' ' + codes.map(label).join(', ') + '.' : '')
      };
    }
    if (error.status === 403 || error.status === 404) {
      return { title: 'Investigation unavailable for this session', detail: 'Check case access or sign in again.' };
    }
    if (error.status === 429) return { title: 'Investigation capacity reached', detail: 'Try again after an active request finishes.' };
    if (error.status === 504) return { title: 'Investigation timed out', detail: 'Try again when the provider is ready.' };
  }
  return { title: 'Provider or evidence unavailable', detail: 'Try again or continue reviewing the case manually.' };
}

export default function AiBrief({ id, open, reduced, limitedEvidence, activeCitation, onInspect, onAction }: {
  id: string;
  open: boolean;
  reduced: boolean;
  limitedEvidence: boolean;
  activeCitation: (ref: string) => boolean;
  onInspect: (ref: string, packet: EvidencePacket) => void;
  onAction: (action: string) => void;
}) {
  const pending = useRef<AbortController | null>(null);
  const [working, setWorking] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [result, setResult] = useState<{ brief: ValidatedBrief; packet: EvidencePacket } | null>(null);
  const [policy, setPolicy] = useState<string | null>(null);
  useEffect(() => () => pending.current?.abort(), []);

  async function investigate() {
    if (pending.current) return;
    const requestController = new AbortController();
    pending.current = requestController;
    const signal = AbortSignal.any([requestController.signal, AbortSignal.timeout(40_000)]);
    setWorking(true);
    setNotice(null);
    setResult(null);
    setPolicy(null);
    try {
      const brief = await runInvestigation(id, signal);
      if (requestController.signal.aborted) return;
      if (!isValidatedBrief(brief)) {
        setNotice(invalid);
        return;
      }
      const packet = await request<EvidencePacket>(packetPath(id), { signal });
      if (requestController.signal.aborted) return;
      if (packet?.packet?.investigation?.caseId !== id.toLowerCase() || packet.packetVersion !== brief.packetVersion) {
        setNotice(stale);
        return;
      }
      if (!isBoundToPacket(brief, packet.packet)) {
        setNotice(invalid);
        return;
      }
      setResult({ brief, packet });
    } catch (error) {
      if (!requestController.signal.aborted) setNotice(failure(error));
    } finally {
      pending.current = null;
      if (!requestController.signal.aborted) setWorking(false);
    }
  }

  if (!open) return null;
  return <motion.section className="lp-ai-brief" id="lp-ai-brief" aria-labelledby="lp-ai-title"
    initial={reduced ? false : { opacity: .65, y: 4 }} animate={{ opacity: 1, y: 0 }}
    transition={{ duration: reduced ? 0 : .16 }}>
    <header className="lp-ai-heading">
      <h2 id="lp-ai-title">AI investigation</h2>
      {!result && <p>Request an advisory brief for this case.</p>}
      <button type="button" className={result ? 'lp-ai-rerun' : 'lp-primary'} disabled={working} onClick={investigate}>
        {working ? 'Investigating…' : result ? 'Run new investigation' : 'Run investigation'}
      </button>
    </header>
    <div className="lp-ai-content">
      {(limitedEvidence || (result && result.packet.packet.observations.every(({ type }) => type === 'EXCEPTION'))) &&
        <p className="lp-ai-state">Incomplete evidence. Review the case coverage and treat the brief as advisory.</p>}
      {working && <p className="lp-ai-state" role="status">Investigating this case and checking the evidence.</p>}
      {notice && <div className="lp-ai-state" role="alert"><strong>{notice.title}</strong><p>{notice.detail}</p></div>}
      {result && <BriefResult {...result} policy={policy} onPolicy={setPolicy}
        activeCitation={activeCitation} onInspect={ref => onInspect(ref, result.packet)} onAction={onAction} />}
    </div>
  </motion.section>;
}

function BriefResult({ brief, packet, policy, onPolicy, activeCitation, onInspect, onAction }: {
  brief: ValidatedBrief;
  packet: EvidencePacket;
  policy: string | null;
  onPolicy: (reference: string | null) => void;
  activeCitation: (ref: string) => boolean;
  onInspect: (ref: string) => void;
  onAction: (action: string) => void;
}) {
  const result = brief.investigation;
  const passage = packet.packet.policies.find(candidate => policyKey(candidate) === policy);
  const limitations = [...new Set([...packet.packet.limitations, ...result.limitations])];
  function citations(refs: string[]) {
    return <div className="lp-ai-citations">{[...new Set(refs)].map(ref => <button type="button" key={ref}
      aria-label={'Inspect evidence ' + ref} aria-pressed={activeCitation(ref)} onClick={() => onInspect(ref)}>
      <code>{ref}</code></button>)}</div>;
  }
  return <>
    <div className="lp-ai-provider" role="status">
      <strong>Validated advisory</strong>
      <span>{brief.provider === 'offline' ? 'Offline fixture' : 'Live Amazon Bedrock'}</span>
    </div>
    <p className="lp-ai-model">{brief.provider === 'offline' ? 'Deterministic example' : brief.model}</p>
    <p className="lp-ai-summary">{result.caseSummary}</p>
    <section>
      <h3>Observed facts</h3>
      {result.observedFacts.length ? <ul>{result.observedFacts.map(({ field, value, citation }, index) =>
        <li key={index}><p className="lp-ai-fact"><span>{label(field)}</span>
          <strong>{field === 'TYPE' || field === 'STATUS' ? label(value) : value}</strong></p>
          {citations([citation])}</li>)}</ul> : <p>No typed observations were returned.</p>}
      <a className="lp-ai-inspector-link" href="#lp-inspector">Go to the evidence inspector</a>
    </section>
    <section>
      <h3>Interpretation</h3>
      {result.probableRootCause
        ? <div><p><strong>Probable root cause</strong></p><p>{result.probableRootCause.interpretation}</p>
          {citations(result.probableRootCause.citations)}</div>
        : <p>No probable root cause was provided.</p>}
      {result.findings.length > 0 && <ul>{result.findings.map((finding, index) =>
        <li key={index}><p>{finding.interpretation}</p>{citations(finding.citations)}</li>)}</ul>}
    </section>
    <section>
      <h3>Policy evidence</h3>
      {result.policyReferences.length ? <div className="lp-ai-citations">{[...new Set(result.policyReferences)].map(ref => <button
        type="button" key={ref} aria-expanded={ref === policy} aria-controls="lp-ai-policy"
        onClick={() => onPolicy(ref === policy ? null : ref)}>{ref.split('@')[0].replaceAll('-', ' ')}</button>)}</div>
        : <p>No policy passages were cited.</p>}
      <div id="lp-ai-policy" hidden={!passage}>
        {passage && <section className="lp-ai-policy" aria-label="Cited policy passage">
          <h4>{passage.documentId}</h4>
          <p>{passage.scope === 'SHARED_SYNTHETIC' ? 'Shared synthetic guidance' : label(passage.scope)}</p>
          <p className="lp-ai-model">Version {passage.version} / Passage {passage.passageId}</p>
          <p className="lp-ai-policy-text">{passage.text}</p>
        </section>}
      </div>
    </section>
    <section>
      <h3>Suggested actions</h3>
      {result.recommendedActions.length ? <ul>{result.recommendedActions.map(({ action, citations: refs }, index) =>
        <li key={index}><strong>{label(action)}</strong>{citations(refs)}
          <button type="button" onClick={() => onAction(action)}>Open in Resolution Sandbox</button></li>)}</ul>
        : <p>No supported corrective action was suggested.</p>}
      <p className="lp-ai-note">Recommendations are advisory. Financial changes require a separate Resolution Sandbox workflow and approval.</p>
    </section>
    {result.nextInvestigationSteps.length > 0 && <section><h3>Next investigation steps</h3>
      <ul>{result.nextInvestigationSteps.map((step, index) => <li key={index}>{step}</li>)}</ul></section>}
    <section>
      <h3>Uncertainty and evidence limits</h3>
      <p className="lp-ai-note">Validation checks references and typed facts. Review whether the evidence supports each interpretation.</p>
      <ul>{[...new Set([...result.uncertainties, ...limitations])].map(text => <li key={text}>{text}</li>)}</ul>
    </section>
  </>;
}
