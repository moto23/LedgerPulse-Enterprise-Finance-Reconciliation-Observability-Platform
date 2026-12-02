/* Run after studio-smoke against a fresh disposable backend with demo capacity 3. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const { chromium } = require(process.env.LEDGERPULSE_PLAYWRIGHT || 'playwright');

const frontend = process.env.LEDGERPULSE_FRONTEND || 'http://127.0.0.1:5173';
const backend = process.env.LEDGERPULSE_BACKEND || 'http://127.0.0.1:5189';
const screenshots = process.env.LEDGERPULSE_SCREENSHOTS;
const endpoint = '**/api/auth/demo';
const postDemo = response => response.url().endsWith('/api/auth/demo') && response.request().method() === 'POST';

async function opensCase(page) {
  await page.getByRole('button', { name: 'Generate scenario' }).click();
  await page.waitForURL(/\/studio\/cases\/[a-f\d-]+$/);
  await page.getByRole('heading', { name: 'Duplicate payment' }).waitFor();
  return page.url();
}

async function run() {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH, headless: true });
  try {
    const context = await browser.newContext({ viewport: { width: 1440, height: 940 } });
    const page = await context.newPage();
    const errors = [];
    const apiRequests = [];
    const protectedReads = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('request', request => {
      const pathname = new URL(request.url()).pathname;
      if (pathname.startsWith('/api/')) apiRequests.push(pathname);
      if (pathname.startsWith('/api/') && !pathname.startsWith('/api/auth/')) protectedReads.push(pathname);
    });
    await page.goto(frontend);
    const heading = page.getByRole('heading', { name: 'Trace what went wrong.' });
    await heading.waitFor();
    const heroLaunch = page.getByRole('main').getByRole('button', { name: 'Launch interactive demo', exact: true }).first();
    const second = page.getByRole('button', { name: 'Second capture 10:02' });
    const first = page.getByRole('button', { name: 'First capture 10:01' });
    assert.equal(await second.getAttribute('aria-pressed'), 'true');
    await first.focus();
    await first.press('Enter');
    await page.getByRole('heading', { name: 'Payment 01', exact: true }).waitFor();
    await page.getByRole('button', { name: 'Next preview event' }).click();
    await page.getByRole('heading', { name: 'Payment 02', exact: true }).waitFor();
    assert.match(await page.locator('.lp-preview-inspector').textContent(), /Captured beforeUSD 120\.50Captured afterUSD 241\.00/);
    await page.getByRole('link', { name: 'Play example' }).click();
    await page.getByRole('heading', { name: 'Order', exact: true }).waitFor();
    await page.getByRole('heading', { name: 'Payment 01', exact: true }).waitFor();
    await page.getByRole('button', { name: 'Pause preview' }).click();
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await page.getByRole('button', { name: 'Play preview' }).waitFor({ state: 'hidden' });
    await page.getByRole('link', { name: 'Explore example' }).click();
    await page.getByRole('heading', { name: 'Order', exact: true }).waitFor();
    await page.getByRole('button', { name: 'Next preview event' }).click();
    await page.getByRole('heading', { name: 'Payment 01', exact: true }).waitFor();
    await second.click();
    const picker = page.getByRole('group', { name: 'Preview scenario' });
    await page.getByRole('button', { name: 'Reversal preview Projected' }).click();
    await page.getByText('Settlement adjustment', { exact: true }).waitFor();
    await page.keyboard.press('Tab');
    await picker.getByRole('button', { name: 'Refund mismatch' }).focus();
    const outline = await picker.getByRole('button', { name: 'Refund mismatch' }).evaluate(node => getComputedStyle(node).outlineWidth);
    assert.notEqual(outline, '0px');
    await picker.getByRole('button', { name: 'Refund mismatch' }).press('Enter');
    await page.getByText('Excess refund', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Reversal preview Projected' }).click();
    await page.getByText('Refund adjustment', { exact: true }).waitFor();
    await picker.getByRole('button', { name: 'Overdue settlement' }).click();
    await page.getByRole('button', { name: 'Waiver option Administrative' }).click();
    await page.getByText('Unresolved', { exact: true }).waitFor();
    assert.equal(await page.getByText('Projected mismatch', { exact: true }).count(), 0);
    assert.ok(await page.evaluate(() => [...document.querySelectorAll('a[href^="#"]')].every(link => document.getElementById(link.hash.slice(1)))));
    await picker.getByRole('button', { name: 'Duplicate payment' }).click();
    await page.getByRole('navigation', { name: 'Footer navigation' }).getByRole('link', { name: 'How it works' }).click();
    assert.equal(new URL(page.url()).hash, '#workflow');
    assert.match(await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'GitHub' }).getAttribute('href'), /^https:\/\/github\.com\//);
    assert.deepEqual(protectedReads, []);

    for (const width of [1440, 1024, 768, 390]) {
      await page.setViewportSize({ width, height: width === 390 ? 844 : 940 });
      await page.evaluate(async () => { await document.fonts.ready; window.scrollTo(0, 0); });
      const fits = await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth &&
        [...document.querySelectorAll('.lp-preview-node')].every(node => node.scrollWidth <= node.clientWidth + 1));
      assert.ok(fits, 'Landing layout overflow at ' + width);
      for (const name of ['Refund mismatch', 'Overdue settlement', 'Duplicate payment']) {
        await picker.getByRole('button', { name }).click();
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth &&
          [...document.querySelectorAll('.lp-preview-node, .lp-preview-events button')].every(node => node.scrollWidth <= node.clientWidth + 1)),
        name + ' overflow at ' + width);
      }
      await page.evaluate(() => window.scrollTo(0, 0));
      const hero = await heroLaunch.boundingBox();
      assert.ok(hero && hero.y + hero.height < 800, 'Primary CTA falls below the fold at ' + width);
      if (screenshots && (width === 1440 || width === 390)) {
        await fs.mkdir(screenshots, { recursive: true });
        await page.screenshot({ path: path.join(screenshots, 'landing-' + width + '.png'), fullPage: true, animations: 'disabled' });
        if (process.argv.includes('--preview-only') && width === 1440) {
          for (const [name, event, file] of [
            ['Refund mismatch', 'Reversal preview Projected', 'showcase-refund.png'],
            ['Overdue settlement', 'Waiver option Administrative', 'showcase-settlement.png']
          ]) {
            await picker.getByRole('button', { name }).click();
            await page.getByRole('button', { name: event }).click();
            await page.locator('#payment-preview').screenshot({ path: path.join(screenshots, file), animations: 'disabled' });
          }
          await picker.getByRole('button', { name: 'Duplicate payment' }).click();
        }
      }
    }

    if (process.argv.includes('--preview-only')) {
      assert.deepEqual(errors, []);
      if (process.env.LEDGERPULSE_SPLIT_PREVIEW === 'true') assert.deepEqual(apiRequests, []);
      console.log('Public preview passed at four widths for all three scenarios.');
      return;
    }

    let submissions = 0;
    let release;
    const hold = new Promise(resolve => { release = resolve; });
    await page.route(endpoint, async route => {
      submissions += 1;
      await hold;
      await route.continue();
    });
    await heroLaunch.evaluate(button => { button.click(); button.click(); });
    try {
      await page.getByRole('button', { name: 'Opening workspace…' }).first().waitFor();
      assert.equal(await page.locator('.lp-public-cta:not(:disabled)').count(), 0);
    } finally {
      release();
    }
    await page.waitForURL('**/studio/scenarios?scenario=DUPLICATE_PAYMENT');
    assert.equal(submissions, 1);
    const session = await (await context.request.get(backend + '/api/auth/me')).json();
    assert.equal(session.demo, true);
    assert.equal(session.role, 'ANALYST');
    await opensCase(page);
    await page.goto(frontend);
    await page.reload();
    for (const [name, code] of [['Refund mismatch', 'DUPLICATE_REFUND'], ['Overdue settlement', 'MISSING_SETTLEMENT']]) {
      await picker.getByRole('button', { name }).click();
      await page.getByRole('button', { name: 'Open scenario in studio' }).click();
      await page.waitForURL('**/studio/scenarios?scenario=' + code);
      await page.waitForFunction(expected => document.querySelector('.lp-scenario-form select')?.value === expected, code);
      await page.goto(frontend);
    }
    const resumed = await (await context.request.get(backend + '/api/auth/me')).json();
    assert.equal(resumed.workspaceId, session.workspaceId);
    assert.equal(submissions, 1);
    assert.deepEqual(errors, []);

    const outsider = await browser.newPage();
    await outsider.goto(frontend);
    const launch = outsider.getByRole('main').getByRole('button', { name: 'Launch interactive demo' }).first();
    const quotaResponse = outsider.waitForResponse(postDemo);
    await launch.click();
    assert.equal((await quotaResponse).status(), 429);
    await outsider.getByRole('status').getByText('Demo capacity has been reached. Try again later.').waitFor();
    await outsider.route(endpoint, route => route.fulfill({ status: 503, json: {},
      headers: { 'access-control-allow-origin': frontend, 'access-control-allow-credentials': 'true' } }));
    await launch.click();
    await outsider.getByRole('status').getByText('The isolated demo is currently unavailable.').waitFor();
    await outsider.unroute(endpoint);
    await outsider.route(endpoint, route => route.abort('failed'));
    await launch.click();
    await outsider.getByRole('status').getByText('Could not open the demo. Check your connection and try again.').waitFor();
    await outsider.close();

    const analyst = await browser.newPage();
    await analyst.goto(frontend);
    await analyst.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Sign in' }).click();
    await analyst.waitForURL('**/sign-in');
    async function signIn() {
      await analyst.getByLabel('Username').fill(process.env.LEDGERPULSE_SMOKE_USERNAME);
      await analyst.getByLabel('Password').fill(process.env.LEDGERPULSE_SMOKE_PASSWORD);
      await analyst.getByRole('button', { name: 'Sign in', exact: true }).click();
    }
    await signIn();
    await analyst.waitForURL('**/studio/cases');
    await analyst.getByRole('link', { name: 'Scenario Lab', exact: true }).click();
    const caseUrl = await opensCase(analyst);
    const graph = await (await analyst.request.get(backend + '/api/cases/' + caseUrl.split('/').at(-1) + '/graph')).json();
    const evidence = graph.nodes.find(node => node.type === 'PAYMENT').evidenceId;
    const deepLink = caseUrl + '?evidence=' + encodeURIComponent(evidence);
    await analyst.getByLabel('Account profile').click();
    await analyst.getByRole('button', { name: 'Sign out', exact: true }).click();
    await analyst.getByRole('button', { name: 'Sign in', exact: true }).waitFor();
    await analyst.goto(deepLink);
    await signIn();
    await analyst.locator('[data-selected-reference]').and(analyst.getByText(evidence, { exact: true })).waitFor();
    assert.equal(analyst.url(), deepLink);
    const csrf = await (await analyst.request.get(backend + '/api/auth/csrf')).json();
    assert.equal((await analyst.request.post(backend + '/api/auth/logout', { headers: { [csrf.headerName]: csrf.token } })).status(), 204);
    await analyst.getByRole('link', { name: 'Operations', exact: true }).click();
    await analyst.getByText(/Session expired/).waitFor();
    await analyst.getByRole('button', { name: 'Sign in', exact: true }).waitFor();
    console.log('Landing smoke passed: three public previews and handoffs, keyboard, reduced motion, four widths, one demo POST, session reuse, real quota denial and session invalidation, injected API failures, real case and named sign-in deep link.');
  } finally {
    await browser.close();
  }
}

run().catch(error => { console.error(error); process.exitCode = 1; });
