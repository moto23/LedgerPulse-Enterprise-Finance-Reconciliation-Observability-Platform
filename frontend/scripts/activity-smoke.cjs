/* Run after resolution-smoke. --broker expects persisted consumer activity from a real broker. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const { chromium } = require(process.env.LEDGERPULSE_PLAYWRIGHT || 'playwright');

const frontend = process.env.LEDGERPULSE_FRONTEND || 'http://127.0.0.1:5173';
const backend = process.env.LEDGERPULSE_BACKEND || 'http://127.0.0.1:5189';
const screenshots = process.env.LEDGERPULSE_SCREENSHOTS;
const broker = process.argv.includes('--broker');

async function get(page, endpoint) {
  const response = await page.request.get(backend + endpoint);
  assert.equal(response.status(), 200);
  return response.json();
}

async function post(page, endpoint) {
  const csrf = await get(page, '/api/auth/csrf');
  return page.request.post(backend + endpoint, { headers: { [csrf.headerName]: csrf.token } });
}

async function run(browser) {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1120 } });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await page.goto(frontend + '/sign-in');
  await page.getByLabel('Username').fill(process.env.LEDGERPULSE_SMOKE_USERNAME);
  await page.getByLabel('Password').fill(process.env.LEDGERPULSE_SMOKE_PASSWORD);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await page.waitForURL('**/studio/cases');
  const cases = (await get(page, '/api/cases?size=50')).items;
  const item = cases.find(row => row.type === 'DUPLICATE_PAYMENT' && row.verifiedResolutionId);
  assert.ok(item, 'Run resolution-smoke first');
  const base = '/api/cases/' + item.id;
  const reportEndpoint = base + '/resolutions/' + item.verifiedResolutionId + '/report';
  const details = await get(page, '/api/resolutions/' + item.verifiedResolutionId);
  const timeline = page.getByRole('region', { name: 'Case activity' });
  const kafka = timeline.getByRole('region', { name: 'Kafka activity' });
  const decisions = timeline.getByRole('region', { name: 'Resolution decisions' });
  await page.goto(frontend + '/studio/cases/' + item.id + '?tab=activity');
  await decisions.getByText('Persisted effective ledger reconciled to MATCHED.', { exact: true }).waitFor();
  const refresh = timeline.getByRole('button', { name: 'Refresh activity' });
  const refreshed = page.waitForResponse(response => response.url().includes(base + '/activity?'));
  await refresh.click();
  assert.equal((await refreshed).status(), 200);
  if (broker) {
    await kafka.getByText('Consumed correction event', { exact: true }).waitFor({ timeout: 20_000 });
    const [event] = await get(page, base + '/activity');
    assert.equal(event.resolutionId, item.verifiedResolutionId);
    assert.equal(event.action, 'REVERSE_DUPLICATE_CAPTURE');
    await kafka.getByText(event.eventId, { exact: true }).waitFor();
    await kafka.getByRole('button', { name: 'Inspect event’s resolution' }).click();
    assert.equal(new URL(page.url()).searchParams.get('request'), event.resolutionId);
  } else {
    assert.deepEqual(await get(page, base + '/activity'), []);
    await kafka.getByText(/No consumed events on this page/).waitFor();
    assert.equal(await kafka.getByText('Consumed correction event').count(), 0);
  }
  const evidenceRef = details.proposal.evidenceIds[0];
  await decisions.getByText(/^Linked evidence/).click();
  const citation = decisions.getByRole('button', { name: evidenceRef, exact: true });
  await citation.focus();
  await citation.press('Enter');
  assert.equal(new URL(page.url()).searchParams.get('evidence'), evidenceRef);

  if (!broker) {
    const pattern = '**' + reportEndpoint;
    await page.route(pattern, route => route.fulfill({ status: 503, json: { message: 'REPORT_STORAGE_UNAVAILABLE' },
      headers: { 'access-control-allow-origin': frontend, 'access-control-allow-credentials': 'true' } }));
    await timeline.getByRole('button', { name: 'Export verified report' }).click();
    await timeline.getByRole('alert').getByText(/Report storage is unavailable/).waitFor();
    assert.equal((await get(page, base)).verifiedResolutionId, item.verifiedResolutionId);
    await page.unroute(pattern);
  }
  let posts = 0;
  page.on('request', incoming => {
    if (incoming.method() === 'POST' && incoming.url().endsWith(reportEndpoint)) posts++;
  });
  const outgoing = page.waitForResponse(response => response.url().endsWith(reportEndpoint) && response.request().method() === 'POST');
  await timeline.getByRole('button', { name: 'Export verified report' }).evaluate(button => { button.click(); button.click(); });
  const receipt = await (await outgoing).json();
  assert.equal(receipt.provider, 'local');
  assert.equal(receipt.reportId, item.verifiedResolutionId);
  assert.equal(receipt.schemaVersion, 1);
  assert.equal(receipt.created, !broker && !process.argv.includes('--existing-report'));
  const display = timeline.getByRole('status', { name: 'Report receipt' });
  await display.getByText('Local storage (offline)', { exact: true }).waitFor();
  await display.getByText(receipt.sha256, { exact: true }).waitFor();
  assert.equal(posts, 1);
  if (!broker) {
    await timeline.getByRole('button', { name: 'Check stored report' }).click();
    await display.getByText('Existing report verified', { exact: true }).waitFor();
    await display.getByText(receipt.sha256, { exact: true }).waitFor();
  }
  const open = cases.find(row => !row.verifiedResolutionId && row.id !== item.id);
  assert.ok(open);
  assert.equal((await post(page, '/api/cases/' + open.id + '/resolutions/' + item.verifiedResolutionId + '/report')).status(), 404);
  const unexecuted = (await get(page, base + '/resolutions')).find(row => row.status !== 'EXECUTED');
  assert.ok(unexecuted);
  assert.equal((await post(page, base + '/resolutions/' + unexecuted.id + '/report')).status(), 404);

  for (const width of [1440, 1024, 768, 390]) {
    await page.setViewportSize({ width, height: width === 390 ? 844 : 1120 });
    if (width === 390) {
      await page.emulateMedia({ reducedMotion: 'reduce' });
      await page.getByRole('button', { name: 'Play replay' }).waitFor({ state: 'hidden' });
    }
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
    if (screenshots && (width === 1440 || width === 390)) {
      await fs.mkdir(screenshots, { recursive: true });
      await page.evaluate(async () => { await document.fonts.ready; window.scrollTo(0, 0); });
      await page.screenshot({ path: path.join(screenshots, (broker ? 'activity' : 'report') + '-' + width + '.png'),
        fullPage: true, animations: 'disabled' });
    }
  }
  const reportRoute = '**' + reportEndpoint;
  await page.route(reportRoute, route => route.fulfill({ status: 409, json: { message: 'REPORT_CONTENT_MISMATCH' },
    headers: { 'access-control-allow-origin': frontend, 'access-control-allow-credentials': 'true' } }));
  await timeline.getByRole('button', { name: 'Check stored report' }).click();
  await timeline.getByRole('alert').getByText(/Stored report content did not match/).waitFor();
  assert.equal(await display.count(), 0);
  await page.unroute(reportRoute);
  if (!broker) {
    const visitor = await browser.newPage();
    assert.equal((await post(visitor, reportEndpoint)).status(), 401);
    assert.equal((await visitor.request.get(backend + base + '/activity')).status(), 401);
    await visitor.goto(frontend + '/sign-in');
    await visitor.getByRole('button', { name: 'Start isolated demo' }).click();
    await visitor.waitForURL('**/studio/cases');
    assert.equal((await visitor.request.get(backend + base + '/activity')).status(), 404);
    assert.equal((await post(visitor, reportEndpoint)).status(), 404);
  }
  assert.deepEqual(errors, []);
  console.log(broker ? 'Activity smoke passed with real Kafka projection and verified stored report.'
    : 'Activity smoke passed in broker-disabled mode with a genuine local report, duplicate receipt, denial checks and injected storage failure.');
}

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH });
  try { await run(browser); } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
