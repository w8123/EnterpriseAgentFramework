#!/usr/bin/env node
import { execFileSync, spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import crypto from 'node:crypto';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const runId = crypto.randomBytes(8).toString('hex');
const imageTag = `reachai-sandbox-office-check:${runId}`;
const containerName = `reachai-sandbox-office-check-${runId}`;
const input = readFileSync(new URL('./office-container-probe.mjs', import.meta.url));
execFileSync('docker', ['build', '--target', 'sandbox-office', '-f', 'deploy/docker/Dockerfile', '-t', imageTag, '.'],
  { cwd: repoRoot, stdio: 'inherit' });
try {
  execFileSync('docker', ['run', '--rm', '-i', '--name', containerName,
    '--read-only', '--network', 'none', '--cap-drop', 'ALL', '--security-opt', 'no-new-privileges',
    '--memory', '768m', '--cpus', '1', '--pids-limit', '128', '--tmpfs',
    '/tmp:rw,nosuid,nodev,size=256m,uid=65532,gid=65532', '--entrypoint', 'node', imageTag, '--input-type=module', '-'],
  { input, stdio: ['pipe', 'inherit', 'inherit'], timeout: 90000 });
} finally {
  spawnSync('docker', ['rm', '-f', containerName], { stdio: 'ignore' });
  execFileSync('docker', ['image', 'rm', imageTag], { stdio: 'inherit' });
}
