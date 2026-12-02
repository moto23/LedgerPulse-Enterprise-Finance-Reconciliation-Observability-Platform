import {
  AlertTriangle,
  CircleDollarSign,
  Clock,
  Database,
  Download,
  FileText,
  Filter,
  Play,
  RefreshCw,
  Search,
  SlidersHorizontal,
  StopCircle,
  Upload,
  X
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ChangeEvent, FormEvent, ReactNode } from 'react';
import InvestigationStudio from './studio/InvestigationStudio';
import LandingPage from './landing/LandingPage';
import type { ShowcaseScenario } from './landing/showcaseScenarios';
import { navigateStudio, useStudioLocation } from './studio/studioState';
import {
  ApiError,
  AuditLog,
  DashboardSummary,
  ExceptionWorkflowEvent,
  ExceptionPage,
  ExceptionRow,
  ImportJob,
  ImportQualitySummary,
  ReconciliationRun,
  ReconciliationRunRequest,
  cancelRun,
  exportExceptionsUrl,
  getAuditLogs,
  getExceptions,
  getImportJobs,
  getImportQuality,
  getLatestRun,
  getRun,
  getSummary,
  getWorkflowEvents,
  runReconciliation,
  updateException,
  uploadCsv,
  waitForDemoBackend,
  getCurrentUser,
  signIn,
  signOut,
  startDemo,
  UserSession
} from './api';

const STATUSES = [
  'UNMATCHED_ORDER',
  'ORPHAN_PAYMENT',
  'AMOUNT_MISMATCH',
  'DUPLICATE_PAYMENT',
  'REFUND_MISMATCH',
  'SETTLEMENT_DELAYED'
];

const OPERATIONAL_STATUSES = ['OPEN', 'INVESTIGATING', 'RESOLVED', 'WAIVED'];

const IMPORTS = [
  { type: 'orders', label: 'Orders' },
  { type: 'payments', label: 'Payments' },
  { type: 'refunds', label: 'Refunds' },
  { type: 'provider-settlements', label: 'Settlements' }
];

const EMPTY_SUMMARY: DashboardSummary = {
  runId: null,
  totalOrders: 0,
  matchedCount: 0,
  exceptionCount: 0,
  totalOrderAmount: 0,
  totalPaidAmount: 0,
  totalMismatchAmount: 0,
  statusBreakdown: {}
};

const EMPTY_IMPORT_QUALITY: ImportQualitySummary = {
  recentJobCount: 0,
  completedJobCount: 0,
  failedJobCount: 0,
  rowsProcessed: 0,
  errorCount: 0,
  errorRate: 0,
  topErrorColumns: []
};

const EMPTY_RUN_REQUEST: ReconciliationRunRequest = {
  businessDate: '',
  provider: '',
  currency: '',
  cutoffTimezone: 'UTC',
  settlementGraceDays: 0,
  refundToleranceAmount: 0
};

const SPLIT_DEPLOYMENT = import.meta.env.VITE_DEPLOYMENT_SPLIT === 'true';

