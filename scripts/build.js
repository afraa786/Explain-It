'use strict';

const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const { assertVersionMatches } = require('./version');

const root = path.resolve(__dirname, '..');
const server = path.join(root, 'server');
assertVersionMatches(
  fs.readFileSync(path.join(server, 'pom.xml'), 'utf8'),
  JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'))
);
const args = ['clean', 'package', 'dependency:copy-dependencies', '-DskipTests',
  '-DincludeScope=runtime', '-DexcludeArtifactIds=spring-boot-devtools,lombok',
  '-DoutputDirectory=target/npm-lib'];
const wrapper = path.join(server, process.platform === 'win32' ? 'mvnw.cmd' : 'mvnw');
const command = process.platform === 'win32'
  ? (process.env.ComSpec || 'cmd.exe') : 'sh';
const commandArgs = process.platform === 'win32'
  ? ['/d', '/s', '/c', `call mvnw.cmd ${args.join(' ')}`] : [wrapper, ...args];
const result = spawnSync(command, commandArgs, {
  cwd: server, stdio: 'inherit', windowsVerbatimArguments: process.platform === 'win32'
});
if (result.error || result.status !== 0) {
  console.error(`Java distribution build failed${result.error ? `: ${result.error.message}` : '.'}`);
  process.exit(result.status || 1);
}

const output = path.join(root, 'dist');
const marker = path.join(output, '.explainit-build-output');
const java = path.join(output, 'java');
if (fs.existsSync(java) && !fs.existsSync(marker)) {
  throw new Error('Refusing to overwrite dist/java without an Explain-It build marker.');
}
fs.mkdirSync(output, { recursive: true });
fs.writeFileSync(marker, 'Generated Explain-It distribution files.\n');
fs.rmSync(java, { recursive: true, force: true });
fs.mkdirSync(java, { recursive: true });
const jars = fs.readdirSync(path.join(server, 'target'))
  .filter((name) => name.endsWith('-cli.jar'));
if (jars.length !== 1) throw new Error('Expected exactly one Maven CLI JAR.');
fs.copyFileSync(path.join(server, 'target', jars[0]), path.join(java, 'explainit-cli.jar'));
fs.cpSync(path.join(server, 'target', 'npm-lib'), path.join(java, 'lib'), { recursive: true });
console.log('Java CLI and runtime dependencies staged in dist/java.');
