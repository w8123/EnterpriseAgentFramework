#!/usr/bin/env node
import { executeManagedJob } from './execute-job.js';
import { loadManagedExecutorJob } from './job-config.js';

async function main(): Promise<number> {
  const configPath = parseArgs(process.argv.slice(2));
  if (!configPath) {
    process.stderr.write('Usage: reachai-managed-executor-local --job <absolute-job-config.json>\n');
    return 2;
  }
  const job = await loadManagedExecutorJob(configPath);
  const result = await executeManagedJob(job);
  process.stdout.write(`${JSON.stringify(result.workerResult)}\n`);
  return result.exitCode;
}

function parseArgs(args: string[]): string | undefined {
  return args.length === 2 && args[0] === '--job' ? args[1] : undefined;
}

main()
  .then((exitCode) => {
    process.exitCode = exitCode;
  })
  .catch(() => {
    process.stderr.write('Managed Executor Worker failed during initialization\n');
    process.exitCode = 2;
  });
