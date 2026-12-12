'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { EventEmitter } = require('node:events');
const path = require('node:path');
const { main, wantsMenu } = require('../bin/explainit');
const { ITEMS, runMenu, select } = require('../bin/menu');

function terminal() {
  const input = Object.assign(new EventEmitter(), {
    isTTY: true, raw: false,
    setRawMode(value) { this.raw = value; },
    resume() {}, pause() {}
  });
  const output = { isTTY: true, text: '', write(chunk) { this.text += chunk; return true; } };
  return { input, output };
}

async function choose(...keys) {
  const { input, output } = terminal();
  const chosen = select(ITEMS, input, output);
  assert.equal(input.raw, true);
  for (const key of keys) input.emit('keypress', '', typeof key === 'string' ? { name: key } : key);
  const id = await chosen;
  assert.equal(input.raw, false);
  assert.equal(input.listenerCount('keypress'), 0);
  return id;
}

test('arrow keys move, wrap around, and Enter selects', async () => {
  assert.equal(await choose('return'), 'scan');
  assert.equal(await choose('down', 'down', 'return'), 'chat');
  assert.equal(await choose('up', 'return'), 'quit');
  assert.equal(await choose('up', 'down', 'x', 'down', 'return'), 'index');
  assert.equal(await choose({ name: 'c', ctrl: true }), 'quit');
  assert.equal(await choose('escape'), 'quit');
});

async function session(choices, answers, extra = {}) {
  const commands = [];
  const printed = [];
  const questions = [];
  const cwd = path.resolve('work');
  const code = await runMenu({
    cwd,
    choose: async () => choices.shift() || 'quit',
    prompt: async (question) => { questions.push(question); return answers.shift(); },
    execute: (args) => { commands.push(args); return 0; },
    print: (line) => printed.push(line),
    isDirectory: () => true,
    ...extra
  });
  assert.equal(code, 0);
  return { commands, printed, questions, cwd };
}

test('each option runs its command; an empty path means the current folder', async () => {
  const s = await session(['scan', 'index', 'chat', 'doctor', 'setup', 'help'], ['', 'sub dir', '"quoted"']);
  assert.deepEqual(s.commands, [['scan', s.cwd], ['index', path.join(s.cwd, 'sub dir')],
    ['chat', path.join(s.cwd, 'quoted')], ['doctor'], ['setup'], ['--help']]);
  assert.equal(s.questions.length, 3);
});

test('a bad folder or a cancelled prompt runs nothing', async () => {
  const bad = await session(['scan'], ['nope'], { isDirectory: () => false });
  assert.deepEqual(bad.commands, []);
  assert.match(bad.printed[0], /Not a folder/);
  assert.deepEqual((await session(['scan'], [null])).commands, []);
});

test('chat starts directly: no index question and no index command', async () => {
  const s = await session(['chat'], ['']);
  assert.deepEqual(s.commands, [['chat', s.cwd]]);
  assert.equal(s.questions.length, 1);
});

test('the menu appears only for no arguments at a real terminal outside CI', async () => {
  const tty = { isTTY: true };
  assert.equal(wantsMenu([], tty, tty, {}), true);
  assert.equal(wantsMenu([], tty, {}, {}), false);
  assert.equal(wantsMenu([], {}, tty, {}), false);
  assert.equal(wantsMenu([], tty, tty, { CI: 'true' }), false);
  assert.equal(wantsMenu(['scan', '.', '--json'], tty, tty, {}), false);

  const commands = [];
  const execute = (args) => { commands.push(args); return 7; };
  const menu = { runMenu: () => assert.fail('menu must not open') };
  assert.equal(await main([], { input: {}, output: {}, env: {}, execute, menu }), 7);
  assert.equal(await main(['doctor'], { input: tty, output: tty, env: {}, execute, menu }), 7);
  assert.equal(await main(['repl'], { input: tty, output: tty, env: {}, execute, menu }), 7);
  assert.deepEqual(commands, [[], ['doctor'], []]);
});
