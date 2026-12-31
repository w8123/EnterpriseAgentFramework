// Runs via stdin in the isolated Office image, with no host port or persistent secret.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import crypto from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';
import { sha256Hex, signSandboxRequest } from './src/auth.mjs';

const secret = crypto.randomBytes(32).toString('hex');

function makeFileEntry(relativePath, content) {
  const buffer = Buffer.from(content, 'utf8');
  return { path: relativePath, contentBase64: buffer.toString('base64'), sha256: sha256Hex(buffer), size: buffer.byteLength };
}

const pythonScript = [
  'import io, os',
  'from pathlib import Path',
  'os.environ.setdefault("MPLCONFIGDIR", "/tmp/matplotlib")',
  'os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")',
  'import matplotlib; matplotlib.use("Agg")',
  'import matplotlib.pyplot as plt, openpyxl, pandas as pd',
  'from docx import Document',
  'from pptx import Presentation',
  'outputs_dir = Path(os.environ["REACHAI_OUTPUTS_DIR"]); outputs_dir.mkdir(parents=True, exist_ok=True)',
  'frame = pd.DataFrame({"quarter": ["Q1", "Q2"], "revenue": [120, 180]})',
  'frame.to_excel(str(outputs_dir / "report.xlsx"), index=False)',
  'figure, axis = plt.subplots(); axis.plot(frame["quarter"], frame["revenue"])',
  'chart_bytes = io.BytesIO(); figure.savefig(chart_bytes, format="png"); plt.close(figure)',
  'document = Document(); document.add_paragraph(f"Rows: {len(frame)} Chart: {chart_bytes.tell()}")',
  'document.save(str(outputs_dir / "report.docx"))',
  'presentation = Presentation(); slide = presentation.slides.add_slide(presentation.slide_layouts[0])',
  'slide.shapes.title.text = "ReachAI Office Check"; presentation.save(str(outputs_dir / "report.pptx"))',
].join('\n');

const worker = spawn(process.execPath, ['src/cli.mjs'], {
  env: { ...process.env, REACHAI_SANDBOX_SECRET: secret, REACHAI_SANDBOX_HOST: '127.0.0.1' },
  stdio: 'ignore',
});
try {
  const base = 'http://127.0.0.1:18608';
  let health;
  for (let i = 0; i < 80 && !health; i++) {
    await delay(125);
    health = await fetch(base + '/healthz').then(r => r.json()).catch(() => null);
  }
  assert.equal(health?.profile, 'office');
  const path = '/v1/skills/execute';
  const scriptPath = 'scripts/generate_office.py';
  const file = makeFileEntry(scriptPath, pythonScript);
  const files = [file];
  const contentTreeSha256 = sha256Hex(Buffer.from([file.path, file.sha256, String(file.size)].join('\0') + '\n', 'utf8'));
  const body = JSON.stringify({ packageSha256: sha256Hex(JSON.stringify(files)), contentTreeSha256, scriptPath, files,
    timeoutMs: 30000, workspace: { inputs: [], work: [] } });
  const headers = signSandboxRequest({ secret, method: 'POST', path, timestamp: Date.now(), nonce: crypto.randomUUID(), body });
  const response = await fetch(base + path, { method: 'POST', headers: { ...headers, 'content-type': 'application/json' },
    body, signal: AbortSignal.timeout(40000) });
  const result = await response.json();
  if (!response.ok || result.exitCode !== 0) {
    throw new Error([response.status, result.code, result.message, result.stderr?.slice(-350)].join(' ').replaceAll(secret, '[redacted]'));
  }
  const outputs = result.workspace.outputs;
  assert.deepEqual(outputs.map(f => f.name).sort(), ['report.docx', 'report.pptx', 'report.xlsx']);
  for (const file of outputs) {
    const bytes = Buffer.from(file.contentBase64, 'base64');
    assert.equal(sha256Hex(bytes), file.sha256);
    assert.equal(bytes.readUInt32LE(0), 0x04034b50);
    console.log(file.name, bytes.length, 'bytes, SHA256 OK');
  }
} finally {
  worker.kill();
}
