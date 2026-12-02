const MAX_BODY_BYTES = 3 * 1024 * 1024;
const requestHeaders = ['accept', 'content-type', 'cookie', 'origin', 'x-csrf-token', 'idempotency-key'];
const responseHeaders = ['content-type', 'content-disposition', 'retry-after'];

function problem(status, message) {
  return Response.json({ message }, { status, headers: { 'Cache-Control': 'no-store' } });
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
      return problem(503, 'Demo gateway is unavailable.');
    }
    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.startsWith('text/html')) {
      await response.body?.cancel();
      const status = response.status >= 400 && response.status < 500 ? response.status : 503;
      return problem(status, status === 429 ? 'Request limit reached. Try again shortly.'
        : status === 503 ? 'The demo backend is starting or unavailable.' : 'The gateway rejected the request.');
    }
    const returned = new Headers({ 'Cache-Control': 'no-store' });
    for (const name of responseHeaders) {
      const value = response.headers.get(name);
      if (value !== null) returned.set(name, value);
    }
    for (const cookie of response.headers.getSetCookie()) returned.append('Set-Cookie', cookie);
    return new Response(response.body, { status: response.status, headers: returned });
  },
};
