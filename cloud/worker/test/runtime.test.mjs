import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { Miniflare } from 'miniflare';

test('local Workers runtime enforces durable quotas without invoking remote AI', async () => {
  const token = 'z'.repeat(43);
  const hash = createHash('sha256').update(token).digest('hex');
  const runtime = new Miniflare({
    modules: true,
    scriptPath: fileURLToPath(new URL('../dist/index.js', import.meta.url)),
    compatibilityDate: '2025-11-20',
    durableObjects: { QUOTAS: { className: 'QuotaGate', useSQLite: true } },
    bindings: { BETA_TOKEN_HASHES: JSON.stringify([hash]), ENVIRONMENT: 'development' }
  });
  try {
    assert.equal((await runtime.dispatchFetch('http://localhost/health')).status, 200);
    const body = JSON.stringify({
      model: 'explainit-beta', messages: [{ role: 'user', content: 'synthetic input' }],
      stream: false, temperature: 0, max_tokens: 768, response_format: { type: 'json_object' }
    });
    const responses = await Promise.all(Array.from({ length: 25 }, () =>
      runtime.dispatchFetch('http://localhost/v1/chat/completions', {
        method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body
      })));
    assert.ok(responses.filter((response) => response.status === 429).length >= 5);
    assert.ok(responses.some((response) => response.status === 502));
    assert.ok(responses.every((response) => response.status === 429 || response.status === 502));
  } finally {
    await runtime.dispose();
  }
});
