"""Microsoft Graph client for the SharePoint core. Stdlib only.

The token comes from rclone: listing the remote refreshes it if needed,
then `rclone config dump` holds it. Nothing here ever signs in; a missing
or expired sign-in raises SignInError and the caller exits 6.
"""
import base64
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
from urllib.parse import quote

import sharepoint_core as core

DEFAULT_BASE = "https://graph.microsoft.com/v1.0"


class SignInError(Exception):
    def __init__(self, kind="read"):
        self.kind = kind
        cmd = {"write": "sharepoint login --write", "app": "sharepoint snapshot-app-setup"}.get(kind, "sharepoint login")
        super().__init__(f"The {kind} sign-in is missing or expired: the user runs `{cmd}`.")


class GraphError(Exception):
    """A network failure (no HTTP answer at all)."""


def base_url():
    return (os.environ.get("SHAREPOINT_GRAPH_URL") or DEFAULT_BASE).rstrip("/")


def remote_of(kind):
    if kind == "write":
        return os.environ.get("SHAREPOINT_WRITE_REMOTE") or "sharepoint-write"
    return core.account_remote()


def rclone_dump(timeout=60):
    r = subprocess.run(["rclone", "config", "dump"], capture_output=True, text=True, timeout=timeout)
    if r.returncode != 0:
        raise OSError(r.stderr.strip() or "rclone config dump failed")
    d = json.loads(r.stdout)
    if not isinstance(d, dict):
        raise ValueError("rclone config dump: not an object")
    return d


def time_left(timeout, deadline=None):
    """Seconds a step may take: `timeout`, cut to what is left before
    `deadline` (time.monotonic()), at least 0.5."""
    if deadline is None:
        return timeout
    return max(0.5, min(timeout, deadline - time.monotonic()))


def token(kind="read", timeout=60, deadline=None):
    """A current access token of the read (account) or write remote. Each
    rclone call gets `timeout` seconds, and all of them end by `deadline`
    (time.monotonic()) when given; running out is a GraphError."""
    remote = remote_of(kind)
    if not remote:
        raise SignInError(kind)
    try:
        r = subprocess.run(["rclone", "lsf", "--max-depth", "1", f"{remote}:"],
                           capture_output=True, text=True, timeout=time_left(timeout, deadline))
    except subprocess.TimeoutExpired as e:
        raise GraphError(f"rclone lsf {remote}: timed out") from e
    except OSError as e:
        raise GraphError(f"rclone lsf {remote}: {e}") from e
    if r.returncode != 0:
        # Only a dead sign-in is exit 6; offline, throttled or anything else
        # is a transient failure, not "run sharepoint login".
        cls, _ = core.classify_msgs(r.stderr.splitlines())
        if cls == "signin":
            raise SignInError(kind)
        try:
            known = remote in rclone_dump(time_left(timeout, deadline))
        except (OSError, ValueError, subprocess.SubprocessError):
            known = True
        if not known:
            raise SignInError(kind)  # never signed in: no such remote
        last = ([x for x in r.stderr.splitlines() if x.strip()] or [f"exit {r.returncode}"])[-1]
        raise GraphError(f"rclone lsf {remote}: {last}")
    try:
        tok = json.loads(rclone_dump(time_left(timeout, deadline))[remote]["token"])["access_token"]
    except subprocess.TimeoutExpired as e:
        raise GraphError("rclone config dump: timed out") from e
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError) as e:
        raise SignInError(kind) from e
    if not isinstance(tok, str) or not tok:
        raise SignInError(kind)
    return tok


def share_id(url):
    """The /shares/{id} key of a sharing (or any) URL."""
    return "u!" + base64.urlsafe_b64encode(url.encode("utf-8")).decode("ascii").rstrip("=")


def drive_id(remote, timeout=60):
    """A remote's drive id: remotes.json first, then rclone.conf."""
    v = (core.load_remotes().get(remote) or {}).get("drive_id")
    if v:
        return v
    try:
        return (rclone_dump(timeout).get(remote) or {}).get("drive_id") or None
    except (OSError, ValueError, subprocess.SubprocessError):
        return None


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None  # the 3xx comes back as a status; the caller follows it


_NO_REDIRECT = urllib.request.build_opener(_NoRedirect)


class Graph:
    def __init__(self, kind="read"):
        self.kind = kind
        self.base = base_url()
        self._token = None

    def ensure_token(self, timeout=60, deadline=None):
        """Fetch the token now (else the first request does, with 60 s per
        rclone call); see token()."""
        if self._token is None:
            self._token = token(self.kind, timeout, deadline)
        return self._token

    def refresh(self):
        """Forget the cached token: the next request fetches a current one
        (a user token lasts about an hour; rclone renews it on the next
        token() call)."""
        self._token = None

    def url(self, path_or_url):
        u = path_or_url if "://" in path_or_url else self.base + path_or_url
        # Callers quote path segments; this only makes the rest (spaces,
        # non-ASCII) safe on the wire without re-quoting existing escapes.
        return quote(u, safe="%/:?&=$!,;@+'()*~[]")

    def request(self, method, path_or_url, body=None, headers=None, data=None, timeout=60, redirect=True):
        """(status, headers, parsed JSON or bytes). HTTP errors come back as
        a status; only network failures raise (GraphError). redirect=False
        returns a 3xx as it is (urllib would carry the Authorization header
        along to the redirect's host)."""
        url = self.url(path_or_url)
        h = dict(headers or {})
        if url == self.base or url.startswith(self.base + "/"):
            self.ensure_token()
            h.setdefault("Authorization", f"Bearer {self._token}")
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            h.setdefault("Content-Type", "application/json")
        req = urllib.request.Request(url, data=data, method=method, headers=h)
        try:
            with (urllib.request.urlopen if redirect else _NO_REDIRECT.open)(req, timeout=timeout) as resp:
                return self._result(resp.status, resp.headers, resp.read())
        except urllib.error.HTTPError as e:
            try:
                raw = e.read()
            except OSError:
                raw = b""
            return self._result(e.code, e.headers, raw)
        except (urllib.error.URLError, OSError, ValueError) as e:
            raise GraphError(f"{method} {url}: {getattr(e, 'reason', e)}") from e

    @staticmethod
    def _result(status, headers, raw):
        hd = {k.lower(): v for k, v in (headers or {}).items()}
        out = raw
        if raw and "json" in hd.get("content-type", ""):
            try:
                out = json.loads(raw)
            except ValueError:
                pass
        return status, hd, out

    def get(self, path_or_url):
        return self.request("GET", path_or_url)
