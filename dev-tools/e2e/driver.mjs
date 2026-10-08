// DEV ONLY end-to-end driver. Drives the REAL application (127.0.0.1:8082) with the FAKE Payphone (127.0.0.1:8090),
// using the widget core (createCheckout) with a real HTTP client, an Origin header and a stub window.
// Prints PASS/FAIL per scenario, never a token, key or secret; exits non-zero when any scenario fails.
// Run through dev-tools/e2e/run-e2e.sh (needs the stack up and seeded).
import http from 'node:http';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { execFile } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '../..');
const widgetDir = process.env.KODICIA_WIDGET_DIR ?? path.resolve(repoRoot, '../kodicia-widget');
const { createCheckout } = await import(pathToFileURL(path.join(widgetDir, 'src/core.js')).href);

const ORIGIN = 'http://localhost:8099';
const FAKE = 'http://127.0.0.1:8090';
const COMPOSE = path.join(repoRoot, 'docker-compose.e2e.yml');
const ENV_FILE = path.join(here, '.env.e2e');
const sess = JSON.parse(readFileSync(path.join(here, '.session.json'), 'utf8'));
const API = sess.apiBase;
const SCENARIO_LIMIT_MS = 75_000;

const agent = new http.Agent({ keepAlive: false });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function check(cond, message) {
  if (!cond) throw new Error(message);
}

// --- HTTP (node:http, so the Origin header can be set; loopback only) ---------------------------------------------
function rawRequest(method, urlStr, { headers = {}, body, signal } = {}) {
  const url = new URL(urlStr);
  if (url.hostname !== '127.0.0.1' && url.hostname !== 'localhost') throw new Error('the driver only talks to loopback');
  const h = { ...headers };
  if (body !== undefined) h['Content-Length'] = Buffer.byteLength(body);
  return new Promise((resolve, reject) => {
    const req = http.request(url, { method, headers: h, agent }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        resolve({
          status: res.statusCode,
          text,
          raw: res.headers,
          headers: { get: (n) => { const v = res.headers[n.toLowerCase()]; return v === undefined ? null : Array.isArray(v) ? v.join(', ') : v; } },
          json: async () => JSON.parse(text),
        });
      });
    });
    req.on('error', reject);
    if (signal) {
      const abort = () => req.destroy(new Error('aborted'));
      if (signal.aborted) abort();
      else signal.addEventListener('abort', abort, { once: true });
    }
    if (body !== undefined) req.write(body);
    req.end();
  });
}

/** fetch-compatible function for the widget core, adding the Origin header a browser would send. */
const fetchWithOrigin = (origin) => (url, init = {}) =>
  rawRequest(init.method ?? 'GET', url, { headers: { ...(init.headers ?? {}), Origin: origin }, signal: init.signal });

const jsonOf = (res) => { try { return JSON.parse(res.text); } catch { return null; } };

const merchant = (method, p, body, extra = {}) =>
  rawRequest(method, API + p, {
    headers: { 'X-API-Key': sess.secretKey, Accept: 'application/json', ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}), ...extra },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

const widgetHeaders = (token, key = sess.publicKey, extra = {}) => ({ 'X-Checkout-Token': token, 'X-Public-Key': key, Accept: 'application/json', ...extra });

let counter = 0;
const unique = (p) => `${p}-${Date.now().toString(36)}-${(counter++).toString(36)}`;

async function newSession(prefix, amount = 1.0) {
  const external = unique(prefix);
  const res = await merchant('POST', '/api/v1/merchant/checkout-sessions', { externalId: external, amount, description: 'E2E payment', gatewayCode: 'PAYPHONE' });
  check(res.status === 201, `create session answered HTTP ${res.status}`);
  const body = jsonOf(res);
  check(body && typeof body.token === 'string', 'the session answer has no token');
  return { external, token: body.token };
}

// --- fake Payphone control, database check ------------------------------------------------------------------------
async function fake(method, p) {
  const res = await rawRequest(method, FAKE + p);
  return { status: res.status, body: jsonOf(res) };
}

const refOf = (url) => {
  const m = /^\/e2e-([A-Za-z0-9_-]+)$/.exec(new URL(url).pathname);
  check(m, 'the payment URL does not look like https://payp.page.link/e2e-<ref>');
  return m[1];
};

function psql(sql) {
  return new Promise((resolve, reject) => {
    execFile('docker', ['compose', '-p', 'kodicia-e2e', '-f', COMPOSE, '--env-file', ENV_FILE, 'exec', '-T', 'db', 'psql', '-U', 'kodicia_e2e', '-d', 'kodicia_e2e', '-tA', '-c', sql],
      { timeout: 30_000 }, (err, stdout) => (err ? reject(new Error('the read-only psql check failed')) : resolve(stdout.trim())));
  });
}

