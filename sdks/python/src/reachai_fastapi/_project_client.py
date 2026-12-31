"""Shared setup and ownership of HTTP connections for project clients."""
from __future__ import annotations

import re
from typing import Any, TypeVar
from urllib.parse import urlsplit

import httpx

_PROJECT_CODE_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,95}$")
_Client = TypeVar("_Client", bound="_ProjectClient")


class _ProjectClient:
    def __init__(
        self,
        registry_url: str,
        project_code: str,
        app_key: str,
        app_secret: str,
        http: httpx.AsyncClient | None = None,
    ) -> None:
        parts = urlsplit(registry_url)
        if parts.scheme not in ("http", "https") or not parts.hostname or parts.username or parts.password:
            raise ValueError("registry_url must be a valid HTTP(S) URL without embedded credentials")
        if not _PROJECT_CODE_RE.fullmatch(project_code):
            raise ValueError("project_code must be lowercase alphanumeric with _ or -")
        if not app_key or not app_secret:
            raise ValueError("app_key and app_secret are required")
        self.registry_url = registry_url.rstrip("/")
        self.project_code = project_code
        self._app_key = app_key
        self._app_secret = app_secret
        self.http = http if http is not None else httpx.AsyncClient(timeout=120.0, follow_redirects=False, trust_env=False)
        self._owns_http = http is None

    async def close(self) -> None:
        if self._owns_http:
            await self.http.aclose()

    async def __aenter__(self: _Client) -> _Client:
        return self

    async def __aexit__(self, *_: Any) -> None:
        await self.close()
