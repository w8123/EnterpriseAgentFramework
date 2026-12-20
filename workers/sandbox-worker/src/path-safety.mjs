import path from 'node:path';

const WINDOWS_RESERVED_NAMES = new Set([
  'CON', 'PRN', 'AUX', 'NUL',
  'COM1', 'COM2', 'COM3', 'COM4', 'COM5', 'COM6', 'COM7', 'COM8', 'COM9',
  'LPT1', 'LPT2', 'LPT3', 'LPT4', 'LPT5', 'LPT6', 'LPT7', 'LPT8', 'LPT9',
]);

const WINDOWS_FORBIDDEN_CHARS = /[<>:"|?*\x00-\x1f]/;

/**
 * Validates and normalizes a portable relative path inside a Skill package or workspace.
 * Rejects absolute paths, parent traversal, backslashes, control characters, and Windows device names.
 *
 * @param {unknown} rawPath
 * @returns {string}
 */
export function sanitizePortableRelativePath(rawPath) {
  if (typeof rawPath !== 'string') {
    throw new PathValidationError('Relative path must be a non-empty string');
  }
  const normalizedUnicode = rawPath.normalize('NFC').trim();
  if (!normalizedUnicode || normalizedUnicode.length > 512) {
    throw new PathValidationError('Relative path is empty or exceeds 512 characters');
  }
  if (normalizedUnicode.startsWith('/') || normalizedUnicode.includes('\\') || /^[A-Za-z]:/.test(normalizedUnicode)) {
    throw new PathValidationError(`Disallowed non-portable path: ${rawPath}`);
  }
  if (WINDOWS_FORBIDDEN_CHARS.test(normalizedUnicode)) {
    throw new PathValidationError(`Path contains forbidden characters: ${rawPath}`);
  }

  const segments = normalizedUnicode.split('/');
  for (const segment of segments) {
    if (!segment || segment === '.' || segment === '..') {
      throw new PathValidationError(`Path contains invalid traversal segment: ${rawPath}`);
    }
    if (segment.endsWith('.') || segment.endsWith(' ')) {
      throw new PathValidationError(`Path segment has trailing dot or space: ${rawPath}`);
    }
    const stem = segment.includes('.') ? segment.slice(0, segment.indexOf('.')) : segment;
    if (WINDOWS_RESERVED_NAMES.has(stem.toUpperCase())) {
      throw new PathValidationError(`Path uses reserved device name: ${rawPath}`);
    }
  }
  return segments.join('/');
}

/**
 * Resolves a validated relative path strictly inside rootDir.
 *
 * @param {string} rootDir
 * @param {string} relativePath
 * @returns {string}
 */
export function resolveInsideRoot(rootDir, relativePath) {
  const safeRelative = sanitizePortableRelativePath(relativePath);
  const rootResolved = path.resolve(rootDir);
  const candidate = path.resolve(rootResolved, ...safeRelative.split('/'));
  const relativeFromRoot = path.relative(rootResolved, candidate);
  if (!relativeFromRoot || relativeFromRoot.startsWith('..') || path.isAbsolute(relativeFromRoot)) {
    throw new PathValidationError(`Path escapes sandbox root: ${relativePath}`);
  }
  return candidate;
}

export class PathValidationError extends Error {
  constructor(message) {
    super(message);
    this.name = 'PathValidationError';
    this.code = 'SANDBOX_PATH_INVALID';
  }
}
