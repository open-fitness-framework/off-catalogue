"""Reads tags and digests from an OCI registry (GHCR) with the token flow of the registry API.

Standard library only. Used by resolve-mode and registry (PROJ-14 AC-1, AC-12, EC-1, EC-6).
"""

from __future__ import annotations

import base64
import hashlib
import json
import re
import urllib.error
import urllib.parse
import urllib.request

from release_lib import RELEASE_VERSION, version_key

MANIFEST_TYPES = ", ".join(
    [
        "application/vnd.oci.image.index.v1+json",
        "application/vnd.docker.distribution.manifest.list.v2+json",
        "application/vnd.oci.image.manifest.v1+json",
        "application/vnd.docker.distribution.manifest.v2+json",
    ]
)


def _headers(message) -> dict[str, str]:
    """The response headers with their names in lower case: HTTP header names are case-insensitive,
    and GHCR sends them in lower case (www-authenticate, link)."""
    return {name.lower(): value for name, value in message.items()}


class RegistryError(Exception):
    """The registry could not be read (network, server error, unexpected answer)."""


class Denied(RegistryError):
    """The registry refused access (401/403). On GHCR also the answer for a package that does not exist."""


class Registry:
    def __init__(self, image: str, user: str = "", password: str = "", timeout: float = 30) -> None:
        host, _, repository = image.partition("/")
        if not host or not repository or "@" in image or ":" in repository:
            raise ValueError(f"'{image}' is not <registry>/<repository> without tag or digest")
        local = host.startswith("localhost") or host.startswith("127.0.0.1")
        self.base = f"{'http' if local else 'https'}://{host}"
        self.repository = repository
        self.user = user
        self.password = password
        self.timeout = timeout
        self._token: str | None = None

    def _request(self, path: str, accept: str | None = None) -> tuple[int, bytes, dict[str, str]]:
        url = path if path.startswith("http") else self.base + path
        for attempt in range(2):
            request = urllib.request.Request(url)
            if accept:
                request.add_header("Accept", accept)
            if self._token:
                request.add_header("Authorization", f"Bearer {self._token}")
            try:
                with urllib.request.urlopen(request, timeout=self.timeout) as response:
                    return response.status, response.read(), _headers(response.headers)
            except urllib.error.HTTPError as error:
                status, body, headers = error.code, error.read(), _headers(error.headers)
            except (urllib.error.URLError, OSError) as error:
                raise RegistryError(f"{url}: {error}") from error
            challenge = headers.get("www-authenticate", "")
            if status == 401 and attempt == 0 and challenge.lower().startswith("bearer "):
                self._token = self._fetch_token(challenge)
                continue
            return status, body, headers
        raise RegistryError(f"{url}: no access after authentication")

    def _fetch_token(self, challenge: str) -> str:
        params = dict(re.findall(r'(\w+)="([^"]*)"', challenge))
        realm = params.pop("realm", None)
        if not realm:
            raise RegistryError(f"no realm in the registry's challenge: {challenge}")
        params.setdefault("scope", f"repository:{self.repository}:pull")
        request = urllib.request.Request(realm + "?" + urllib.parse.urlencode(params))
        if self.password:
            credentials = base64.b64encode(f"{self.user or 'token'}:{self.password}".encode()).decode()
            request.add_header("Authorization", f"Basic {credentials}")
        try:
            with urllib.request.urlopen(request, timeout=self.timeout) as response:
                data = json.loads(response.read() or b"{}")
        except urllib.error.HTTPError as error:
            if error.code in (401, 403):
                raise Denied(f"the registry refused a token for {self.repository} (HTTP {error.code})") from error
            raise RegistryError(f"token request failed with HTTP {error.code}") from error
        except (urllib.error.URLError, OSError, ValueError) as error:
            raise RegistryError(f"token request failed: {error}") from error
        token = data.get("token") or data.get("access_token")
        if not token:
            raise Denied(f"the registry gave no token for {self.repository}")
        return token

    def digest(self, tag: str) -> str | None:
        """The digest of the manifest (or index) a tag points to, None if the tag does not exist."""
        status, body, headers = self._request(f"/v2/{self.repository}/manifests/{tag}", MANIFEST_TYPES)
        if status == 200:
            return "sha256:" + hashlib.sha256(body).hexdigest()
        if status == 404:
            return None
        if status in (401, 403):
            raise Denied(f"no read access to {self.repository}:{tag} (HTTP {status})")
        raise RegistryError(f"reading {self.repository}:{tag} failed with HTTP {status}")

    def tags(self) -> list[str]:
        """Every tag of the repository; empty if the repository does not exist."""
        found: list[str] = []
        path: str | None = f"/v2/{self.repository}/tags/list?n=1000"
        while path:
            status, body, headers = self._request(path)
            if status == 404:
                return found
            if status in (401, 403):
                raise Denied(f"no read access to the tags of {self.repository} (HTTP {status})")
            if status != 200:
                raise RegistryError(f"listing the tags of {self.repository} failed with HTTP {status}")
            found += json.loads(body or b"{}").get("tags") or []
            link = re.search(r"<([^>]+)>;\s*rel=\"next\"", headers.get("link", ""))
            path = link.group(1) if link else None
        return found


def minor_tag_moves(version: str, tags: list[str]) -> bool:
    """True if <major>.<minor> may point at <version>: no higher patch of that line is released (EC-6)."""
    major, minor, _ = version_key(version)
    for tag in tags:
        if RELEASE_VERSION.fullmatch(tag):
            other = version_key(tag)
            if other[:2] == (major, minor) and other > version_key(version):
                return False
    return True


def publish_action(existing: str | None, tested: str) -> str:
    """'push' if the tag is free, 'skip' if it already has the tested digest (EC-1), else 'refuse'."""
    if existing is None:
        return "push"
    if existing == tested:
        return "skip"
    return "refuse"
