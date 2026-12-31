// Node 22 resolves "node --test tools/migrations/" as a directory entry point.
// Discover the same files as CI's tools/migrations/test/*.test.mjs glob.
const { readdirSync } = require('node:fs');
const { join } = require('node:path');

for (const name of readdirSync(join(__dirname, 'test'))) {
  if (name.endsWith('.test.mjs')) require('./test/' + name);
}
