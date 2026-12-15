import { constants as fsConstants, promises as fs } from 'node:fs';
import path from 'node:path';
import { sha256Hex } from './auth.mjs';
import { sanitizePortableRelativePath } from './path-safety.mjs';

const MAX_FILES_PER_DIRECTION = 8;
const MAX_FILE_BYTES = 4 * 1024 * 1024;
const MAX_TOTAL_BYTES = 8 * 1024 * 1024;
const MAX_BASENAME_LENGTH = 120;
const MAX_BASE64_LENGTH = Math.ceil(MAX_FILE_BYTES / 3) * 4;
const BASE64_PATTERN = /^[A-Za-z0-9+/]+={0,2}$/;
const SHA256_PATTERN = /^[0-9a-f]{64}$/;
const OPEN_NOFOLLOW_FLAGS = fsConstants.O_RDONLY | (fsConstants.O_NOFOLLOW ?? 0);
const ALLOWED_IO_EXTENSIONS = new Set(['.xlsx', '.docx', '.pptx', '.csv', '.txt', '.json', '.png', '.pdf']);

function defaultFail(code, message) {
  return Object.assign(new Error(message), { name: 'SandboxExecutionError', code });
}

function ensure(condition, createError, code, message) {
  if (!condition) throw createError(code, message);
}

function isPlainObject(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  return [Object.prototype, null].includes(Object.getPrototypeOf(value));
}

function validateBasename(rawName, restrictExtension, seenLower, label, createError) {
  ensure(typeof rawName === 'string' && rawName === rawName.trim(), createError, 'SANDBOX_PATH_INVALID', 'Invalid workspace file name');
  let cleanName;
  try {
    cleanName = sanitizePortableRelativePath(rawName);
  } catch {
    throw createError('SANDBOX_PATH_INVALID', 'Workspace file name is not a valid portable path');
  }
  const isFlat = !cleanName.includes('/') && cleanName.length <= MAX_BASENAME_LENGTH && !cleanName.startsWith('.') && !cleanName.includes('~');
  ensure(isFlat, createError, 'SANDBOX_PATH_INVALID', 'Workspace file name violates flat basename rules');
  const extension = path.posix.extname(cleanName).toLowerCase();
  ensure(!restrictExtension || ALLOWED_IO_EXTENSIONS.has(extension), createError, 'SANDBOX_WORKSPACE_INVALID', `Disallowed workspace extension in ${label}`);
  const lowerName = cleanName.toLowerCase();
  ensure(!seenLower.has(lowerName), createError, 'SANDBOX_WORKSPACE_INVALID', `Duplicate workspace file name in ${label}`);
  seenLower.add(lowerName);
  return cleanName;
}

function decodeIncomingFiles(rawList, label, restrictExtension, budget, createError) {
  if (rawList === undefined) return [];
  ensure(Array.isArray(rawList), createError, 'SANDBOX_WORKSPACE_INVALID', `Workspace ${label} must be an array`);
  const seenLower = new Set();
  const decoded = [];
  for (const item of rawList) {
    ensure(isPlainObject(item), createError, 'SANDBOX_WORKSPACE_INVALID', `Workspace ${label} entry must be an object`);
    const cleanName = validateBasename(item.name, restrictExtension, seenLower, label, createError);
    ensure(++budget.fileCount <= MAX_FILES_PER_DIRECTION, createError, 'SANDBOX_WORKSPACE_LIMIT_EXCEEDED', 'Workspace exceeds 8 file limit');
    const { contentBase64, sha256 } = item;
    ensure(typeof sha256 === 'string' && SHA256_PATTERN.test(sha256), createError, 'SANDBOX_WORKSPACE_INVALID', `Invalid sha256 in ${label}`);
    const validSyntax = typeof contentBase64 === 'string' && contentBase64.length % 4 === 0 && (contentBase64.length === 0 || BASE64_PATTERN.test(contentBase64));
    ensure(validSyntax, createError, 'SANDBOX_WORKSPACE_INVALID', `Invalid base64 payload in ${label}`);
    ensure(contentBase64.length <= MAX_BASE64_LENGTH, createError, 'SANDBOX_WORKSPACE_LIMIT_EXCEEDED', 'Workspace file exceeds 4 MiB limit');
    const buffer = Buffer.from(contentBase64, 'base64');
    ensure(buffer.toString('base64') === contentBase64, createError, 'SANDBOX_WORKSPACE_INVALID', `Non-canonical base64 payload in ${label}`);
    ensure(buffer.byteLength <= MAX_FILE_BYTES && (budget.totalBytes += buffer.byteLength) <= MAX_TOTAL_BYTES, createError, 'SANDBOX_WORKSPACE_LIMIT_EXCEEDED', 'Workspace exceeds byte limit');
    ensure(sha256Hex(buffer) === sha256, createError, 'SANDBOX_WORKSPACE_INVALID', `Workspace sha256 mismatch in ${label}`);
    decoded.push({ name: cleanName, buffer });
  }
  return decoded;
}

async function initDirectory(dirPath, stagedFiles) {
  await fs.mkdir(dirPath);
  const [dirStat, dirRealpath] = await Promise.all([fs.lstat(dirPath), fs.realpath(dirPath)]);
  for (const fileItem of stagedFiles) await fs.writeFile(path.join(dirPath, fileItem.name), fileItem.buffer, { flag: 'wx' });
  return { dirPath, dev: dirStat.dev, ino: dirStat.ino, dirRealpath };
}

