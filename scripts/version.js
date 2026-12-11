'use strict';

const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');

function projectVersion(pom) {
  const match = pom.match(/<artifactId>\s*demo\s*<\/artifactId>\s*<version>\s*([^<\s]+)\s*<\/version>/);
  if (!match) throw new Error('Cannot find the project version in server/pom.xml.');
  return match[1];
}

function assertVersionMatches(pom, manifest) {
  const version = projectVersion(pom);
  if (manifest.version !== version) {
    throw new Error(`npm version ${manifest.version} does not match Maven version ${version}; run npm run sync-version.`);
  }
}

if (require.main === module) {
  const packagePath = path.join(root, 'package.json');
  const manifest = JSON.parse(fs.readFileSync(packagePath, 'utf8'));
  manifest.version = projectVersion(fs.readFileSync(path.join(root, 'server', 'pom.xml'), 'utf8'));
  fs.writeFileSync(packagePath, `${JSON.stringify(manifest, null, 2)}\n`);
  console.log(`Synchronized npm version to ${manifest.version}.`);
}

module.exports = { projectVersion, assertVersionMatches };