// --- widget core harness ------------------------------------------------------------------------------------------
function startCore(token, { publicKey = sess.publicKey, origin = ORIGIN } = {}) {
  const opened = [];
  const windowOpen = (url) => {
    const w = { closed: false, opener: { stub: true }, location: { href: url }, focus() {}, close() { this.closed = true; } };
    opened.push(w);
    return w;
  };
  const t0 = Date.now();
  const co = createCheckout({ apiBase: API, publicKey, token, lang: 'en', fetch: fetchWithOrigin(origin), windowOpen });
  const run = { co, opened, states: [], completed: [], errors: [], t0 };
  co.on('state', (s) => run.states.push({ at: Date.now() - t0, phase: s.phase, status: s.status, position: s.queue ? s.queue.position : null }));
  co.on('completed', (d) => run.completed.push(d.status));
  co.on('error', (d) => run.errors.push(d.code));
  return run;
}

function waitState(run, pred, ms, what) {
  return new Promise((resolve, reject) => {
    const now = run.co.getState();
    if (pred(now)) return resolve(now);
    let off = () => {};
    const timer = setTimeout(() => { off(); reject(new Error(`timeout waiting for ${what} (phase ${run.co.getState().phase})`)); }, ms);
    off = run.co.on('state', (s) => { if (pred(s)) { clearTimeout(timer); off(); resolve(s); } });
  });
}

const isAwaiting = (s) => s.phase === 'awaiting' && s.action && s.action.url;
const isFinal = (s) => s.phase === 'final';

async function payAndAwait(prefix, { limitMs = 25_000 } = {}) {
  const s = await newSession(prefix);
  const run = startCore(s.token);
  await run.co.load();
  check(run.co.getState().phase === 'ready', `the widget did not reach ready (phase ${run.co.getState().phase})`);
  run.pay = run.co.pay();
  const st = await waitState(run, isAwaiting, limitMs, 'the payment link');
  const url = st.action.url;
  check(new URL(url).hostname === 'payp.page.link', 'the link host is not payp.page.link');
  check(run.opened.length === 1 && run.opened[0].location.href === url, 'the stub window was not navigated to the link');
  check(run.opened[0].opener === null, 'the window opener was not cut');
  run.ref = refOf(url);
  run.external = s.external;
  return run;
}

async function transactionOf(external) {
  const res = await merchant('GET', `/api/v1/merchant/transactions?externalId=${encodeURIComponent(external)}`);
  check(res.status === 200, `list transactions answered HTTP ${res.status}`);
  const item = jsonOf(res)?.content?.[0];
  check(item && /^[0-9a-f-]{36}$/.test(item.publicId), 'the transaction was not found');
  return item;
}

async function eventTypes(publicId) {
  const res = await merchant('GET', `/api/v1/merchant/transactions/${publicId}/events`);
  check(res.status === 200, `events answered HTTP ${res.status}`);
  return jsonOf(res).events.map((e) => e.eventType);
}

const orderedIn = (list, ...names) => {
  let last = -1;
  for (const n of names) {
    const i = list.indexOf(n, last + 1);
    if (i < 0) return false;
    last = i;
  }
  return true;
};

// --- platform admin login -----------------------------------------------------------------------------------------
const adminEnv = () => Object.fromEntries(readFileSync(ENV_FILE, 'utf8').split('\n').filter((l) => l.includes('=')).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));

const loginBody = (email, password) => JSON.stringify({ email, password });
const loginRequest = (email, password) => rawRequest('POST', `${API}/api/v1/auth/platform/login`, { headers: { 'Content-Type': 'application/json' }, body: loginBody(email, password) });

/**
 * The harness admin's login. The per-IP login limiter (20 per minute) is shared by every login from this machine, and
 * scenario 8 deliberately empties it, so a login that is answered 429 waits the Retry-After seconds (capped at 70 s) and
 * retries ONCE. That makes an immediate second run of run-e2e.sh pass.
 */
async function adminLogin() {
  const env = adminEnv();
  let res = await loginRequest(env.PLATFORM_ADMIN_EMAIL, env.PLATFORM_ADMIN_PASSWORD);
  if (res.status === 429) {
    const wait = Math.min(70, Math.max(1, Number.parseInt(res.headers.get('retry-after') ?? '5', 10) || 5));
    await sleep(wait * 1000);
    res = await loginRequest(env.PLATFORM_ADMIN_EMAIL, env.PLATFORM_ADMIN_PASSWORD);
  }
  return res;
}

// --- scenarios ----------------------------------------------------------------------------------------------------
const scenarios = [];
// phase 1 = scenarios 1 to 8 (plus the baseline of scenario 9); phase 2 = scenario 9, run by run-e2e.sh AFTER it switched the
// application to a second key. A `part` is a step of a scenario that reports a note when it passes (never a PASS line of its own).
const scenario = (name, fn, extra = false, limitMs = SCENARIO_LIMIT_MS, { phase = 1, part = false } = {}) => scenarios.push({ name, fn, extra, limitMs, phase, part });
const phaseArg = process.argv.indexOf('--phase');
const PHASE = phaseArg >= 0 ? Number(process.argv[phaseArg + 1]) : 1;
check(PHASE === 1 || PHASE === 2, 'usage: driver.mjs [--phase 1|2]');

