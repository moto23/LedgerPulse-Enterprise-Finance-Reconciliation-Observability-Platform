"""Authenticate local LedgerPulse CLI tools with the browser session API."""

import json
import os
from http.cookiejar import CookieJar
from urllib import parse, request
from urllib.error import HTTPError


def authenticated_opener(base_url: str) -> request.OpenerDirector:
    username = os.environ.get("LEDGERPULSE_USERNAME")
    password = os.environ.get("LEDGERPULSE_PASSWORD")
    if not username or not password:
        raise SystemExit("Set LEDGERPULSE_USERNAME and LEDGERPULSE_PASSWORD for the target backend.")
    origin = parse.urlsplit(base_url)
    localhost = origin.hostname in ("localhost", "127.0.0.1", "::1")
    if origin.scheme != "https" and not (origin.scheme == "http" and localhost):
        raise SystemExit("Use HTTPS for authentication outside localhost.")

    opener = request.build_opener(request.HTTPCookieProcessor(CookieJar()))

    def csrf() -> dict:
        with opener.open(f"{base_url}/api/auth/csrf", timeout=15) as response:
            return json.load(response)

    try:
        token = csrf()
        login = request.Request(
            f"{base_url}/api/auth/login",
            data=parse.urlencode({"username": username, "password": password}).encode(),
            headers={token["headerName"]: token["token"]},
        )
        with opener.open(login, timeout=15):
            pass
        token = csrf()
    except HTTPError as error:
        raise SystemExit(f"Authentication failed (HTTP {error.code}).") from None

    opener.addheaders.append((token["headerName"], token["token"]))
    return opener
