// Tiny JSON helper for the e2e shell scripts (no jq on the machine). Never prints anything it was not asked for.
//   jsonx.mjs get <dotted.path> [file]      value at the path from stdin (or the file); strings raw, others as JSON; exit 1 if absent
//   jsonx.mjs obj key=value ...             JSON object; a value starting with "@" is read from that environment variable
//                                           (so a secret never appears in argv); dotted keys build nested objects
//   jsonx.mjs session <file>                writes the e2e session file (mode 600) from the E2E_* environment variables
import { readFileSync, writeFileSync, chmodSync } from 'node:fs';

const [, , cmd, ...args] = process.argv;

const readInput = (file) => readFileSync(file ?? 0, 'utf8');

if (cmd === 'get') {
  const [path, file] = args;
  let value;
  try {
    value = JSON.parse(readInput(file));
  } catch {
    process.exit(1);
  }
  for (const part of path.split('.')) {
    if (value === null || value === undefined || typeof value !== 'object') process.exit(1);
    value = value[part];
  }
  if (value === undefined || value === null) process.exit(1);
  process.stdout.write(typeof value === 'string' ? value : JSON.stringify(value));
} else if (cmd === 'obj') {
  const out = {};
  for (const arg of args) {
    const eq = arg.indexOf('=');
    const key = arg.slice(0, eq);
    let value = arg.slice(eq + 1);
    if (value.startsWith('@')) {
      value = process.env[value.slice(1)];
      if (value === undefined) {
        process.stderr.write('jsonx: a referenced environment variable is not set\n');
        process.exit(2);
      }
    }
    const parts = key.split('.');
    let target = out;
    for (const p of parts.slice(0, -1)) target = target[p] ??= {};
    target[parts.at(-1)] = value;
  }
  process.stdout.write(JSON.stringify(out));
} else if (cmd === 'session') {
  const [file] = args;
  const env = process.env;
  for (const k of ['E2E_SECRET_KEY', 'E2E_PUBLIC_KEY', 'E2E_TENANT', 'E2E_API_BASE']) {
    if (!env[k]) {
      process.stderr.write('jsonx: missing session value\n');
      process.exit(2);
    }
  }
  writeFileSync(file, JSON.stringify({ secretKey: env.E2E_SECRET_KEY, publicKey: env.E2E_PUBLIC_KEY, tenantPublicId: env.E2E_TENANT, apiBase: env.E2E_API_BASE }), { mode: 0o600 });
  chmodSync(file, 0o600);
} else {
  process.stderr.write('usage: jsonx.mjs get|obj|session ...\n');
  process.exit(2);
}
