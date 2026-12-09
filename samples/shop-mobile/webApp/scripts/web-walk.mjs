// The web app against the combined stand (samples/shop-mobile/stand/stand.sh up), in headless Chrome, the way a
// person uses it: sign in with the mock code, land on home, open a conversation from the Messages tab, send a
// text that the other person reads over REST; then the outbox across a real reload (the chat service is
// unreachable, REST and socket: the send waits, the page reloads, the pending message is still there from
// IndexedDB and goes out once the chat is back), still signed in after the reload (the httpOnly cookie session),
// and sign-out (the cookie and the account's cache database are gone, a reload stays signed out).
// Not part of the default gate: it needs the stand.
//   node web-walk.mjs <distribution dir> <report dir>   (CHROME_BIN, NODE_PATH = the build's node_modules)
//   SHOP_STAND_URL (http://localhost:18791/: the `web` base URL the build carries), SHOP_WEB_PORT (18793: the
//   origin the stand allows, stand_settings.py's SHOP_WEB_ORIGINS)
// The screens are Compose on a canvas; the walk finds controls through Compose's accessibility tree (test tags
// are element ids in it) and clicks and types at their place on the canvas, as a pointer and keyboard would.
// Writes results.json and screenshots; exits 1 on a failed expectation.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';

const [dist, reports] = process.argv.slice(2);
await mkdir(reports, { recursive: true });
const require = createRequire(join(process.env.NODE_PATH || '.', 'noop.js'));
const { chromium, request: apiRequest } = require('playwright-core');

const stand = new URL(process.env.SHOP_STAND_URL || 'http://localhost:18791/');
const webPort = Number(process.env.SHOP_WEB_PORT || 18793);
const origin = `http://localhost:${webPort}`;
const run = Date.now().toString(36);

const TYPES = { '.webmanifest': 'application/manifest+json', '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.wasm': 'application/wasm', '.json': 'application/json', '.css': 'text/css', '.png': 'image/png', '.ttf': 'font/ttf', '.otf': 'font/otf', '.svg': 'image/svg+xml', '.xml': 'application/xml' };
const server = createServer(async (req, res) => {
  const path = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname)).replace(/^(\.\.[/\\])+/, '');
  try {
    const body = await readFile(join(dist, path === '/' ? 'index.html' : path));
    res.writeHead(200, { 'content-type': TYPES[extname(path)] || 'application/octet-stream', 'cache-control': 'no-store' });
    res.end(body);
  } catch {
    res.writeHead(404).end();
  }
});
await new Promise((ok, no) => server.once('error', no).listen(webPort, 'localhost', ok));

const failures = [];
const results = { stand: stand.href, origin };
const expect = (ok, what) => { if (!ok) failures.push(what); console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); return ok; };
const api = (path) => new URL(path, stand).href;

// --- the page through Compose's accessibility tree ---
const findBox = (page, id) => page.evaluate((id) => {
  const find = (root) => {
    const hit = root.getElementById ? root.getElementById(id) : null;
    if (hit) return hit;
    for (const el of root.querySelectorAll('*')) if (el.shadowRoot) { const f = find(el.shadowRoot); if (f) return f; }
    return null;
  };
  const el = find(document);
  if (!el) return null;
  const r = el.getBoundingClientRect();
  return { x: r.x + r.width / 2, y: r.y + r.height / 2, w: r.width, h: r.height };
}, id);
const idsWithPrefix = (page, prefix) => page.evaluate((prefix) => {
  const out = [];
  const walk = (root) => { for (const el of root.querySelectorAll('*')) { if (el.id && el.id.startsWith(prefix)) out.push(el.id); if (el.shadowRoot) walk(el.shadowRoot); } };
  walk(document);
  return out;
}, prefix);
const shownText = (page) => page.evaluate(() => {
  const out = [];
  const walk = (root) => { for (const el of root.querySelectorAll('*')) { if (el.childElementCount === 0 && el.textContent) out.push(el.textContent); if (el.shadowRoot) walk(el.shadowRoot); } };
  walk(document);
  return out.join('\n');
});
const waitFor = async (what, check, timeout = 20000) => {
  const until = Date.now() + timeout;
  for (;;) {
    const value = await check().catch(() => null);
    if (value) return value;
    if (Date.now() > until) throw new Error(`${what} did not happen within ${timeout} ms`);
    await new Promise((ok) => setTimeout(ok, 200));
  }
};
const waitForId = (page, id, timeout) => waitFor(`'${id}' on screen`, () => findBox(page, id), timeout);
const tap = async (page, id) => { const b = await waitForId(page, id); await page.mouse.click(b.x, b.y); };
const typeInto = async (page, id, text) => { await tap(page, id); await page.waitForTimeout(200); await page.keyboard.type(text, { delay: 10 }); };
const shot = (page, name) => page.screenshot({ path: join(reports, `${name}.png`) });

