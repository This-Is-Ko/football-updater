import os
import sys
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import app as fetcher  # noqa: E402


class FakeSession:
    def __init__(self, response=None, error=None):
        self.response = response
        self.error = error
        self.calls = []

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def get(self, url, **kwargs):
        self.calls.append((url, kwargs))
        if self.error:
            raise self.error
        return self.response


def upstream(status=200, body=b'{"events": []}', url="https://www.sofascore.com/api/v1/player/1/events/last/0",
             content_type="application/json", extra_headers=None):
    headers = {"content-type": content_type, **(extra_headers or {})}
    return SimpleNamespace(status_code=status, content=body, url=url, headers=headers)


@pytest.fixture
def client():
    return TestClient(fetcher.app)


def use(monkeypatch, session):
    monkeypatch.setattr(fetcher, "_session", lambda: session)
    return session


def test_health(client):
    assert client.get("/health").json()["status"] == "ok"


def test_passes_body_status_and_content_type(client, monkeypatch):
    session = use(monkeypatch, FakeSession(upstream()))
    url = "https://www.sofascore.com/api/v1/player/1/events/last/0"
    res = client.get("/fetch", params={"url": url})
    assert res.status_code == 200
    assert res.content == b'{"events": []}'
    assert res.headers["content-type"].startswith("application/json")
    assert res.headers["x-upstream-status"] == "200"
    assert session.calls[0][0] == url
    assert session.calls[0][1]["timeout"] == fetcher.TIMEOUT_SECONDS


def test_passes_upstream_error_status(client, monkeypatch):
    use(monkeypatch, FakeSession(upstream(status=403, body=b"blocked", content_type="text/html")))
    res = client.get("/fetch", params={"url": "https://www.sofascore.com/x"})
    assert res.status_code == 403
    assert res.headers["x-upstream-status"] == "403"
    assert "x-fetch-error" not in res.headers


def test_passes_retry_after(client, monkeypatch):
    use(monkeypatch, FakeSession(upstream(status=429, body=b"slow down", extra_headers={"retry-after": "120"})))
    res = client.get("/fetch", params={"url": "https://www.sofascore.com/x"})
    assert res.status_code == 429
    assert res.headers["retry-after"] == "120"


def test_rejects_host_not_allowed(client, monkeypatch):
    session = use(monkeypatch, FakeSession(upstream()))
    res = client.get("/fetch", params={"url": "https://example.com/secret"})
    assert res.status_code == 403
    assert res.headers["x-fetch-error"] == "host not allowed"
    assert session.calls == []


@pytest.mark.parametrize("url", ["http://www.sofascore.com/x", "file:///etc/passwd", "https:///nohost"])
def test_rejects_non_https_or_hostless(client, monkeypatch, url):
    session = use(monkeypatch, FakeSession(upstream()))
    res = client.get("/fetch", params={"url": url})
    assert res.status_code == 400
    assert session.calls == []


def test_rejects_redirect_off_allowlist(client, monkeypatch):
    use(monkeypatch, FakeSession(upstream(url="https://evil.example/landing")))
    res = client.get("/fetch", params={"url": "https://www.sofascore.com/x"})
    assert res.status_code == 403
    assert "redirected" in res.headers["x-fetch-error"]


def test_network_error_is_502(client, monkeypatch):
    use(monkeypatch, FakeSession(error=TimeoutError("slow")))
    res = client.get("/fetch", params={"url": "https://www.sofascore.com/x"})
    assert res.status_code == 502
    assert res.headers["x-fetch-error"] == "upstream request failed: TimeoutError"
