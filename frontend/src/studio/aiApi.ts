import { request } from '../api';
import { casePath } from './studioApi';

type Finding = { interpretation: string; citations: string[] };
type ObservedFact = { citation: string; field: 'TYPE' | 'AMOUNT' | 'CURRENCY' | 'STATUS'; value: string };
type Recommendation = { action: string; citations: string[] };
type Investigation = {
  caseSummary: string;
  probableRootCause: Finding | null;
  findings: Finding[];
  observedFacts: ObservedFact[];
  policyReferences: string[];
  recommendedActions: Recommendation[];
  uncertainties: string[];
  limitations: string[];
  nextInvestigationSteps: string[];
};
export type ValidatedBrief = {
  provider: 'offline' | 'bedrock';
  model: string;
  simulated: boolean;
  packetVersion: string;
  validation: { accepted: true; verifiedFactCount: number };
  investigation: Investigation;
};
export type PolicyPassage = { documentId: string; version: string; passageId: string; scope: string; text: string };
export type EvidencePacket = {
  packetVersion: string;
  packet: {
    investigation: { caseId: string };
    observations: { id: string; type: string; label: string; timestamp: string | null; amount: string | null; currency: string | null; status: string | null }[];
    timeline: { id: string; type: string; timestamp: string | null }[];
    recordedActivity: { eventId: string; action: string; occurredAt: string }[];
    resolution: { availableActions: string[] };
    policyReferences: string[];
    policies: PolicyPassage[];
    limitations: string[];
  };
};

export const packetPath = (id: string) => casePath(id) + '/evidence-packet';
export const policyKey = (passage: PolicyPassage) => passage.documentId + '@' + passage.version + '#' + passage.passageId;

export function evidenceEntry(packet: EvidencePacket['packet'], ref: string) {
  const observation = packet.observations.find(value => value.id === ref);
  if (observation) return { ...observation, source: 'Packet observation' };
  const event = packet.timeline.find(value => value.id === ref);
  if (event) return { ...event, label: event.type, amount: null, currency: null, source: 'Packet timeline event' };
  const activity = packet.recordedActivity.find(value => 'activity:' + value.eventId === ref);
  if (activity) return { label: activity.action, timestamp: activity.occurredAt, amount: null, currency: null, source: 'Recorded activity' };
}

function object(value: unknown): value is Record<string, unknown> {
  return Boolean(value && typeof value === 'object' && !Array.isArray(value));
}
function list<T>(value: unknown, check: (item: unknown) => item is T): value is T[] {
  return Array.isArray(value) && value.length <= 12 && value.every(check);
}
function text(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0 && value.length <= 1000;
}
function finding(value: unknown): value is Finding {
  return object(value) && text(value.interpretation) && list(value.citations, text) && value.citations.length > 0;
}
function fact(value: unknown): value is ObservedFact {
  return object(value) && text(value.citation) && text(value.value)
    && (value.field === 'TYPE' || value.field === 'AMOUNT' || value.field === 'CURRENCY' || value.field === 'STATUS');
}
function recommendation(value: unknown): value is Recommendation {
  return object(value) && text(value.action) && list(value.citations, text) && value.citations.length > 0;
}

export function isValidatedBrief(value: unknown): value is ValidatedBrief {
  if (!object(value) || !object(value.validation) || !object(value.investigation)) return false;
  const brief = value.investigation;
  return ((value.provider === 'offline' && value.simulated === true) || (value.provider === 'bedrock' && value.simulated === false))
    && text(value.model) && text(value.packetVersion) && value.validation.accepted === true
    && list(brief.observedFacts, fact) && value.validation.verifiedFactCount === brief.observedFacts.length
    && text(brief.caseSummary) && (brief.probableRootCause === null || finding(brief.probableRootCause))
    && list(brief.findings, finding) && list(brief.policyReferences, text) && list(brief.recommendedActions, recommendation)
    && list(brief.uncertainties, text) && list(brief.limitations, text) && list(brief.nextInvestigationSteps, text);
}

export function isBoundToPacket(brief: ValidatedBrief, packet: EvidencePacket['packet']) {
  const investigation = brief.investigation;
  const citations = [...(investigation.probableRootCause?.citations ?? []),
    ...investigation.findings.flatMap(({ citations }) => citations),
    ...investigation.observedFacts.map(({ citation }) => citation),
    ...investigation.recommendedActions.flatMap(({ citations }) => citations)];
  return citations.every(ref => evidenceEntry(packet, ref))
    && investigation.observedFacts.every(({ citation, field, value }) => {
      const row = packet.observations.find(observation => observation.id === citation);
      return row && { TYPE: row.type, AMOUNT: row.amount, CURRENCY: row.currency, STATUS: row.status }[field] === value;
    })
    && investigation.policyReferences.every(ref => packet.policyReferences.includes(ref) && packet.policies.some(passage => policyKey(passage) === ref))
    && investigation.recommendedActions.every(({ action }) => packet.resolution.availableActions.includes(action));
}

export function validationCodes(body: unknown) {
  if (!object(body) || !object(body.validation) || !Array.isArray(body.validation.errors)) return [];
  return body.validation.errors.filter((code): code is string => typeof code === 'string' && /^[A-Z_]{1,80}$/.test(code)).slice(0, 12);
}

export function runInvestigation(id: string, signal: AbortSignal) {
  return request<unknown>(casePath(id) + '/ai-investigation', { method: 'POST', signal });
}
