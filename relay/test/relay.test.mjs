import { describe, it } from "node:test";
import assert from "node:assert/strict";
import worker, {
  ChannelDO,
  MAX_BODY_BYTES,
  MAX_READ_TOKENS,
  MIN_BODY_BYTES,
  TTL_MS,
  REVOKED_TTL_MS,
  constantTimeEqual,
  matchesIfNoneMatch,
  parseBearerToken,
  parseChannelRoute,
  parseReadTokenHashes,
  parseSeq,
  sha256Hex,
} from "../src/index.mjs";

class FakeStorage {
  constructor() {
    this.map = new Map();
    this.alarmAt = null;
  }

  async get(key) {
    const value = this.map.get(key);
    if (value instanceof Uint8Array) return new Uint8Array(value);
    return value === undefined ? undefined : structuredClone(value);
  }

  async put(entries) {
    for (const [k, v] of Object.entries(entries)) {
      this.map.set(k, v instanceof Uint8Array ? new Uint8Array(v) : structuredClone(v));
    }
  }

  async delete(key) {
    return this.map.delete(key);
  }

  async deleteAll() {
    this.map.clear();
  }

  async setAlarm(ts) {
    this.alarmAt = ts;
  }

  async deleteAlarm() {
    this.alarmAt = null;
  }
}

function createHarness(initialNow = 1_700_000_000_000) {
  let now = initialNow;
  const instances = new Map();
  const env = {
    CHANNELS: {
      idFromName(name) {
        return name;
      },
      get(id) {
        if (!instances.has(id)) {
          const storage = new FakeStorage();
          instances.set(id, { storage, stub: new ChannelDO({ storage }, env, () => now) });
        }
        return instances.get(id).stub;
      },
    },
  };
  return {
    env,
    getNow: () => now,
    advance(ms) {
      now += ms;
    },
    getInstance(channelId) {
      return instances.get(channelId);
    },
    fetch(path, init = {}) {
      return worker.fetch(new Request(`https://relay.example${path}`, init), env);
    },
  };
}

function sampleBlob(size = 64, fill = 0x42) {
  const bytes = new Uint8Array(size);
  bytes.fill(fill);
  bytes[0] = 1; // envelope format version
  return bytes;
}

const CHANNEL = "AbCdEfGhIjKlMnOpQrStUv";
const WRITE_TOKEN = "write-token-0123456789abcdef";
const READ_TOKEN_1 = "read-token-1-0123456789abcdef";
const READ_TOKEN_2 = "read-token-2-0123456789abcdef";

describe("relay helpers", () => {
  it("parses valid and invalid channel routes", () => {
    assert.deepEqual(parseChannelRoute(`/v1/channels/${CHANNEL}`), { kind: "channel", channelId: CHANNEL });
    assert.deepEqual(parseChannelRoute("/v1/channels/short"), { kind: "invalid_id" });
    assert.deepEqual(parseChannelRoute("/v1/channels/bad$chars_1234567890"), { kind: "invalid_id" });
    assert.deepEqual(parseChannelRoute("/v1/channels/"), { kind: "not_found" });
    assert.deepEqual(parseChannelRoute(`/v1/channels/${CHANNEL}/extra`), { kind: "not_found" });
    assert.deepEqual(parseChannelRoute("/other"), { kind: "not_found" });
  });

  it("validates bearer tokens, seq, read token hashes, and If-None-Match", () => {
    assert.equal(parseBearerToken(`Bearer ${WRITE_TOKEN}`), WRITE_TOKEN);
    assert.equal(parseBearerToken(`bearer   ${WRITE_TOKEN}  `), WRITE_TOKEN);
    assert.equal(parseBearerToken("Basic abcdefghijklmnop"), null);
    assert.equal(parseBearerToken("Bearer short"), null);
    assert.equal(parseBearerToken("Bearer token with spaces 123456"), null);

    assert.equal(parseSeq("1"), 1);
    assert.equal(parseSeq("42"), 42);
    assert.equal(parseSeq("0"), null);
    assert.equal(parseSeq("-1"), null);
    assert.equal(parseSeq("01"), null);
    assert.equal(parseSeq("99999999999999999999"), null);

    const h1 = "a".repeat(64);
    const h2 = "b".repeat(64);
    assert.deepEqual(parseReadTokenHashes(null), { provided: false, hashes: null });
    assert.deepEqual(parseReadTokenHashes(` ${h1.toUpperCase()} , ${h2}, ${h1} `), {
      provided: true,
      hashes: [h1, h2],
    });
    assert.deepEqual(parseReadTokenHashes(""), { provided: true, hashes: null });
    assert.deepEqual(parseReadTokenHashes("not-a-hash"), { provided: true, hashes: null });
    const tooMany = Array.from({ length: MAX_READ_TOKENS + 1 }, (_, i) => i.toString(16).repeat(64)).join(",");
    assert.deepEqual(parseReadTokenHashes(tooMany), { provided: true, hashes: null });

    assert.equal(matchesIfNoneMatch('"5"', 5), true);
    assert.equal(matchesIfNoneMatch('W/"5"', 5), true);
    assert.equal(matchesIfNoneMatch('"3", "5"', 5), true);
    assert.equal(matchesIfNoneMatch("*", 5), true);
    assert.equal(matchesIfNoneMatch('"4"', 5), false);
    assert.equal(matchesIfNoneMatch(null, 5), false);

    assert.equal(constantTimeEqual("abc", "abc"), true);
    assert.equal(constantTimeEqual("abc", "abd"), false);
    assert.equal(constantTimeEqual("abc", "abcd"), false);
  });
});

