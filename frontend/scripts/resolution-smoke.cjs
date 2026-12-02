/* Private training browser smoke. All successful decisions and corrections use the real backend. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const { chromium } = require(process.env.LEDGERPULSE_PLAYWRIGHT || 'playwright');

const frontend = process.env.LEDGERPULSE_FRONTEND || 'http://127.0.0.1:5173';
const backend = process.env.LEDGERPULSE_BACKEND || 'http://127.0.0.1:5189';
const screenshots = process.env.LEDGERPULSE_SCREENSHOTS;
const sandbox = page => page.getByRole('region', { name: 'Resolution Sandbox' });
const button = (page, name) => sandbox(page).getByRole('button', { name, exact: true });
const caseApi = caseUrl => '/api/cases/' + new URL(caseUrl).pathname.split('/').at(-1);
const reviewUrl = (caseUrl, id) => caseUrl + '?tab=resolution&request=' + id;

async function signIn(page, role) {
  await page.goto(frontend + '/sign-in');
  const analyst = role === 'ANALYST';
  await page.getByLabel('Username').fill(process.env[analyst ? 'LEDGERPULSE_SMOKE_USERNAME' : 'LEDGERPULSE_SMOKE_MANAGER']);
  await page.getByLabel('Password').fill(process.env[analyst ? 'LEDGERPULSE_SMOKE_PASSWORD' : 'LEDGERPULSE_SMOKE_MANAGER_PASSWORD']);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await page.waitForURL('**/studio/cases');
  const me = await get(page, '/api/auth/me');
  assert.equal(me.role, role);
  assert.equal(me.workspaceId, 'synthetic_training');
  return me;
}

async function get(page, endpoint) {
  const response = await page.request.get(backend + endpoint);
  assert.equal(response.status(), 200);
  return response.json();
}

async function write(page, endpoint, options = {}) {
  const csrf = await get(page, '/api/auth/csrf');
  return page.request.post(backend + endpoint, { ...options, headers: { ...options.headers, [csrf.headerName]: csrf.token } });
}

async function generate(page, scenario) {
  await page.getByRole('link', { name: 'Scenario Lab', exact: true }).click();
  await page.locator('.lp-scenario-form select').selectOption(scenario);
  await page.getByRole('button', { name: 'Generate scenario', exact: true }).click();
  await page.waitForURL(/\/studio\/cases\/[a-f\d-]+$/);
  return page.url();
}

async function simulate(page, unsupported = false) {
  const response = page.waitForResponse(reply => reply.url().endsWith('/resolution-simulation') && reply.request().method() === 'POST');
  await button(page, unsupported ? 'Inspect unsupported simulation' : 'Run simulation').click();
  const result = await response;
  assert.equal(result.status(), 200);
  await sandbox(page).getByRole('region', { name: 'Financial simulation' }).waitFor();
  const body = await result.json();
  assert.equal(body.supported, !unsupported);
  return body;
}

async function review(page, caseUrl, id) {
  await page.goto(reviewUrl(caseUrl, id));
  await sandbox(page).getByRole('region', { name: 'Immutable proposal' }).waitFor();
}

async function submit(page, expected = 201) {
  await button(page, 'Review proposal submission').click();
  const response = page.waitForResponse(reply => reply.url().endsWith('/resolutions') && reply.request().method() === 'POST');
  await button(page, 'Submit proposal').click();
  const result = await response;
  assert.equal(result.status(), expected);
  if (expected !== 201) return null;
  const body = await result.json();
  await page.waitForURL(url => url.searchParams.get('request') === body.id);
  await sandbox(page).getByRole('region', { name: 'Immutable proposal' }).waitFor();
  return body;
}

async function decision(page, open, confirm, reason, endpoint, status = 200) {
  await button(page, open).click();
  if (reason) await sandbox(page).getByLabel('Decision reason').fill(reason);
  const outgoing = page.waitForResponse(response => response.url().endsWith(endpoint) && response.request().method() !== 'GET');
  await button(page, confirm).click();
  const response = await outgoing;
  assert.equal(response.status(), status);
  return response.json();
}

function compare(page, name) {
  return sandbox(page).getByRole('rowheader', { name, exact: true }).locator('..').getByRole('cell');
}

async function capture(page, file) {
  if (!screenshots) return;
  await fs.mkdir(screenshots, { recursive: true });
  await page.evaluate(async () => { await document.fonts.ready; window.scrollTo(0, 0); });
  await page.screenshot({ path: path.join(screenshots, file), animations: 'disabled', fullPage: file.includes('390') });
}