scenario('1 happy path: pay, link, approve, APPROVED, events, WEBHOOK job', async () => {
  await fake('POST', '/fake/reset');
  const run = await payAndAwait('e2e-happy');
  const links = (await fake('GET', '/fake/links')).body;
  check(links.some((l) => l.ref === run.ref && l.storeId === 'e2e-store'), 'the fake did not receive the tenant credentials (storeId)');
  await sleep(3000);
  check((await fake('POST', `/fake/approve/${run.ref}`)).status === 200, 'the fake did not accept the approval');
  const final = await waitState(run, isFinal, 40_000, 'the final state');
  check(final.status === 'APPROVED', `the widget ended ${final.status}`);
  check(run.completed.join() === 'APPROVED', 'the completed event was not emitted exactly once with APPROVED');
  const tx = await transactionOf(run.external);
  check(tx.status === 'APPROVED', `the merchant API says ${tx.status}`);
  const types = await eventTypes(tx.publicId);
  check(orderedIn(types, 'CREATED', 'LINK_CREATED', 'APPROVED'), `the timeline is ${types.join(' > ')}`);
  const count = await psql(`SELECT count(*) FROM outbox_jobs j JOIN transactions t ON t.id = j.aggregate_id WHERE j.type = 'WEBHOOK' AND t.public_id = '${tx.publicId}'`);
  check(count === '1', `expected 1 WEBHOOK outbox job, found ${count}`);
  const jobStatus = await psql(`SELECT j.status || ' attempts=' || j.attempts FROM outbox_jobs j JOIN transactions t ON t.id = j.aggregate_id WHERE j.type = 'WEBHOOK' AND t.public_id = '${tx.publicId}'`);
  return `timeline ${types.join(' > ')}; WEBHOOK job exists (read-only psql in the db container: ${jobStatus}; the SSRF guard blocks the loopback URL, nothing was sent)`;
});

scenario('2 cancel path ends CANCELED', async () => {
  await fake('POST', '/fake/reset');
  const run = await payAndAwait('e2e-cancel');
  await sleep(1500);
  check((await fake('POST', `/fake/cancel/${run.ref}`)).status === 200, 'the fake did not accept the cancellation');
  const final = await waitState(run, isFinal, 40_000, 'the final state');
  check(final.status === 'CANCELED', `the widget ended ${final.status}`);
  const tx = await transactionOf(run.external);
  check(tx.status === 'CANCELED', `the merchant API says ${tx.status}`);
  const types = await eventTypes(tx.publicId);
  check(orderedIn(types, 'LINK_CREATED', 'CANCELED'), `the timeline is ${types.join(' > ')}`);
  return `timeline ${types.join(' > ')}`;
});

scenario('3 wrong public key and garbage token give the same generic 401; wrong origin 403', async () => {
  const s = await newSession('e2e-auth');
  const get = (headers) => rawRequest('GET', `${API}/api/v1/checkout/session`, { headers });
  const wrongKey = await get(widgetHeaders(s.token, 'kod_pk_WRONGKEYWRONGKEYWRONGKE', { Origin: ORIGIN }));
  const garbage = await get(widgetHeaders('cst_garbagegarbagegarbagegarbage', sess.publicKey, { Origin: ORIGIN }));
  const noKey = await get({ 'X-Checkout-Token': s.token, Accept: 'application/json', Origin: ORIGIN });
  check(wrongKey.status === 401, `wrong public key answered ${wrongKey.status}`);
  check(garbage.status === 401, `garbage token answered ${garbage.status}`);
  check(noKey.status === 401, `missing public key answered ${noKey.status}`);
  check(wrongKey.text === garbage.text && garbage.text === noKey.text, 'the 401 bodies differ');
  const foreign = await get(widgetHeaders(s.token, sess.publicKey, { Origin: 'http://evil.example' }));
  check(foreign.status === 403, `a foreign origin answered ${foreign.status}`);
  check(foreign.headers.get('access-control-allow-origin') === null, 'the 403 carries an Access-Control-Allow-Origin header');
  const good = await get(widgetHeaders(s.token, sess.publicKey, { Origin: ORIGIN }));
  check(good.status === 200, `the valid request answered ${good.status}`);
  check(good.headers.get('access-control-allow-origin') === ORIGIN, 'the allowed origin was not echoed');
  return 'wrong key, garbage token and missing key: 401 with identical bodies; foreign origin 403 without ACAO; allowed origin 200 with ACAO';
});

