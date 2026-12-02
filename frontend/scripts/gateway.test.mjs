import assert from 'node:assert/strict';
import { afterEach, test } from 'node:test';
import gateway from '../api/gateway.mjs';

const token = 'a'.repeat(64);
const origin = 'https://static.example';
const backend = 'https://private-gateway.example';
process.env.LEDGERPULSE_RENDER_ORIGIN = backend;
process.env.LEDGERPULSE_GATEWAY_TOKEN = token;
const realFetch = globalThis.fetch;
afterEach(() => { globalThis.fetch = realFetch; });

test('preserves an authenticated write and forwards separate session cookies', async () => {
  globalThis.fetch = async (url, upstream) => {
    assert.equal(url.href, backend + '/api/auth/demo?scenario=refund');
    assert.equal(upstream.headers.get('x-ledgerpulse-gateway'), token);
    assert.equal(upstream.headers.get('cookie'), 'JSESSIONID=old');
    assert.equal(upstream.headers.get('x-csrf-token'), 'session-csrf-fixture');
    assert.equal(upstream.headers.get('idempotency-key'), 'fixture-1');
    assert.equal(upstream.headers.get('x-forwarded-for'), null);
    assert.equal(upstream.redirect, 'manual');
    assert.equal(new TextDecoder().decode(upstream.body), '{"seed":42}');
    const headers = new Headers({ 'Content-Type': 'application/json' });
    headers.append('Set-Cookie', 'JSESSIONID=new; Path=/; Secure; HttpOnly; SameSite=Lax');
    headers.append('Set-Cookie', 'second=fixture; Path=/; Secure');
    return new Response('{"role":"ANALYST"}', { status: 201, headers });
  };
  const response = await gateway.fetch(new Request(origin + '/api/gateway?__ledgerpulse_route=auth/demo&scenario=refund', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json', Origin: origin, Cookie: 'JSESSIONID=old',
      'X-CSRF-TOKEN': 'session-csrf-fixture', 'Idempotency-Key': 'fixture-1',
      'X-LedgerPulse-Gateway': 'client supplied', 'X-Forwarded-For': '127.0.0.1',
    },
    body: '{"seed":42}',
  }));
  assert.equal(response.status, 201);
  assert.equal(response.headers.get('cache-control'), 'private, no-store');
  assert.equal(response.headers.get('vercel-cdn-cache-control'), 'no-store');
  assert.equal(response.headers.get('cdn-cache-control'), 'no-store');
  assert.equal(response.headers.getSetCookie().length, 2);
  assert.match(response.headers.getSetCookie()[0], /Secure; HttpOnly; SameSite=Lax/);
  assert.deepEqual(await response.json(), { role: 'ANALYST' });
});

test('preserves gateway throttling and reports a sleeping origin', async () => {
  for (const [upstreamStatus, expected] of [[429, 429], [200, 503], [302, 502]]) {
    globalThis.fetch = async () => new Response('<html></html>', {
      status: upstreamStatus, headers: { 'Content-Type': 'text/html' },
    });
    const response = await gateway.fetch(new Request(origin + '/api/auth/csrf'));
    assert.equal(response.status, expected);
    assert.match(response.headers.get('content-type'), /^application\/json/);
  }
});

test('rejects foreign origins, non-API paths and over-limit uploads locally', async () => {
  globalThis.fetch = async () => assert.fail('Rejected request reached the origin');
  const foreign = new Request(origin + '/api/auth/demo', { headers: { Origin: 'https://foreign.example' } });
  const badPath = new Request(origin + '/api/gateway?__ledgerpulse_route=../actuator/health');
  const oversized = new Request(origin + '/api/imports/orders', { method: 'POST', body: 'x'.repeat(3 * 1024 * 1024 + 1) });
  for (const [request, expected] of [[foreign, 403], [badPath, 404], [oversized, 413]]) {
    assert.equal((await gateway.fetch(request)).status, expected);
  }
});

test('checks Render readiness without forwarding browser credentials or following wake redirects', async () => {
  const request = new Request(origin + '/api/gateway?__ledgerpulse_route=readiness', {
    headers: { Cookie: 'JSESSIONID=sample', 'X-CSRF-TOKEN': 'sample' },
  });
  for (const [body, type, expected] of [
    ['<html>Starting</html>', 'text/html', 503],
    ['{"status":"DOWN"}', 'application/json', 503],
    ['{"status":"UP"}', 'application/json', 204],
  ]) {
    globalThis.fetch = async (url, upstream) => {
      assert.equal(url.href, backend + '/healthz');
      assert.equal(new Headers(upstream.headers).get('cookie'), null);
      assert.equal(new Headers(upstream.headers).get('x-ledgerpulse-gateway'), null);
      assert.equal(upstream.redirect, 'manual');
      return new Response(body, { headers: { 'Content-Type': type } });
    };
    const response = await gateway.fetch(request);
    assert.equal(response.status, expected);
    assert.equal(response.headers.get('cache-control'), 'private, no-store');
    assert.equal(response.headers.get('retry-after'), expected === 503 ? '5' : null);
  }
});
