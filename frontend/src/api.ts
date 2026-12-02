export type DashboardSummary = {
  runId: number | null;
  totalOrders: number;
  matchedCount: number;
  exceptionCount: number;
  totalOrderAmount: number;
  totalPaidAmount: number;
  totalMismatchAmount: number;
  statusBreakdown: Record<string, number>;
};

export type ExceptionRow = {
  id: number;
  status: string;
  orderId: string | null;
  paymentId: string | null;
  reason: string;
  orderAmount: number | null;
  paidAmount: number | null;
  refundedAmount: number | null;
  mismatchAmount: number | null;
  currency: string | null;
  expectedSettlementDate: string | null;
  actualSettlementAt: string | null;
  operationalStatus: string;
  assignee: string | null;
  operationsNote: string | null;
  resolutionReason: string | null;
  resolvedAt: string | null;
  createdAt: string;
};

export type ExceptionPage = {
  items: ExceptionRow[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
};

export type ImportJob = {
  id: number;
  importType: string;
  filename: string;
  status: string;
  rowsProcessed: number;
  errorCount: number;
  durationMs: number | null;
  fileHash: string | null;
  sourceBatchId: string | null;
  idempotencyKey: string | null;
  message: string;
  createdAt: string;
};

export type ImportQualitySummary = {
  recentJobCount: number;
  completedJobCount: number;
  failedJobCount: number;
  rowsProcessed: number;
  errorCount: number;
  errorRate: number;
  topErrorColumns: Array<{
    columnName: string | null;
    errorCount: number;
  }>;
};

export type ReconciliationRun = {
  id: number;
  status: string;
  startedAt: string;
  finishedAt: string | null;
  businessDate: string | null;
  provider: string | null;
  currency: string | null;
  cutoffTimezone: string;
  settlementGraceDays: number;
  refundToleranceAmount: number;
  totalOrders: number;
  totalPayments: number;
  matchedCount: number;
  exceptionCount: number;
  resultCount: number;
  durationMs: number | null;
  progressPercent: number;
  cancelRequested: boolean;
  errorMessage: string | null;
  ruleVersion: string;
  datasetSnapshot: string | null;
  configHash: string | null;
};

export type ReconciliationRunRequest = {
  businessDate?: string;
  provider?: string;
  currency?: string;
  cutoffTimezone?: string;
  settlementGraceDays?: number;
  refundToleranceAmount?: number;
};

export type ExceptionWorkflowEvent = {
  id: number;
  resultId: number;
  fromStatus: string | null;
  toStatus: string | null;
  assigneeBefore: string | null;
  assigneeAfter: string | null;
  note: string | null;
  resolutionReason: string | null;
  actor: string;
  createdAt: string;
};

export type AuditLog = {
  id: number;
  actor: string;
  action: string;
  entityType: string;
  entityId: string;
  message: string;
  createdAt: string;
};

const API_BASE_URL = import.meta.env.VITE_API_BASE_URL ?? (import.meta.env.DEV ? 'http://localhost:8080' : '');
export type UserSession = {
  username: string;
  role: 'ANALYST' | 'MANAGER';
  workspaceId: string;
  demo: boolean;
  expiresAt: string | null;
  displayName?: string;
  email?: string | null;
  emailVerified?: boolean;
  profileEditable?: boolean;
};

export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly body?: unknown) {
    super(message);
  }
}

export async function request<T>(path: string, options?: RequestInit, decode?: (text: string) => T): Promise<T> {
  const headers = new Headers(options?.headers);
  if (options?.method && options.method !== 'GET') {
    const csrf = await request<{ headerName: string; token: string }>('/api/auth/csrf', { signal: options.signal });
    headers.set(csrf.headerName, csrf.token);
  }
  const signal = options?.signal ?? AbortSignal.timeout(options?.method && options.method !== 'GET' ? 90_000 : 20_000);
  const response = await fetch(`${API_BASE_URL}${path}`, { ...options, headers, credentials: 'include', signal });
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    const message = response.status === 401
      ? (path === '/api/auth/login' ? 'Sign-in failed. Check your credentials or start an isolated demo.' : 'Session expired. Sign in again or resume an isolated demo.')
      : typeof body?.message === 'string' ? body.message
      : response.status === 403 ? 'This session is not authorized for the requested action.'
      : response.status === 429 ? 'Request limit reached. Wait briefly and retry.'
      : response.status === 507 ? 'This personal workspace has reached its storage limit. Contact the deployment operator.'
      : `Request failed with ${response.status}`;
    if (response.status === 401 && !path.startsWith('/api/auth/')) {
      window.dispatchEvent(new Event('ledgerpulse-session-expired'));
    }
    throw new ApiError(message, response.status, body);
  }
  if (response.status === 204) {
    return null as T;
  }
  return decode ? decode(await response.text()) : response.json() as Promise<T>;
}

export async function getCurrentUser(signal?: AbortSignal): Promise<UserSession | null> {
  try {
    return await request('/api/auth/me', { signal });
  } catch (error) {
    if (error instanceof ApiError && error.status === 401) return null;
    throw error;
  }
}

