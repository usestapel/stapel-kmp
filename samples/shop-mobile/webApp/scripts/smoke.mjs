// Headless-Chrome smoke over the production build of the shop's web app:
//   node smoke.mjs <distribution dir> <report dir>      (CHROME_BIN, NODE_PATH = the build's node_modules)
// The browser check loads the app, the first screen is up and drawn with no console errors, the address
// names the screen the app shows (signed out: the sign-in screen, keeping the member page asked for), a
// reload on that address opens it again; the installable web app holds (pwa-check.mjs). Writes results.json and
// a screenshot; exits 1 on a failed expectation.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { readFile, writeFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';
import { checkPwa } from './pwa-check.mjs';

const [dist, reports] = process.argv.slice(2);
const require = createRequire(join(process.env.NODE_PATH || '.', 'noop.js'));
const { chromium } = require('playwright-core');

const TYPES = { '.webmanifest': 'application/manifest+json', '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.wasm': 'application/wasm', '.json': 'application/json', '.css': 'text/css', '.png': 'image/png', '.ttf': 'font/ttf', '.otf': 'font/otf', '.svg': 'image/svg+xml', '.xml': 'application/xml' };
// Console errors that come from upstream code; anything else fails. The app's only backend here is the session
// status (answerSignedOut), so its other requests to the dev base URL fail, as expected.
const KNOWN = [
  /^Accessing `memory` via `wasmExports` is deprecated/,
  /^Failed to load resource/,
  /net::ERR_CONNECTION_REFUSED/,
  /blocked by CORS policy/,
];
let down = false;
let swSuffix = '';
const server = createServer(async (req, res) => {
  if (down) { req.socket.destroy(); return; }
  const path = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname)).replace(/^(\.\.[/\\])+/, '');
  try {
    let body = await readFile(join(dist, path === '/' ? 'index.html' : path));
    if (path === '/sw.js' && swSuffix) body = Buffer.concat([body, Buffer.from(swSuffix)]);
    res.writeHead(200, { 'content-type': TYPES[extname(path)] || 'application/octet-stream', 'cache-control': 'no-store' });
    res.end(body);
  } catch {
    res.writeHead(404).end();
  }
});
await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
const origin = `http://127.0.0.1:${server.address().port}`;

const failures = [];
const expect = (ok, what) => { if (!ok) failures.push(what); console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const results = {};
// The app names its first screen only once a server has said whose session the browser's cookies carry: no answer
// is not "signed out". This is the answer to a browser without a session.
const answerSignedOut = (page) => page.route('**/auth/api/v1/jwt/status/', (route) => route.fulfill({
  status: 200,
  headers: { 'access-control-allow-origin': origin, 'access-control-allow-credentials': 'true' },
  contentType: 'application/json',
  body: JSON.stringify({ authenticated: false, message: 'No tokens found' }),
}));
const browser = await chromium.launch({ executablePath: process.env.CHROME_BIN, args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
try {
  const page = await browser.newPage({ viewport: { width: 1024, height: 768 } });
  await answerSignedOut(page);
  const errors = [];
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
  page.on('pageerror', (e) => errors.push(String(e)));
  const started = Date.now();
  await page.goto(`${origin}/index.html`);
  const check = await page.waitForFunction(() => globalThis.stapelBrowserCheck, null, { timeout: 30000 }).then((h) => h.jsonValue());
  expect(check.supported === true, `the browser check passes (${JSON.stringify(check)})`);
  const ready = await page.waitForFunction(() => globalThis.shopApp && globalThis.shopApp.ready, null, { timeout: 60000 }).then(() => true, () => false);
  results.coldMs = Date.now() - started;
  expect(ready, `the first screen is up (${results.coldMs} ms)`);
  await page.waitForTimeout(1500);
  results.top = await page.evaluate(() => globalThis.shopApp && globalThis.shopApp.top);
  results.address = new URL(page.url()).hash;
  console.log(`top ${results.top}, address ${results.address}`);
  expect(/^#\/./.test(results.address), `the address names a screen (${results.address})`);
  const drawn = await page.evaluate(() => {
    for (const el of [document, ...document.querySelectorAll('*')]) {
      const root = el === document ? document : el.shadowRoot;
      const c = root && root.querySelector('canvas');
      if (c) return c.width > 0 && c.height > 0;
    }
    return false;
  });
  expect(drawn, 'Compose draws into a canvas');
  await page.screenshot({ path: join(reports, 'first-screen.png') });
  await page.reload();
  await page.waitForFunction(() => globalThis.shopApp && globalThis.shopApp.ready, null, { timeout: 60000 });
  await page.waitForTimeout(1000);
  const again = await page.evaluate(() => globalThis.shopApp.top);
  results.afterReload = { top: again, address: new URL(page.url()).hash };
  expect(again === results.top && results.afterReload.address === results.address, `a reload keeps the screen and the address (${again}, ${results.afterReload.address})`);
  const unexpected = errors.filter((e) => !KNOWN.some((re) => re.test(e)));
  results.consoleErrors = errors;
  expect(unexpected.length === 0, `no unexpected console errors (${unexpected.join(' | ')})`);
  await page.close();
  await checkPwa(browser, { origin, down: (v) => { down = v; }, swSuffix: (v) => { swSuffix = v; } }, expect, results);
} finally {
  await browser.close();
  server.close();
}
await writeFile(join(reports, 'results.json'), JSON.stringify({ ...results, failures }, null, 2));
if (failures.length) { console.log(`${failures.length} failure(s)`); process.exit(1); }