scenario('4 queue path: QUEUED with a shrinking position, AWAITING_PAYMENT, final', async () => {
  await fake('POST', '/fake/reset');
  const runs = [];
  for (let i = 0; i < 5; i++) {
    const s = await newSession(`e2e-queue${i}`);
    const run = startCore(s.token);
    await run.co.load();
    check(run.co.getState().phase === 'ready', 'a widget did not reach ready');
    run.external = s.external;
    runs.push(run);
  }
  // Burst: every pay is started in the same tick, as five customers clicking together.
  for (const run of runs) run.pay = run.co.pay();
  const finals = runs.map(async (run) => {
    const st = await waitState(run, (s) => isAwaiting(s) || isFinal(s), 55_000, 'the link of a queued payment');
    check(isAwaiting(st), 'a payment ended without ever reaching AWAITING_PAYMENT');
    run.ref = refOf(st.action.url);
    // The fake approves each payment as soon as its link is ready.
    check((await fake('POST', `/fake/approve/${run.ref}`)).status === 200, 'the fake did not accept an approval');
    return waitState(run, isFinal, 45_000, 'the final state');
  });
  const results = await Promise.all(finals);
  check(results.every((s) => s.status === 'APPROVED'), 'not every payment ended APPROVED');
  const queued = runs.filter((r) => r.states.some((s) => s.phase === 'queued'));
  check(queued.length >= 3, `only ${queued.length} of 5 payments were queued`);
  let shrank = 0;
  const lines = [];
  for (const r of queued) {
    const positions = r.states.filter((s) => s.phase === 'queued' && s.position !== null).map((s) => s.position);
    const dedup = positions.filter((p, i) => i === 0 || p !== positions[i - 1]);
    check(dedup.every((p, i) => i === 0 || p < dedup[i - 1]), `a queue position grew: ${dedup.join(' > ')}`);
    if (dedup.length >= 2) shrank += 1;
    lines.push(dedup.join('>'));
    const phases = r.states.map((s) => s.phase);
    check(phases.indexOf('queued') < phases.indexOf('awaiting'), 'AWAITING_PAYMENT came before QUEUED');
  }
  check(shrank >= 2, `the position shrank in only ${shrank} payments`);
  const maxElapsed = Math.max(...runs.map((r) => r.states.at(-1).at));
  return `queued ${queued.length}/5; positions seen per queued payment: ${lines.join(' | ')}; all 5 APPROVED in ${(maxElapsed / 1000).toFixed(1)} s`;
});

scenario('5 idempotent create-session replay', async () => {
  const key = unique('e2e-idem');
  const external = unique('e2e-idem-order');
  const body = { externalId: external, amount: 3.5, description: 'E2E idempotency', gatewayCode: 'PAYPHONE' };
  const first = await merchant('POST', '/api/v1/merchant/checkout-sessions', body, { 'Idempotency-Key': key });
  const second = await merchant('POST', '/api/v1/merchant/checkout-sessions', body, { 'Idempotency-Key': key });
  check(first.status === 201 && second.status === 201, `statuses ${first.status}/${second.status}`);
  check(first.headers.get('idempotent-replayed') === null, 'the first answer is marked as a replay');
  check(second.headers.get('idempotent-replayed') === 'true', 'the replay lacks Idempotent-Replayed: true');
  const a = jsonOf(first);
  const b = jsonOf(second);
  check(a.token === b.token && a.publicId === b.publicId, 'the replay returned another session or token');
  const other = await merchant('POST', '/api/v1/merchant/checkout-sessions', { ...body, amount: 4.5 }, { 'Idempotency-Key': key });
  check(other.status === 422, `the same key with another body answered ${other.status}`);
  return 'replay: same session and token with Idempotent-Replayed true; different body 422';
});

