/* Optional browser smoke against a disposable LedgerPulse instance. */
const assert = require('node:assert/strict');
const { execFile } = require('node:child_process');
const fs = require('node:fs/promises');
const path = require('node:path');
const { promisify } = require('node:util');
const { chromium } = require(process.env.LEDGERPULSE_PLAYWRIGHT || 'playwright');

const frontend = process.env.LEDGERPULSE_FRONTEND || 'http://127.0.0.1:5173';
const backend = process.env.LEDGERPULSE_BACKEND || 'http://127.0.0.1:5189';
const screenshots = process.env.LEDGERPULSE_SCREENSHOTS;
const isolatedFixture = process.env.LEDGERPULSE_ISOLATED_EVIDENCE_FIXTURE;

async function until(check, message) {
  const deadline = Date.now() + 25_000;
  while (Date.now() < deadline) {
    if (await check()) return;
    await new Promise(resolve => setTimeout(resolve, 100));
  }
  assert.fail(message);
}

async function run() {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH, headless: true });
  try {
    const context = await browser.newContext({ viewport: { width: 1440, height: 960 } });
    const page = await context.newPage();
    const browserErrors = [];
    page.on('pageerror', error => browserErrors.push(error.message));
    const assertReference = id => until(async () =>
      (await page.locator('[data-selected-reference]').textContent({ timeout: 1000 }).catch(() => null)) === id,
      'Inspector reference did not synchronize: ' + id);
    const snapshot = async (width, height) => {
      await page.setViewportSize({ width, height });
      await page.evaluate(() => document.fonts.ready);
      const widths = await page.evaluate(() => [document.documentElement.scrollWidth, window.innerWidth]);
      assert.ok(widths[0] <= widths[1], 'Horizontal overflow at ' + width);
      if (screenshots) {
        await fs.mkdir(screenshots, { recursive: true });
        await page.screenshot({ path: path.join(screenshots, 'studio-' + width + '.png'),
          fullPage: width < 820, animations: 'disabled' });
      }
    };

    await page.goto(frontend + '/sign-in');
    await page.getByRole('button', { name: 'Start isolated demo' }).click();
    await page.getByText('No cases match these filters.').waitFor();
    const session = await (await context.request.get(backend + '/api/auth/me')).json();
    assert.equal(session.demo, true);
    assert.equal(session.role, 'ANALYST');
    await page.getByRole('link', { name: 'Scenario Lab', exact: true }).click();
    await page.getByRole('button', { name: 'Generate scenario' }).click();
    await page.waitForURL(/\/studio\/cases\/[a-f\d-]+$/);
    const caseUrl = page.url();
    const caseId = new URL(caseUrl).pathname.split('/').at(-1);
    const graphResponse = await context.request.get(backend + '/api/cases/' + caseId + '/graph');
    assert.equal(graphResponse.status(), 200);
    const graph = await graphResponse.json();
    const payments = graph.nodes.filter(node => node.type === 'PAYMENT');
    assert.equal(payments.length, 2);
    assert.ok(graph.edges.some(edge => edge.type === 'ORDER_PAYMENT'));
    const timelineResponse = await context.request.get(backend + '/api/cases/' + caseId + '/timeline');
    const timeline = await timelineResponse.json();
    const first = payments[0].evidenceId, second = payments[1].evidenceId;
    const secondEvent = timeline.items.find(event => event.id === 'observed:' + second);
    const amount = secondEvent.stateAfter.find(state => state.currency === 'USD').paid;
    const graphNode = id => page.locator('.lp-node-button[data-evidence-id="' + id + '"]');
    const event = id => page.locator('.lp-event[data-event-id="' + id + '"]');

    await page.getByRole('link', { name: 'Cases', exact: true }).click();
    await page.locator('.lp-case-list a').first().click();
    await page.waitForURL(caseUrl);
    await graphNode(second).click();
    await assertReference(second);
    assert.equal(await event('observed:' + second).getAttribute('aria-pressed'), 'true');
    assert.ok((await page.getByRole('region', { name: 'Historical replay totals' }).textContent()).includes(amount));
    assert.equal(new URL(page.url()).searchParams.get('evidence'), second);
    const viewport = page.locator('.react-flow__viewport');
    const original = await viewport.evaluate(element => element.style.transform);
    const pane = await page.locator('.react-flow__pane').boundingBox();
    assert.ok(pane);
    await page.mouse.move(pane.x + pane.width / 2, pane.y + 20);
    await page.mouse.down();
    await page.mouse.move(pane.x + pane.width / 2 + 45, pane.y + 38, { steps: 4 });
    await page.mouse.up();
    await until(async () => (await viewport.evaluate(element => element.style.transform)) !== original, 'Canvas did not pan');
    await page.getByRole('button', { name: /zoom in/i }).click();
    await page.getByRole('button', { name: /fit view/i }).click();
    await event('observed:' + first).click();
    await assertReference(first);
    await page.goBack();
    await assertReference(second);
    await page.goForward();
    await assertReference(first);
    await graphNode(second).focus();
    await graphNode(second).press('Enter');
    await assertReference(second);

    const explicit = page.url();
    await page.goto(caseUrl + '?evidence=' + encodeURIComponent(second));
    await assertReference(second);
    await until(async () => await event('observed:' + second).getAttribute('aria-pressed') === 'true', 'Evidence-only URL lost its event');
    await page.goto(caseUrl + '?event=' + encodeURIComponent('observed:' + first));
    await assertReference(first);
    const derived = timeline.items.find(record => record.provenance === 'DERIVED' && record.evidenceIds.length > 1);
    assert.ok(derived);
    await page.goto(caseUrl + '?event=' + encodeURIComponent(derived.id));
    await page.getByRole('region', { name: 'Evidence linked to selected event' }).waitFor();
    assert.equal(await page.locator('[data-selected-reference]').count(), 0);
    const secondChoice = page.getByRole('region', { name: 'Evidence linked to selected event' })
      .getByRole('button', { name: new RegExp(payments[1].label, 'i') });
    await secondChoice.click();
    await assertReference(second);
    assert.equal(new URL(page.url()).searchParams.get('event'), derived.id);
    await page.goto(caseUrl + '?evidence=PAYMENT%3Amissing');
    await page.getByText('That selection is unavailable in this case.').waitFor();
    await page.getByRole('button', { name: 'Clear selection' }).click();
    assert.equal(new URL(page.url()).search, '');

    await page.goto(explicit);
    await assertReference(second);
    await graphNode(second).waitFor();
    await snapshot(1440, 1100);
    await snapshot(1024, 1100);
    await snapshot(768, 900);
    await page.setViewportSize({ width: 390, height: 844 });
    const evidenceList = page.getByRole('region', { name: 'Evidence records' });
    await evidenceList.getByRole('button', { name: new RegExp(payments[0].label, 'i') }).click();
    await assertReference(first);
    await page.getByRole('button', { name: 'Show graph' }).click();
    await graphNode(first).waitFor();
    await page.getByRole('button', { name: 'Hide graph' }).click();
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await page.getByRole('button', { name: 'Play replay' }).waitFor({ state: 'hidden' });
    await page.getByRole('button', { name: 'Next event' }).click();
    await assertReference(second);
    await snapshot(390, 844);

    await page.getByRole('link', { name: 'Operations' }).click();
    await page.getByRole('heading', { name: 'Reconciliation Control Center' }).waitFor();
    await page.getByRole('link', { name: 'Investigation studio' }).click();
    await page.getByRole('heading', { name: 'Open an investigation' }).waitFor();

    if (isolatedFixture) {
      assert.match(session.workspaceId, /^demo_[a-f\d]{32}$/);
      await promisify(execFile)('java', ['-cp', process.env.LEDGERPULSE_FIXTURE_CLASSPATH,
        isolatedFixture, session.workspaceId, caseId], { timeout: 15_000 });
      await page.goto(caseUrl);
      await page.getByText('No historical transaction records were captured for this case.').waitFor();
    }

    const outsider = await browser.newContext();
    const foreign = await outsider.newPage();
    await foreign.goto(caseUrl);
    await foreign.getByRole('button', { name: 'Start isolated demo' }).waitFor();
    await foreign.getByRole('button', { name: 'Start isolated demo' }).click();
    await foreign.getByText('Case or resource unavailable.').waitFor();
    await outsider.close();
    assert.deepEqual(browserErrors, []);
    console.log('Studio smoke passed: authenticated scenario, genuine graph, replay totals, deep links, history, keyboard, four viewports, reduced motion, Operations, foreign access' +
      (isolatedFixture ? ', and incomplete persisted evidence.' : '.'));
  } finally {
    await browser.close();
  }
}
run().catch(error => { console.error(error); process.exitCode = 1; });
