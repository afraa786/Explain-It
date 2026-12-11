# Explain-It beta Worker

This independent Cloudflare Worker provides a restricted OpenAI-compatible
`POST /v1/chat/completions` endpoint for the existing Java CLI. It does not
perform indexing, retrieval, embeddings, or citation validation. `GET /health`
reports process availability only; it does not prove that inference or token
configuration is working. There is no embeddings endpoint.

The CLI model name `explainit-beta` maps server-side to
[`@cf/meta/llama-3.3-70b-instruct-fp8-fast`](https://developers.cloudflare.com/workers-ai/models/llama-3.3-70b-instruct-fp8-fast/).
Cloudflare lists this model and documents
[JSON mode](https://developers.cloudflare.com/workers-ai/features/json-mode/);
availability in a particular account and actual inference have not been tested.
The alias is necessary because the Java client's model-name validation does not
accept the `@` prefix. Only non-streaming JSON-object chat requests with
temperature zero are supported. Requests are limited to 16,384 bytes, 6,000
prompt bytes including message overhead, and 768 output tokens.

## Security and limits

Generate a separate high-entropy beta token for each user. The Worker accepts
only tokens whose SHA-256 hashes appear in the `BETA_TOKEN_HASHES` Worker secret:
a JSON array of lowercase 64-character hexadecimal hashes, up to 256 entries.
The raw beta tokens and Cloudflare credentials must never be committed or added
to frontend code. Removing a hash from that secret revokes that token once the
updated Worker version has propagated; requests already in flight can finish.
This allowlist is not a user account system and has no automatic expiry.

One SQLite-backed Durable Object atomically enforces fixed-window limits:
10 requests per token per minute, 100 per token per UTC day, and 500 total per
UTC day. Limits count accepted inference attempts, including failed inference,
and return HTTP 429 with `Retry-After`. Counters do not include invalid requests.
These limits are not a guarantee of Cloudflare spending or abuse protection:
configure account billing alerts and Cloudflare WAF/rate limits for unauthenticated
traffic. The single global object can limit throughput. Development and
production use separate Worker environments and quota state.

The Java CLI defaults to local mode. When cloud or auto mode selects this
service, the CLI previews the exact request and requires terminal approval
before sending it. The Worker authenticates the token but cannot independently
prove that a client displayed a consent prompt; protect beta tokens and do not
use a different client to bypass this safeguard. Review every preview for
secrets: automatic detection is incomplete. Cloudflare receives the approved
question, conversation context, selected source snippets and paths, and model
options. Check the provider's current data handling and pricing before use.
No inference bodies, tokens, or provider errors are intentionally logged by
this Worker; account-level observability settings are controlled separately.

## Windows CMD: setup and deployment

These are manual steps. Nothing here creates an account, deploys, publishes, or
makes a paid inference request automatically. Use a Cloudflare account with
Workers, Workers AI, and SQLite Durable Objects available, and Node.js 20+.
Worker and Workers AI usage may incur charges.

1. From CMD, install and validate the Worker:

   ```cmd
   cd /d C:\Users\Afraa\Downloads\Explain-It\cloud\worker
   npm ci
   npm test
   npm run typecheck
   set WRANGLER_SEND_METRICS=false
   npx wrangler deploy --dry-run --env production
   ```

2. Authenticate as the account operator with `npx wrangler login`. Create a
   strong token and hash locally:

   ```cmd
   node -e "const c=require('node:crypto');const t=c.randomBytes(32).toString('base64url');console.log('TOKEN: '+t);console.log('SHA256: '+c.createHash('sha256').update(t).digest('hex'))"
   ```

   This prints the token to the terminal. Use a private terminal, store the
   token securely, share it only with the intended beta user, and do not record
   it in logs. Repeat for each user. Keep a secure operator-maintained list of
   hashes: Cloudflare secrets cannot be read back.

3. If browser clients are explicitly authorized later, replace production
   `ALLOWED_ORIGIN` in `wrangler.jsonc` with their **exact HTTPS origin**, with
   no path or trailing slash. Leave it empty for CLI-only access. The default
   development origin is `http://localhost:5173`. Requests with another
   `Origin` are rejected; originless CLI requests remain allowed. CORS is not
   authentication.

4. Configure the production secret interactively. Enter a JSON array containing
   the generated hashes, for example `["<64-hex-hash>"]`; use actual hashes,
   not the placeholder:

   ```cmd
   npx wrangler secret put BETA_TOKEN_HASHES --env production
   npx wrangler deploy --env production
   ```

   Wrangler reports the assigned HTTPS URL. No production hostname is assumed.
   To revoke a token, run the secret command again with the complete remaining
   hash array, deploy the updated configuration as directed by Wrangler, and
   verify that token now receives HTTP 401. Use `[]` to revoke all tokens.
   Never remove the Durable Object binding to reset quotas.

5. Test the returned HTTPS URL, substituting the real Worker hostname:

   ```cmd
   curl.exe https://YOUR_WORKER_HOST/health
   ```

   A healthy response alone is not an inference test. To test the full flow,
   configure the existing Java CLI in a private CMD session:

   ```cmd
   set EXPLAINIT_AI_PROVIDER=cloud
   set EXPLAINIT_CLOUD_BASE_URL=https://YOUR_WORKER_HOST/v1/
   set EXPLAINIT_CLOUD_MODEL=explainit-beta
   set /p EXPLAINIT_CLOUD_API_KEY=Enter beta token:
   explainit ask "How does this project work?"
   ```

   `set /p` echoes input; use a trusted terminal. Use an already indexed project
   and approve only after checking the exact preview. This test invokes Workers
   AI and may incur charges. Clear the token afterwards with
   `set EXPLAINIT_CLOUD_API_KEY=`. In `auto` mode, the existing CLI may instead
   fall back to local Ollama on transient failures; the answer identifies its
   provider.

For local development, create the ignored `cloud\worker\.dev.vars` with
`BETA_TOKEN_HASHES='["<development-hash>"]'`, using a separate synthetic token,
then run `npm run dev`. Wrangler's Workers AI binding may contact Cloudflare and
incur charges when inference is invoked, even during development. The normal
tests mock inference and use a local Workers runtime; they do not call Workers AI.

See the [Cloudflare Worker configuration](https://developers.cloudflare.com/workers/wrangler/configuration/)
and [secret management](https://developers.cloudflare.com/workers/configuration/secrets/)
documentation for account-specific requirements.