export async function signIn(username: string, password: string, remember = false): Promise<UserSession> {
  await request('/api/auth/login', { method: 'POST', body: new URLSearchParams({ username, password, remember: String(remember) }) });
  const user = await getCurrentUser();
  if (!user) throw new ApiError('Sign-in succeeded but the session could not be restored. Retry sign-in.', 401);
  return user;
}

export type AuthOptions = { inviteRegistration: boolean; rememberDevice: boolean };

export function authOptions(signal?: AbortSignal): Promise<AuthOptions> {
  return request('/api/auth/options', { signal });
}

export function registerAccount(details: { fullName: string; email: string; password: string; confirmPassword: string; invite: string }) {
  return request<void>('/api/auth/register', { method: 'POST',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(details) }, () => undefined);
}

export function updateProfile(fullName: string) {
  return request<UserSession>('/api/auth/profile', { method: 'PATCH',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ fullName }) });
}

export function changePassword(details: { currentPassword: string; password: string; confirmPassword: string }) {
  return request<void>('/api/auth/password', { method: 'POST',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(details) });
}

export async function startDemo(signal?: AbortSignal): Promise<UserSession> {
  await request('/api/auth/demo-attempt', { signal });
  return request('/api/auth/demo', { method: 'POST', signal });
}

export async function waitForDemoBackend(signal?: AbortSignal): Promise<void> {
  const deadline = AbortSignal.any([AbortSignal.timeout(270_000), ...(signal ? [signal] : [])]);
  while (!deadline.aborted) {
    try {
      const response = await fetch('/api/readiness', { signal: deadline, cache: 'no-store' });
      if (response.status === 204) return;
      if (![429, 502, 503, 504].includes(response.status)) {
        throw new ApiError('The demo backend is unavailable.', response.status);
      }
    } catch (error) {
      if (error instanceof ApiError) throw error;
    }
    if (!deadline.aborted) await new Promise(resolve => setTimeout(resolve, 5_000));
  }
  throw new ApiError('The demo is still starting. Try again shortly.', 503);
}

export function signOut(): Promise<void> {
  return request('/api/auth/logout', { method: 'POST' });
}

export function getSummary(): Promise<DashboardSummary> {
  return request('/api/dashboard/summary');
}

export function getExceptions(params: {
  status?: string;
  operationalStatus?: string;
  search?: string;
  page?: number;
  size?: number;
}): Promise<ExceptionPage> {
  const searchParams = new URLSearchParams();
  if (params.status) searchParams.set('status', params.status);
  if (params.operationalStatus) searchParams.set('operationalStatus', params.operationalStatus);
  if (params.search) searchParams.set('search', params.search);
  searchParams.set('page', String(params.page ?? 0));
  searchParams.set('size', String(params.size ?? 50));
  return request(`/api/dashboard/exceptions?${searchParams.toString()}`);
}

export function exportExceptionsUrl(status?: string, search?: string, operationalStatus?: string): string {
  const searchParams = new URLSearchParams();
  if (status) searchParams.set('status', status);
  if (operationalStatus) searchParams.set('operationalStatus', operationalStatus);
  if (search) searchParams.set('search', search);
  const query = searchParams.toString();
  return `${API_BASE_URL}/api/dashboard/exceptions/export${query ? `?${query}` : ''}`;
}

export function getImportJobs(): Promise<ImportJob[]> {
  return request('/api/imports');
}

export function getImportQuality(): Promise<ImportQualitySummary> {
  return request('/api/imports/quality');
}

export function getLatestRun(): Promise<ReconciliationRun | null> {
  return request('/api/reconciliation-runs/latest');
}

export function getRun(id: number): Promise<ReconciliationRun> {
  return request(`/api/reconciliation-runs/${id}`);
}

export function getAuditLogs(): Promise<AuditLog[]> {
  return request('/api/audit-logs');
}

export function runReconciliation(payload?: ReconciliationRunRequest): Promise<ReconciliationRun> {
  return request('/api/reconciliation-runs', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json'
    },
    body: payload ? JSON.stringify(payload) : undefined
  });
}

export function cancelRun(id: number): Promise<ReconciliationRun> {
  return request(`/api/reconciliation-runs/${id}/cancel`, {
    method: 'POST'
  });
}

export function getWorkflowEvents(id: number): Promise<ExceptionWorkflowEvent[]> {
  return request(`/api/dashboard/exceptions/${id}/events`);
}

export function updateException(
  id: number,
  payload: {
    operationalStatus: string;
    assignee?: string;
    operationsNote?: string;
    resolutionReason?: string;
  }
): Promise<ExceptionRow> {
  return request(`/api/dashboard/exceptions/${id}`, {
    method: 'PATCH',
    headers: {
      'Content-Type': 'application/json'
    },
    body: JSON.stringify(payload)
  });
}

export async function uploadCsv(type: string, file: File, sourceBatchId?: string): Promise<ImportJob> {
  const body = new FormData();
  body.append('file', file);
  if (sourceBatchId) {
    body.append('sourceBatchId', sourceBatchId);
  }
  return request(`/api/imports/${type}`, {
    method: 'POST',
    body
  });
}