async function collectDirectory(dirMeta, label, restrictExtension, budget, createError) {
  let currentStat, currentRealpath, rawNames;
  try {
    [currentStat, currentRealpath] = await Promise.all([fs.lstat(dirMeta.dirPath), fs.realpath(dirMeta.dirPath)]);
    if (!currentStat.isSymbolicLink() && currentStat.isDirectory()) rawNames = (await fs.readdir(dirMeta.dirPath)).sort();
  } catch {
    throw createError('SANDBOX_WORKSPACE_INVALID', `Workspace ${label} directory is missing or unreadable`);
  }
  const sameInode = currentStat.dev === dirMeta.dev && (dirMeta.ino === 0 || currentStat.ino === dirMeta.ino);
  ensure(Boolean(rawNames) && sameInode && currentRealpath === dirMeta.dirRealpath, createError, 'SANDBOX_WORKSPACE_INVALID', `Workspace ${label} directory was substituted`);
  const seenLower = new Set();
  const collected = [];
  for (const rawName of rawNames) {
    const filePath = path.join(dirMeta.dirPath, rawName);
    const entryStat = await fs.lstat(filePath).catch(() => null);
    ensure(Boolean(entryStat) && !entryStat.isSymbolicLink() && entryStat.isFile() && entryStat.nlink === 1, createError, 'SANDBOX_WORKSPACE_INVALID', `Unsafe file in ${label}`);
    const cleanName = validateBasename(rawName, restrictExtension, seenLower, label, createError);
    ensure(++budget.fileCount <= MAX_FILES_PER_DIRECTION && entryStat.size <= MAX_FILE_BYTES && budget.totalBytes + entryStat.size <= MAX_TOTAL_BYTES, createError, 'SANDBOX_WORKSPACE_LIMIT_EXCEEDED', 'Workspace output exceeds limit');
    let fileHandle, openedStat, buffer;
    try {
      fileHandle = await fs.open(filePath, OPEN_NOFOLLOW_FLAGS);
      openedStat = await fileHandle.stat();
      if (openedStat.isFile() && openedStat.size <= MAX_FILE_BYTES) {
        buffer = Buffer.alloc(openedStat.size);
        let offset = 0;
        while (offset < buffer.length) {
          const { bytesRead } = await fileHandle.read(buffer, offset, buffer.length - offset, offset);
          if (!bytesRead) throw new Error('Incomplete workspace file');
          offset += bytesRead;
        }
      }
    } catch {
      throw createError('SANDBOX_WORKSPACE_INVALID', `Workspace ${label} file could not be safely read`);
    } finally {
      await fileHandle?.close();
    }
    const matchingHandle = openedStat.isFile() && openedStat.nlink === 1 && openedStat.dev === entryStat.dev && (entryStat.ino === 0 || openedStat.ino === entryStat.ino);
    ensure(matchingHandle, createError, 'SANDBOX_WORKSPACE_INVALID', `Workspace ${label} file failed safety verification`);
    ensure(Boolean(buffer) && openedStat.size <= MAX_FILE_BYTES && buffer.byteLength <= MAX_FILE_BYTES, createError, 'SANDBOX_WORKSPACE_LIMIT_EXCEEDED', 'Workspace output file exceeds 4 MiB limit');
    ensure((budget.totalBytes += buffer.byteLength) <= MAX_TOTAL_BYTES, createError, 'SANDBOX_WORKSPACE_LIMIT_EXCEEDED', 'Workspace output exceeds 8 MiB limit');
    collected.push({ name: cleanName, contentBase64: buffer.toString('base64'), sha256: sha256Hex(buffer) });
  }
  return collected.sort((left, right) => (left.name < right.name ? -1 : left.name > right.name ? 1 : 0));
}

export async function prepareWorkspace(runDir, workspace, fail = defaultFail) {
  const createError = typeof fail === 'function' ? fail : defaultFail;
  ensure(typeof runDir === 'string' && Boolean(runDir.trim()), createError, 'SANDBOX_WORKSPACE_INVALID', 'Invalid workspace runDir');
  if (workspace === undefined || workspace === null) return { env: {}, collect: async () => undefined };
  ensure(isPlainObject(workspace), createError, 'SANDBOX_WORKSPACE_INVALID', 'Workspace must be an object');
  const incomingBudget = { fileCount: 0, totalBytes: 0 };
  const inputFiles = decodeIncomingFiles(workspace.inputs, 'inputs', true, incomingBudget, createError);
  const workFiles = decodeIncomingFiles(workspace.work, 'work', false, incomingBudget, createError);
  const rootDir = path.resolve(runDir);
  await fs.mkdir(rootDir, { recursive: true });
  const inputsMeta = await initDirectory(path.join(rootDir, 'inputs'), inputFiles);
  const workMeta = await initDirectory(path.join(rootDir, 'work'), workFiles);
  const outputsMeta = await initDirectory(path.join(rootDir, 'outputs'), []);
  return {
    env: { REACHAI_INPUTS_DIR: inputsMeta.dirPath, REACHAI_WORK_DIR: workMeta.dirPath, REACHAI_OUTPUTS_DIR: outputsMeta.dirPath },
    async collect() {
      const outgoingBudget = { fileCount: 0, totalBytes: 0 };
      const outputs = await collectDirectory(outputsMeta, 'outputs', true, outgoingBudget, createError);
      const work = await collectDirectory(workMeta, 'work', false, outgoingBudget, createError);
      return { outputs, work };
    },
  };
}
