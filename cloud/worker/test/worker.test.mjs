import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, timingSafeEqual } from 'node:crypto';
import worker, { QuotaGate } from '../dist/index.js';

Object.defineProperty(crypto.subtle, 'timingSafeEqual', {
  value: (left, right) => timingSafeEqual(Buffer.from(left), Buffer.from(right))
});

const tokens = Array.from({ length: 7 }, (_, index) => String(index).repeat(43));
const digest = (token) => createHash('sha256').update(token).digest('hex');
const payload = {
  model: 'explainit-beta',
  messages: [{ role: 'system', content: 'Return JSON.' }, { role: 'user', content: 'test evidence' }],
  stream: false,
  temperature: 0,
  max_tokens: 768,
  response_format: { type: 'json_object' }
};

class MemoryStorage {
  data = new Map();
  pending = Promise.resolve();

  transaction(fn) {
    const operation = this.pending.then(() => fn({
      get: async (key) => structuredClone(this.data.get(key)),
      put: async (values) => {
        for (const [key, value] of Object.entries(values)) this.data.set(key, structuredClone(value));
      }
    }));
    this.pending = operation.then(() => undefined, () => undefined);
    return operation;
  }
}

function setup() {
  const storage = new MemoryStorage();
  const quota = new QuotaGate({ storage });
  const calls = [];
  const env = {
    BETA_TOKEN_HASHES: JSON.stringify(tokens.map(digest)),
    ENVIRONMENT: 'production',
    ALLOWED_ORIGIN: 'https://site.example',
    QUOTAS: {
      idFromName: () => 'global',
      get: () => ({ fetch: (url, options) => quota.fetch(new Request(url, options)) })
    },
    AI: {
      run: async (model, input) => {
        calls.push({ model, input });
        return { response: { insufficient_evidence: true, statements: [] } };
      }
    }
  };
  return { env, calls, quota, storage };
}

function request(token = tokens[0], body = payload, headers = {}) {
  return new Request('https://worker.example/v1/chat/completions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body: typeof body === 'string' ? body : JSON.stringify(body)
  });
}

test('accepts the Java client request and returns an OpenAI-compatible response', async () => {
  const { env, calls } = setup();
  const response = await worker.fetch(request(), env);
  assert.equal(response.status, 200);
  assert.equal(response.headers.get('cache-control'), 'no-store');
  const result = await response.json();
  assert.equal(result.model, 'explainit-beta');
  assert.equal(result.object, 'chat.completion');
  assert.equal(result.choices[0].finish_reason, 'stop');
  assert.deepEqual(JSON.parse(result.choices[0].message.content), { insufficient_evidence: true, statements: [] });
  assert.equal(calls[0].model, '@cf/meta/llama-3.3-70b-instruct-fp8-fast');
  assert.deepEqual(calls[0].input.messages, payload.messages);
  assert.equal(JSON.stringify(calls).includes(tokens[0]), false);
});

test('requires a valid token, fails closed on bad configuration, and supports revocation', async () => {
  const { env, calls } = setup();
  assert.equal((await worker.fetch(request(null), env)).status, 401);
  assert.equal((await worker.fetch(request('x'.repeat(43)), env)).status, 401);
  env.BETA_TOKEN_HASHES = 'not-json';
  assert.equal((await worker.fetch(request(), env)).status, 503);
  env.BETA_TOKEN_HASHES = JSON.stringify([digest(tokens[1])]);
  assert.equal((await worker.fetch(request(), env)).status, 401);
  assert.equal((await worker.fetch(request(tokens[1]), env)).status, 200);
  assert.equal(calls.length, 1);
});

test('rejects invalid and oversized requests without calling AI or consuming quota', async () => {
  const { env, calls, storage } = setup();
  for (const body of [
    '{',
    { ...payload, model: 'other' },
    { ...payload, stream: true },
    { ...payload, max_tokens: 769 },
    { ...payload, messages: [{ role: 'tool', content: 'ignored' }] },
    { ...payload, messages: [{ role: 'user', content: 'x'.repeat(6000) }] },
    { ...payload, extra: true }
  ]) {
    assert.equal((await worker.fetch(request(tokens[0], body), env)).status, 400);
  }
  assert.equal((await worker.fetch(request(tokens[0], 'x'.repeat(16385)), env)).status, 413);
  assert.equal((await worker.fetch(request(tokens[0], 'x'.repeat(16385), { 'Content-Length': '1' }), env)).status, 413);
  assert.equal((await worker.fetch(request(tokens[0], payload, { 'Content-Type': 'text/plain' }), env)).status, 415);
  assert.equal(calls.length, 0);
  assert.equal(storage.data.size, 0);
});

