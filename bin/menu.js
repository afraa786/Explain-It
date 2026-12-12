'use strict';

const fs = require('node:fs');
const path = require('node:path');
const readline = require('node:readline');

const ITEMS = [
  { id: 'scan', label: 'Scan a projects folder' },
  { id: 'index', label: 'Index a projects folder' },
  { id: 'chat', label: 'Chat about my projects' },
  { id: 'doctor', label: 'Check setup (doctor)' },
  { id: 'help', label: 'Help' },
  { id: 'quit', label: 'Quit' }
];

// Mirrors ProjectRootFinder, so "indexed" means an index that chat will actually find.
const MARKERS = new Set(['pom.xml', 'build.gradle', 'build.gradle.kts', 'package.json', 'requirements.txt',
  'pyproject.toml', 'setup.py', 'go.mod', 'cargo.toml', 'composer.json', 'gemfile']);
const SKIPPED = new Set(['node_modules', 'target', 'dist', 'build', 'out', 'venv', 'env', '__pycache__',
  'coverage', 'vendor', 'pods', 'bin', 'obj', 'appdata']);

function isIndexed(folder, depth = 0) {
  let entries;
  try { entries = fs.readdirSync(folder, { withFileTypes: true }); } catch { return false; }
  const project = entries.some((entry) => {
    const name = entry.name.toLowerCase();
    return entry.isFile() && (MARKERS.has(name) || name.endsWith('.csproj') || name.endsWith('.sln'));
  });
  if (project) return fs.existsSync(path.join(folder, '.explainit', 'code-index.sqlite'));
  return depth < 4 && entries.some((entry) => entry.isDirectory() && !entry.name.startsWith('.')
    && !SKIPPED.has(entry.name.toLowerCase()) && isIndexed(path.join(folder, entry.name), depth + 1));
}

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

async function runMenu({ choose, prompt, execute, print, cwd = process.cwd(), indexed = isIndexed,
  isDirectory = (folder) => fs.existsSync(folder) && fs.statSync(folder).isDirectory() }) {
  for (;;) {
    const choice = await choose(ITEMS);
    if (choice === 'quit') return 0;
    if (choice === 'doctor') { execute(['doctor']); continue; }
    if (choice === 'help') { execute(['--help']); continue; }

    const answer = await prompt(`Folder path [${cwd}]: `);
    if (answer === null) continue;
    // Windows "Copy as path" and drag-and-drop add quotes.
    const folder = path.resolve(cwd, answer.trim().replace(/^"(.*)"$/, '$1') || '.');
    if (!isDirectory(folder)) { print(`Not a folder: ${folder}`); continue; }

    if (choice === 'chat' && !indexed(folder)) {
      const reply = await prompt('This folder is not indexed. Index it now? [Y/n]: ');
      if (reply === null || !['', 'y', 'yes'].includes(reply.trim().toLowerCase())) continue;
      execute(['index', folder]);
      if (!indexed(folder)) { print('No usable index was created, so chat was not started.'); continue; }
    }
    execute([choice, folder]);
  }
}

module.exports = { ITEMS, ask, isIndexed, runMenu, select };
