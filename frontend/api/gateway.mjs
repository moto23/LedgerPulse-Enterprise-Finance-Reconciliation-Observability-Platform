const MAX_BODY_BYTES = 3 * 1024 * 1024;
const requestHeaders = ['accept', 'content-type', 'cookie', 'origin', 'x-csrf-token', 'idempotency-key'];
const responseHeaders = ['content-type', 'content-disposition', 'retry-after'];
const privateCacheHeaders = {
  'Cache-Control': 'private, no-store',
  'CDN-Cache-Control': 'no-store',
  'Vercel-CDN-Cache-Control': 'no-store',
};

function problem(status, message, headers = {}) {
  return Response.json({ message }, { status, headers: { ...privateCacheHeaders, ...headers } });
}

async function readiness(upstream, signal) {
  upstream.pathname = '/healthz';
  upstream.search = '';
  try {
    const response = await fetch(upstream, {
      headers: { Accept: 'application/json' },
      redirect: 'manual',
      signal: AbortSignal.any([signal, AbortSignal.timeout(8_000)]),
    });
    if (response.ok && response.headers.get('content-type')?.includes('application/json')) {
      const health = await response.json();
      if (health.status === 'UP') return new Response(null, { status: 204, headers: privateCacheHeaders });
    } else {
      await response.body?.cancel();
    }
  } catch {
    // The instance can be booting, or Render can be serving its wake page.
  }
  return problem(503, 'The demo backend is starting.', { 'Retry-After': '5' });
}

export default {
  async fetch(request) {
    const incoming = new URL(request.url);
    if (!incoming.pathname.startsWith('/api/')) return problem(404, 'Unknown endpoint.');
    const origin = request.headers.get('origin');
    if (origin && origin !== incoming.origin) return problem(403, 'Origin is not allowed.');

    const token = process.env.LEDGERPULSE_GATEWAY_TOKEN;
    let upstream;
    try {
      upstream = new URL(process.env.LEDGERPULSE_RENDER_ORIGIN);
    } catch {
      return problem(503, 'Demo API is unavailable.');
    }
    if (upstream.protocol !== 'https:' || upstream.username || upstream.password || !/^[a-f0-9]{64}$/.test(token ?? '')) {
      return problem(503, 'Demo API is unavailable.');
    }
    const routed = incoming.searchParams.getAll('__ledgerpulse_route');
    if (incoming.pathname === '/api/gateway' && routed.length !== 1) return problem(404, 'Unknown endpoint.');
    upstream.pathname = incoming.pathname === '/api/gateway' ? '/api/' + routed[0] : incoming.pathname;
    incoming.searchParams.delete('__ledgerpulse_route');
    if (!upstream.pathname.startsWith('/api/')) return problem(404, 'Unknown endpoint.');
    if (upstream.pathname === '/api/readiness') {
      if (request.method !== 'GET') return problem(405, 'Readiness requires GET.');
      return readiness(upstream, request.signal);
    }
    upstream.search = incoming.search;
    const headers = new Headers();
    for (const name of requestHeaders) {
      const value = request.headers.get(name);
      if (value !== null) headers.set(name, value);
    }
    headers.set('X-LedgerPulse-Gateway', token);
    const body = request.body ? await request.arrayBuffer() : undefined;
    if (body && body.byteLength > MAX_BODY_BYTES) return problem(413, 'Request exceeds the demo upload limit.');

    let response;
    try {
      response = await fetch(upstream, {
        method: request.method, headers, body, redirect: 'manual',
        signal: AbortSignal.any([request.signal, AbortSignal.timeout(260_000)]),
      });
    } catch {
      return problem(503, 'Demo API is unavailable. Check the workspace before retrying a submission.');
    }
    if (response.status >= 300 && response.status < 400) {
      await response.body?.cancel();
      return problem(502, 'The API gateway received an unexpected redirect.');
    }
    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.startsWith('text/html')) {
      await response.body?.cancel();
      const status = response.status >= 400 && response.status < 500 ? response.status : 503;
      return problem(status, status === 429 ? 'Request limit reached. Try again shortly.'
        : status === 503 ? 'The demo backend is starting or unavailable.' : 'The gateway rejected the request.');
    }
    const returned = new Headers(privateCacheHeaders);
    for (const name of responseHeaders) {
      const value = response.headers.get(name);
      if (value !== null) returned.set(name, value);
    }
    for (const cookie of response.headers.getSetCookie()) returned.append('Set-Cookie', cookie);
    return new Response(response.body, { status: response.status, headers: returned });
  },
};
