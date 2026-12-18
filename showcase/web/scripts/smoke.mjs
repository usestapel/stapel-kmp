// Headless-Chrome smoke over the production build of the showcase web app:
//   node smoke.mjs <distribution dir> <report dir>      (CHROME_BIN, NODE_PATH = the build's node_modules)
// 1. the browser check: the real browser qualifies and loads the app; a browser without WebAssembly, without
//    WasmGC, without the exception-handling encoding or without WebGL 2 (stubbed before any page script)
//    gets the static page in its language and never fetches the app;
// 2. the gallery: every discovered story is announced, the first frame is drawn, cold load is timed;
// 3. the glass story (a Skia runtime shader) draws without console errors; screenshots of both;
// 4. the address and the browser's buttons: an address typed into the page opens its page, back and forward walk
//    the pages, a reload on a deep address reopens it, back at the first page leaves the app; a back right after
//    two addresses typed before the app drew them returns to the first;
// 5. the installable web app: the manifest linked and installable, the worker active with one versioned
//    precache (an unsupported browser, in 1., gets no worker and fetches nothing).
// Writes results.json and PNGs into the report dir; exits 1 on any failed expectation.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';

const [dist, reports] = process.argv.slice(2);
const require = createRequire(join(process.env.NODE_PATH || '.', 'noop.js'));
const { chromium } = require('playwright-core');

const TYPES = { '.webmanifest': 'application/manifest+json', '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.wasm': 'application/wasm', '.json': 'application/json', '.css': 'text/css', '.png': 'image/png', '.ttf': 'font/ttf', '.otf': 'font/otf', '.svg': 'image/svg+xml', '.xml': 'application/xml' };
const GLASS_STORY = '/s/ui/page.bar_over_content?skin=Glass';
// Console errors that come from upstream code, each with where it comes from; anything else fails.
const KNOWN_UPSTREAM_ERRORS = [
  // Skiko's JS glue reads `wasmExports.memory`; Kotlin 2.4's runtime logs that access as deprecated.
  /^Accessing `memory` via `wasmExports` is deprecated/,
];
const unexpected = (errors) => errors.filter((e) => !KNOWN_UPSTREAM_ERRORS.some((re) => re.test(e)));
// Compose draws into a canvas inside the viewport container's shadow root.
const CANVAS = `(() => { for (const el of [document, ...document.querySelectorAll('*')]) { const root = el === document ? document : el.shadowRoot; const c = root && root.querySelector('canvas'); if (c) return c; } return null; })()`;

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
await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
const origin = `http://127.0.0.1:${server.address().port}`;

const failures = [];
const expect = (ok, what) => { if (!ok) failures.push(what); console.log(`${ok ? 'ok  ' : 'FAIL'} ${what}`); };
const results = { checker: {}, gallery: {} };

// --- 1. the browser check -------------------------------------------------------------------------------------
const STUBS = {
  'no-webassembly': `Object.defineProperty(globalThis, 'WebAssembly', { value: undefined, configurable: true });`,
  // Refuses only the GC probe (its type section declares a struct, 0x5f): an engine before WasmGC.
  'no-wasm-gc': `{ const v = WebAssembly.validate; WebAssembly.validate = (b) => (b[11] === 0x5f ? false : v.call(WebAssembly, b)); }`,
  // Refuses the legacy try/catch probe (opcode 0x06 after its tag section): an engine with only the new encoding.
  'no-legacy-exceptions': `{ const v = WebAssembly.validate; WebAssembly.validate = (b) => (Array.prototype.indexOf.call(b, 0x0d) === 18 ? false : v.call(WebAssembly, b)); }`,
  'no-webgl2': `{ const g = HTMLCanvasElement.prototype.getContext; HTMLCanvasElement.prototype.getContext = function (k, o) { return k === 'webgl2' ? null : g.call(this, k, o); }; }`,
};
const EXPECTED_MISSING = {
  'no-webassembly': ['wasm-gc', 'wasm-exceptions'],
  'no-wasm-gc': ['wasm-gc'],
  'no-legacy-exceptions': ['wasm-exceptions'],
  'no-webgl2': ['webgl2'],
};

const browser = await chromium.launch({
  executablePath: process.env.CHROME_BIN,
  headless: true,
  args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--ignore-gpu-blocklist'],
});
results.browser = browser.version();

