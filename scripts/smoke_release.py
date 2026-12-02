"""Exercise a fresh three-demo release through its gateway on loopback."""

import http.cookiejar
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request


def gateway_credential(request):
    token = os.getenv("LEDGERPULSE_GATEWAY_TOKEN")
    if token:
        request.add_header("X-LedgerPulse-Gateway", token)
    return request


def call(client, base, path, expected, method="GET", data=None, headers=None):
    body = json.dumps(data).encode() if data is not None else None
    request = urllib.request.Request(base + path, body, headers or {}, method=method)
    if body is not None:
        request.add_header("Content-Type", "application/json")
    try:
        response = client.open(gateway_credential(request), timeout=12)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        if response.code != expected:
            raise AssertionError(f"{method} {path}: expected {expected}, received {response.code}")
        payload = response.read()
        if response.headers.get_content_type() == "application/json" and payload:
            payload = json.loads(payload)
        return payload, response.headers


def run(base):
    if urllib.parse.urlsplit(base).hostname != "127.0.0.1":
        raise ValueError("This fixture requires loopback and a clean disposable database")
    # Allow Secure cookie replay over loopback HTTP for the isolated gateway fixture.
    policy = http.cookiejar.DefaultCookiePolicy(secure_protocols=("https", "http"))
    anonymous = urllib.request.build_opener()
    start = time.monotonic()
    while True:
        try:
            call(anonymous, base, "/api/cases", 401)
            break
        except (OSError, AssertionError):
            if time.monotonic() - start >= 270:
                raise
            time.sleep(2)
    print(f"Gateway to ready backend: {time.monotonic() - start:.2f}s")
    landing, _ = call(anonymous, base, "/", 200)
    deep_link, _ = call(anonymous, base, "/studio/cases", 200)
    if b'id="root"' not in landing or landing != deep_link:
        raise AssertionError("SPA gateway fallback failed")
    call(anonymous, base, "/api/imports/orders", 413, method="POST", data="x" * (3 * 1024 * 1024))

    previous_case = None
    for scenario in ("DUPLICATE_PAYMENT", "DUPLICATE_REFUND", "MISSING_SETTLEMENT"):
        started = time.monotonic()
        cookies = http.cookiejar.CookieJar(policy)
        client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))
        call(client, base, "/api/auth/demo-attempt", 204)
        attempt = next(cookie for cookie in cookies if cookie.name == "LEDGERPULSE_DEMO_ATTEMPT")
        csrf, response = call(client, base, "/api/auth/csrf", 200)
        cookie = response.get("Set-Cookie", "").lower()
        if not all(flag in cookie for flag in ("secure", "httponly", "samesite=lax")):
            raise AssertionError("Missing public session cookie flags")
        if previous_case is None:
            call(client, base, "/api/auth/demo", 403, method="POST")
        demo, _ = call(client, base, "/api/auth/demo", 201, method="POST",
                       headers={csrf["headerName"]: csrf["token"]})
        if demo["role"] != "ANALYST":
            raise AssertionError("Demo principal must be an analyst")
        if previous_case is None:
            retry_cookies = http.cookiejar.CookieJar(policy)
            retry_cookies.set_cookie(attempt)
            retry = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(retry_cookies))
            retry_csrf, _ = call(retry, base, "/api/auth/csrf", 200)
            resumed, _ = call(retry, base, "/api/auth/demo", 201, method="POST",
                              headers={retry_csrf["headerName"]: retry_csrf["token"]})
            if resumed["workspaceId"] != demo["workspaceId"]:
                raise AssertionError("Lost-response replay allocated a second workspace")
        if previous_case:
            call(client, base, f"/api/cases/{previous_case}", 404)
        csrf, _ = call(client, base, "/api/auth/csrf", 200)
        call(client, base, "/api/imports", 200)
        call(client, base, "/api/dashboard/summary", 200)
        call(client, base, "/api/reconciliation-runs/latest", 204)
        headers = {csrf["headerName"]: csrf["token"], "Idempotency-Key": scenario}
        call(client, base, "/api/scenarios/executions", 202, method="POST",
             data={"scenario": scenario, "seed": 42}, headers=headers)
        while True:
            cases, _ = call(client, base, "/api/cases", 200)
            if len(cases["items"]) == 1:
                break
            if time.monotonic() - started >= 90:
                raise TimeoutError(f"Case unavailable for {scenario}")
            time.sleep(1)
        case = cases["items"][0]["id"]
        path = f"/api/cases/{case}"
        graph, _ = call(client, base, path + "/graph", 200)
        if not graph["nodes"]:
            raise AssertionError("Graph has no persisted evidence")
        response, _ = call(client, base, path + "/ai-investigation", 200, method="POST", headers=headers)
        if response["provider"] != "offline" or not response["validation"]["accepted"]:
            raise AssertionError("Expected a validated offline advisory")
        call(client, base, path + "/resolution-simulation", 200, method="POST", headers=headers)
        print(f"{scenario}: {time.monotonic() - started:.2f}s through simulation")
        previous_case = case


if __name__ == "__main__":
    run(sys.argv[1].rstrip("/"))
