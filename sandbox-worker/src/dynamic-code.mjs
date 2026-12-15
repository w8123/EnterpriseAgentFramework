import { existsSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { isAbsolute } from 'node:path';

// Only a deployment can enable this lane. Never inherit the Worker environment, cwd,
// package cache, network or arbitrary mount paths from a request.
const launcher = '/usr/bin/bwrap';
const minimalEnv = { PATH: '/usr/local/bin:/usr/bin:/bin', LANG: 'C.UTF-8' };

function baseFlags() {
  const flags = [
    '--unshare-all', '--disable-userns', '--die-with-parent', '--new-session',
    '--cap-drop', 'ALL', '--clearenv',
    '--ro-bind', '/usr', '/usr', '--dev', '/dev', '--proc', '/proc',
    '--tmpfs', '/tmp', '--dir', '/job',
    '--setenv', 'PATH', minimalEnv.PATH, '--setenv', 'HOME', '/tmp',
    '--setenv', 'LANG', 'C.UTF-8', '--setenv', 'TMPDIR', '/tmp',
    '--setenv', 'OPENBLAS_NUM_THREADS', '1', '--setenv', 'OMP_NUM_THREADS', '1',
    '--setenv', 'MPLCONFIGDIR', '/tmp/mpl',
  ];
  for (const p of ['/bin', '/lib', '/lib64', '/etc/fonts', '/opt/reachai-node/node_modules']) {
    if (existsSync(p)) flags.push('--ro-bind', p, p);
  }
  if (existsSync('/opt/reachai-node/node_modules')) {
    flags.push('--symlink', '/opt/reachai-node/node_modules', '/node_modules',
      '--setenv', 'NODE_PATH', '/opt/reachai-node/node_modules');
  }
  return flags;
}

export function supportsDynamicCode(enabled) {
  if (!enabled || process.platform !== 'linux' || process.getuid() === 0) return false;
  if (!existsSync(launcher) || !existsSync('/usr/bin/prlimit')) return false;
  const probe = spawnSync(launcher, [...baseFlags(), '--', '/usr/bin/true'], {
    stdio: 'ignore', timeout: 3000, env: minimalEnv, cwd: '/',
  });
  return probe.status === 0;
}

export function isolatedProgram({ runtime, program, workspace, memoryMb, timeoutMs }) {
  if (!isAbsolute(program) || !['python', 'node'].includes(runtime)) throw new Error('Invalid program');
  const python = runtime === 'python';
  const file = python ? 'main.py' : 'main.js';
  const flags = [...baseFlags(), '--ro-bind', program, '/job/' + file, '--chdir', '/job'];
  if (workspace) {
    for (const key of ['INPUTS', 'WORK', 'OUTPUTS']) {
      const variable = 'REACHAI_' + key + '_DIR';
      const target = '/job/' + key.toLowerCase();
      flags.push(key === 'INPUTS' ? '--ro-bind' : '--bind', workspace.env[variable], target,
        '--setenv', variable, target);
    }
  }
  // Memory and process ceilings are also bounded by the deployment cgroup.
  flags.push('--', '/usr/bin/prlimit', '--core=0', '--nofile=128', '--nproc=128', '--fsize=8388608',
    '--cpu=' + (Math.ceil(timeoutMs / 1000) + 1), '--');
  if (python) flags.push('python3', '-I', '-B', file);
  else flags.push('node', '--disable-proto=delete', '--max-old-space-size=' + memoryMb, file);
  return { command: launcher, argv: flags, cwd: '/', env: minimalEnv };
}
