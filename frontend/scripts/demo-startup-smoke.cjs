/* Exercise the split frontend with a controlled sleeping API. */
const assert = require('node:assert/strict');
const { chromium } = require(process.env.LEDGERPULSE_PLAYWRIGHT || 'playwright');

async function run() {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH, headless: true });
  try {
    const page = await browser.newPage();
    const calls = [];
    const demo = { username: 'demo-fixture', role: 'ANALYST', workspaceId: 'demo_fixture', demo: true };
    let readyChecks = 0;
    let signedIn = false;
    await page.route('**/api/**', async route => {
      const request = route.request();
      const pathname = new URL(request.url()).pathname;
      calls.push(pathname);
      if (pathname === '/api/readiness') {
        return route.fulfill({ status: ++readyChecks === 1 ? 503 : 204 });
      }
      if (pathname === '/api/auth/me') return route.fulfill(signedIn ? { json: demo } : { status: 401 });
      if (pathname === '/api/auth/demo-attempt') return route.fulfill({ status: 204 });
      if (pathname === '/api/auth/csrf') return route.fulfill({ json: { headerName: 'X-CSRF-TOKEN', token: 'fixture' } });
      if (pathname === '/api/auth/demo') {
        assert.equal(request.method(), 'POST');
        assert.equal(request.headers()['x-csrf-token'], 'fixture');
        signedIn = true;
        return route.fulfill({ status: 201, json: demo });
      }
      return route.fulfill({ status: 404 });
    });
    await page.goto(process.env.LEDGERPULSE_FRONTEND || 'http://127.0.0.1:5199');
    assert.deepEqual(calls, []);
    const launch = page.locator('main').getByRole('button', { name: 'Launch interactive demo', exact: true }).first();
    await launch.click();
    await page.getByRole('status').filter({ hasText: 'The demo is waking up.' }).waitFor();
    assert.equal(await page.locator('main').getByRole('button', { name: 'Starting demo backend…' }).first().isDisabled(), true);
    assert.equal(calls.includes('/api/auth/demo'), false);
    await page.waitForURL('**/studio/scenarios?*');
    assert.deepEqual(calls.slice(0, 6), [
      '/api/readiness', '/api/readiness', '/api/auth/me', '/api/auth/demo-attempt', '/api/auth/csrf', '/api/auth/demo',
    ]);
    assert.equal(calls.filter(path => path === '/api/auth/demo').length, 1);
    console.log('Cold-start UI passed. Two readiness checks preceded one CSRF-protected demo submission.');
  } finally {
    await browser.close();
  }
}

run().catch(error => { console.error(error); process.exitCode = 1; });