async function unsupported(name, locale) {
  const context = await browser.newContext({ locale, viewport: { width: 800, height: 600 } });
  const page = await context.newPage();
  const fetched = [];
  page.on('request', (r) => fetched.push(new URL(r.url()).pathname));
  await page.addInitScript(STUBS[name]);
  await page.goto(`${origin}/index.html`);
  await page.waitForSelector('#stapel-unsupported:not([hidden])', { timeout: 10_000 }).catch(() => {});
  const seen = await page.evaluate(() => ({
    check: globalThis.stapelBrowserCheck,
    visible: !document.getElementById('stapel-unsupported').hidden,
    lang: document.getElementById('stapel-unsupported').getAttribute('lang'),
    title: document.querySelector('[data-stapel-text="title"]').textContent,
    missing: document.querySelector('[data-stapel-text="missing"]').textContent,
  }));
  const app = fetched.filter((p) => p.endsWith('.wasm') || p.endsWith('/app.js'));
  await page.screenshot({ path: join(reports, `unsupported-${name}-${locale}.png`) });
  await context.close();
  results.checker[`${name}/${locale}`] = { ...seen, fetched: app };
  expect(seen.visible && seen.check && !seen.check.supported, `${name} (${locale}): the static page is shown`);
  expect(JSON.stringify(seen.check && seen.check.missing) === JSON.stringify(EXPECTED_MISSING[name]),
    `${name} (${locale}): missing ${JSON.stringify(seen.check && seen.check.missing)} = ${JSON.stringify(EXPECTED_MISSING[name])}`);
  expect(app.length === 0, `${name} (${locale}): the app is never fetched (${app.join(', ')})`);
  expect(seen.title.length > 0 && seen.missing.length > 0, `${name} (${locale}): the page has its texts`);
  return seen;
}

for (const name of Object.keys(STUBS)) await unsupported(name, 'en-US');
const ru = await unsupported('no-webgl2', 'ru-RU');
expect(ru.lang === 'ru' && /браузер/.test(ru.title), `the page follows the browser language (ru: "${ru.title}")`);

// --- 2. the gallery, cold --------------------------------------------------------------------------------------
async function open(hash, shot) {
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 }, deviceScaleFactor: 1 });
  const page = await context.newPage();
  const errors = [];
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
  page.on('pageerror', (e) => errors.push(String(e)));
  const started = Date.now();
  await page.goto(`${origin}/index.html${hash}`);
  await page.waitForFunction(`globalThis.stapelShowcase && ${CANVAS}`, null, { timeout: 60_000 });
  // Two animation frames after the canvas exists: the first composition has been drawn.
  await page.evaluate(() => new Promise((ok) => requestAnimationFrame(() => requestAnimationFrame(ok))));
  const firstFrameMs = Date.now() - started;
  await page.waitForTimeout(1500);
  const state = await page.evaluate(() => ({
    check: globalThis.stapelBrowserCheck,
    showcase: globalThis.stapelShowcase,
  }));
  const canvas = await page.evaluate(`(() => { const c = ${CANVAS}; return c ? { width: c.width, height: c.height } : null; })()`);
  const png = await page.screenshot({ path: join(reports, shot) });
  await context.close();
  return { ...state, canvas, firstFrameMs, errors, unexpectedErrors: unexpected(errors), screenshotBytes: png.length };
}

const home = await open('', 'gallery-home.png');
results.gallery.home = home;
expect(home.check && home.check.supported, `the headless browser qualifies (${JSON.stringify(home.check)})`);
expect(home.showcase && home.showcase.stories > 0, `stories announced: ${home.showcase && home.showcase.stories} in ${home.showcase && home.showcase.catalogs} catalogues`);
expect(home.canvas && home.canvas.width > 0, `Compose draws into a canvas (${JSON.stringify(home.canvas)})`);
expect(home.unexpectedErrors.length === 0, `no console errors on the home page beyond the known upstream ones (${home.unexpectedErrors.join(' | ')})`);

const loads = [];
for (let i = 0; i < 3; i++) loads.push((await open('', `gallery-home-${i}.png`)).firstFrameMs);
results.gallery.coldFirstFrameMs = loads;

const glass = await open(`#${GLASS_STORY}`, 'glass-story.png');
results.gallery.glass = glass;
expect(glass.unexpectedErrors.length === 0, `the glass story draws without console errors beyond the known upstream ones (${glass.unexpectedErrors.join(' | ')})`);
expect(glass.screenshotBytes > 10_000, `the glass story screenshot is not blank (${glass.screenshotBytes} bytes)`);

