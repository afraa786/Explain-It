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
    if (args[0] !== 'doctor') return;
    error('[FAIL] Java 17+');
    error('  Fix: install Java 17 or newer from https://adoptium.net/ then run: explainit doctor');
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

if (require.main === module) process.exitCode = run(process.argv.slice(2));
module.exports = { run };
