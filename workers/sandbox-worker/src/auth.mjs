import crypto from 'node:crypto';

export const SANDBOX_AUTH_VERSION = 'REACHAI_SANDBOX_V1';
export const HEADER_TIMESTAMP = 'x-reachai-sandbox-timestamp';
export const HEADER_NONCE = 'x-reachai-sandbox-nonce';
export const HEADER_BODY_SHA256 = 'x-reachai-sandbox-body-sha256';
export const HEADER_SIGNATURE = 'x-reachai-sandbox-signature';

export function sha256Hex(buffer) {
  return crypto.createHash('sha256').update(buffer).digest('hex');
}

export function buildCanonicalPayload({ method, path, timestamp, nonce, bodySha256 }) {
  return [
    SANDBOX_AUTH_VERSION,
    String(method || '').toUpperCase(),
    String(path || ''),
    String(timestamp || ''),
    String(nonce || ''),
    String(bodySha256 || '').toLowerCase(),
  ].join('\n');
}

export function signSandboxRequest({ secret, method, path, timestamp, nonce, body }) {
  const rawBody = Buffer.isBuffer(body) ? body : Buffer.from(String(body ?? ''), 'utf8');
  const bodySha256 = sha256Hex(rawBody);
  const canonical = buildCanonicalPayload({ method, path, timestamp, nonce, bodySha256 });
  const signature = crypto
    .createHmac('sha256', Buffer.from(secret, 'utf8'))
    .update(canonical, 'utf8')
    .digest('hex');
  return {
    [HEADER_TIMESTAMP]: String(timestamp),
    [HEADER_NONCE]: String(nonce),
    [HEADER_BODY_SHA256]: bodySha256,
    [HEADER_SIGNATURE]: signature,
  };
}

export class SandboxRequestVerifier {
  /**
   * @param {object} options
   * @param {string} [options.sharedSecret]
   * @param {boolean} [options.allowUnauthenticated=false]
   * @param {number} [options.skewMs=300000]
   * @param {number} [options.maxNonces=50000]
   * @param {() => number} [options.clock]
   */
  constructor(options = {}) {
    this.sharedSecret = typeof options.sharedSecret === 'string' ? options.sharedSecret.trim() : '';
    this.allowUnauthenticated = Boolean(options.allowUnauthenticated);
    this.skewMs = Number.isFinite(options.skewMs) && options.skewMs > 0 ? options.skewMs : 300_000;
    this.maxNonces = Number.isFinite(options.maxNonces) && options.maxNonces > 0 ? options.maxNonces : 50_000;
    this.clock = typeof options.clock === 'function' ? options.clock : () => Date.now();
    /** @type {Map<string, number>} */
    this.nonces = new Map();
  }

  verify({ method, path, headers, rawBody, requireSecret = false }) {
    if (!this.sharedSecret) {
      if (this.allowUnauthenticated && !requireSecret) {
        return { ok: true };
      }
      return {
        ok: false,
        status: 503,
        code: 'SANDBOX_SECRET_NOT_CONFIGURED',
        message: 'Sandbox shared secret is not configured',
      };
    }

    const timestampRaw = headerText(headers, HEADER_TIMESTAMP);
    const nonce = headerText(headers, HEADER_NONCE);
    const claimedBodySha = headerText(headers, HEADER_BODY_SHA256).toLowerCase();
    const signature = headerText(headers, HEADER_SIGNATURE).toLowerCase();

    if (!timestampRaw || !nonce || !claimedBodySha || !signature) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_HEADERS_REQUIRED',
        message: 'Missing required sandbox authentication headers',
      };
    }
    if (!/^\d{10,16}$/.test(timestampRaw)) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_TIMESTAMP_INVALID',
        message: 'Invalid sandbox timestamp header',
      };
    }
    if (nonce.length < 8 || nonce.length > 128 || /[\r\n\s]/.test(nonce)) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_NONCE_INVALID',
        message: 'Invalid sandbox nonce header',
      };
    }
    if (!/^[0-9a-f]{64}$/.test(claimedBodySha) || !/^[0-9a-f]{64}$/.test(signature)) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_DIGEST_INVALID',
        message: 'Invalid sandbox digest format',
      };
    }

    const now = this.clock();
    const timestamp = Number(timestampRaw);
    if (Math.abs(now - timestamp) > this.skewMs) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_TIMESTAMP_EXPIRED',
        message: 'Sandbox request timestamp is outside the allowed clock skew window',
      };
    }

    const actualBodySha = sha256Hex(rawBody);
    if (!constantTimeHexEquals(claimedBodySha, actualBodySha)) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_BODY_MISMATCH',
        message: 'Sandbox request body digest does not match',
      };
    }

    const canonical = buildCanonicalPayload({
      method,
      path,
      timestamp: timestampRaw,
      nonce,
      bodySha256: actualBodySha,
    });
    const expectedSignature = crypto
      .createHmac('sha256', Buffer.from(this.sharedSecret, 'utf8'))
      .update(canonical, 'utf8')
      .digest('hex');

    if (!constantTimeHexEquals(signature, expectedSignature)) {
      return {
        ok: false,
        status: 401,
        code: 'SANDBOX_AUTH_SIGNATURE_INVALID',
        message: 'Sandbox request signature verification failed',
      };
    }

    this.evictExpiredNonces(now);
    if (this.nonces.has(nonce)) {
      return {
        ok: false,
        status: 409,
        code: 'SANDBOX_AUTH_NONCE_REPLAYED',
        message: 'Sandbox request nonce has already been consumed',
      };
    }
    if (this.nonces.size >= this.maxNonces) {
      const oldestKey = this.nonces.keys().next().value;
      if (oldestKey !== undefined) {
        this.nonces.delete(oldestKey);
      }
    }
    this.nonces.set(nonce, now + this.skewMs * 2);
    return { ok: true };
  }

  evictExpiredNonces(now) {
    for (const [key, expiresAt] of this.nonces) {
      if (expiresAt <= now) {
        this.nonces.delete(key);
      } else {
        break;
      }
    }
  }
}

function headerText(headers, name) {
  const value = headers?.[name];
  if (Array.isArray(value)) {
    return String(value[0] ?? '').trim();
  }
  return typeof value === 'string' ? value.trim() : '';
}

function constantTimeHexEquals(leftHex, rightHex) {
  if (leftHex.length !== rightHex.length) {
    return false;
  }
  const left = Buffer.from(leftHex, 'utf8');
  const right = Buffer.from(rightHex, 'utf8');
  return crypto.timingSafeEqual(left, right);
}
