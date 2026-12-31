import fs from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';
import { sha256Hex } from './auth.mjs';
import { PathValidationError, resolveInsideRoot, sanitizePortableRelativePath } from './path-safety.mjs';

const HEX_64 = /^[0-9a-f]{64}$/;

export class SandboxPackageError extends Error {
  constructor(code, message, status = 400) {
    super(message);
    this.name = 'SandboxPackageError';
    this.code = code;
    this.status = status;
  }
}

export class SkillPackageCache {
  /**
   * @param {object} options
   * @param {string} options.cacheRoot
   * @param {number} [options.maxPackageCount=128]
   * @param {number} [options.maxExpandedBytes=104857600]
   * @param {number} [options.maxSingleFileBytes=20971520]
   * @param {number} [options.maxFiles=1024]
   */
  constructor(options) {
    this.cacheRoot = path.resolve(options.cacheRoot);
    this.maxPackageCount = positiveInt(options.maxPackageCount, 128);
    this.maxExpandedBytes = positiveInt(options.maxExpandedBytes, 100 * 1024 * 1024);
    this.maxSingleFileBytes = positiveInt(options.maxSingleFileBytes, 20 * 1024 * 1024);
    this.maxFiles = positiveInt(options.maxFiles, 1024);
    /** @type {Map<string, Promise<string>>} */
    this.inflight = new Map();
    /** @type {Map<string, number>} */
    this.lru = new Map();
  }

  validateDigest(rawDigest, label = 'packageSha256') {
    const normalized = typeof rawDigest === 'string' ? rawDigest.trim().toLowerCase() : '';
    if (!HEX_64.test(normalized)) {
      throw new SandboxPackageError('SANDBOX_PACKAGE_DIGEST_INVALID', `Invalid ${label}: expected 64-char hex`);
    }
    return normalized;
  }

  packageDir(cacheKey) {
    const key = this.validateDigest(cacheKey, 'cacheKey');
    return path.join(this.cacheRoot, key.slice(0, 2), key);
  }

  async hasVerifiedPackage(cacheKey, digest, treeDigest) {
    const dir = this.packageDir(cacheKey);
    const markerFile = path.join(dir, '.verified.json');
    try {
      const markerRaw = await fs.readFile(markerFile, 'utf8');
      const marker = JSON.parse(markerRaw);
      if (marker?.packageSha256 !== digest || marker?.contentTreeSha256 !== treeDigest) {
        return false;
      }
      const filesDir = path.join(dir, 'files');
      const stats = await fs.stat(filesDir);
      if (!stats.isDirectory()) {
        return false;
      }
      this.touchLru(cacheKey);
      return true;
    } catch {
      return false;
    }
  }

  /**
   * Ensures the package exists in the content-addressed cache. If files are omitted and
   * the package is not cached, throws SANDBOX_PACKAGE_CACHE_MISS (HTTP 428) so Runtime
   * can transparently re-send the verified file bundle once.
   */
  async ensureCached({ packageSha256, contentTreeSha256, files }) {
    const digest = this.validateDigest(packageSha256, 'packageSha256');
    const treeDigest = this.validateDigest(contentTreeSha256, 'contentTreeSha256');
    // A source archive can hold several selected Skill roots.
    const cacheKey = sha256Hex(digest + ':' + treeDigest);
    const entries = files === undefined ? null : this.validateFiles(files, treeDigest);
    if (await this.hasVerifiedPackage(cacheKey, digest, treeDigest)) {
      return path.join(this.packageDir(cacheKey), 'files');
    }

    if (!entries) {
      throw new SandboxPackageError(
        'SANDBOX_PACKAGE_CACHE_MISS',
        `Skill package ${digest} is not cached on this sandbox worker; resend with files`,
        428,
      );
    }

    let pending = this.inflight.get(cacheKey);
    if (!pending) {
      pending = this.storeVerifiedPackage(cacheKey, digest, treeDigest, entries).finally(() => {
        this.inflight.delete(cacheKey);
      });
      this.inflight.set(cacheKey, pending);
    }
    return pending;
  }

