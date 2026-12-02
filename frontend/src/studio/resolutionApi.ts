import { request, type ExceptionWorkflowEvent } from '../api';
import { casePath } from './studioApi';

export type Balance = { currency: string; ordered: string; paid: string; refunded: string; settled: string; netCaptured: string; classification: string };
export type Discrepancy = {
  status: 'AVAILABLE' | 'NOT_APPLICABLE' | 'UNAVAILABLE'; currency: string | null; basis: string | null;
  currentAmount: string | null; projectedAmount: string | null; absoluteReduction: string | null;
  percentageReduction: string | null; limitation: string | null;
};
export type Proposal = {
  caseId: string; supported: boolean; action: string | null; version: string | null; validation: string;
  before: Balance | null; after: Balance | null; evidenceIds: string[];
  discrepancy?: Discrepancy;
  postings: { kind: string; sourceRow: number; evidenceId: string; amount: string; currency: string }[];
};
export type ResolutionStatus = 'SUBMITTED' | 'APPROVED' | 'REJECTED' | 'CANCELLED' | 'EXECUTED';
export type ResolutionSummary = { id: string; status: ResolutionStatus; requester: string; createdAt: string };
export type Resolution = Omit<ResolutionSummary, 'createdAt'> & {
  caseId: string; proposal: Proposal;
  history: { status: ResolutionStatus; actor: string; reason: string | null; at: string }[];
};
export type AvailableActions = { actions: string[]; validation: string };
export type Decision = 'approve' | 'reject' | 'cancel' | 'execute';

const moneyFields = new Set(['amount', 'ordered', 'paid', 'refunded', 'settled', 'netCaptured',
  'currentAmount', 'projectedAmount', 'absoluteReduction', 'percentageReduction']);
const fieldToken = /("(?:[^"\\]|\\.)*")(?:\s*:\s*(-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?)(?=\s*[,}]))?/g;

function decimalText(token: string) {
  const [value, exponent] = token.toLowerCase().split('e');
  if (exponent === undefined) return token;
  const shift = Number(exponent);
  if (!Number.isInteger(shift) || Math.abs(shift) > 1000) throw new Error('Unrecognized monetary scale.');
  const negative = value.startsWith('-');
  const [whole, fraction = ''] = (negative ? value.slice(1) : value).split('.');
  const digits = whole + fraction;
  const point = whole.length + shift;
  const plain = point <= 0 ? '0.' + '0'.repeat(-point) + digits
    : point >= digits.length ? digits + '0'.repeat(point - digits.length)
      : digits.slice(0, point) + '.' + digits.slice(point);
  return (negative ? '-' : '') + plain.replace(/^0+(?=\d)/, '');
}

// Capture the JSON decimal lexeme before native parsing can round it.
export function decodeResolution<T>(body: string): T {
  return JSON.parse(body.replace(fieldToken, (token, key: string, value: string | undefined) =>
    value !== undefined && moneyFields.has(JSON.parse(key))
      ? key + ':' + JSON.stringify(decimalText(value)) : token)) as T;
}

export const resolutionPath = (id: string) => '/api/resolutions/' + encodeURIComponent(id);
export const resolutionList = (id: string) => casePath(id) + '/resolutions';
export const readResolution = (path: string, signal: AbortSignal) =>
  request<Resolution>(path, { signal }, decodeResolution);

function jsonWrite(method: 'POST' | 'PATCH', signal: AbortSignal, body: object, key?: string) {
  const headers = new Headers({ 'Content-Type': 'application/json' });
  if (key) headers.set('Idempotency-Key', key);
  return { method, signal, headers, body: JSON.stringify(body) };
}

export function simulate(id: string, signal: AbortSignal) {
  return request<Proposal>(casePath(id) + '/resolution-simulation', { method: 'POST', signal }, decodeResolution);
}
export function submitProposal(id: string, version: string, key: string, signal: AbortSignal) {
  return request<Resolution>(resolutionList(id), jsonWrite('POST', signal, { version }, key), decodeResolution);
}
export function decide(id: string, decision: Decision, reason: string, signal: AbortSignal) {
  return request<Resolution>(resolutionPath(id) + '/' + decision, decision === 'execute'
    ? { method: 'POST', signal } : jsonWrite('POST', signal, { reason }), decodeResolution);
}
export const workflowPath = (source: number) => '/api/dashboard/exceptions/' + source + '/events';
export async function waive(source: number, assignee: string | null, reason: string, signal: AbortSignal) {
  const [latest] = await request<ExceptionWorkflowEvent[]>(workflowPath(source), { signal });
  await request('/api/dashboard/exceptions/' + source, jsonWrite('PATCH', signal, {
    operationalStatus: 'WAIVED', resolutionReason: reason,
    assignee: latest ? latest.assigneeAfter : assignee, operationsNote: latest?.note
  }));
}