export default function App() {
  const location = useStudioLocation();
  const pathname = location.split('?')[0];
  const [user, setUser] = useState<UserSession | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [startingBackend, setStartingBackend] = useState(false);
  const [message, setMessage] = useState('');
  const [demoMessage, setDemoMessage] = useState('');
  const sessionChange = useRef(false);
  const sessionVersion = useRef(0);
  const checkSession = !SPLIT_DEPLOYMENT || pathname !== '/';

  useEffect(() => {
    if (!checkSession) {
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    const current = sessionVersion.current;
    const isCurrent = () => !controller.signal.aborted && current === sessionVersion.current;
    getCurrentUser(AbortSignal.any([controller.signal, AbortSignal.timeout(12_000)]))
      .then(session => { if (isCurrent()) setUser(session); })
      .catch((error: Error) => { if (isCurrent()) setMessage(error.message); })
      .finally(() => { if (isCurrent()) setLoading(false); });
    const expireSession = () => {
      setUser(null);
      setMessage('Session expired. Sign in again or start a new demo.');
    };
    window.addEventListener('ledgerpulse-session-expired', expireSession);
    return () => {
      controller.abort();
      window.removeEventListener('ledgerpulse-session-expired', expireSession);
    };
  }, [checkSession]);

  async function changeSession(action: () => Promise<UserSession | null>, launchFromLanding?: ShowcaseScenario) {
    if (sessionChange.current) return;
    sessionChange.current = true;
    sessionVersion.current += 1;
    setBusy(true);
    setMessage('');
    setDemoMessage('');
    try {
      const session = await action();
      setUser(session);
      if (session && launchFromLanding) {
        navigateStudio(session.demo || session.workspaceId === 'synthetic_training'
          ? '/studio/scenarios?scenario=' + encodeURIComponent(launchFromLanding)
          : '/studio/cases');
        window.scrollTo(0, 0);
      } else if (session && pathname === '/sign-in') {
        navigateStudio('/studio/cases', true);
      }
    } catch (error) {
      if (launchFromLanding) {
        const status = error instanceof ApiError ? error.status : null;
        setDemoMessage(status === 429 ? (error as ApiError).message
          : status === 503 ? (SPLIT_DEPLOYMENT && error instanceof ApiError ? error.message : 'The isolated demo is currently unavailable.')
          : status === 502 ? 'The demo gateway could not reach the requested API. Try again shortly.'
          : status === 410 ? 'This demo attempt expired. Launch again to start a fresh workspace.'
          : 'Could not open the demo. Check your connection and try again.');
      } else setMessage((error as Error).message);
    } finally {
      sessionChange.current = false;
      setLoading(false);
      setBusy(false);
    }
  }

  function launchDemo(scenario: ShowcaseScenario) {
    void changeSession(prepareDemoSession, scenario);
  }

  async function ensureBackendReady() {
    if (SPLIT_DEPLOYMENT) {
      setStartingBackend(true);
      try {
        await waitForDemoBackend();
      } finally {
        setStartingBackend(false);
      }
    }
  }

  async function prepareDemoSession() {
    await ensureBackendReady();
    const signal = AbortSignal.timeout(60_000);
    // Recover an acknowledged session first. The attempt cookie covers a lost acknowledgment.
    return await getCurrentUser(signal) ?? await startDemo(signal);
  }

  function handleSignIn(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void changeSession(async () => {
      await ensureBackendReady();
      return signIn(String(form.get('username')), String(form.get('password')));
    });
  }

  if (pathname === '/') {
    return <LandingPage session={user} busy={busy} starting={startingBackend} error={demoMessage} onLaunch={launchDemo} />;
  }

  if (user) {
    const Surface = pathname === '/studio/operations' ? Workspace : InvestigationStudio;
    return <Surface key={user.workspaceId + ':' + user.username} user={user}
      onSignOut={() => changeSession(async () => { await signOut(); navigateStudio('/sign-in', true); return null; })}
      sessionBusy={busy} sessionMessage={message} />;
  }

  return (
    <main className="lp-studio lp-signin">
      <div className="lp-signin-form">
      <a href="/">Back to LedgerPulse</a>
      <h1>LedgerPulse</h1>
      <p>Financial investigation studio</p>
      {loading ? <p>Checking session...</p> : (
        <>
          {startingBackend && <p role="status">The backend is starting. This can take a few minutes.</p>}
          <form onSubmit={handleSignIn}>
            <label>Username <input name="username" autoComplete="username" required /></label>
            <label>Password <input name="password" type="password" autoComplete="current-password" required /></label>
            <button className="lp-primary" disabled={busy}>Sign in</button>
          </form>
          <button onClick={() => changeSession(prepareDemoSession)} disabled={busy}>
            {startingBackend ? 'Starting demo backend…' : 'Start isolated demo'}
          </button>
        </>
      )}
      {message && <p role="alert">{message}</p>}
      </div>
    </main>
  );
}

function Workspace({ user, onSignOut, sessionBusy, sessionMessage }: {
  user: UserSession;
  onSignOut: () => void;
  sessionBusy: boolean;
  sessionMessage: string;
}) {
  const manager = user.role === 'MANAGER';
  const [summary, setSummary] = useState<DashboardSummary>(EMPTY_SUMMARY);
  const [exceptions, setExceptions] = useState<ExceptionPage>({
    items: [],
    page: 0,
    size: 50,
    totalElements: 0,
    totalPages: 0
  });
  const [jobs, setJobs] = useState<ImportJob[]>([]);
  const [importQuality, setImportQuality] = useState<ImportQualitySummary>(EMPTY_IMPORT_QUALITY);
  const [auditLogs, setAuditLogs] = useState<AuditLog[]>([]);
  const [latestRun, setLatestRun] = useState<ReconciliationRun | null>(null);
  const [runRequest, setRunRequest] = useState<ReconciliationRunRequest>(EMPTY_RUN_REQUEST);
  const [status, setStatus] = useState('');
  const [operationalStatus, setOperationalStatus] = useState('');
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<ExceptionRow | null>(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'unavailable'>('loading');
  const loadVersion = useRef(0);

  const refresh = useCallback(async () => {
    const version = ++loadVersion.current;
    try {
      const [summaryData, exceptionData, jobData, qualityData, auditData, latestRun] = await Promise.all([
      getSummary(),
      getExceptions({ status, operationalStatus, search, page, size: 50 }),
      getImportJobs(),
      getImportQuality(),
      manager ? getAuditLogs() : Promise.resolve([]),
      getLatestRun()
      ]);
      if (version !== loadVersion.current) return;
      setSummary(summaryData);
      setExceptions(exceptionData);
      setJobs(jobData);
      setImportQuality(qualityData);
      setAuditLogs(auditData);
      setLatestRun(latestRun);
      setLoadState('ready');
    } catch (error) {
      if (version !== loadVersion.current) return;
      setLoadState('unavailable');
      setMessage(error instanceof Error ? error.message : 'Operations could not load.');
    }
  }, [manager, operationalStatus, page, search, status]);

  useEffect(() => {
    const timer = window.setTimeout(() => void refresh(), 250);
    return () => { window.clearTimeout(timer); loadVersion.current += 1; };
  }, [refresh]);

  useEffect(() => {
    if (loadState !== 'ready' || latestRun?.status !== 'STARTED') return;
    const timer = window.setInterval(async () => {
      try {
        const run = await getRun(latestRun.id);
        setLatestRun(run);
        if (run.status !== 'STARTED') {
          await refresh();
        }
      } catch (error) {
        setMessage((error as Error).message);
        setLoadState('unavailable');
      }
    }, 1500);
    return () => window.clearInterval(timer);
  }, [latestRun?.id, latestRun?.status, loadState, refresh]);

  const breakdownMax = useMemo(() => {
    const values = Object.values(summary.statusBreakdown);
    return Math.max(...values, 1);
  }, [summary.statusBreakdown]);

  async function handleRun() {
    setBusy(true);
    setMessage('Starting reconciliation...');
    try {
      const run = await runReconciliation(compactRunRequest(runRequest));
      setLatestRun(run);
      setPage(0);
      await refresh();
      setMessage(`Run #${run.id} started with ${run.cutoffTimezone} cutoff rules`);
    } catch (error) {
      setMessage((error as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function handleCancelRun() {
    if (!latestRun) return;
    setBusy(true);
    try {
      const run = await cancelRun(latestRun.id);
      setLatestRun(run);
      setMessage(`Cancellation requested for run #${run.id}`);
    } catch (error) {
      setMessage((error as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function handleUpload(type: string, event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    if (!file) return;
    setBusy(true);
    setMessage(`Importing ${file.name}...`);
    try {
      const job = await uploadCsv(type, file);
      await refresh();
      setMessage(`${job.importType} import completed: ${job.rowsProcessed.toLocaleString()} rows`);
    } catch (error) {
      setMessage((error as Error).message);
    } finally {
      event.target.value = '';
      setBusy(false);
    }
  }

  function applyStatus(nextStatus: string) {
    setStatus(nextStatus);
    setPage(0);
    setSelected(null);
  }

  function applyOperationalStatus(nextStatus: string) {
    setOperationalStatus(nextStatus);
    setPage(0);
    setSelected(null);
  }

  function applySearch(nextSearch: string) {
    setSearch(nextSearch);
    setPage(0);
  }

  return (
    <main className="app-shell lp-operations">
      <header className="topbar">
        <div>
          <h1>Reconciliation Control Center</h1>
        </div>
        <div className="topbar-actions">
          <a className="icon-button ghost" href="/studio/cases" onClick={event => {
            if (!event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey) {
              event.preventDefault();
              navigateStudio('/studio/cases');
            }
          }}>Investigation studio</a>
          <span>{user.demo ? 'Demo' : user.username} / {user.role}</span>
          <button className="icon-button ghost" onClick={onSignOut} disabled={sessionBusy}>Sign out</button>
          <button className="icon-button ghost" onClick={() => { setMessage(''); void refresh(); }} disabled={busy} aria-label="Refresh Operations">
            <RefreshCw size={18} /> Refresh
          </button>
        </div>
      </header>

      {(sessionMessage || message) && <div className="message-strip" role="status">{sessionMessage || message}</div>}
      {loadState !== 'ready' ? <section className="panel" aria-live="polite">
        <h2>{loadState === 'loading' ? 'Loading Operations…' : 'Operations data unavailable'}</h2>
        {loadState === 'unavailable' && <p>Refresh to load the latest reconciliation and import data.</p>}
      </section> : <>

      <section className="panel run-control-panel">
        <div className="panel-heading">
          <div>
            <h2>Run control</h2>
            <span>
              {latestRun
                ? `#${latestRun.id} ${labelStatus(latestRun.status)} / ${latestRun.progressPercent}%`
                : 'No reconciliation run yet'}
            </span>
          </div>
          <div className="run-actions">
            <button className="primary-button" onClick={handleRun} disabled={busy || latestRun?.status === 'STARTED'}>
              <Play size={17} />
              Start
            </button>
            <button
              className="secondary-button"
              onClick={handleCancelRun}
              disabled={busy || latestRun?.status !== 'STARTED' || latestRun.cancelRequested}
            >
              <StopCircle size={17} />
              Cancel
            </button>
          </div>
        </div>
        <div className="run-control-grid">
          <label>
            <span>Business date</span>
            <input
              type="date"
              value={runRequest.businessDate ?? ''}
              onChange={(event) => setRunRequest((current) => ({ ...current, businessDate: event.target.value }))}
            />
          </label>
          <label>
            <span>Provider</span>
            <input
              value={runRequest.provider ?? ''}
              onChange={(event) => setRunRequest((current) => ({ ...current, provider: event.target.value }))}
              placeholder="ProviderOne"
            />
          </label>
          <label>
            <span>Currency</span>
            <select
              value={runRequest.currency ?? ''}
              onChange={(event) => setRunRequest((current) => ({ ...current, currency: event.target.value }))}
            >
              <option value="">All</option>
              <option value="USD">USD</option>
              <option value="EUR">EUR</option>
              <option value="GBP">GBP</option>
            </select>
          </label>
          <label>
            <span>Cutoff timezone</span>
            <input
              value={runRequest.cutoffTimezone ?? 'UTC'}
              onChange={(event) => setRunRequest((current) => ({ ...current, cutoffTimezone: event.target.value }))}
            />
          </label>
          <label>
            <span>Grace days</span>
            <input
              min={0}
              type="number"
              value={runRequest.settlementGraceDays ?? 0}
              onChange={(event) =>
                setRunRequest((current) => ({ ...current, settlementGraceDays: Number(event.target.value) }))
              }
            />
          </label>
          <label>
            <span>Refund tolerance</span>
            <input
              min={0}
              step="0.01"
              type="number"
              value={runRequest.refundToleranceAmount ?? 0}
              onChange={(event) =>
                setRunRequest((current) => ({ ...current, refundToleranceAmount: Number(event.target.value) }))
              }
            />
          </label>
        </div>
        {latestRun && (
          <div className="run-meta-grid">
            <div>
              <Clock size={16} />
              <span>{formatDuration(latestRun.durationMs)}</span>
            </div>
            <div>
              <SlidersHorizontal size={16} />
              <span>{latestRun.configHash ? latestRun.configHash.slice(0, 16) : 'config pending'}</span>
            </div>
            <div className="progress-track" aria-label="Run progress">
              <span style={{ width: `${latestRun.progressPercent}%` }} />
            </div>
          </div>
        )}
      </section>

      <section className="summary-grid" aria-label="Summary">
        <MetricCard icon={<Database size={20} />} label="Total orders" value={summary.totalOrders} />
        <MetricCard icon={<FileText size={20} />} label="Matched" value={summary.matchedCount} />
        <MetricCard icon={<AlertTriangle size={20} />} label="Exceptions" value={summary.exceptionCount} tone="danger" />
        <MetricCard icon={<CircleDollarSign size={20} />} label="Order amount" value={summary.totalOrderAmount} money />
        <MetricCard icon={<CircleDollarSign size={20} />} label="Paid amount" value={summary.totalPaidAmount} money />
        <MetricCard icon={<AlertTriangle size={20} />} label="Mismatch amount" value={summary.totalMismatchAmount} money tone="warning" />
      </section>

      <section className="dashboard-grid">
        <div className="panel status-panel">
          <div className="panel-heading">
            <h2>Status breakdown</h2>
            <span>Run {summary.runId ? `#${summary.runId}` : 'pending'}</span>
          </div>
          <div className="bar-list">
            {['MATCHED', ...STATUSES].map((item) => {
              const count = summary.statusBreakdown[item] ?? 0;
              return (
                <button
                  className={`bar-row ${status === item ? 'active' : ''}`}
                  key={item}
                  onClick={() => applyStatus(item === 'MATCHED' ? '' : item)}
                  type="button"
                >
                  <span className={`status-dot ${item.toLowerCase()}`} />
                  <span className="bar-label">{labelStatus(item)}</span>
                  <span className="bar-track">
                    <span style={{ width: `${Math.max((count / breakdownMax) * 100, count > 0 ? 3 : 0)}%` }} />
                  </span>
                  <strong>{count.toLocaleString()}</strong>
                </button>
              );
            })}
          </div>
        </div>

        <div className="panel import-panel">
          <div className="panel-heading">
            <h2>CSV imports</h2>
            <span>{jobs[0]?.status ?? 'No jobs'}</span>
          </div>
          <div className="import-grid">
            {IMPORTS.map((item) => (
              <label className="upload-button" key={item.type}>
                <Upload size={16} />
                <span>{item.label}</span>
                <input type="file" accept=".csv,text/csv" onChange={(event) => handleUpload(item.type, event)} disabled={busy} />
              </label>
            ))}
          </div>
          <div className="activity-list">
            <div className="quality-grid">
              <div>
                <span>Validated rows</span>
                <strong>{importQuality.rowsProcessed.toLocaleString()}</strong>
              </div>
              <div>
                <span>Error rate</span>
                <strong>{formatPercent(importQuality.errorRate)}</strong>
              </div>
              <div>
                <span>Completed jobs</span>
                <strong>{importQuality.completedJobCount.toLocaleString()}</strong>
              </div>
              <div>
                <span>Failed jobs</span>
                <strong>{importQuality.failedJobCount.toLocaleString()}</strong>
              </div>
            </div>
            {importQuality.topErrorColumns.length > 0 && (
              <div className="quality-errors">
                {importQuality.topErrorColumns.map((column) => (
                  <span key={column.columnName ?? 'unknown'}>
                    {column.columnName ?? 'unknown'}: {column.errorCount.toLocaleString()}
                  </span>
                ))}
              </div>
            )}
            {jobs.slice(0, 4).map((job) => (
              <div className="activity-item" key={job.id}>
                <strong>{job.importType}</strong>
                <span>
                  {job.rowsProcessed.toLocaleString()} rows
                  {job.errorCount > 0 ? `, ${job.errorCount.toLocaleString()} errors` : ''}
                </span>
                <em title={job.idempotencyKey ?? undefined}>
                  {job.fileHash ? job.fileHash.slice(0, 12) : formatDate(job.createdAt)}
                </em>
              </div>
            ))}
          </div>
        </div>
      </section>

      <section className="panel exceptions-panel">
        <div className="panel-heading table-heading">
          <div>
            <h2>Exception queue</h2>
            <span>{exceptions.totalElements.toLocaleString()} open items</span>
          </div>
          <div className="table-actions">
            <div className="search-box">
              <Search size={16} />
              <input
                value={search}
                onChange={(event) => applySearch(event.target.value)}
                placeholder="Order or payment ID"
              />
            </div>
            <div className="select-box">
              <Filter size={16} />
              <select value={status} onChange={(event) => applyStatus(event.target.value)}>
                <option value="">All exceptions</option>
                {STATUSES.map((item) => (
                  <option key={item} value={item}>
                    {labelStatus(item)}
                  </option>
                ))}
              </select>
            </div>
            <div className="select-box">
              <Filter size={16} />
              <select value={operationalStatus} onChange={(event) => applyOperationalStatus(event.target.value)}>
                <option value="">All workflow</option>
                {OPERATIONAL_STATUSES.map((item) => (
                  <option key={item} value={item}>
                    {labelStatus(item)}
                  </option>
                ))}
              </select>
            </div>
            <a className="icon-link" href={exportExceptionsUrl(status, search, operationalStatus)} title="Export exceptions">
              <Download size={17} />
              Export
            </a>
          </div>
        </div>

        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Status</th>
                <th>Workflow</th>
                <th>Order</th>
                <th>Payment</th>
                <th>Order amount</th>
                <th>Paid amount</th>
                <th>Mismatch</th>
                <th>Reason</th>
              </tr>
            </thead>
            <tbody>
              {exceptions.items.map((item) => (
                <tr key={item.id} onClick={() => setSelected(item)} className={selected?.id === item.id ? 'selected-row' : ''}>
                  <td>
                    <span className={`status-pill ${item.status.toLowerCase()}`}>{labelStatus(item.status)}</span>
                  </td>
                  <td>
                    <span className={`workflow-pill ${item.operationalStatus.toLowerCase()}`}>{labelStatus(item.operationalStatus)}</span>
                  </td>
                  <td>{item.orderId ?? '-'}</td>
                  <td>{item.paymentId ?? '-'}</td>
                  <td>{formatMoney(item.orderAmount, item.currency)}</td>
                  <td>{formatMoney(item.paidAmount, item.currency)}</td>
                  <td>{formatMoney(item.mismatchAmount, item.currency)}</td>
                  <td className="reason-cell">{item.reason}</td>
                </tr>
              ))}
              {exceptions.items.length === 0 && (
                <tr>
                  <td className="empty-table" colSpan={8}>
                    No exception rows for the current filter.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        <div className="pagination">
          <button onClick={() => setPage((value) => Math.max(0, value - 1))} disabled={page === 0}>
            Previous
          </button>
          <span>
            Page {exceptions.totalPages === 0 ? 0 : exceptions.page + 1} of {exceptions.totalPages}
          </span>
          <button
            onClick={() => setPage((value) => value + 1)}
            disabled={exceptions.totalPages === 0 || exceptions.page >= exceptions.totalPages - 1}
          >
            Next
          </button>
        </div>
      </section>

      {manager && <section className="panel audit-panel">
        <div className="panel-heading">
          <h2>Audit trail</h2>
          <span>{auditLogs.length} recent events</span>
        </div>
        <div className="audit-grid">
          {auditLogs.slice(0, 8).map((log) => (
            <div className="audit-item" key={log.id}>
              <strong>{log.action}</strong>
              <span>{log.message}</span>
              <em>{formatDate(log.createdAt)}</em>
            </div>
          ))}
        </div>
      </section>}

      {selected && (
        <DetailPanel
          row={selected}
          manager={manager}
          onClose={() => setSelected(null)}
          onSaved={(row) => {
            setSelected(row);
            setExceptions((current) => ({
              ...current,
              items: current.items.map((item) => (item.id === row.id ? row : item))
            }));
            refresh().catch((error: Error) => setMessage(error.message));
          }}
        />
      )}
      </>}
    </main>
  );
}

function MetricCard({
  icon,
  label,
  value,
  money = false,
  tone = 'neutral'
}: {
  icon: ReactNode;
  label: string;
  value: number;
  money?: boolean;
  tone?: 'neutral' | 'danger' | 'warning';
}) {
  return (
    <div className={`metric-card ${tone}`}>
      <div className="metric-icon">{icon}</div>
      <span>{label}</span>
      <strong>{money ? formatMoney(value, 'USD') : value.toLocaleString()}</strong>
    </div>
  );
}

function DetailPanel({
  row,
  manager,
  onClose,
  onSaved
}: {
  row: ExceptionRow;
  manager: boolean;
  onClose: () => void;
  onSaved: (row: ExceptionRow) => void;
}) {
  const [operationalStatus, setOperationalStatus] = useState(row.operationalStatus);
  const [assignee, setAssignee] = useState(row.assignee ?? '');
  const [operationsNote, setOperationsNote] = useState(row.operationsNote ?? '');
  const readOnly = !manager && (row.operationalStatus === 'RESOLVED' || row.operationalStatus === 'WAIVED');
  const [resolutionReason, setResolutionReason] = useState(row.resolutionReason ?? '');
  const [events, setEvents] = useState<ExceptionWorkflowEvent[]>([]);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    setOperationalStatus(row.operationalStatus);
    setAssignee(row.assignee ?? '');
    setOperationsNote(row.operationsNote ?? '');
    setResolutionReason(row.resolutionReason ?? '');
    setError('');
  }, [row]);

  useEffect(() => {
    getWorkflowEvents(row.id)
      .then(setEvents)
      .catch((err: Error) => setError(err.message));
  }, [row.id]);

  async function handleSave() {
    setSaving(true);
    setError('');
    try {
      const updated = await updateException(row.id, {
        operationalStatus,
        assignee,
        operationsNote,
        resolutionReason
      });
      const nextEvents = await getWorkflowEvents(row.id);
      setEvents(nextEvents);
      onSaved(updated);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setSaving(false);
    }
  }

  return (
    <aside className="detail-panel" aria-label="Exception detail">
      <div className="detail-header">
        <div>
          <span className={`status-pill ${row.status.toLowerCase()}`}>{labelStatus(row.status)}</span>
          <h2>{row.orderId ?? row.paymentId ?? `Result #${row.id}`}</h2>
        </div>
        <button className="icon-button ghost" onClick={onClose} title="Close detail">
          <X size={18} />
        </button>
      </div>
      <dl>
        <div>
          <dt>Order ID</dt>
          <dd>{row.orderId ?? '-'}</dd>
        </div>
        <div>
          <dt>Payment ID</dt>
          <dd>{row.paymentId ?? '-'}</dd>
        </div>
        <div>
          <dt>Order amount</dt>
          <dd>{formatMoney(row.orderAmount, row.currency)}</dd>
        </div>
        <div>
          <dt>Paid amount</dt>
          <dd>{formatMoney(row.paidAmount, row.currency)}</dd>
        </div>
        <div>
          <dt>Refunded amount</dt>
          <dd>{formatMoney(row.refundedAmount, row.currency)}</dd>
        </div>
        <div>
          <dt>Mismatch amount</dt>
          <dd>{formatMoney(row.mismatchAmount, row.currency)}</dd>
        </div>
        <div>
          <dt>Expected settlement</dt>
          <dd>{row.expectedSettlementDate ?? '-'}</dd>
        </div>
        <div>
          <dt>Actual settlement</dt>
          <dd>{row.actualSettlementAt ? formatDate(row.actualSettlementAt) : '-'}</dd>
        </div>
        <div>
          <dt>Workflow</dt>
          <dd>{labelStatus(row.operationalStatus)}</dd>
        </div>
        <div>
          <dt>Resolved</dt>
          <dd>{row.resolvedAt ? formatDate(row.resolvedAt) : '-'}</dd>
        </div>
      </dl>
      <div className="detail-reason">
        <strong>Reason</strong>
        <p>{row.reason}</p>
      </div>
      <div className="ops-form">
        <label>
          <span>Workflow status</span>
          <select value={operationalStatus} onChange={(event) => setOperationalStatus(event.target.value)}>
            {OPERATIONAL_STATUSES.filter((item) => manager || readOnly || item === 'OPEN' || item === 'INVESTIGATING').map((item) => (
              <option key={item} value={item}>
                {labelStatus(item)}
              </option>
            ))}
          </select>
        </label>
        <label>
          <span>Assignee</span>
          <input value={assignee} onChange={(event) => setAssignee(event.target.value)} placeholder="ops-analyst" />
        </label>
        <label>
          <span>Operations note</span>
          <textarea value={operationsNote} onChange={(event) => setOperationsNote(event.target.value)} rows={3} />
        </label>
        <label>
          <span>Resolution reason</span>
          <textarea value={resolutionReason} onChange={(event) => setResolutionReason(event.target.value)} rows={3} />
        </label>
        {error && <p className="form-error">{error}</p>}
        <button className="primary-button" onClick={handleSave} disabled={saving || readOnly}>
          Save workflow
        </button>
      </div>
      <div className="workflow-history">
        <h3>Workflow history</h3>
        {events.map((event) => (
          <div className="workflow-event" key={event.id}>
            <strong>
              {labelStatus(event.fromStatus ?? 'OPEN')} to {labelStatus(event.toStatus ?? row.operationalStatus)}
            </strong>
            <span>{event.actor}</span>
            <p>{event.note || event.resolutionReason || 'State updated'}</p>
            <em>{formatDate(event.createdAt)}</em>
          </div>
        ))}
        {events.length === 0 && <p className="empty-history">No workflow events yet.</p>}
      </div>
    </aside>
  );
}

function compactRunRequest(request: ReconciliationRunRequest): ReconciliationRunRequest {
  return {
    businessDate: request.businessDate || undefined,
    provider: request.provider || undefined,
    currency: request.currency || undefined,
    cutoffTimezone: request.cutoffTimezone || 'UTC',
    settlementGraceDays: request.settlementGraceDays ?? 0,
    refundToleranceAmount: request.refundToleranceAmount ?? 0
  };
}

function labelStatus(status: string): string {
  return status
    .toLowerCase()
    .split('_')
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(' ');
}

function formatMoney(value: number | null, currency: string | null = 'USD'): string {
  if (value === null || value === undefined) return '-';
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency: currency ?? 'USD',
    maximumFractionDigits: 2
  }).format(Number(value));
}

function formatDate(value: string): string {
  return new Intl.DateTimeFormat('en-US', {
    month: 'short',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit'
  }).format(new Date(value));
}

function formatDuration(value: number | null): string {
  if (value === null || value === undefined) return '-';
  if (value < 1000) return `${value} ms`;
  return `${(value / 1000).toFixed(1)} s`;
}

function formatPercent(value: number): string {
  return new Intl.NumberFormat('en-US', {
    style: 'percent',
    maximumFractionDigits: 2
  }).format(value);
}
