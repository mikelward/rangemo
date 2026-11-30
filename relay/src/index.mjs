/**
 * Rangemo end-to-end encrypted follower relay (`docs/SHARING.md` §3).
 *
 * Stores only opaque AES-256-GCM ciphertext blobs in SQLite-backed Cloudflare
 * Durable Objects (one DO per channel) with a 48-hour TTL and zero accounts.
 * Never logs request bodies, auth headers, or keys.
 */

export const MAX_BODY_BYTES = 32 * 1024;
// 1-byte envelope version + 12-byte GCM IV + 16-byte GCM tag.
export const MIN_BODY_BYTES = 1 + 12 + 16;
export const MAX_READ_TOKENS = 5;
export const TTL_MS = 48 * 60 * 60 * 1000;
// A channel's token hashes (never its data) outlive the 48-hour ciphertext by this long, so a
// Stop & revoke can still be signaled after a pause; after a revoke, only the read token hashes
// stay this long, so a follower that checks in can tell "revoked" (410, delete what you have)
// from "expired" (404, keep it).
export const REVOKED_TTL_MS = 30 * 24 * 60 * 60 * 1000;

const CHANNEL_ID_RE = /^[A-Za-z0-9_-]{16,64}$/;
const TOKEN_RE = /^[\x21-\x7e]{16,256}$/;
const SEQ_RE = /^[1-9][0-9]*$/;
const SHA256_HEX_RE = /^[0-9a-f]{64}$/;

const BASE_HEADERS = Object.freeze({
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
});

function response(status, body = null, extraHeaders = {}) {
  const headers = { ...BASE_HEADERS, ...extraHeaders };
  if (typeof body === "string" && !headers["Content-Type"]) {
    headers["Content-Type"] = "text/plain; charset=utf-8";
  }
  return new Response(body, { status, headers });
}

function jsonResponse(status, payload, extraHeaders = {}) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      ...BASE_HEADERS,
      "Content-Type": "application/json; charset=utf-8",
      ...extraHeaders,
    },
  });
}

export function parseBearerToken(headerValue) {
  if (!headerValue) return null;
  const match = /^Bearer\s+(.+)$/i.exec(headerValue.trim());
  if (!match) return null;
  const token = match[1].trim();
  return TOKEN_RE.test(token) ? token : null;
}

export async function sha256Hex(value) {
  const bytes = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

export function constantTimeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  const len = Math.max(a.length, b.length);
  let diff = a.length ^ b.length;
  for (let i = 0; i < len; i++) {
    diff |= (a.charCodeAt(i) || 0) ^ (b.charCodeAt(i) || 0);
  }
  return diff === 0;
}

export function parseSeq(headerValue) {
  if (!headerValue) return null;
  const trimmed = headerValue.trim();
  if (!SEQ_RE.test(trimmed)) return null;
  const num = Number(trimmed);
  return Number.isSafeInteger(num) && num > 0 ? num : null;
}

export function parseReadTokenHashes(headerValue) {
  if (headerValue == null) return { provided: false, hashes: null };
  const parts = headerValue
    .split(",")
    .map((part) => part.trim().toLowerCase())
    .filter((part) => part.length > 0);
  const unique = [...new Set(parts)];
  if (unique.length === 0 || unique.length > MAX_READ_TOKENS) {
    return { provided: true, hashes: null };
  }
  if (!unique.every((h) => SHA256_HEX_RE.test(h))) {
    return { provided: true, hashes: null };
  }
  return { provided: true, hashes: unique };
}