  validateFiles(files, treeDigest) {
    if (!Array.isArray(files) || files.length === 0) {
      throw new SandboxPackageError('SANDBOX_PACKAGE_INVALID', 'Expected a non-empty list of Skill files');
    }
    if (files.length > this.maxFiles) {
      throw new SandboxPackageError(
        'SANDBOX_PACKAGE_TOO_MANY_FILES',
        `Skill package exceeds maximum file count (${this.maxFiles})`,
      );
    }

    const seenPaths = new Set();
    const seenPortablePaths = new Set();
    const validatedEntries = [];
    let totalBytes = 0;

    for (const entry of files) {
      if (!entry || typeof entry !== 'object') {
        throw new SandboxPackageError('SANDBOX_PACKAGE_INVALID', 'Invalid file entry in Skill package');
      }
      let safePath;
      try {
        safePath = sanitizePortableRelativePath(entry.path);
      } catch (err) {
        if (err instanceof PathValidationError) {
          throw new SandboxPackageError('SANDBOX_PATH_INVALID', err.message);
        }
        throw err;
      }
      const portableKey = safePath.toLowerCase();
      if (seenPaths.has(safePath) || seenPortablePaths.has(portableKey)) {
        throw new SandboxPackageError(
          'SANDBOX_PACKAGE_DUPLICATE_PATH',
          `Duplicate or case-colliding file path in Skill package: ${safePath}`,
        );
      }
      seenPaths.add(safePath);
      seenPortablePaths.add(portableKey);

      if (typeof entry.contentBase64 !== 'string') {
        throw new SandboxPackageError(
          'SANDBOX_PACKAGE_INVALID',
          `File ${safePath} is missing contentBase64`,
        );
      }
      const buffer = Buffer.from(entry.contentBase64, 'base64');
      if (buffer.length > this.maxSingleFileBytes) {
        throw new SandboxPackageError(
          'SANDBOX_FILE_TOO_LARGE',
          `File ${safePath} exceeds single-file limit (${this.maxSingleFileBytes} bytes)`,
        );
      }
      totalBytes += buffer.length;
      if (totalBytes > this.maxExpandedBytes) {
        throw new SandboxPackageError(
          'SANDBOX_PACKAGE_TOO_LARGE',
          `Skill package expanded size exceeds limit (${this.maxExpandedBytes} bytes)`,
        );
      }

      const expectedSha = this.validateDigest(entry.sha256, 'file sha256 (' + safePath + ')');
      if (sha256Hex(buffer) !== expectedSha) {
        throw new SandboxPackageError('SANDBOX_FILE_DIGEST_MISMATCH', 'SHA-256 mismatch for Skill file ' + safePath);
      }
      validatedEntries.push({ safePath, buffer, sha256: expectedSha });
    }

    // Use RuntimeAgentSkillRepositoryFactory.treeSha256's UTF-16 path ordering and byte sizes.
    const tree = crypto.createHash('sha256');
    validatedEntries.sort((a, b) => a.safePath < b.safePath ? -1 : a.safePath > b.safePath ? 1 : 0);
    for (const { safePath, buffer, sha256 } of validatedEntries) {
      tree.update(safePath).update('\0').update(sha256).update('\0').update(String(buffer.length)).update('\n');
    }
    if (tree.digest('hex') !== treeDigest) {
      throw new SandboxPackageError('SANDBOX_PACKAGE_TREE_MISMATCH', 'Content tree SHA-256 mismatch for Skill package');
    }
    return { validatedEntries, totalBytes };
  }

  async storeVerifiedPackage(cacheKey, digest, treeDigest, { validatedEntries, totalBytes }) {
    const finalDir = this.packageDir(cacheKey);
    const parentDir = path.dirname(finalDir);
    await fs.mkdir(parentDir, { recursive: true });
    const tempDir = path.join(parentDir, `${digest}.tmp-${crypto.randomUUID()}`);
    const tempFilesDir = path.join(tempDir, 'files');

    try {
      await fs.mkdir(tempFilesDir, { recursive: true });
      for (const item of validatedEntries) {
        const dest = resolveInsideRoot(tempFilesDir, item.safePath);
        await fs.mkdir(path.dirname(dest), { recursive: true });
        await fs.writeFile(dest, item.buffer, { mode: 0o444 });
      }
      const marker = {
        packageSha256: digest,
        contentTreeSha256: treeDigest,
        fileCount: validatedEntries.length,
        totalBytes,
        cachedAt: new Date().toISOString(),
      };
      await fs.writeFile(path.join(tempDir, '.verified.json'), JSON.stringify(marker), 'utf8');

      await fs.rm(finalDir, { recursive: true, force: true });
      await fs.rename(tempDir, finalDir);
      this.touchLru(cacheKey);
      await this.evictIfNeeded();
      return path.join(finalDir, 'files');
    } catch (err) {
      await fs.rm(tempDir, { recursive: true, force: true }).catch(() => undefined);
      throw err;
    }
  }

  /**
   * Materializes an isolated writable copy of a cached Skill package into targetWorkspaceDir
   * so script execution cannot mutate the shared content-addressed cache.
   */
  async materializeToWorkspace(cachedFilesDir, targetWorkspaceDir) {
    await fs.mkdir(targetWorkspaceDir, { recursive: true });
    await copyTreeWritable(cachedFilesDir, targetWorkspaceDir);
  }

  touchLru(cacheKey) {
    this.lru.delete(cacheKey);
    this.lru.set(cacheKey, Date.now());
  }

  async evictIfNeeded() {
    while (this.lru.size > this.maxPackageCount) {
      const oldest = this.lru.keys().next().value;
      if (!oldest) break;
      this.lru.delete(oldest);
      await fs.rm(this.packageDir(oldest), { recursive: true, force: true }).catch(() => undefined);
    }
  }
}

async function copyTreeWritable(srcDir, dstDir) {
  const entries = await fs.readdir(srcDir, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.isSymbolicLink()) {
      throw new SandboxPackageError('SANDBOX_SYMLINK_FORBIDDEN', `Symlink forbidden in cached Skill: ${entry.name}`);
    }
    const srcPath = path.join(srcDir, entry.name);
    const dstPath = path.join(dstDir, entry.name);
    if (entry.isDirectory()) {
      await fs.mkdir(dstPath, { recursive: true, mode: 0o755 });
      await copyTreeWritable(srcPath, dstPath);
    } else if (entry.isFile()) {
      await fs.copyFile(srcPath, dstPath);
      const isScript = /\.(sh|bash|py|js|mjs|cjs)$/i.test(entry.name);
      await fs.chmod(dstPath, isScript ? 0o755 : 0o644).catch(() => undefined);
    }
  }
}

function positiveInt(value, fallback) {
  return Number.isInteger(value) && value > 0 ? value : fallback;
}
