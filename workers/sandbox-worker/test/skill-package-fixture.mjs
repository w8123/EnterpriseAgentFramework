import { sha256Hex } from '../src/auth.mjs';

export function makeFileEntry(relativePath, utf8Content) {
  const buf = Buffer.from(utf8Content, 'utf8');
  return {
    path: relativePath,
    contentBase64: buf.toString('base64'),
    sha256: sha256Hex(buf),
  };
}

export function treeDigest(files) {
  const lines = files.map(({ path, sha256, contentBase64 }) =>
    [path, sha256, Buffer.from(contentBase64, 'base64').length].join('\0') + '\n');
  return sha256Hex(Buffer.from(lines.sort().join(''), 'utf8'));
}