export function matchesIfNoneMatch(headerValue, seq) {
  if (!headerValue) return false;
  const target = String(seq);
  for (const rawTag of headerValue.split(",")) {
    const tag = rawTag.trim();
    if (tag === "*") return true;
    const stripped = tag.replace(/^W\//i, "").replace(/^"(.*)"$/, "$1");
    if (stripped === target) return true;
  }
  return false;
}

async function readBoundedBody(request, maxBytes) {
  const contentLength = request.headers.get("Content-Length");
  if (contentLength != null) {
    const trimmed = contentLength.trim();
    if (!/^\d+$/.test(trimmed)) {
      return { errorStatus: 400, message: "Invalid Content-Length" };
    }
    const declared = Number(trimmed);
    if (!Number.isSafeInteger(declared) || declared > maxBytes) {
      return { errorStatus: 413, message: "Payload too large" };
    }
  }
  if (!request.body) {
    return { bytes: new Uint8Array(0) };
  }
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel();
        return { errorStatus: 413, message: "Payload too large" };
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { bytes: out };
}

export function parseChannelRoute(pathname) {
  const prefix = "/v1/channels/";
  if (!pathname.startsWith(prefix)) return { kind: "not_found" };
  const rawId = pathname.slice(prefix.length);
  if (rawId.length === 0 || rawId.includes("/")) return { kind: "not_found" };
  if (!CHANNEL_ID_RE.test(rawId)) return { kind: "invalid_id" };
  return { kind: "channel", channelId: rawId };
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/health") {
      if (request.method !== "GET") {
        return response(405, "Method Not Allowed", { Allow: "GET" });
      }
      return jsonResponse(200, { ok: true });
    }

    const route = parseChannelRoute(url.pathname);
    if (route.kind === "not_found") {
      return response(404, "Not Found");
    }
    if (route.kind === "invalid_id") {
      return response(400, "Invalid channel ID");
    }
    if (!["GET", "PUT", "DELETE"].includes(request.method)) {
      return response(405, "Method Not Allowed", { Allow: "GET, PUT, DELETE" });
    }

    const stub = env.CHANNELS.get(env.CHANNELS.idFromName(route.channelId));
    return stub.fetch(request);
  },
};

const KEY_META = "meta";

// When a channel's metadata is forgotten; a revocation marker's expiresAt is that time.
function forgetAt(meta) {
  return meta.revoked ? meta.expiresAt : (meta.forgetAt ?? meta.expiresAt);
}
const KEY_BLOB = "blob";

export class ChannelDO {
  constructor(state, env, now = () => Date.now()) {
    this.storage = state.storage;
    this.env = env;
    this.now = now;
  }

  async fetch(request) {
    switch (request.method) {
      case "PUT":
        return this.handlePut(request);
      case "GET":
        return this.handleGet(request);
      case "DELETE":
        return this.handleDelete(request);
      default:
        return response(405, "Method Not Allowed", { Allow: "GET, PUT, DELETE" });
    }
  }

  async alarm() {
    const meta = await this.loadActiveMeta(this.now());
    if (!meta) return;
    await this.storage.setAlarm(meta.revoked || meta.dataExpired ? forgetAt(meta) : meta.expiresAt);
  }

  // The channel's metadata, or null once forgotten. Past the 48-hour TTL the ciphertext is
  // deleted and the metadata marked dataExpired, so a later Stop & revoke still leaves a marker.
  async loadActiveMeta(now) {
    const meta = await this.storage.get(KEY_META);
    if (!meta) return null;
    if (now >= forgetAt(meta)) {
      await this.purge();
      return null;
    }
    if (!meta.revoked && !meta.dataExpired && now >= meta.expiresAt) {
      await this.storage.delete(KEY_BLOB);
      meta.dataExpired = true;
      await this.storage.put({ [KEY_META]: meta });
    }
    return meta;
  }

  async purge() {
    await this.storage.deleteAll();
    if (typeof this.storage.deleteAlarm === "function") {
      await this.storage.deleteAlarm();
    }
  }