// --- 4. history: the address follows the pages, back / forward / reload ---------------------------------------
{
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e)));
  const at = () => page.evaluate(() => ({ hash: location.hash, index: history.state && history.state.stapelIndex }));
  // The app has followed when the current entry carries its index and the address is the expected one.
  const settled = (hash, index) => page.waitForFunction(
    ([h, i]) => location.hash === h && history.state && history.state.stapelIndex === i, [hash, index], { timeout: 20_000 },
  ).then(() => true, () => false);
  await page.goto(`${origin}/index.html`);
  await page.waitForFunction(`globalThis.stapelShowcase && ${CANVAS}`, null, { timeout: 60_000 });
  const home = await at();
  results.history = { home };
  expect(home.index === 0 && home.hash.startsWith('#/'), `the first page writes its address and entry (${JSON.stringify(home)})`);
  const CATALOG = '#/c/ui';
  await page.evaluate((h) => { location.hash = h; }, CATALOG);
  expect(await settled(CATALOG, 1), `a typed address opens its page as a new entry (${JSON.stringify(await at())})`);
  await page.evaluate((h) => { location.hash = h; }, `#${GLASS_STORY}`);
  expect(await settled(`#${GLASS_STORY}`, 2), `a second page is the next entry (${JSON.stringify(await at())})`);
  await page.goBack();
  expect(await settled(CATALOG, 1), `back returns to the catalogue page (${JSON.stringify(await at())})`);
  await page.goForward();
  expect(await settled(`#${GLASS_STORY}`, 2), `forward reopens the story (${JSON.stringify(await at())})`);
  await page.reload();
  await page.waitForFunction(`globalThis.stapelShowcase && ${CANVAS}`, null, { timeout: 60_000 });
  expect(await settled(`#${GLASS_STORY}`, 2), `a reload on the deep address reopens the story in the same entry (${JSON.stringify(await at())})`);
  await page.screenshot({ path: join(reports, 'history-after-reload.png') });
  await page.goBack();
  expect(await settled(CATALOG, 1), `back after the reload returns to the page of that entry (${JSON.stringify(await at())})`);
  await page.goBack();
  expect(await settled(home.hash, 0), `back again reaches the first page (${JSON.stringify(await at())})`);
  await page.goBack();
  await page.waitForURL('about:blank', { timeout: 20_000 }).catch(() => {});
  expect(page.url() === 'about:blank', `back at the first page leaves the app (${page.url()})`);
  expect(unexpected(errors).length === 0, `no page errors while walking the history (${errors.join(' | ')})`);
  results.history.errors = errors;
  await context.close();
}

// --- 4b. a back before the app has drawn: two addresses typed a task apart right after the first draw, then
// back. The navigation is ahead of the composed display; the back still reaches the previous page.
{
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const page = await context.newPage();
  await page.goto(`${origin}/index.html`);
  await page.waitForFunction(`globalThis.stapelShowcase && ${CANVAS}`, null, { timeout: 60_000 });
  await page.evaluate(async ([c, g]) => {
    const task = () => new Promise((ok) => setTimeout(ok, 0));
    location.hash = c; await task();
    location.hash = g; await task();
    history.back();
  }, ['#/c/ui', `#${GLASS_STORY}`]);
  const ok = await page.waitForFunction(
    () => location.hash === '#/c/ui' && history.state && history.state.stapelIndex === 1, null, { timeout: 20_000 },
  ).then(() => true, () => false);
  const at = await page.evaluate(() => ({ hash: location.hash, index: history.state && history.state.stapelIndex }));
  await page.waitForTimeout(1_000);
  const still = await page.evaluate(() => location.hash);
  expect(ok && still === '#/c/ui', `a back right after two typed addresses returns to the first of them (${JSON.stringify(at)}, then ${still})`);
  await context.close();
}

// --- 5. the installable web app ------------------------------------------------------------------------------------
{
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const page = await context.newPage();
  await page.goto(`${origin}/index.html`);
  const pwa = await page.evaluate(async () => {
    const manifest = await (await fetch(document.querySelector('link[rel="manifest"]').getAttribute('href'))).json();
    const registration = await navigator.serviceWorker.ready;
    const precaches = (await caches.keys()).filter((k) => k.startsWith('stapel-pwa-'));
    return { name: manifest.name, display: manifest.display, icons: manifest.icons.map((i) => i.sizes), worker: registration.active && registration.active.scriptURL, precaches };
  }).catch((e) => ({ error: String(e) }));
  results.pwa = pwa;
  expect(pwa.display === 'standalone' && (pwa.icons || []).includes('512x512'), `the manifest is installable (${JSON.stringify(pwa)})`);
  expect(/sw\.js$/.test(pwa.worker || '') && (pwa.precaches || []).length === 1, `the worker is active with one versioned precache (${pwa.precaches})`);
  await context.close();
}

await browser.close();
server.close();
results.failures = failures;
await mkdir(reports, { recursive: true });
await writeFile(join(reports, 'results.json'), JSON.stringify(results, null, 2));
console.log(`cold first frame (ms): ${loads.join(', ')}; report: ${reports}`);
if (failures.length) {
  console.error(`${failures.length} expectation(s) failed`);
  process.exit(1);
}
