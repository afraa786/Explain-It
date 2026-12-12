#!/usr/bin/env node
'use strict';

const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');

function run(args, options = {}) {
  const spawn = options.spawn || spawnSync;
  const env = options.env || process.env;
  const error = options.error || ((message) => console.error(message));
  const platform = options.platform || process.platform;
  const root = path.resolve(__dirname, '..');
  const java = env.JAVA_HOME
    ? path.join(env.JAVA_HOME, 'bin', platform === 'win32' ? 'java.exe' : 'java')
    : 'java';
  const javaHomeHelp = () => {
    if (!env.JAVA_HOME) return;
    error('JAVA_HOME takes precedence over PATH. Fix it to point to a Java 17+ installation directory, or unset it.');
    if (platform === 'win32') {
      error('Windows PowerShell: $env:JAVA_HOME = "C:\\path\\to\\jdk" or Remove-Item Env:\\JAVA_HOME');
      error('Windows CMD: set "JAVA_HOME=C:\\path\\to\\jdk" or set "JAVA_HOME="');
    }
  };
  const doctorFailure = () => {
    if (args[0] !== 'doctor' && args[0] !== 'setup') return;
    error('[FAIL] Java 17+');
    error(`  Fix: install Java 17 or newer from https://adoptium.net/ then run: explainit ${args[0]}`);
  };
  const version = spawn(java, ['-version'], {
    encoding: 'utf8',
    timeout: 10000,
    windowsHide: true
  });
  if (version.error || version.status !== 0) {
    error('Explain-It could not run Java. Install Java 17 or newer and set JAVA_HOME or add java to PATH: https://adoptium.net/');
    if (version.error && version.error.code !== 'ENOENT') error(`Java check failed: ${version.error.message}`);
    javaHomeHelp();
    doctorFailure();
    return 1;
  }
  const match = `${version.stderr || ''}\n${version.stdout || ''}`.match(/version\s+"(?:1\.)?(\d+)/i);
  if (!match || Number(match[1]) < 17) {
    error('Explain-It requires Java 17 or newer. Install a supported JDK or JRE and update JAVA_HOME or PATH: https://adoptium.net/');
    javaHomeHelp();
    doctorFailure();
    return 1;
  }
  const jar = path.join(root, 'dist', 'java', 'explainit-cli.jar');
  const lib = path.join(root, 'dist', 'java', 'lib');
  if (!(options.exists || fs.existsSync)(jar) || !(options.exists || fs.existsSync)(lib)) {
    error('Explain-It Java files are missing. Reinstall the packaged CLI; developers should run npm run build.');
    return 1;
  }
  const forwarded = args.length === 1 && args[0] === 'version' ? ['--version'] : args;
  const classpath = `${jar}${path.delimiter}${path.join(lib, '*')}`;
  const cacheDirectory = path.join(process.cwd(), '.explainit');
  const result = spawn(java, [`-Dexplainit.cache.directory=${cacheDirectory}`,
    '-cp', classpath, 'io.explainit.cli.ExplainItCli', ...forwarded], {
    stdio: 'inherit',
    windowsHide: false
  });
  if (result.error) {
    error(`Explain-It could not start Java: ${result.error.message}`);
    return 1;
  }
  if (result.signal) {
    error(`Explain-It terminated by ${result.signal}.`);
    return 1;
  }
  return result.status === null ? 1 : result.status;
}

/** The menu needs a person at a terminal; pipes, redirects and CI keep the plain behavior. */
function wantsMenu(args, input, output, env) {
  return args.length === 0 && Boolean(input.isTTY && output.isTTY) && !env.CI;
}

async function main(args, options = {}) {
  const input = options.input || process.stdin;
  const output = options.output || process.stdout;
  const env = options.env || process.env;
  const execute = options.execute || run;
  // "repl" keeps the single-project mode reachable now that plain "explainit" shows the menu.
  if (args.length === 1 && args[0] === 'repl') return execute([]);
  if (!wantsMenu(args, input, output, env)) return execute(args);
  const menu = options.menu || require('./menu');
  const code = await menu.runMenu({
    choose: (items) => menu.select(items, input, output),
    prompt: (question) => menu.ask(question, input, output),
    print: (line) => output.write(`${line}\n`),
    execute: (command) => {
      // Ctrl+C stops the running command, not the menu.
      const ignore = () => {};
      process.on('SIGINT', ignore);
      try { return execute(command); } finally { setImmediate(() => process.removeListener('SIGINT', ignore)); }
    }
  });
  // An open stdin handle would keep Node running after Quit.
  if (input.destroy) input.destroy();
  return code;
}

if (require.main === module) {
  main(process.argv.slice(2)).then((code) => { process.exitCode = code; });
}
module.exports = { main, run, wantsMenu };
