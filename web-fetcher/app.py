"""Stateless fetch proxy for the Java app.

Some data sources (Sofascore) reject plain Java/curl requests by fingerprinting the TLS handshake, whatever
headers are sent. curl_cffi makes the request with a real browser's TLS and HTTP/2 fingerprint instead.

GET /fetch?url=<encoded url> returns the upstream body with the upstream status code and content type.
Only hosts in ALLOWED_HOSTS can be fetched, so the service cannot be used to reach anything else.
"""
import os
from urllib.parse import urlsplit

from curl_cffi import requests as cffi_requests
from fastapi import FastAPI, Query, Response

IMPERSONATE = os.environ.get("FETCH_IMPERSONATE", "chrome")
TIMEOUT_SECONDS = float(os.environ.get("FETCH_TIMEOUT_SECONDS", "20"))
ALLOWED_HOSTS = {
    host.strip().lower()
    for host in os.environ.get(
        "ALLOWED_HOSTS",
        "api.sofascore.com,www.sofascore.com,www.fotmob.com,fbref.com",
    ).split(",")
    if host.strip()
}
# Upstream headers worth passing back; hop-by-hop and encoding headers are dropped.
# Retry-After tells the Java app how long to pause a site that rate limits us
PASS_HEADERS = ("content-type", "retry-after")

app = FastAPI(title="web-fetcher")


def _session():
    return cffi_requests.Session(impersonate=IMPERSONATE)


def _error(status: int, reason: str) -> Response:
    # X-Fetch-Error marks a failure of this service, not of the upstream site
    return Response(content=reason, status_code=status, media_type="text/plain", headers={"X-Fetch-Error": reason})


@app.get("/health")
def health():
    return {"status": "ok", "impersonate": IMPERSONATE}


@app.get("/fetch")
def fetch(url: str = Query(..., min_length=8, max_length=2048)):
    parts = urlsplit(url)
    if parts.scheme != "https" or not parts.hostname:
        return _error(400, "only absolute https urls are allowed")
    if parts.hostname.lower() not in ALLOWED_HOSTS:
        return _error(403, "host not allowed")
    try:
        with _session() as session:
            upstream = session.get(url, timeout=TIMEOUT_SECONDS, allow_redirects=True)
    except Exception as ex:  # network errors, timeouts, TLS failures
        return _error(502, f"upstream request failed: {type(ex).__name__}")

    final_host = urlsplit(str(upstream.url)).hostname or ""
    if final_host.lower() not in ALLOWED_HOSTS:
        return _error(403, "redirected to a host that is not allowed")

    headers = {name: upstream.headers[name] for name in PASS_HEADERS if name in upstream.headers}
    headers["X-Upstream-Status"] = str(upstream.status_code)
    return Response(content=upstream.content, status_code=upstream.status_code, headers=headers)
