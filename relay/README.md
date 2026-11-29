# Steadmo Relay

A minimal, bring-your-own end-to-end encrypted relay for Steadmo follower sharing
(`docs/SHARING.md`). It stores only opaque AES-256-GCM ciphertext blobs in SQLite-backed
Cloudflare Durable Objects (one Durable Object per channel) with a 48-hour TTL and no
user accounts. Plaintext glucose values and encryption keys never touch the server.

## Deploy to Cloudflare Workers (free tier)

### Cost and limits

- **Cloudflare Workers Free plan:** **$0/month** (100,000 requests/day, 100,000 Durable
  Object row writes/day, 5M row reads/day; hard-stops at the daily limit rather than
  surprise-billing).
- One family with 1–2 followers uses roughly **600–1,000 requests/day** (~1% of the free
  tier).
- If you ever need more headroom, Cloudflare Workers Paid is $5/month and supports Spend
  Management caps.

### Deploy from a phone or browser (no laptop needed)

1. Open <https://dash.cloudflare.com> and sign in (or create a free account).
2. Go to **Workers & Pages** → **Create application** → **Import a repository** (connect GitHub).
3. Pick `mikelward/steadmo` (or your fork) and configure:
   - **Project name:** `steadmo-relay` (must match `wrangler.jsonc`)
   - **Root directory / Path** (under **Advanced settings**): `relay`
   - **Build command:** *(leave blank)*
   - **Deploy command:** `npx wrangler deploy`
   - Untick **Builds for non-production branches** (so PR branches don't run Durable Object migrations).
4. Tap **Save and Deploy** (~2 minutes; stay on the Free plan).
5. Open `https://steadmo-relay.<your-subdomain>.workers.dev/health` and confirm it returns `{"ok":true}`.
6. Enter `https://steadmo-relay.<your-subdomain>.workers.dev` in Steadmo on the primary phone under
   **⋮ → Settings → Share with follower**.

Or use Cloudflare's one-tap deploy flow (clones `relay/` into a new repository on your GitHub account):
<https://deploy.workers.cloudflare.com/?url=https://github.com/mikelward/steadmo/tree/main/relay>

### Deploy from a laptop (CLI)

1. Create a free Cloudflare account at <https://dash.cloudflare.com>.
2. From this directory (`relay/`), deploy with Wrangler (requires Node.js 20+):

```bash
npx wrangler login
npx wrangler deploy
```

3. Verify the deployed Worker URL (for example `https://steadmo-relay.<your-subdomain>.workers.dev`):

```bash
curl https://steadmo-relay.<your-subdomain>.workers.dev/health
# {"ok":true}
```

4. Enter that `https://...` URL in Steadmo on the primary phone under
   **⋮ → Settings → Share with follower**.

## Self-hosting alternative

Any HTTPS server implementing these three endpoints works with Steadmo:

| Endpoint | Auth | Request / Response |
|---|---|---|
| `PUT /v1/channels/{channelId}` | `Authorization: Bearer <writeToken>` | Headers: `X-Steadmo-Seq: <positive integer>`, `X-Steadmo-Read-Tokens: <1..5 comma-separated lowercase SHA-256 hex hashes>` (required on creation, optional on update). Body: 29 B – 32 KB ciphertext. Returns `204` (`ETag: "<seq>"`), `409` if `seq` did not increase, `403` on wrong token, `413` if over 32 KB. Stores SHA-256 token hashes only and expires the channel after 48 hours. |
| `GET /v1/channels/{channelId}` | `Authorization: Bearer <readToken>` | Optional `If-None-Match: "<seq>"` → `304 Not Modified`. Otherwise `200 OK` (`application/octet-stream`) with `ETag: "<seq>"`, `X-Steadmo-Seq`, `X-Steadmo-Updated-At`, `Cache-Control: no-store`. Returns `404` if missing or expired, `403` on wrong token. |
| `DELETE /v1/channels/{channelId}` | `Authorization: Bearer <writeToken>` | Immediately deletes channel state and tokens. Idempotent `204`, or `403` on wrong token. |

## Running tests

Zero npm packages are required; tests use Node.js's built-in test runner (`node --test`):

```bash
node --test relay/test/*.test.mjs
```