scenario('6 CORS preflight', async () => {
  const pre = (origin) => rawRequest('OPTIONS', `${API}/api/v1/checkout/session/pay`, {
    headers: { Origin: origin, 'Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'x-checkout-token,x-public-key,content-type' },
  });
  const ok = await pre(ORIGIN);
  check(ok.status === 204, `the preflight answered ${ok.status}`);
  check(ok.headers.get('access-control-allow-origin') === ORIGIN, 'the origin was not echoed');
  check(/x-public-key/i.test(ok.headers.get('access-control-allow-headers') ?? ''), 'Access-Control-Allow-Headers lacks X-Public-Key');
  check(/x-checkout-token/i.test(ok.headers.get('access-control-allow-headers') ?? ''), 'Access-Control-Allow-Headers lacks X-Checkout-Token');
  check(/POST/.test(ok.headers.get('access-control-allow-methods') ?? ''), 'Access-Control-Allow-Methods lacks POST');
  // By design the preflight cannot know the tenant (no token on a preflight): any well-formed origin is echoed and the real
  // enforcement is the 403 of the actual request (scenario 3). Only a malformed origin gets no CORS headers.
  const odd = await pre('null');
  check(odd.status === 204 && odd.headers.get('access-control-allow-origin') === null, 'a malformed origin got CORS headers');
  const foreign = await pre('http://evil.example');
  return `allowed origin: 204 + ACAO + X-Public-Key allowed; malformed origin: 204 without ACAO; foreign well-formed origin: ${foreign.status}, ACAO ${foreign.headers.get('access-control-allow-origin') === null ? 'absent' : 'echoed (preflight is tenant-agnostic by design; the actual request is refused with 403, scenario 3)'}`;
});

scenario('7 EXTRA notification hint: forged notification, hint event, APPROVED without result polling', async () => {
  await fake('POST', '/fake/reset');
  // Platform admin login with the throwaway e2e credentials (read from the generated, git-ignored env file).
  const login = await adminLogin();
  check(login.status === 200, `admin login answered ${login.status}`);
  const bearer = { Authorization: `Bearer ${jsonOf(login).accessToken}`, Accept: 'application/json' };
  const tgs = await rawRequest('GET', `${API}/api/v1/tenants/${sess.tenantPublicId}/gateways`, { headers: bearer });
  const tgId = jsonOf(tgs)?.content?.[0]?.publicId;
  check(tgs.status === 200 && tgId, 'the tenant gateway was not found');
  const rotated = await rawRequest('POST', `${API}/api/v1/tenants/${sess.tenantPublicId}/gateways/${tgId}/notification-key`, { headers: bearer });
  check(rotated.status === 200, `notification-key answered ${rotated.status}`);
  const notificationUrl = jsonOf(rotated)?.notificationUrl;
  check(typeof notificationUrl === 'string', 'the admin view has no notificationUrl');
  const notifyPath = new URL(notificationUrl).pathname; // the https://e2e.invalid host is never called: we post to loopback
  // Pay with plain HTTP and never read /result afterwards: nothing but the job or the notification can finalize it.
  const s = await newSession('e2e-notify');
  const headers = widgetHeaders(s.token, sess.publicKey, { Origin: ORIGIN });
  const pay = await rawRequest('POST', `${API}/api/v1/checkout/session/pay`, { headers });
  check(pay.status === 200, `pay answered ${pay.status}`);
  let url = jsonOf(pay)?.action?.url;
  for (let i = 0; !url && i < 20; i++) {
    await sleep(1500);
    url = jsonOf(await rawRequest('GET', `${API}/api/v1/checkout/session/result`, { headers }))?.action?.url;
  }
  check(url, 'no payment link');
  const ref = refOf(url);
  await fake('POST', `/fake/approve/${ref}`);
  const t0 = Date.now();
  const note = await rawRequest('POST', `http://127.0.0.1:8082${notifyPath}`, { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ClientTransactionId: ref, StatusCode: 3, Amount: 100 }) });
  check(note.status === 200 && jsonOf(note)?.ErrorCode === '000', `the notification answered ${note.status} ${note.text.slice(0, 60)}`);
  const unknown = await rawRequest('POST', `http://127.0.0.1:8082/api/v1/webhooks/payphone/${'x'.repeat(43)}/NotificacionPago`, { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ClientTransactionId: ref, StatusCode: 3 }) });
  check(jsonOf(unknown)?.ErrorCode === '666', 'an unknown endpoint key was not answered 666');
  const tx = await transactionOf(s.external);
  let status = tx.status;
  while (status !== 'APPROVED' && Date.now() - t0 < 25_000) {
    await sleep(1000);
    status = (await transactionOf(s.external)).status;
  }
  const elapsed = Date.now() - t0;
  check(status === 'APPROVED', `the payment is ${status} ${elapsed} ms after the notification`);
  const types = await eventTypes(tx.publicId);
  check(types.includes('PROVIDER_NOTIFIED'), `no PROVIDER_NOTIFIED event (${types.join(' > ')})`);
  return `notification answered 000, unknown key 666; APPROVED ${(elapsed / 1000).toFixed(1)} s after it with no /result polling; timeline ${types.join(' > ')}`;
}, true);

