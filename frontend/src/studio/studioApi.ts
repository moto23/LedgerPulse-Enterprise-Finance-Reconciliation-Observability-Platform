import { request } from '../api';

export type CaseRecord = {
  id: string;
  title: string;
  type: string;
  severity: 'HIGH' | 'MEDIUM';
  status: string;
  reason: string;
  assignee: string | null;
  runId: number;
  sourceResultId: number;
  scenarioId: string | null;
  verifiedResolutionId: string | null;
};
export type Page<T> = { items: T[]; page: number; totalPages: number; totalElements: number };
export type Coverage = { omittedEvidence: number; auditTruncated: boolean; unreplayableEvidence: number };
export type EvidenceNode = {
  id: string;
  evidenceId: string;
  type: string;
  label: string;
  amount: string | null;
  currency: string | null;
  status: string | null;
  timestamp: string | null;
  expectedSettlementDate: string | null;
  anomalies: string[];
};
export type EvidenceLink = { id: string; source: string; target: string; type: string };
export type EvidenceGraph = { nodes: EvidenceNode[]; edges: EvidenceLink[]; coverage: Coverage };
export type Reference = { recordId: number; kind: string; identifier: string; orderIdentifier?: string; paymentIdentifier?: string };
export type CurrencyState = {
  currency: string;
  ordered: string;
  paid: string;
  refunded: string;
  settled: string;
  netCaptured: string;
};
export type TimelineEvent = {
  id: string;
  type: string;
  timestamp: string | null;
  provenance: 'LEDGER_OBSERVATION' | 'RECORDED_AUDIT' | 'DERIVED';
  evidenceIds: string[];
  description: string;
  change: { bucket: string; currency: string; amount: string } | null;
  stateAfter: CurrencyState[] | null;
};
type TimelinePage = Page<TimelineEvent> & { coverage: Coverage };
export type Timeline = { items: TimelineEvent[]; coverage: Coverage };
export type Scenario = { scenario: string; description: string; expectedStatus: string };
export type Execution = { id: string; runId: number; status: string; errorMessage: string | null };

export const casePath = (id: string) => '/api/cases/' + encodeURIComponent(id);

export async function readTimeline(path: string, signal: AbortSignal): Promise<Timeline> {
  const page = (index: number) => request<TimelinePage>(path + '?size=100&page=' + index, { signal });
  const first = await page(0);
  // The server bounds the projection to 200 evidence rows, 50 audit rows and one derived finding.
  const rest = await Promise.all(Array.from({ length: Math.max(0, Math.min(3, first.totalPages) - 1) },
    (_, index) => page(index + 1)));
  return { items: [first, ...rest].flatMap(part => part.items), coverage: first.coverage };
}

export function startScenario(scenario: string, seed: number, key: string, signal: AbortSignal) {
  return request<Execution>('/api/scenarios/executions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    body: JSON.stringify({ scenario, seed }),
    signal
  });
}
