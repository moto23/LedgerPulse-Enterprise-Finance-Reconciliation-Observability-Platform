/* Uses the real backend in offline or disabled AI mode. Error injections are named below. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const { execFile } = require('node:child_process');
const { promisify } = require('node:util');
const { chromium } = require(process.env.LEDGERPULSE_PLAYWRIGHT || 'playwright');

const frontend = process.env.LEDGERPULSE_FRONTEND || 'http://127.0.0.1:5173';
const backend = process.env.LEDGERPULSE_BACKEND || 'http://127.0.0.1:5189';
const screenshots = process.env.LEDGERPULSE_SCREENSHOTS;
const endpoint = '**/api/cases/*/ai-investigation';
const post = response => response.url().endsWith('/ai-investigation') && response.request().method() === 'POST';
const headers = { 'access-control-allow-origin': frontend, 'access-control-allow-credentials': 'true' };
const panel = page => page.getByRole('region', { name: 'AI investigation' });
const toggle = page => page.getByRole('button', { name: 'AI investigation', exact: true });
const runButton = page => panel(page).getByRole('button', { name: /^Run (new )?investigation$/ });

async function namedSignIn(page) {
  await page.goto(frontend + '/sign-in');
  await page.getByLabel('Username').fill(process.env.LEDGERPULSE_SMOKE_USERNAME);
  await page.getByLabel('Password').fill(process.env.LEDGERPULSE_SMOKE_PASSWORD);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await page.waitForURL('**/studio/cases');
}

async function generate(page, option) {
  await page.getByRole('link', { name: 'Scenario Lab', exact: true }).click();
  if (option) await page.locator('.lp-scenario-form select').selectOption({ index: option });
  await page.getByRole('button', { name: 'Generate scenario' }).click();
  await page.waitForURL(/\/studio\/cases\/[a-f\d-]+$/);
  return page.url();
}

async function disabled(page) {
  await namedSignIn(page);
  await page.locator('.lp-case-list a').first().click();
  await toggle(page).click();
  const pending = page.waitForResponse(post);
  await runButton(page).click();
  const response = await pending;
  assert.equal(response.status(), 503);
  assert.equal((await response.json()).message, 'AI_DISABLED');
  await panel(page).getByText('AI is disabled', { exact: true }).waitFor();
  await page.getByRole('heading', { name: 'Transaction canvas' }).waitFor();
  await page.getByRole('heading', { name: 'Financial Time Machine' }).waitFor();
  assert.equal(await panel(page).getByText('Validated advisory').count(), 0);
  console.log('AI-disabled smoke passed using actual HTTP 503 AI_DISABLED.');
}