scenario('8 EXTRA login lockout of one (account, address) pair and a real 429 from the per-IP login limiter', async () => {
  // A dedicated throwaway platform user, so the harness admin is NEVER locked: the lockout is per (email, address) pair.
  const login = await adminLogin();
  check(login.status === 200, `admin login answered ${login.status}`);
  const bearer = { Authorization: `Bearer ${jsonOf(login).accessToken}`, Accept: 'application/json', 'Content-Type': 'application/json' };
  const email = `lock-test-${Date.now().toString(36)}@e2e.test`;
  const password = randomBytes(24).toString('base64url'); // never printed
  const created = await rawRequest('POST', `${API}/api/v1/platform-users`, { headers: bearer, body: JSON.stringify({ email, password, firstName: 'Lock', lastName: 'Test' }) });
  check(created.status === 201, `creating the throwaway user answered ${created.status}`);
  const userId = jsonOf(created)?.publicId;
  const attempt = (pw) => loginRequest(email, pw);
  // Everything an observer sees of an answer. Only Date and X-Request-Id may differ: the request id is a fresh random
  // value per request by design and says nothing about the account.
  const volatile = new Set(['date', 'x-request-id']);
  const shape = (res) => JSON.stringify({ status: res.status, body: res.text, headers: Object.entries(res.raw).filter(([k]) => !volatile.has(k)).sort(([a], [b]) => a.localeCompare(b)) });
  try {
    // (a) five wrong passwords: the same generic 401 each time (the fifth is itself an ordinary 401 and starts the lock).
    const wrong = [];
    for (let i = 0; i < 5; i++) wrong.push(await attempt(`wrong-${i}-${randomBytes(6).toString('hex')}`));
    check(wrong.every((r) => r.status === 401), `the wrong passwords answered ${wrong.map((r) => r.status).join(',')}`);
    check(new Set(wrong.map((r) => r.text)).size === 1, 'the five 401 bodies differ');
    check(new Set(wrong.map(shape)).size === 1, 'the five 401 answers differ in their headers');
    // (b) the correct password now: still the same generic 401, byte for byte like a bad credential.
    const locked = await attempt(password);
    check(locked.status === 401, `the correct password during the lock answered ${locked.status} (it must stay 401)`);
    check(shape(locked) === shape(wrong[0]), 'the locked answer differs from a normal bad-credential 401');
    check(!/lock|block|too many/i.test(locked.text), 'the locked answer reveals the lock');
    // (c) keep sending logins until the per-IP login limiter answers 429 (20 per minute, shared by every login from here).
    let limited = null;
    let sent = 6;
    while (limited === null && sent < 45) {
      const r = await attempt(`wrong-more-${randomBytes(6).toString('hex')}`);
      sent += 1;
      check(r.status === 401 || r.status === 429, `a login answered ${r.status}`);
      if (r.status === 429) limited = r;
    }
    check(limited !== null, `no 429 after ${sent} login attempts in a minute`);
    check(/^application\/problem\+json/.test(limited.headers.get('content-type') ?? ''), `the 429 content type is ${limited.headers.get('content-type')}`);
    const problem = jsonOf(limited);
    check(problem && problem.status === 429 && problem.detail === 'Too many requests. Please retry later.', 'the 429 detail is not the fixed sentence');
    const retryAfter = limited.headers.get('retry-after');
    check(/^\d+$/.test(retryAfter ?? '') && Number(retryAfter) >= 1, `Retry-After is ${retryAfter}`);
    check(!limited.text.includes(email) && !/\b\d{1,3}(\.\d{1,3}){3}\b/.test(limited.text), 'the 429 body carries the email or an address');
    // The harness admin was never locked: its pair is (admin, this address) and it only ever succeeded.
    return `5 wrong logins: identical 401; correct password while locked: same 401 byte for byte; 429 after ${sent} attempts in this minute (problem+json, fixed detail, Retry-After ${retryAfter}, no email or address in the body); the admin pair is untouched`;
  } finally {
    // Hygiene only (the e2e database is wiped by down.sh anyway): the throwaway user can no longer log in.
    if (userId) await rawRequest('POST', `${API}/api/v1/platform-users/${userId}/deactivate`, { headers: bearer }).catch(() => {});
  }
}, true, 150_000);

// --- scenario 9: encryption key rotation --------------------------------------------------------------------------------------
// Two steps around the key switch that run-e2e.sh makes between the phases. Nothing printed here is a key, a ciphertext or a plaintext:
// the status endpoint returns key IDS and counts only.
const COLUMN_NAMES = ['tenant_gateways.credentials_encrypted', 'tenant_settings.webhook_secret_encrypted', 'idempotency_keys.token_encrypted'];
let adminAuth = null;
async function adminHeaders() {
  if (!adminAuth) {
    const login = await adminLogin();
    check(login.status === 200, `admin login answered ${login.status}`);
    adminAuth = { Authorization: `Bearer ${jsonOf(login).accessToken}`, Accept: 'application/json' };
  }
  return adminAuth;
}
async function cryptoStatus() {
  const res = await rawRequest('GET', `${API}/api/v1/admin/crypto/status`, { headers: await adminHeaders() });
  check(res.status === 200, `crypto status answered HTTP ${res.status}`);
  const body = jsonOf(res);
  check(body && Array.isArray(body.keyIds) && Array.isArray(body.columns), 'the crypto status has an unexpected shape');
  check(COLUMN_NAMES.every((n) => body.columns.some((c) => c.name === n)), 'the crypto status does not list the three encrypted columns');
  return body;
}
const cryptoPost = async (p) => rawRequest('POST', `${API}/api/v1/admin/crypto${p}`, { headers: await adminHeaders() });
const countsOf = (st) => JSON.stringify(Object.fromEntries(st.columns.map((c) => [c.name, c.counts])));
/** Stored values that are NOT under the active key (legacy, an old key, unknown). */
const pendingOf = (st) => st.columns.reduce((n, c) => n + Object.entries(c.counts).filter(([k]) => k !== st.activeKeyId).reduce((m, [, v]) => m + v, 0), 0);
const processedOf = (run) => run.columns.reduce((n, c) => n + c.processed, 0);