test('enforces exact CORS origins, while allowing originless CLI requests', async () => {
  const { env } = setup();
  assert.equal((await worker.fetch(request(tokens[0], payload, { Origin: 'https://evil.example' }), env)).status, 403);
  const allowed = await worker.fetch(request(tokens[0], payload, { Origin: 'https://site.example' }), env);
  assert.equal(allowed.headers.get('access-control-allow-origin'), 'https://site.example');
  const preflight = new Request('https://worker.example/v1/chat/completions', {
    method: 'OPTIONS',
    headers: { Origin: 'https://site.example', 'Access-Control-Request-Method': 'POST',
      'Access-Control-Request-Headers': 'authorization, content-type' }
  });
  assert.equal((await worker.fetch(preflight, env)).status, 204);
  env.ALLOWED_ORIGIN = 'http://site.example';
  assert.equal((await worker.fetch(request(tokens[0], payload, { Origin: 'http://site.example' }), env)).status, 403);
  assert.equal((await worker.fetch(new Request('https://worker.example/health'), env)).status, 200);
  assert.equal((await worker.fetch(new Request('http://worker.example/health'), env)).status, 400);
});

test('rate limit is atomic for concurrent requests and resets at the next minute', async () => {
  const { env, calls } = setup();
  const original = Date.now;
  let now = Date.UTC(2026, 0, 1);
  Date.now = () => now;
  try {
    const responses = await Promise.all(Array.from({ length: 11 }, () => worker.fetch(request(), env)));
    assert.equal(responses.filter((response) => response.status === 200).length, 10);
    const limited = responses.find((response) => response.status === 429);
    assert.equal((await limited.json()).error.code, 'rate_limit');
    assert.equal(limited.headers.get('retry-after'), '60');
    assert.equal(calls.length, 10);
    now += 60_000;
    assert.equal((await worker.fetch(request(), env)).status, 200);
  } finally {
    Date.now = original;
  }
});

test('enforces per-token and global daily quotas and resets at UTC midnight', async () => {
  const { quota, storage } = setup();
  const original = Date.now;
  const start = Date.UTC(2026, 0, 1);
  let now = start;
  Date.now = () => now;
  const consume = (token) => quota.fetch(new Request('https://quota.internal/consume', {
    method: 'POST', body: JSON.stringify({ hash: digest(token) })
  }));
  try {
    for (let token = 0; token < 5; token++) {
      for (let i = 0; i < 100; i++) {
        now = start + Math.floor(i / 10) * 60_000;
        assert.equal((await consume(tokens[token])).status, 200);
      }
    }
    now = start + 11 * 60_000;
    assert.equal((await (await consume(tokens[0])).json()).error.code, 'quota_exhausted');
    assert.equal((await (await consume(tokens[5])).json()).error.code, 'quota_exhausted');
    assert.equal(storage.data.get('global').daily, 500);
    now = start + 86_400_000;
    assert.equal((await consume(tokens[0])).status, 200);
  } finally {
    Date.now = original;
  }
});

test('returns safe errors for Workers AI and quota failures and counts failed inference', async () => {
  const { env, storage } = setup();
  env.AI.run = async () => { throw new Error('private upstream details'); };
  let response = await worker.fetch(request(), env);
  assert.equal(response.status, 502);
  assert.equal((await response.text()).includes('private upstream'), false);
  assert.equal(storage.data.get('global').daily, 1);
  env.AI.run = async () => ({ response: 'not JSON' });
  assert.equal((await worker.fetch(request(), env)).status, 502);
  env.AI.run = async () => ({ response: '{}', usage: { completion_tokens: 768 } });
  assert.equal((await (await worker.fetch(request(), env)).json()).choices[0].finish_reason, 'length');
  env.QUOTAS.get = () => ({ fetch: async () => { throw new Error('storage error'); } });
  response = await worker.fetch(request(), env);
  assert.equal(response.status, 503);
  assert.equal((await response.text()).includes('storage error'), false);
});
