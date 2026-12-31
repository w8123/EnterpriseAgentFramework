"""Verify the bundled Open-Meteo profile without credentials, database access or response storage."""
import hashlib
import json
import math
from pathlib import Path
import time

import requests

ORIGIN = "https://api.open-meteo.com"
PATH = "/v1/forecast"
VERSION = "official-930063f12047-scalar-query-20261009"
DIGEST = "570d8f8258ee4b9d187cb9d2f3416ef098f75c2320c1406f0eee1600781f51fc"
SAMPLE = {"latitude": "52.52", "longitude": "13.41"}


def verify():
    path = Path(__file__).resolve().parents[2] / "docs/integrations/api-market/open-meteo-forecast-scalar-20261009.json"
    profile = json.loads(path.read_text(encoding="utf-8"))
    raw = json.dumps(profile, sort_keys=True, separators=(",", ":")).encode()
    if (hashlib.sha256(raw).hexdigest() != DIGEST or profile["info"]["version"] != VERSION
            or profile["servers"][0]["url"] != ORIGIN or profile["paths"][PATH]["get"]["security"]):
        raise ValueError("Unexpected operation profile")
    started = time.monotonic()
    with requests.Session() as session:
        # Preserve proxy and TLS settings, avoid implicit .netrc credentials.
        request = requests.Request("GET", ORIGIN + PATH, params=SAMPLE,
                                   headers={"Accept": "application/json", "Accept-Encoding": "identity"}).prepare()
        settings = session.merge_environment_settings(request.url, {}, True, None, None)
        with session.send(request, timeout=10, allow_redirects=False, **settings) as response:
            if (response.status_code != 200 or response.url != request.url
                    or response.headers.get("content-type", "").split(";")[0].strip().lower() != "application/json"):
                raise ValueError("Unexpected HTTP result")
            body = response.raw.read(8193, decode_content=True)
            if len(body) > 8192:
                raise ValueError("Oversized response")
            data = json.loads(body)
            if not isinstance(data, dict) or not all(
                    type(data.get(key)) in (int, float) and math.isfinite(data[key])
                    and abs(data[key] - float(value)) < 1 for key, value in SAMPLE.items()):
                raise ValueError("Expected numeric coordinates")
            return {"version": VERSION, "specHash": DIGEST, "status": response.status_code,
                    "latencyMs": round((time.monotonic() - started) * 1000), "checkedUrl": request.url}


if __name__ == "__main__":
    print(json.dumps(verify(), ensure_ascii=False))