async function offline(browser, page) {
  const requests = [];
  const errors = [];
  page.on('request', request => { if (request.url().endsWith('/ai-investigation')) requests.push(request.url()); });
  page.on('pageerror', error => errors.push(error.message));
  await page.goto(frontend + '/sign-in');
  await page.getByRole('button', { name: 'Start isolated demo' }).click();
  await page.waitForURL('**/studio/cases');
  const caseUrl = await generate(page);
  const otherUrl = await generate(page, 1);
  assert.notEqual(caseUrl, otherUrl);
  await page.goto(caseUrl);
  const casePath = '/api/cases/' + new URL(caseUrl).pathname.split('/').at(-1);
  await toggle(page).click();
  assert.equal(requests.length, 0, 'Opening a case or brief must not invoke AI');

  let release;
  const gate = new Promise(resolve => { release = resolve; });
  await page.route(endpoint, async route => { await gate; await route.continue(); });
  const pending = page.waitForResponse(post);
  try {
    await runButton(page).evaluate(button => { button.click(); button.click(); });
    await panel(page).getByText('Investigating this case').waitFor();
    assert.equal(await panel(page).getByRole('button', { name: 'Investigating…' }).isDisabled(), true);
  } finally {
    release();
  }
  const response = await pending;
  assert.equal(response.status(), 200);
  const result = await response.json();
  assert.equal(result.provider, 'offline');
  assert.equal(result.simulated, true);
  await panel(page).getByText('Validated advisory', { exact: true }).waitFor();
  await panel(page).getByText('Offline fixture', { exact: true }).waitFor();
  assert.equal(requests.length, 1);
  await page.unroute(endpoint);

  const ref = result.investigation.observedFacts[0].citation;
  const citation = panel(page).getByRole('button', { name: 'Inspect evidence ' + ref, exact: true }).first();
  await citation.focus();
  await citation.press('Enter');
  const graph = page.locator('.lp-node-button[data-evidence-id="' + ref + '"]');
  const timeline = page.locator('.lp-event[data-event-id="observed:' + ref + '"]');
  assert.equal(new URL(page.url()).searchParams.get('tab'), 'ai');
  assert.equal(new URL(page.url()).searchParams.get('evidence'), ref);
  assert.equal(new URL(page.url()).searchParams.get('event'), 'observed:' + ref);
  await graph.and(page.locator('[aria-pressed=true]')).waitFor();
  await timeline.and(page.locator('[aria-pressed=true]')).waitFor();
  await page.locator('[data-selected-reference]').and(page.getByText(ref, { exact: true })).waitFor();
  await page.goBack();
  assert.equal(new URL(page.url()).searchParams.has('evidence'), false);
  await page.goForward();
  assert.equal(new URL(page.url()).searchParams.get('evidence'), ref);

  const policyRef = result.investigation.policyReferences[0];
  const [document, parts] = policyRef.split('@');
  const [version, passage] = parts.split('#');
  const policyButton = panel(page).getByRole('button', { name: document.replaceAll('-', ' '), exact: true });
  await policyButton.click();
  const policy = panel(page).getByRole('region', { name: 'Cited policy passage' });
  await policy.getByText('Version ' + version + ' / Passage ' + passage, { exact: true }).waitFor();
  const currentPacket = await (await page.request.get(backend + casePath + '/evidence-packet')).json();
  const policyText = currentPacket.packet.policies.find(value => value.documentId === document && value.version === version && value.passageId === passage).text;
  assert.equal(await policy.locator('.lp-ai-policy-text').textContent(), policyText);
  if (screenshots) {
    await fs.mkdir(screenshots, { recursive: true });
    await policy.scrollIntoViewIfNeeded();
    await page.screenshot({ path: path.join(screenshots, 'ai-policy-1440.png'), animations: 'disabled' });
  }
  await policyButton.click();

  for (const width of [1440, 1024, 768, 390]) {
    await page.setViewportSize({ width, height: width === 390 ? 844 : 1050 });
    await page.evaluate(async () => {
      await document.fonts.ready;
      document.querySelector('.lp-ai-content').scrollTop = 0;
      window.scrollTo(0, 0);
    });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
    if (width === 390) {
      await page.emulateMedia({ reducedMotion: 'reduce' });
      await page.getByRole('button', { name: 'Play replay' }).waitFor({ state: 'hidden' });
      const list = page.getByRole('region', { name: 'Evidence records' });
      await list.getByRole('button', { pressed: true, name: /Exception/ }).waitFor();
      await page.getByRole('button', { name: 'Show graph' }).click();
      await graph.and(page.locator('[aria-pressed=true]')).waitFor();
      await page.getByRole('button', { name: 'Hide graph' }).click();
      await page.evaluate(() => window.scrollTo(0, 0));
    }
    if (screenshots && (width === 1440 || width === 390)) {
      await fs.mkdir(screenshots, { recursive: true });
      await page.screenshot({ path: path.join(screenshots, 'ai-brief-' + width + '.png'), fullPage: width === 390, animations: 'disabled' });
    }
  }
  await page.setViewportSize({ width: 1440, height: 1000 });

  // Rejected, stale and upstream error paths only. No successful provider response is mocked.
  for (const [status, json, message] of [
    [422, { validation: { accepted: false, errors: ['INVALID_FINDING_OR_CITATION'] }, investigation: { caseSummary: 'UNVERIFIED CLAIM' } }, 'Validation failed'],
    [422, { validation: { accepted: false, errors: ['PACKET_VERSION_MISMATCH'] } }, 'Stale evidence'],
    [502, { message: 'AI_PROVIDER_FAILURE' }, 'Provider or evidence unavailable'],
    [504, { message: 'AI_REQUEST_TIMEOUT' }, 'Investigation timed out']
  ]) {
    await page.route(endpoint, route => route.fulfill({ status, json, headers }));
    await runButton(page).click();
    await panel(page).getByRole('alert').getByText(message, { exact: true }).waitFor();
    assert.equal(await panel(page).getByText('Validated advisory').count(), 0);
    assert.equal(await page.getByText('UNVERIFIED CLAIM').count(), 0);
    await page.unroute(endpoint);
  }
  const packetEndpoint = '**/api/cases/*/evidence-packet';
  await page.route(packetEndpoint, async route => {
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...await response.json(), packetVersion: 'changed-after-response' } });
  });
  await runButton(page).click();
  await panel(page).getByRole('alert').getByText('Stale evidence', { exact: true }).waitFor();
  await page.unroute(packetEndpoint);
  await page.route(endpoint, async route => {
    const response = await route.fetch();
    const original = await response.json();
    original.investigation.observedFacts[0].value = 'UNVERIFIED FACT';
    await route.fulfill({ response, json: original });
  });
  await runButton(page).click();
  await panel(page).getByRole('alert').getByText('Validation failed', { exact: true }).waitFor();
  assert.equal(await panel(page).getByText('UNVERIFIED FACT').count(), 0);
  await page.unroute(endpoint);

  let intercepted;
  let finish;
  const hasRequest = new Promise(resolve => { intercepted = resolve; });
  const hold = new Promise(resolve => { finish = resolve; });
  await page.route(endpoint, async route => {
    intercepted();
    await hold;
    await route.continue().catch(() => {});
  });
  await runButton(page).click();
  await hasRequest;
  try {
    await page.locator('.lp-case-list a[href="' + new URL(otherUrl).pathname + '"]').click();
    await page.waitForURL(otherUrl);
    await toggle(page).click();
    await runButton(page).waitFor();
  } finally {
    finish();
  }
  assert.equal(await panel(page).getByText('Validated advisory').count(), 0);
  assert.equal(await panel(page).getByText(result.investigation.caseSummary, { exact: true }).count(), 0);
  await page.unroute(endpoint);

  const fixture = process.env.LEDGERPULSE_ISOLATED_EVIDENCE_FIXTURE;
  if (fixture) {
    const session = await (await page.request.get(backend + '/api/auth/me')).json();
    assert.match(session.workspaceId, /^demo_[a-f\d]{32}$/);
    await promisify(execFile)('java', ['-cp', process.env.LEDGERPULSE_FIXTURE_CLASSPATH,
      fixture, session.workspaceId, casePath.split('/').at(-1)], { timeout: 15000 });
    await page.goto(caseUrl + '?tab=ai');
    await runButton(page).click();
    await panel(page).getByText('Validated advisory', { exact: true }).waitFor();
    await panel(page).getByText(/^Incomplete evidence/).waitFor();
  }

  const outsider = await browser.newPage();
  await outsider.goto(caseUrl + '?tab=ai');
  await outsider.getByRole('button', { name: 'Start isolated demo' }).click();
  await outsider.getByText('Case or resource unavailable.', { exact: true }).waitFor();
  assert.equal(await panel(outsider).count(), 0);
  const csrf = await (await outsider.request.get(backend + '/api/auth/csrf')).json();
  assert.equal((await outsider.request.post(backend + casePath + '/ai-investigation', { headers: { [csrf.headerName]: csrf.token } })).status(), 404);
  assert.equal((await outsider.request.get(backend + casePath + '/evidence-packet')).status(), 404);
  assert.deepEqual(errors, []);
  console.log('Offline AI smoke passed: genuine validated brief and policy, synchronized citation, keyboard, four widths, reduced motion, no automatic or duplicate request, stale/rejected/provider paths, case change, and workspace denial.');
}

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH, headless: true });
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 1050 } });
    if (process.argv.includes('--disabled')) await disabled(page);
    else await offline(browser, page);
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
