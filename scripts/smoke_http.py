"""Cookie and CSRF handling shared by disposable API smoke tests."""

from http.cookiejar import CookieJar
import json
from urllib.error import HTTPError
from urllib.parse import urlparse
from urllib.request import HTTPCookieProcessor, ProxyHandler, Request, build_opener


class Client:
    def __init__(self, base: str):
        self.base = base.rstrip("/") + "/api/v1"
        parsed = urlparse(base)
        self.origin = f"{parsed.scheme}://{parsed.netloc}"
        self.cookies = CookieJar()
        self.http = build_opener(ProxyHandler({}), HTTPCookieProcessor(self.cookies))

    def call(self, method: str, path: str, body=None, *, status=200, csrf=True):
        headers = {"Accept": "application/json"}
        if method not in {"GET", "HEAD"}:
            headers["Origin"] = self.origin
        if method not in {"GET", "HEAD"} and csrf:
            token = self.call("GET", "/auth/csrf")["token"]
            headers["X-XSRF-TOKEN"] = token
        data = None if body is None else json.dumps(body).encode()
        if data is not None:
            headers["Content-Type"] = "application/json"
        request = Request(self.base + path, data=data, headers=headers, method=method)
        try:
            response = self.http.open(request, timeout=15)
        except HTTPError as error:
            response = error
        with response:
            raw = response.read().decode()
            allowed = status if isinstance(status, tuple) else (status,)
            if response.status not in allowed:
                raise AssertionError(
                    f"{method} {path}: expected {allowed}, got {response.status}: {raw[:400]}"
                )
            return json.loads(raw) if raw else None
