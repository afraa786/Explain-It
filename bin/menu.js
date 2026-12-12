'use strict';

const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');

const ITEMS = [
  { id: 'scan', label: 'Scan a projects folder' },
  { id: 'index', label: 'Index a projects folder' },
  { id: 'chat', label: 'Chat about my projects' },
  { id: 'doctor', label: 'Check setup (doctor)' },
  { id: 'setup', label: 'Set up optional models' },
  { id: 'help', label: 'Help' },
  { id: 'quit', label: 'Quit' }
];

/** Arrow-key selection. Resolves with the chosen id; Ctrl+C or Escape resolve with "quit". */
function select(items, input, output) {
  return new Promise((resolve) => {
    let active = 0;
    const draw = () => output.write(items
      .map((item, i) => (i === active ? `\x1b[36m> ${item.label}\x1b[0m` : `  ${item.label}`))
      .join('\n') + '\n');
    const finish = (id) => {
      input.removeListener('keypress', onKey);
      input.setRawMode(false);
      input.pause();
      resolve(id);
    };
    const onKey = (_text, key = {}) => {
      if ((key.ctrl && key.name === 'c') || key.name === 'escape') return finish('quit');
      if (key.name === 'return' || key.name === 'enter') return finish(items[active].id);
      if (key.name !== 'up' && key.name !== 'down') return undefined;
      active = (active + (key.name === 'up' ? items.length - 1 : 1)) % items.length;
      readline.moveCursor(output, 0, -items.length);
      readline.clearScreenDown(output);
      return draw();
    };
    output.write('\nExplain-It (up/down to move, Enter to select)\n');
    readline.emitKeypressEvents(input);
    input.setRawMode(true);
    input.on('keypress', onKey);
    input.resume();
    draw();
  });
}

/** One line of input. Resolves with null if the user presses Ctrl+C or closes input. */
function ask(question, input, output) {
  return new Promise((resolve) => {
    const rl = readline.createInterface({ input, output, terminal: true });
    let answer = null;
    rl.on('close', () => { input.pause(); resolve(answer); });
    rl.on('SIGINT', () => { output.write('\n'); rl.close(); });
    rl.question(question, (line) => { answer = line; rl.close(); });
  });
}

async function runMenu({ choose, prompt, execute, print, cwd = process.cwd(),
  isDirectory = (folder) => fs.existsSync(folder) && fs.statSync(folder).isDirectory() }) {
  for (;;) {
    const choice = await choose(ITEMS);
    if (choice === 'quit') return 0;
    if (choice === 'doctor' || choice === 'setup') { execute([choice]); continue; }
    if (choice === 'help') { execute(['--help']); continue; }

    const answer = await prompt(`Folder path [${cwd}]: `);
    if (answer === null) continue;
    // Windows "Copy as path" and drag-and-drop add quotes.
    const folder = path.resolve(cwd, answer.trim().replace(/^"(.*)"$/, '$1') || '.');
    if (!isDirectory(folder)) { print(`Not a folder: ${folder}`); continue; }

    // Chat reads the files themselves; asking for an index first would only add files to the project.
    execute([choice, folder]);
  }
}

module.exports = { ITEMS, ask, runMenu, select };
