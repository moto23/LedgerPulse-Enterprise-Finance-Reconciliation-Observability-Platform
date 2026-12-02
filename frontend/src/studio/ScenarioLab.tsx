import { useEffect, useRef, useState } from 'react';
import { FlaskConical } from 'lucide-react';
import { ApiError, request } from '../api';
import { startScenario, type CaseRecord, type Execution, type Page, type Scenario } from './studioApi';
import { label, navigateStudio, useResource } from './studioState';

const inbox = '/studio/cases';
const terminal = new Set(['COMPLETED', 'FAILED', 'CANCELLED']);

export default function ScenarioLab({ executionId, preferredScenario, onCreated }: {
  executionId: string | null;
  preferredScenario: string | null;
  onCreated: () => void;
}) {
  const scenarios = useResource<Scenario[]>('/api/scenarios');
  const [scenario, setScenario] = useState('');
  const [seed, setSeed] = useState('42');
  const [busy, setBusy] = useState(false);
  const [execution, setExecution] = useState<Execution | null>(null);
  const [matches, setMatches] = useState<CaseRecord[] | null>(null);
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  const submission = useRef<{ scenario: string; seed: number; key: string } | null>(null);
  const submitRequest = useRef<AbortController | null>(null);
  const selected = scenario || scenarios.data?.find(item => item.scenario === preferredScenario)?.scenario || scenarios.data?.[0]?.scenario || '';

  useEffect(() => () => submitRequest.current?.abort(), []);

  useEffect(() => {
    if (!executionId) return;
    const controller = new AbortController();
    const deadline = Date.now() + 60_000;
    let timer: number | undefined;
    async function poll() {
      try {
        const record = await request<Execution>('/api/scenarios/executions/' + encodeURIComponent(executionId!), {
          signal: controller.signal
        });
        if (controller.signal.aborted) return;
        setExecution(record);
        if (record.status === 'COMPLETED') {
          const cases = await request<Page<CaseRecord>>('/api/cases?scenarioId=' + encodeURIComponent(record.id), {
            signal: controller.signal
          });
          if (controller.signal.aborted) return;
          onCreated();
          if (cases.totalElements === 1) navigateStudio(inbox + '/' + cases.items[0].id);
          else setMatches(cases.items);
        } else if (!terminal.has(record.status)) {
          if (Date.now() >= deadline) setError('The scenario is still running. Check its status again.');
          else timer = window.setTimeout(() => void poll(), 900);
        }
      } catch (failure) {
        if (!controller.signal.aborted) setError((failure as Error).message);
      }
    }
    void poll();
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [executionId, onCreated, retry]);

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitRequest.current || !selected || !seed.trim() || !Number.isSafeInteger(Number(seed))) return;
    const payload = { scenario: selected, seed: Number(seed) };
    if (submission.current?.scenario !== payload.scenario || submission.current.seed !== payload.seed) {
      submission.current = { ...payload, key: crypto.randomUUID() };
    }
    const controller = new AbortController();
    submitRequest.current = controller;
    setBusy(true);
    setError('');
    try {
      const record = await startScenario(payload.scenario, payload.seed, submission.current.key, controller.signal);
      if (controller.signal.aborted) return;
      submission.current = null;
      setExecution(record);
      setMatches(null);
      navigateStudio('/studio/scenarios?execution=' + encodeURIComponent(record.id));
    } catch (failure) {
      if (controller.signal.aborted) return;
      setError(failure instanceof ApiError && failure.status === 409
        ? 'A scenario or reconciliation run is already active. Check Operations and retry.'
        : (failure as Error).message);
    } finally {
      submitRequest.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  const running = Boolean(executionId && (!execution || !terminal.has(execution.status)));
  return (
    <section className="lp-scenario" aria-labelledby="scenario-title">
      <FlaskConical size={25} aria-hidden="true" />
      <h1 id="scenario-title">Scenario Lab</h1>
      <p>Generate a synthetic discrepancy and open its persisted investigation.</p>
      {scenarios.loading && <p role="status">Loading scenarios…</p>}
      {scenarios.error && <p role="alert">{scenarios.error.message} <button onClick={scenarios.retry}>Retry</button></p>}
      {scenarios.data?.length === 0 && <p>No scenarios are available in this workspace.</p>}
      {Boolean(scenarios.data?.length) && <form onSubmit={submit} className="lp-scenario-form">
        <label>Scenario
          <select value={selected} onChange={event => setScenario(event.target.value)} disabled={busy || running}>
            {scenarios.data?.map(item => <option key={item.scenario} value={item.scenario}>{label(item.scenario)}</option>)}
          </select>
        </label>
        <label>Seed
          <input type="number" step="1" value={seed} onChange={event => setSeed(event.target.value)} required disabled={busy || running} />
        </label>
        <p>{scenarios.data?.find(item => item.scenario === selected)?.description}</p>
        <button className="lp-primary" disabled={busy || running}>{busy ? 'Submitting…' : 'Generate scenario'}</button>
      </form>}
      {execution && <p role="status">Scenario status: {label(execution.status)}{execution.errorMessage ? '. ' + execution.errorMessage : ''}</p>}
      {running && !execution && !error && <p role="status">Checking scenario status…</p>}
      {error && <div role="alert" className="lp-warning">{error} {executionId && <button onClick={() => {
        setError('');
        setRetry(value => value + 1);
      }}>Check status</button>}</div>}
      {matches && (matches.length ? <ul>{matches.map(item =>
        <li key={item.id}><a href={inbox + '/' + item.id}>{item.title}</a></li>)}</ul>
        : <p>Reconciliation completed without an investigation case.</p>)}
    </section>
  );
}