async function run(browser) {
  const analyst = await browser.newPage({ viewport: { width: 1440, height: 1100 } });
  const manager = await browser.newPage({ viewport: { width: 1440, height: 1100 } });
  const errors = [];
  for (const page of [analyst, manager]) page.on('pageerror', error => errors.push(error.message));
  const analystUser = await signIn(analyst, 'ANALYST');
  const managerUser = await signIn(manager, 'MANAGER');
  assert.notEqual(analystUser.username, managerUser.username);
  const duplicate = await generate(analyst, 'DUPLICATE_PAYMENT');
  const base = caseApi(duplicate);
  const evidence = await get(analyst, base + '/evidence');
  const untouched = await get(analyst, base);
  const ledger = await get(analyst, '/api/dashboard/summary');

  await analyst.getByRole('button', { name: 'AI investigation', exact: true }).click();
  await analyst.getByRole('button', { name: 'Run investigation', exact: true }).click();
  await analyst.getByText('Validated advisory', { exact: true }).waitFor();
  const citation = analyst.getByRole('button', { name: /Inspect evidence EXCEPTION/ }).first();
  await citation.click();
  const selectedEvidence = new URL(analyst.url()).searchParams.get('evidence');
  const handoff = [];
  analyst.on('request', req => { if (req.method() === 'POST' && req.url().includes('/resolution')) handoff.push(req.url()); });
  await analyst.getByRole('button', { name: 'Open in Resolution Sandbox', exact: true }).click();
  assert.equal(new URL(analyst.url()).searchParams.get('evidence'), selectedEvidence);
  assert.equal(new URL(analyst.url()).searchParams.get('action'), 'REVERSE_DUPLICATE_CAPTURE');
  assert.equal(await button(analyst, 'Review proposal submission').count(), 0);
  assert.deepEqual(handoff, []);
  const sim = await simulate(analyst);
  assert.equal(sim.action, 'REVERSE_DUPLICATE_CAPTURE');
  assert.equal(sim.postings.length, 2);
  assert.deepEqual(await compare(analyst, 'Captured').allTextContents(), ['USD 928.22', 'USD 464.11']);
  assert.deepEqual(await compare(analyst, 'Settled').allTextContents(), ['USD 928.22', 'USD 464.11']);
  assert.deepEqual(await compare(analyst, 'Reconciliation').allTextContents(), ['Duplicate payment', 'Matched']);
  assert.deepEqual(await sandbox(analyst).getByRole('region', { name: 'Monetary discrepancy' }).locator('dd').allTextContents(),
    ['USD 464.11', 'USD 0.00', 'USD 464.11100.00%']);
  await analyst.getByRole('button', { name: 'Inspect posting evidence ' + sim.postings[0].evidenceId }).click();
  assert.equal(new URL(analyst.url()).searchParams.get('evidence'), sim.postings[0].evidenceId);
  assert.deepEqual(await get(analyst, base), untouched);
  assert.deepEqual(await get(analyst, base + '/evidence'), evidence);
  assert.deepEqual(await get(analyst, '/api/dashboard/summary'), ledger);
  assert.deepEqual(await get(analyst, base + '/resolutions'), []);
  await capture(analyst, 'sandbox-1440.png');
  await analyst.setViewportSize({ width: 390, height: 844 });
  await capture(analyst, 'sandbox-390.png');
  await analyst.setViewportSize({ width: 1440, height: 1100 });

  await manager.goto(duplicate + '?tab=resolution');
  await simulate(manager);
  const self = await submit(manager);
  assert.equal(await button(manager, 'Review approval').count(), 0);
  assert.equal((await write(manager, '/api/resolutions/' + self.id + '/approve', { data: { reason: 'Self review test' } })).status(), 403);
  await decision(manager, 'Review cancellation', 'Cancel request', 'Independent review required.', '/' + self.id + '/cancel');

  const overdue = await generate(manager, 'MISSING_SETTLEMENT');
  await submit(analyst, 409);
  await sandbox(analyst).getByRole('alert').getByText(/stale proposal/i).waitFor();
  assert.equal(await button(analyst, 'Review proposal submission').count(), 0);
  const fresh = await simulate(analyst);
  assert.notEqual(fresh.version, sim.version);
  const submitted = await submit(analyst);
  assert.equal(submitted.proposal.version, fresh.version);
  const api = '/api/resolutions/' + submitted.id;
  assert.equal(await button(analyst, 'Review approval').count(), 0);
  assert.equal(await button(analyst, 'Review execution').count(), 0);
  assert.equal((await write(analyst, api + '/approve', { data: { reason: 'Analyst approval test' } })).status(), 403);
  assert.equal((await write(analyst, api + '/execute')).status(), 403);

  await review(manager, duplicate, submitted.id);
  await capture(manager, 'approval-1440.png');
  for (const width of [1440, 1024, 768, 390]) {
    await manager.setViewportSize({ width, height: width === 390 ? 844 : 1100 });
    assert.ok(await manager.evaluate(() => {
      const table = document.querySelector('.lp-resolution-balances').getBoundingClientRect();
      const sheet = document.querySelector('.lp-resolution-sheet').getBoundingClientRect();
      return document.documentElement.scrollWidth <= window.innerWidth && table.right <= sheet.right && table.left >= sheet.left;
    }), 'Overflow at ' + width);
  }
  await manager.emulateMedia({ reducedMotion: 'reduce' });
  await manager.getByRole('button', { name: 'Play replay' }).waitFor({ state: 'hidden' });
  await button(manager, 'Review approval').focus();
  await button(manager, 'Review approval').press('Enter');
  await sandbox(manager).getByLabel('Decision reason').fill('Matched both signed reversals to the historical capture and settlement.');
  await capture(manager, 'approval-390.png');
  await button(manager, 'Approve proposal').press('Enter');
  await sandbox(manager).getByRole('region', { name: 'Request status' }).getByText('Approved', { exact: true }).waitFor();
  await manager.setViewportSize({ width: 1440, height: 1100 });
  await button(manager, 'Review execution').click();
  const executeUrl = '**' + api + '/execute';
  const injectedHeaders = { 'access-control-allow-origin': frontend, 'access-control-allow-credentials': 'true' };
  await manager.route(executeUrl, route => route.fulfill({ status: 500, json: { message: 'Injected transport failure' }, headers: injectedHeaders }));
  await button(manager, 'Execute approved correction').click();
  await sandbox(manager).getByRole('alert').getByText(/No new outcome was confirmed/).waitFor();
  assert.equal((await get(manager, api)).status, 'APPROVED');
  await manager.unroute(executeUrl);
  let executions = 0;
  manager.on('request', req => { if (req.method() === 'POST' && req.url().endsWith(api + '/execute')) executions += 1; });
  await button(manager, 'Review execution').click();
  await button(manager, 'Execute approved correction').evaluate(control => { control.click(); control.click(); });
  await sandbox(manager).getByText('Verified correction executed', { exact: true }).waitFor();
  assert.equal(executions, 1);
  const retried = await write(manager, api + '/execute');
  assert.equal(retried.status(), 200);
  const execution = await retried.json();
  assert.equal(execution.status, 'EXECUTED');
  assert.equal(execution.history.filter(event => event.status === 'EXECUTED').length, 1);
  assert.equal(execution.history.find(event => event.status === 'APPROVED').actor, managerUser.username);
  await manager.getByText('Verified resolution', { exact: true }).waitFor();
  await sandbox(manager).getByText(/Historical source run #/).waitFor();
  assert.equal((await get(manager, base)).verifiedResolutionId, submitted.id);
  assert.deepEqual(await get(manager, base + '/evidence'), evidence);
  await capture(manager, 'verified-1440.png');

  const refund = await generate(analyst, 'DUPLICATE_REFUND');
  const refundBase = caseApi(refund);
  const refundEvidence = await get(analyst, refundBase + '/evidence');
  await analyst.goto(refund + '?tab=resolution');
  const refundSimulation = await simulate(analyst);
  assert.equal(refundSimulation.action, 'REVERSE_DUPLICATE_REFUND');
  assert.equal(refundSimulation.postings.length, 1);
  assert.equal(refundSimulation.discrepancy.currentAmount, refundSimulation.before.ordered);
  assert.equal(refundSimulation.discrepancy.projectedAmount, 0);
  assert.deepEqual(await compare(analyst, 'Net captured').allTextContents(),
    ['USD ' + refundSimulation.before.netCaptured.toFixed(2), 'USD ' + refundSimulation.after.netCaptured.toFixed(2)]);
  const rejected = await submit(analyst);
  await review(manager, refund, rejected.id);
  await decision(manager, 'Review rejection', 'Reject proposal', 'Recheck the evidence before proceeding.', '/' + rejected.id + '/reject');
  await sandbox(manager).getByRole('region', { name: 'Request status' }).getByText('Rejected', { exact: true }).waitFor();
  await analyst.goto(refund + '?tab=resolution');
  await simulate(analyst);
  const stale = await submit(analyst);
  await review(manager, refund, stale.id);
  await decision(manager, 'Review approval', 'Approve proposal', 'Reviewed the duplicate refund.', '/' + stale.id + '/approve');
  await analyst.goto(refund + '?tab=resolution');
  await simulate(analyst);
  const pendingReview = await submit(analyst);
  await generate(analyst, 'MISSING_SETTLEMENT');
  await decision(manager, 'Review execution', 'Execute approved correction', '', '/' + stale.id + '/execute', 409);
  await sandbox(manager).getByRole('alert').getByText(/stale proposal/i).waitFor();
  assert.equal(await button(manager, 'Review execution').isDisabled(), true);
  await review(manager, refund, pendingReview.id);
  await decision(manager, 'Review approval', 'Approve proposal', 'Review was overtaken by a ledger revision.',
    '/' + pendingReview.id + '/approve', 409);
  await sandbox(manager).getByRole('alert').getByText(/stale proposal/i).waitFor();
  await review(analyst, refund, stale.id);
  await decision(analyst, 'Review cancellation', 'Cancel request', 'Ledger revision changed.', '/' + stale.id + '/cancel');
  await sandbox(analyst).getByRole('region', { name: 'Request status' }).getByText('Cancelled', { exact: true }).waitFor();
  await analyst.goto(refund + '?tab=resolution');
  await simulate(analyst);
  const freshRefund = await submit(analyst);
  await review(manager, refund, freshRefund.id);
  await decision(manager, 'Review approval', 'Approve proposal', 'Reviewed the current refund and capture.', '/' + freshRefund.id + '/approve');
  await decision(manager, 'Review execution', 'Execute approved correction', '', '/' + freshRefund.id + '/execute');
  await sandbox(manager).getByText('Verified correction executed', { exact: true }).waitFor();
  assert.deepEqual(await get(manager, refundBase + '/evidence'), refundEvidence);

  const overdueBase = caseApi(overdue);
  const overdueCase = await get(analyst, overdueBase);
  await analyst.goto(overdue + '?tab=resolution');
  const unsupported = await simulate(analyst, true);
  assert.equal(unsupported.after, null);
  assert.equal(unsupported.before.classification, 'SETTLEMENT_DELAYED');
  assert.equal(unsupported.discrepancy.status, 'NOT_APPLICABLE');
  await sandbox(analyst).getByText('Monetary projection does not apply', { exact: true }).waitFor();
  assert.equal(await button(analyst, 'Review proposal submission').count(), 0);
  assert.equal(await button(analyst, 'Review administrative waiver').count(), 0);
  await manager.goto(overdue + '?tab=resolution');
  await decision(manager, 'Review administrative waiver', 'Waive exception', 'Document the outstanding late settlement.',
    '/exceptions/' + overdueCase.sourceResultId);
  await sandbox(manager).getByRole('region', { name: 'Administrative outcome' }).getByText('Administratively waived', { exact: true }).waitFor();
  assert.equal((await get(manager, overdueBase)).verifiedResolutionId, null);
  assert.deepEqual(await get(manager, overdueBase + '/resolutions'), []);

  await manager.goto(reviewUrl(overdue, submitted.id));
  await sandbox(manager).getByRole('alert').getByText('Resolution request unavailable for this case.').waitFor();
  assert.equal(await sandbox(manager).getByRole('region', { name: 'Immutable proposal' }).count(), 0);
  const visitor = await browser.newPage();
  await visitor.goto(frontend + '/sign-in');
  await visitor.getByRole('button', { name: 'Start isolated demo' }).click();
  await visitor.waitForURL('**/studio/cases');
  assert.equal((await get(visitor, '/api/auth/me')).role, 'ANALYST');
  assert.equal((await visitor.request.get(backend + api)).status(), 404);
  assert.equal((await write(visitor, api + '/execute')).status(), 403);
  await visitor.goto(reviewUrl(duplicate, submitted.id));
  await visitor.getByText('Case or resource unavailable.', { exact: true }).waitFor();
  assert.deepEqual(errors, []);
  console.log('Resolution smoke passed: three scenarios, read-only exact balances, AI handoff, two accounts, self/analyst/foreign denial, rejection, cancellation, genuine stale submission/execution, two verified corrections, idempotent execution, preserved evidence, administrative waiver and four widths. The HTTP 500 path was injected.');
}

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
  try {
    await run(browser);
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