describe("relay worker and ChannelDO", () => {
  it("handles health check, unknown paths, bad channel IDs, and unsupported methods", async () => {
    const h = createHarness();

    const health = await h.fetch("/health");
    assert.equal(health.status, 200);
    assert.equal(health.headers.get("Cache-Control"), "no-store");
    assert.deepEqual(await health.json(), { ok: true });

    const healthPost = await h.fetch("/health", { method: "POST" });
    assert.equal(healthPost.status, 405);

    assert.equal((await h.fetch("/unknown")).status, 404);
    assert.equal((await h.fetch("/v1/channels/too-short")).status, 400);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { method: "POST" })).status, 405);
  });

  it("supports full PUT -> GET -> 304 -> update -> DELETE lifecycle", async () => {
    const h = createHarness();
    const readHash1 = await sha256Hex(READ_TOKEN_1);
    const blob1 = sampleBlob(128, 0x11);

    // 1. Create channel on first PUT.
    const put1 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: blob1,
    });
    assert.equal(put1.status, 204);
    assert.equal(put1.headers.get("ETag"), '"1"');
    assert.equal(put1.headers.get("X-Rangemo-Seq"), "1");
    assert.equal(put1.headers.get("Cache-Control"), "no-store");

    // Storage must hold only hashed tokens, never plaintext tokens.
    const storedMeta = await h.getInstance(CHANNEL).storage.get("meta");
    assert.notEqual(storedMeta.writeTokenHash, WRITE_TOKEN);
    assert.equal(storedMeta.writeTokenHash, await sha256Hex(WRITE_TOKEN));
    assert.deepEqual(storedMeta.readTokenHashes, [readHash1]);
    assert.equal(h.getInstance(CHANNEL).storage.alarmAt, h.getNow() + TTL_MS);

    // 2. Follower GET returns exact ciphertext + headers.
    const get1 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      headers: { Authorization: `Bearer ${READ_TOKEN_1}` },
    });
    assert.equal(get1.status, 200);
    assert.equal(get1.headers.get("ETag"), '"1"');
    assert.equal(get1.headers.get("X-Rangemo-Seq"), "1");
    assert.equal(get1.headers.get("Content-Type"), "application/octet-stream");
    assert.equal(get1.headers.get("Cache-Control"), "no-store");
    assert.deepEqual(new Uint8Array(await get1.arrayBuffer()), blob1);

    // 3. Conditional GET with matching ETag returns 304 Not Modified.
    const get304 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      headers: {
        Authorization: `Bearer ${READ_TOKEN_1}`,
        "If-None-Match": '"1"',
      },
    });
    assert.equal(get304.status, 304);
    assert.equal(get304.headers.get("ETag"), '"1"');

    // 4. Subsequent PUT without X-Rangemo-Read-Tokens preserves existing read tokens.
    const blob2 = sampleBlob(256, 0x22);
    const put2 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "2",
      },
      body: blob2,
    });
    assert.equal(put2.status, 204);
    assert.equal(put2.headers.get("ETag"), '"2"');

    // 5. Conditional GET with old ETag returns updated ciphertext.
    const get2 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      headers: {
        Authorization: `Bearer ${READ_TOKEN_1}`,
        "If-None-Match": '"1"',
      },
    });
    assert.equal(get2.status, 200);
    assert.equal(get2.headers.get("ETag"), '"2"');
    assert.deepEqual(new Uint8Array(await get2.arrayBuffer()), blob2);

    // 6. DELETE removes the snapshot and write token, keeping only read token hashes as a
    // revocation marker: the follower gets 410 Gone (and deletes its copy), anyone else 404.
    const del1 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${WRITE_TOKEN}` },
    });
    assert.equal(del1.status, 204);
    const tombstone = await h.getInstance(CHANNEL).storage.get("meta");
    assert.deepEqual(Object.keys(tombstone).sort(), ["expiresAt", "readTokenHashes", "revoked"]);
    assert.equal(await h.getInstance(CHANNEL).storage.get("blob"), undefined);
    assert.equal(h.getInstance(CHANNEL).storage.alarmAt, h.getNow() + REVOKED_TTL_MS);

    const getAfterDel = await h.fetch(`/v1/channels/${CHANNEL}`, {
      headers: { Authorization: `Bearer ${READ_TOKEN_1}` },
    });
    assert.equal(getAfterDel.status, 410);
    const strangerAfterDel = await h.fetch(`/v1/channels/${CHANNEL}`, {
      headers: { Authorization: "Bearer wrong-read-token-0123456789" },
    });
    assert.equal(strangerAfterDel.status, 404);
    const putAfterDel = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: { Authorization: `Bearer ${WRITE_TOKEN}`, "X-Rangemo-Seq": "9", "X-Rangemo-Read-Tokens": readHash1 },
      body: sampleBlob(),
    });
    assert.equal(putAfterDel.status, 410);

    const del2 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "DELETE",
      headers: { Authorization: `Bearer ${WRITE_TOKEN}` },
    });
    assert.equal(del2.status, 204);
  });

  it("enforces authentication, per-follower revocation, and monotonic seq", async () => {
    const h = createHarness();
    const readHash1 = await sha256Hex(READ_TOKEN_1);
    const readHash2 = await sha256Hex(READ_TOKEN_2);

    // Missing auth fails with 401.
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { method: "PUT", body: sampleBlob() })).status, 401);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`)).status, 401);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { method: "DELETE" })).status, 401);

    // Create with 2 read tokens.
    const put1 = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "5",
        "X-Rangemo-Read-Tokens": `${readHash1},${readHash2}`,
      },
      body: sampleBlob(),
    });
    assert.equal(put1.status, 204);

    // Both followers can read; writeToken cannot read; wrong readToken gets 403.
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } })).status, 200);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_2}` } })).status, 200);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${WRITE_TOKEN}` } })).status, 403);
    assert.equal(
      (await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: "Bearer wrong-read-token-0123456789" } })).status,
      403,
    );

    // Wrong write token cannot overwrite or delete.
    const wrongPut = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: "Bearer wrong-write-token-0123456789",
        "X-Rangemo-Seq": "6",
      },
      body: sampleBlob(),
    });
    assert.equal(wrongPut.status, 403);

    const wrongDel = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "DELETE",
      headers: { Authorization: "Bearer wrong-write-token-0123456789" },
    });
    assert.equal(wrongDel.status, 403);

    // Non-increasing seq returns 409 Conflict with current ETag.
    const replayPut = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "5",
      },
      body: sampleBlob(),
    });
    assert.equal(replayPut.status, 409);
    assert.equal(replayPut.headers.get("ETag"), '"5"');

    // Revoking follower 2 via updated X-Rangemo-Read-Tokens keeps follower 1 working.
    const revokePut = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "6",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: sampleBlob(),
    });
    assert.equal(revokePut.status, 204);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } })).status, 200);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_2}` } })).status, 403);
  });

  it("enforces body size bounds and required headers", async () => {
    const h = createHarness();
    const readHash1 = await sha256Hex(READ_TOKEN_1);

    // Creating channel without X-Rangemo-Read-Tokens fails with 400.
    const noReadTokens = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
      },
      body: sampleBlob(),
    });
    assert.equal(noReadTokens.status, 400);

    // Body smaller than MIN_BODY_BYTES fails with 400.
    const tooShort = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: sampleBlob(MIN_BODY_BYTES - 1),
    });
    assert.equal(tooShort.status, 400);

    // Body larger than MAX_BODY_BYTES fails with 413.
    const tooLarge = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: sampleBlob(MAX_BODY_BYTES + 1),
    });
    assert.equal(tooLarge.status, 413);

    // Exact MAX_BODY_BYTES succeeds.
    const exactMax = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: sampleBlob(MAX_BODY_BYTES),
    });
    assert.equal(exactMax.status, 204);
  });

  it("keeps a revocation marker for 30 days, then forgets the channel", async () => {
    const h = createHarness(1_700_000_000_000);
    const readHash1 = await sha256Hex(READ_TOKEN_1);
    await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: { Authorization: `Bearer ${WRITE_TOKEN}`, "X-Rangemo-Seq": "1", "X-Rangemo-Read-Tokens": readHash1 },
      body: sampleBlob(),
    });
    await h.fetch(`/v1/channels/${CHANNEL}`, { method: "DELETE", headers: { Authorization: `Bearer ${WRITE_TOKEN}` } });

    h.advance(REVOKED_TTL_MS - 1_000);
    await h.getInstance(CHANNEL).stub.alarm();
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } })).status, 410);

    h.advance(1_000);
    await h.getInstance(CHANNEL).stub.alarm();
    assert.equal(h.getInstance(CHANNEL).storage.map.size, 0);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } })).status, 404);
  });

  it("deletes ciphertext after 48 hours but keeps token hashes for 30 days", async () => {
    const h = createHarness(1_700_000_000_000);
    const readHash1 = await sha256Hex(READ_TOKEN_1);
    const put = (token, seq) => h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: { Authorization: `Bearer ${token}`, "X-Rangemo-Seq": String(seq), "X-Rangemo-Read-Tokens": readHash1 },
      body: sampleBlob(),
    });
    const get = () => h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } });
    assert.equal((await put(WRITE_TOKEN, 1)).status, 204);

    // Early alarm before expiry reschedules without deleting.
    h.advance(TTL_MS - 1_000);
    await h.getInstance(CHANNEL).stub.alarm();
    assert.equal((await get()).status, 200);

    // At expiry the ciphertext goes; the metadata stays, marked expired, until forgotten.
    h.advance(1_000);
    await h.getInstance(CHANNEL).stub.alarm();
    const storage = h.getInstance(CHANNEL).storage;
    assert.equal(await storage.get("blob"), undefined);
    assert.equal((await storage.get("meta")).dataExpired, true);
    assert.equal(storage.alarmAt, 1_700_000_000_000 + REVOKED_TTL_MS);
    assert.equal((await get()).status, 404);

    // The owner can resume with any seq; nobody else can take the channel over.
    assert.equal((await put("new-write-token-0123456789abcdef", 1)).status, 403);
    assert.equal((await put(WRITE_TOKEN, 1)).status, 204);
    assert.equal((await get()).status, 200);

    // A GET past expiry also drops the ciphertext even if the alarm hasn't fired yet.
    h.advance(TTL_MS);
    assert.equal((await get()).status, 404);
    assert.equal(await h.getInstance(CHANNEL).storage.get("blob"), undefined);

    // 30 days after the last write, everything is forgotten and the ID is free again.
    h.advance(REVOKED_TTL_MS);
    await h.getInstance(CHANNEL).stub.alarm();
    assert.equal(h.getInstance(CHANNEL).storage.map.size, 0);
    assert.equal((await put("new-write-token-0123456789abcdef", 1)).status, 204);
  });

  it("still signals a revoke that arrives after the ciphertext expired", async () => {
    const h = createHarness(1_700_000_000_000);
    const readHash1 = await sha256Hex(READ_TOKEN_1);
    await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: { Authorization: `Bearer ${WRITE_TOKEN}`, "X-Rangemo-Seq": "1", "X-Rangemo-Read-Tokens": readHash1 },
      body: sampleBlob(),
    });
    // Paused (or offline) for more than 48 hours, then Stop & revoke.
    h.advance(TTL_MS + 60_000);
    const del = await h.fetch(`/v1/channels/${CHANNEL}`, { method: "DELETE", headers: { Authorization: `Bearer ${WRITE_TOKEN}` } });
    assert.equal(del.status, 204);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } })).status, 410);
  });

  it("rejects oversized streamed bodies without Content-Length and empty read-token updates", async () => {
    const h = createHarness();
    const readHash1 = await sha256Hex(READ_TOKEN_1);

    // Stream exceeding MAX_BODY_BYTES with no Content-Length header.
    const stream = new ReadableStream({
      start(controller) {
        controller.enqueue(new Uint8Array(20 * 1024));
        controller.enqueue(new Uint8Array(20 * 1024));
        controller.close();
      },
    });
    const streamedOverLimit = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: stream,
      duplex: "half",
    });
    assert.equal(streamedOverLimit.status, 413);

    // Create valid channel, then verify empty X-Rangemo-Read-Tokens is rejected (400) and doesn't wipe tokens.
    const okPut = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "1",
        "X-Rangemo-Read-Tokens": readHash1,
      },
      body: sampleBlob(),
    });
    assert.equal(okPut.status, 204);

    const emptyTokensPut = await h.fetch(`/v1/channels/${CHANNEL}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${WRITE_TOKEN}`,
        "X-Rangemo-Seq": "2",
        "X-Rangemo-Read-Tokens": "",
      },
      body: sampleBlob(),
    });
    assert.equal(emptyTokensPut.status, 400);
    assert.equal((await h.fetch(`/v1/channels/${CHANNEL}`, { headers: { Authorization: `Bearer ${READ_TOKEN_1}` } })).status, 200);
  });
});
