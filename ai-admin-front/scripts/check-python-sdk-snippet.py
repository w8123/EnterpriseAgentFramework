"""Execute the actual wizard's Python template using the installed SDK, without starting a server."""
import os
from pathlib import Path
import re
import tempfile

from cryptography.fernet import Fernet
from fastapi.testclient import TestClient

source = (Path(__file__).resolve().parent.parent /
          "src/views/registry/composables/useSdkAccessWizardPythonSnippets.ts").read_text(encoding="utf-8")
match = re.search(r"return `(.+?)`\s*\n", source, re.DOTALL)
if match is None:
    raise AssertionError("Python wizard template not found")
snippet = match.group(1)
substitutions = {
    "registry": '"http://127.0.0.1:18603"',
    "projectCode": '"snippet-test"',
    "projectName": '"测试项目"',
    "environment": '"test"',
    "baseUrl": '"http://127.0.0.1:18790"',
}
for key, value in substitutions.items():
    placeholder = "${" + key + "}"
    if placeholder not in snippet:
        raise AssertionError(f"missing {placeholder}")
    snippet = snippet.replace(placeholder, value)
if "${" in snippet:
    raise AssertionError("unexpected template interpolation")
with tempfile.TemporaryDirectory(prefix="reachai-snippet-") as directory:
    os.environ.update({
        "REACHAI_ENROLLMENT_TOKEN": "test-only-token",
        "REACHAI_BUSINESS_ORIGIN": "http://127.0.0.1:18790",
        "REACHAI_CREDENTIAL_FILE": str(Path(directory) / "credentials"),
        "REACHAI_CREDENTIAL_KEY": Fernet.generate_key().decode(),
    })
    scope = {"__name__": "__main__"}
    exec(compile(snippet, "python-wizard-snippet", "exec"), scope)
    # Run the normal app lifespan without contacting a registry.
    async def no_network(*args, **kwargs):
        return None
    for method in ("register", "heartbeat", "offline", "close"):
        setattr(scope["reach"].registry, method, no_network)
    with TestClient(scope["app"]) as client:
        assert not scope["reach"].catalog.configured
        assert client.post("/reachai/registry/capabilities/sync").status_code == 404
        assert client.post("/reachai/capabilities/order.query/invoke").status_code == 404
        response = client.post("/reachai/embed/token", json={"agentId": "test", "pageInstanceId": "fixture"})
        assert response.status_code == 403
print("Python onboarding exposes no capability routes and rejects an untrusted embed origin")
