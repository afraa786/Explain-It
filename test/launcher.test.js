'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const { run } = require('../bin/explainit');
const { projectVersion, assertVersionMatches } = require('../scripts/version');
const manifest = require('../package.json');

function harness(results, env = {}) {
  const calls = [];
  const errors = [];
  const spawn = (command, args, options) => {
    calls.push({ command, args, options });
    return results.shift();
  };
  return { calls, errors, invoke: (args) => run(args, {
    spawn, env, exists: () => true, error: (message) => errors.push(message)
  }) };
}

const valid = () => ({ status: 0, stderr: 'openjdk version "21.0.5" 2024-10-15', stdout: '' });

test('forwards arguments without changing the user working directory', () => {
  for (const args of [[], ['doctor'], ['index', 'a path'], ['ask', 'How does it work?'],
    ['scan', 'a path'], ['projects'], ['profile'], ['--help']]) {
    const h = harness([valid(), { status: 0 }]);
    assert.equal(h.invoke(args), 0);
    assert.deepEqual(h.calls[1].args.slice(4), args);
    assert.equal(h.calls[1].args[0], `-Dexplainit.cache.directory=${path.join(process.cwd(), '.explainit')}`);
    assert.equal(h.calls[1].options.cwd, undefined);
    assert.equal(h.calls[1].options.stdio, 'inherit');
  }
});

test('uses JAVA_HOME when provided and supports the version command', () => {
  const h = harness([valid(), { status: 0 }], { JAVA_HOME: path.join('jdk', 'with spaces') });
  assert.equal(h.invoke(['version']), 0);
  assert.equal(h.calls[0].command, path.join('jdk', 'with spaces', 'bin', process.platform === 'win32' ? 'java.exe' : 'java'));
  assert.deepEqual(h.calls[1].args.slice(4), ['--version']);
});

test('rejects missing, old, unrecognizable or timed-out Java', () => {
  const checks = [
    { error: Object.assign(new Error('not found'), { code: 'ENOENT' }), status: null },
    { status: 0, stderr: 'java version "1.8.0_402"' },
    { status: 0, stderr: 'unexpected output' },
    { error: Object.assign(new Error('timed out'), { code: 'ETIMEDOUT' }), status: null }
  ];
  for (const result of checks) {
    const h = harness([result]);
    assert.equal(h.invoke([]), 1);
    assert.equal(h.calls.length, 1);
    assert.match(h.errors.join(' '), /Java 17 or newer/);
  }
});

test('doctor prints a pass/fail line with the fix when Java is missing or old', () => {
  for (const result of [{ error: Object.assign(new Error('x'), { code: 'ENOENT' }), status: null },
    { status: 0, stderr: 'java version "1.8.0_402"' }]) {
    const h = harness([result]);
    assert.equal(h.invoke(['doctor']), 1);
    assert.match(h.errors.join('\n'), /\[FAIL\] Java 17\+\n\s+Fix: .*adoptium/);
  }
});

test('postinstall only prints a one-line reminder and succeeds', () => {
  assert.doesNotMatch(manifest.scripts.postinstall, /http|curl|fetch|spawn|exec|require|pull|ollama/);
  const result = spawnSync(manifest.scripts.postinstall, { shell: true, encoding: 'utf8' });
  assert.equal(result.status, 0);
  assert.equal(result.stdout.trim(),
    'Run explainit doctor to check your setup; run explainit setup for optional extras');
});

test('reports missing bundled files and propagates Java failure', () => {
  const messages = [];
  assert.equal(run([], {
    spawn: () => valid(), env: {}, exists: () => false, error: (value) => messages.push(value)
  }), 1);
  assert.match(messages[0], /Reinstall/);
  const h = harness([valid(), { status: 7 }]);
  assert.equal(h.invoke(['doctor']), 7);
  const failure = harness([valid(), { error: new Error('launch failed'), status: null }]);
  assert.equal(failure.invoke([]), 1);
  assert.match(failure.errors[0], /launch failed/);
});

test('executable reports an invalid JAVA_HOME in a separate process', () => {
  const result = spawnSync(process.execPath, [path.join(__dirname, '..', 'bin', 'explainit.js'), '--help'], {
    env: { ...process.env, JAVA_HOME: path.join(__dirname, 'missing-jdk') }, encoding: 'utf8'
  });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /Java 17 or newer/);
  assert.match(result.stderr, /JAVA_HOME takes precedence over PATH/);
  if (process.platform === 'win32') {
    assert.match(result.stderr, /Remove-Item Env:\\JAVA_HOME/);
    assert.match(result.stderr, /set "JAVA_HOME="/);
  }
});

test('scoped package keeps the executable and Maven controls its version', () => {
  const pom = fs.readFileSync(path.join(__dirname, '..', 'server', 'pom.xml'), 'utf8');
  assert.equal(manifest.name, '@appu_chippo/explainit');
  assert.equal(manifest.bin.explainit, 'bin/explainit.js');
  assert.equal(projectVersion(pom), manifest.version);
  assert.doesNotThrow(() => assertVersionMatches(pom, manifest));
  assert.throws(() => assertVersionMatches(pom, { version: '99.0.0' }), /npm run sync-version/);
  assert.throws(() => projectVersion('<project/>'), /Cannot find the project version/);
});