/** Polls with the driver's own timer until fn returns a truthy value (bounded). */
async function until(fn, ms, what, stepMs = 1500) {
  const t0 = Date.now();
  for (;;) {
    const v = await fn();
    if (v) return v;
    if (Date.now() - t0 > ms) throw new Error(`timeout waiting for ${what}`);
    await sleep(stepMs);
  }
}

scenario('9 (part 1 of 2) before the key switch: only k0 is configured and active', async () => {
  const st = await cryptoStatus();
  if (st.keyIds.includes('k1')) {
    check(st.activeKeyId === 'k1', `the keyring has k1 but the active key is ${st.activeKeyId}`);
    return 'the application already runs with k0 and k1, k1 active (an earlier run switched it): the baseline is skipped';
  }
  check(JSON.stringify(st.keyIds) === '["k0"]' && st.activeKeyId === 'k0', `before the switch the keyring is ${JSON.stringify(st.keyIds)} with ${st.activeKeyId} active`);
  for (const c of st.columns) {
    check(Object.keys(c.counts).every((k) => ['k0', 'legacy', 'unknown'].includes(k)), `${c.name} counts keys other than k0, legacy, unknown: ${Object.keys(c.counts).join(',')}`);
    check(c.counts.unknown === 0, `${c.name} holds ${c.counts.unknown} rows under an unknown key`);
  }
  check(st.retirableKeyIds.length === 0, 'a key is retirable although only the active one exists');
  const total = st.columns.reduce((n, c) => n + c.counts.k0 + c.counts.legacy, 0);
  check(total >= 3, `expected at least the gateway credentials, the webhook secret and an idempotency token under k0, found ${total}`);
  return `status before the switch: keys [k0], active k0, ${total} stored secrets all under k0 or legacy (${st.columns.map((c) => `${c.name.split('.')[0]}=${c.counts.k0 + c.counts.legacy}`).join(', ')}); ids and counts only`;
}, true, 60_000, { part: true });