// --- the cache in IndexedDB, read beside the app ---
const cacheDatabases = (page) => page.evaluate(async () => (await indexedDB.databases()).map((d) => d.name).filter((n) => n.startsWith('stapel-cache/')));
const outboxHolds = (page, text) => page.evaluate(async (text) => {
  const names = (await indexedDB.databases()).map((d) => d.name).filter((n) => /^stapel-cache\/u-/.test(n));
  for (const name of names) {
    const db = await new Promise((ok, no) => { const r = indexedDB.open(name); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
    const rows = await new Promise((ok, no) => { const r = db.transaction('entry').objectStore('entry').getAll(); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
    db.close();
    const outbox = rows.find((row) => row.k.startsWith('chat\u001Foutbox\u001F'));
    if (outbox) {
      const json = new TextDecoder().decode(Uint8Array.from(outbox.p, (c) => c.charCodeAt(0)));
      if (json.includes(text)) return true;
    }
  }
  return false;
}, text);

// --- the other person, over REST (their own cookie jar) ---
const signInOverRest = async (ctx, email) => {
  const asked = await ctx.post(api('auth/api/v1/email/request/'), { data: { email } });
  if (!asked.ok()) throw new Error(`code request for ${email}: ${asked.status()} ${await asked.text()}`);
  const verified = await ctx.post(api('auth/api/v1/email/verify/'), { data: { email, code: '0000' } });
  if (!verified.ok()) throw new Error(`verify for ${email}: ${verified.status()} ${await verified.text()}`);
  const me = await ctx.get(api('auth/api/v1/me/'));
  if (!me.ok()) throw new Error(`me for ${email}: ${me.status()}`);
  return (await me.json()).id;
};
const messagesSeenBy = async (ctx, conversation) => {
  const r = await ctx.get(api(`chat/api/v1/conversations/${conversation}/messages`));
  if (!r.ok()) return [];
  const body = await r.json();
  return (body.results || body.items || body).map((m) => m.body);
};

const browser = await chromium.launch({ executablePath: process.env.CHROME_BIN, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const other = await apiRequest.newContext();
try {
  const context = await browser.newContext({ viewport: { width: 420, height: 860 } });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  page.on('requestfailed', (r) => { if (r.url().startsWith(stand.origin)) console.log(`info request failed ${r.method()} ${r.url()} ${r.failure() && r.failure().errorText}`); });

  // The other person exists first, so the conversation has someone to talk to.
  const otherId = await signInOverRest(other, `web-walk-b+${run}@example.com`);

  // 1. Sign in through the screen, with the mock code.
  await page.goto(`${origin}/index.html`);
  await page.waitForFunction(() => globalThis.shopApp && globalThis.shopApp.ready, null, { timeout: 60000 });
  await typeInto(page, 'auth.sign_in.identifier', `web-walk-a+${run}@example.com`);
  await tap(page, 'auth.sign_in.send_code');
  await waitForId(page, 'auth.code.field');
  expect(!!(await findBox(page, 'auth.code.mock_hint')), 'the code step says the delivery was mocked (prototype stand)');
  await typeInto(page, 'auth.code.field', '0000');
  const home = await waitForId(page, 'shop.home', 30000).then(() => true, () => false);
  expect(home, 'signed in, the app lands on home');
  await shot(page, '01-home');
  const cookies = (await context.cookies(stand.origin)).map((c) => c.name);
  results.cookies = cookies;
  expect(cookies.includes('stapel_jwt') && (await context.cookies(stand.origin)).every((c) => c.name !== 'stapel_jwt' || c.httpOnly), `the session is an httpOnly cookie (${cookies.join(', ')})`);
  expect(!(await page.evaluate(() => document.cookie)).includes('stapel_jwt'), 'the page cannot read the session cookie');

  // The conversation, created by the person signed in on the page (the app has no "new conversation" screen).
  const created = await context.request.post(api('chat/api/v1/conversations'), { data: { kind: 'direct', participant_ids: [otherId] }, headers: { 'X-Requested-With': 'XMLHttpRequest' } });
  expect(created.ok(), `a direct conversation exists (${created.status()})`);
  const conversation = (await created.json()).id;
  results.conversation = conversation;

  // 2. Open it from the Messages tab and send a text.
  await tap(page, 'stapel.shell.nav.chat.conversations');
  await waitForId(page, 'chat.list', 20000);
  await tap(page, `chat.list.row.${conversation}`);
  await waitForId(page, 'chat.composer');
  const first = `hello from the web ${run}`;
  await typeInto(page, 'chat.composer', first);
  await tap(page, 'chat.composer.send');
  const delivered = await waitFor('the other person reads the text', async () => (await messagesSeenBy(other, conversation)).includes(first), 20000).then(() => true, () => false);
  expect(delivered, 'a sent text reaches the other person');
  const drawn = await waitFor('the thread shows the text', async () => (await shownText(page)).includes(first) && (await idsWithPrefix(page, 'chat.pending.')).length === 0, 20000).then(() => true, () => false);
  expect(drawn, 'the thread shows it as sent (no pending bubble)');
  results.threadAddress = new URL(page.url()).hash;
  await shot(page, '02-thread');

  // 3. The outbox across a real reload: the send waits while the chat service is unreachable.
  const held = `held through a reload ${run}`;
  const messages = `**/chat/api/v1/conversations/${conversation}/messages`;
  await page.route(messages, (route) => (route.request().method() === 'POST' ? route.abort('internetdisconnected') : route.continue()));
  // The chat's socket is unreachable too from the reload on, as with a service down: the realtime client keeps
  // retrying and, once it gets through, its welcome sends what waits.
  let chatDown = true;
  await page.routeWebSocket(/\/ws\//, (ws) => (chatDown ? ws.close({ code: 1011, reason: 'unreachable' }) : ws.connectToServer()));
  await typeInto(page, 'chat.composer', held);
  await tap(page, 'chat.composer.send');
  const pending = await waitFor('a pending bubble', async () => (await idsWithPrefix(page, 'chat.pending.')).length > 0, 20000).then(() => true, () => false);
  expect(pending, 'with the chat unreachable the text waits as a pending bubble');
  const stored = await waitFor('the outbox entry in IndexedDB', () => outboxHolds(page, held), 10000).then(() => true, () => false);
  expect(stored, 'the waiting text is in the outbox in IndexedDB');
  await shot(page, '03-pending');

  await page.reload();
  await page.waitForFunction(() => globalThis.shopApp && globalThis.shopApp.ready, null, { timeout: 60000 });
  const stillIn = await waitFor('a signed-in screen after the reload', async () => !(await findBox(page, 'auth.sign_in.identifier')) && ((await findBox(page, 'chat.composer')) || (await findBox(page, 'shop.home')) || (await findBox(page, 'chat.list'))), 30000).then(() => true, () => false);
  results.addressAfterReload = new URL(page.url()).hash;
  expect(stillIn, `after the reload the person is still signed in (${results.addressAfterReload})`);
  if (!(await findBox(page, 'chat.composer'))) {
    await tap(page, 'stapel.shell.nav.chat.conversations').catch(() => null);
    await tap(page, `chat.list.row.${conversation}`).catch(() => null);
    await waitForId(page, 'chat.composer').catch(() => null);
  }
  const survived = await waitFor('the pending text after the reload', async () => (await shownText(page)).includes(held) && (await idsWithPrefix(page, 'chat.pending.')).length > 0, 20000).then(() => true, () => false);
  expect(survived, 'the waiting text survived the reload (pending bubble from the stored outbox)');
  expect(!(await messagesSeenBy(other, conversation)).includes(held), 'and it was not sent while the chat was unreachable');
  await shot(page, '04-after-reload');

  // Reachable again: the socket's next attempt gets through and its welcome sends the held text.
  await page.unroute(messages);
  chatDown = false;
  const back = Date.now();
  const flushed = await waitFor('the held text reaches the other person', async () => (await messagesSeenBy(other, conversation)).includes(held), 120000).then(() => true, () => false);
  results.flushMs = Date.now() - back;
  expect(flushed, `once the chat is reachable the held text is sent (${results.flushMs} ms after the chat came back)`);
  const left = await waitFor('the outbox empties', async () => !(await outboxHolds(page, held)) && (await idsWithPrefix(page, 'chat.pending.')).length === 0, 20000).then(() => true, () => false);
  expect(left, 'and leaves the outbox (IndexedDB and the bubble)');
  await shot(page, '05-flushed');

  // 4. Sign out: back to the sign-in screen, the session cookie gone, the account's cache database deleted.
  const before = await cacheDatabases(page);
  results.databasesSignedIn = before;
  await tap(page, 'auth.account_menu');
  await tap(page, 'auth.account_menu.sign_out');
  await waitForId(page, 'auth.sign_out.confirm');
  const confirm = await page.evaluate(() => {
    const find = (root) => root.getElementById?.('auth.sign_out.confirm') || [...root.querySelectorAll('*')].map((e) => e.shadowRoot && find(e.shadowRoot)).find(Boolean);
    const dialog = find(document);
    const button = [...dialog.querySelectorAll('*')].reverse().find((e) => e.textContent.trim() === 'Sign out' && e.getBoundingClientRect().width > 0);
    if (!button) return null;
    const r = button.getBoundingClientRect();
    return { x: r.x + r.width / 2, y: r.y + r.height / 2 };
  });
  expect(!!confirm, 'sign-out asks to confirm');
  if (confirm) await page.mouse.click(confirm.x, confirm.y);
  // The screen is checked after a reload below: once a dialog closes, Compose's web accessibility tree stays
  // empty (Compose Multiplatform 1.12.2; the sign-in screen is drawn, but has no nodes to find).
  await page.waitForTimeout(1500);
  await shot(page, '06a-after-sign-out');
  results.accessibilityTreeAfterDialog = (await idsWithPrefix(page, '')).filter((id) => id !== 'cmp_a11y_root').length;
  if (!results.accessibilityTreeAfterDialog) console.log('note the accessibility tree is empty after the dialog closed (Compose web)');
  const after = await waitFor('the account database is gone', async () => { const dbs = await cacheDatabases(page); return dbs.every((n) => !/^stapel-cache\/u-/.test(n)) ? dbs : null; }, 10000).catch(() => cacheDatabases(page));
  results.databasesSignedOut = after;
  expect(before.some((n) => /^stapel-cache\/u-/.test(n)) && after.every((n) => !/^stapel-cache\/u-/.test(n)), `the account's cache database is deleted (${before.join(', ')} -> ${after.join(', ')})`);
  const remaining = (await context.cookies(stand.origin)).map((c) => c.name);
  results.cookiesSignedOut = remaining;
  expect(!remaining.includes('stapel_jwt'), `the session cookie is gone (${remaining.join(', ')})`);
  await page.reload();
  await page.waitForFunction(() => globalThis.shopApp && globalThis.shopApp.ready, null, { timeout: 60000 });
  expect(await waitForId(page, 'auth.sign_in.identifier', 20000).then(() => true, () => false), 'a reload after sign-out stays signed out');
  await shot(page, '06-signed-out');
  results.pageErrors = errors;
  expect(errors.length === 0, `no uncaught page errors (${errors.join(' | ')})`);
} catch (e) {
  expect(false, `the walk stopped: ${e.message}`);
} finally {
  await other.dispose();
  await browser.close();
  server.close();
}
await writeFile(join(reports, 'results.json'), JSON.stringify({ ...results, failures }, null, 2));
if (failures.length) { console.log(`${failures.length} failure(s)`); process.exit(1); }
console.log('web walk passed');