  async handlePut(request) {
    const writeToken = parseBearerToken(request.headers.get("Authorization"));
    if (!writeToken) return response(401, "Unauthorized");

    const seq = parseSeq(request.headers.get("X-Rangemo-Seq"));
    if (seq === null) return response(400, "Invalid X-Rangemo-Seq");

    const readTokens = parseReadTokenHashes(request.headers.get("X-Rangemo-Read-Tokens"));
    if (readTokens.provided && readTokens.hashes === null) {
      return response(400, "Invalid X-Rangemo-Read-Tokens");
    }

    const bodyResult = await readBoundedBody(request, MAX_BODY_BYTES);
    if (bodyResult.errorStatus) {
      return response(bodyResult.errorStatus, bodyResult.message);
    }
    const blob = bodyResult.bytes;
    if (blob.byteLength < MIN_BODY_BYTES) {
      return response(400, "Ciphertext envelope too short");
    }

    const writeTokenHash = await sha256Hex(writeToken);
    const now = this.now();
    const existing = await this.loadActiveMeta(now);

    let readTokenHashes;
    if (existing?.revoked) return response(410, "Gone");
    if (existing) {
      if (!constantTimeEqual(writeTokenHash, existing.writeTokenHash)) {
        return response(403, "Forbidden");
      }
      if (!existing.dataExpired && seq <= existing.seq) {
        return response(409, "Sequence number must increase", {
          ETag: `"${existing.seq}"`,
          "X-Rangemo-Seq": String(existing.seq),
        });
      }
      readTokenHashes = readTokens.provided ? readTokens.hashes : existing.readTokenHashes;
    } else {
      if (!readTokens.provided || !readTokens.hashes) {
        return response(400, "X-Rangemo-Read-Tokens required when creating channel");
      }
      readTokenHashes = readTokens.hashes;
    }

    const expiresAt = now + TTL_MS;
    const nextMeta = {
      writeTokenHash,
      readTokenHashes,
      seq,
      updatedAt: now,
      expiresAt,
      forgetAt: now + REVOKED_TTL_MS,
    };

    await this.storage.put({
      [KEY_META]: nextMeta,
      [KEY_BLOB]: blob,
    });
    await this.storage.setAlarm(expiresAt);

    return response(204, null, {
      ETag: `"${seq}"`,
      "X-Rangemo-Seq": String(seq),
      "X-Rangemo-Updated-At": String(now),
    });
  }

  async handleGet(request) {
    const readToken = parseBearerToken(request.headers.get("Authorization"));
    if (!readToken) return response(401, "Unauthorized");

    const now = this.now();
    const meta = await this.loadActiveMeta(now);
    if (!meta) return response(404, "Not Found");

    const readTokenHash = await sha256Hex(readToken);
    let authorized = false;
    for (const candidate of meta.readTokenHashes) {
      if (constantTimeEqual(readTokenHash, candidate)) {
        authorized = true;
      }
    }
    // Only a follower holding a valid token learns the channel was revoked.
    if (meta.revoked) return response(authorized ? 410 : 404, authorized ? "Gone" : "Not Found");
    if (!authorized) return response(403, "Forbidden");
    if (meta.dataExpired) return response(404, "Not Found");

    const commonHeaders = {
      ETag: `"${meta.seq}"`,
      "X-Rangemo-Seq": String(meta.seq),
      "X-Rangemo-Updated-At": String(meta.updatedAt),
    };

    if (matchesIfNoneMatch(request.headers.get("If-None-Match"), meta.seq)) {
      return response(304, null, commonHeaders);
    }

    const blob = await this.storage.get(KEY_BLOB);
    if (!blob) return response(404, "Not Found");

    return response(200, blob, {
      ...commonHeaders,
      "Content-Type": "application/octet-stream",
    });
  }

  async handleDelete(request) {
    const writeToken = parseBearerToken(request.headers.get("Authorization"));
    if (!writeToken) return response(401, "Unauthorized");

    const now = this.now();
    const meta = await this.loadActiveMeta(now);
    if (!meta || meta.revoked) return response(204);

    const writeTokenHash = await sha256Hex(writeToken);
    if (!constantTimeEqual(writeTokenHash, meta.writeTokenHash)) {
      return response(403, "Forbidden");
    }

    // Delete the snapshot and write token now; keep only the read token hashes, so followers
    // learn of the revocation and delete their copies (docs/SHARING.md).
    await this.purge();
    const expiresAt = now + REVOKED_TTL_MS;
    await this.storage.put({
      [KEY_META]: { revoked: true, readTokenHashes: meta.readTokenHashes, expiresAt },
    });
    await this.storage.setAlarm(expiresAt);
    return response(204);
  }
}