scenario('9 EXTRA key rotation: second key, dry run, re-encrypt, pay with the re-encrypted credentials, webhook secret still readable', async () => {
  const notes = [];
  // (b) after the application container was recreated with the second key
  let st = await cryptoStatus();
  check(JSON.stringify(st.keyIds) === '["k0","k1"]' && st.activeKeyId === 'k1', `after the switch the keyring is ${JSON.stringify(st.keyIds)} with ${st.activeKeyId} active (expected [k0,k1], k1 active)`);
  const pending = pendingOf(st);
  notes.push(`keys [k0,k1], active k1, ${pending} secrets still not under k1`);
  if (pending > 0) {
    check(st.columns.some((c) => c.counts.k0 + c.counts.legacy > 0), 'pending rows exist but none is under k0 or legacy');
    // (c) dry run: counts only, nothing written
    const before = countsOf(st);
    const dry = await cryptoPost('/reencrypt?dryRun=true&batchSize=50');
    check(dry.status === 202, `the dry run answered HTTP ${dry.status}`);
    const dryRun = await until(async () => { const s = await cryptoStatus(); return s.lastRun && s.lastRun.status !== 'RUNNING' ? s : null; }, 90_000, 'the dry run to finish');
    check(dryRun.lastRun.status === 'COMPLETED' && dryRun.lastRun.dryRun === true, `the dry run ended ${dryRun.lastRun.status}`);
    check(countsOf(dryRun) === before, 'the dry run changed the stored counts');
    check(processedOf(dryRun.lastRun) === pending, `the dry run reported ${processedOf(dryRun.lastRun)} would-be rows, expected ${pending}`);
    notes.push(`dry run COMPLETED reporting ${pending} rows, counts unchanged`);
    // (d) the real run, watched through the status endpoint
    const start = await cryptoPost('/reencrypt');
    check(start.status === 202, `the re-encryption answered HTTP ${start.status}`);
    const runId = jsonOf(start)?.runId;
    check(typeof runId === 'string', 'the run has no id');
    const done = await until(async () => { const s = await cryptoStatus(); return s.lastRun && s.lastRun.runId === runId && s.lastRun.status !== 'RUNNING' ? s : null; }, 120_000, 'the re-encryption to finish');
    check(done.lastRun.status === 'COMPLETED' && done.lastRun.dryRun === false, `the re-encryption ended ${done.lastRun.status}`);
    for (const c of done.columns) {
      check(c.counts.k0 === 0 && c.counts.legacy === 0 && c.counts.unknown === 0, `${c.name} still has old rows after the run: ${JSON.stringify(c.counts)}`);
    }
    check(done.columns.reduce((n, c) => n + c.counts.k1, 0) >= pending, 'the rows are not under k1');
    check(done.lastRun.columns.every((c) => c.failed.UNKNOWN_KEY === 0 && c.failed.CORRUPT === 0 && c.failed.CONFLICT === 0), 'the run reported failures');
    check(processedOf(done.lastRun) === pending, `the run processed ${processedOf(done.lastRun)} rows, expected ${pending}`);
    check(done.retirableKeyIds.includes('k0'), 'k0 is not reported as retirable after the run');
    notes.push(`re-encrypted ${pending} rows, old counts 0, retirableKeyIds [${done.retirableKeyIds.join(',')}]`);
    st = done;
  } else {
    check(st.retirableKeyIds.includes('k0'), 'nothing is pending but k0 is not reported as retirable');
    notes.push('already rotated by an earlier run (nothing pending, k0 retirable)');
  }
  // 422 when nothing is pending: expected both after the run above and on a second run of this scenario
  const again = await cryptoPost('/reencrypt');
  check(again.status === 422, `starting again with nothing pending answered HTTP ${again.status} (expected 422)`);
  const cancel = await cryptoPost('/reencrypt/cancel');
  check(cancel.status === 409, `cancel with no active run answered HTTP ${cancel.status} (expected 409)`);
  notes.push('a new run answers 422 (nothing pending), cancel without a run 409');
  // (e) pay with the RE-ENCRYPTED gateway credentials: the fake only creates a link for a request with a Bearer token and a storeId
  await fake('POST', '/fake/reset');
  const run = await payAndAwait('e2e-rotated');
  const links = (await fake('GET', '/fake/links')).body;
  check(links.some((l) => l.ref === run.ref && l.storeId === 'e2e-store'), 'the fake did not receive the tenant credentials (storeId) after the rotation');
  await sleep(2000);
  check((await fake('POST', `/fake/approve/${run.ref}`)).status === 200, 'the fake did not accept the approval');
  const final = await waitState(run, isFinal, 40_000, 'the final state');
  check(final.status === 'APPROVED', `the widget ended ${final.status}`);
  const tx = await transactionOf(run.external);
  check(tx.status === 'APPROVED', `the merchant API says ${tx.status}`);
  notes.push('paid APPROVED with the re-encrypted gateway credentials (the fake received a Bearer token and storeId e2e-store)');
  // (f) the webhook secret still decrypts: WebhookJobHandler decrypts the secret BEFORE it checks the destination address, so a
  // job whose recorded reason is BLOCKED_ADDRESS (the loopback URL, nothing is sent) got through the decryption; SECRET_UNAVAILABLE would mean it failed.
  const reason = await until(async () => psql(`SELECT coalesce(j.last_error, '') FROM outbox_jobs j JOIN transactions t ON t.id = j.aggregate_id WHERE j.type = 'WEBHOOK' AND t.public_id = '${tx.publicId}'`), 45_000, 'the webhook job to be attempted');
  check(reason !== 'SECRET_UNAVAILABLE', 'the webhook job could not decrypt the secret after the rotation (SECRET_UNAVAILABLE)');
  check(reason === 'BLOCKED_ADDRESS', `the webhook job reason is ${reason} (expected BLOCKED_ADDRESS)`);
  notes.push('WEBHOOK job reason BLOCKED_ADDRESS, not SECRET_UNAVAILABLE: the secret was decrypted before the SSRF block (nothing was sent)');
  return notes.join('; ');
}, true, 300_000, { phase: 2 });

// --- runner -------------------------------------------------------------------------------------------------------
let failed = 0;
let passed = 0;
const started = Date.now();
for (const sc of scenarios.filter((s) => s.phase === PHASE)) {
  const t = Date.now();
  let timer;
  try {
    const note = await Promise.race([
      sc.fn(),
      new Promise((_, rej) => { timer = setTimeout(() => rej(new Error(`scenario exceeded ${sc.limitMs / 1000} s`)), sc.limitMs); }),
    ]);
    if (sc.part) {
      // A step of a scenario that finishes in the other phase: its note is shown, the scenario's PASS line comes later.
      console.log(`     ${sc.name}: ${note ?? 'ok'}`);
    }
    else {
      passed += 1;
      console.log(`PASS ${sc.name} (${((Date.now() - t) / 1000).toFixed(1)} s)`);
      if (note) console.log(`     ${note}`);
    }
  } catch (e) {
    failed += 1;
    console.log(`FAIL ${sc.name}: ${String(e && e.message ? e.message : e).slice(0, 240)}`);
  } finally {
    clearTimeout(timer);
  }
}
console.log(`E2E driver (phase ${PHASE}): ${passed} passed, ${failed} failed (${((Date.now() - started) / 1000).toFixed(1)} s)`);
process.exit(failed === 0 ? 0 : 1);
