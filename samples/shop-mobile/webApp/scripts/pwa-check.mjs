// The installable web app over a served production build (stapelPwa): the manifest as the page links it,
// the worker registered and controlling, the page script's state, a pushed message handled by the shipped
// worker and posted to the page (CDP ServiceWorker.deliverPushMessage; whether the headless browser displays
// the notification is printed, not asserted), the offline page when the server is gone, and a new
// build waiting until the page applies it. `server` is { origin, down(bool), swSuffix(string) }.
export async function checkPwa(browser, server, expect, results) {
  const context = await browser.newContext({ viewport: { width: 1024, height: 768 } });
  try {
    await context.grantPermissions(['notifications'], { origin: server.origin });
    const page = await context.newPage();
    await page.goto(`${server.origin}/index.html`);
    const manifestHref = await page.evaluate(() => document.querySelector('link[rel="manifest"]')?.getAttribute('href'));
    expect(manifestHref === 'manifest.webmanifest', `the page links its manifest (${manifestHref})`);
    const manifest = await page.evaluate(async () => (await fetch('manifest.webmanifest')).json());
    const sizes = (manifest.icons || []).map((i) => i.sizes);
    expect(manifest.display === 'standalone' && sizes.includes('192x192') && sizes.includes('512x512'), `the manifest is installable (${manifest.name}, ${sizes.join(' ')})`);
    const icon = await page.evaluate(async () => (await fetch('icons/icon-512.png')).headers.get('content-type'));
    expect(icon === 'image/png', 'the 512 px icon is served');

    const controlled = await page.evaluate(async () => {
      const registration = await navigator.serviceWorker.ready;
      if (!navigator.serviceWorker.controller) await new Promise((ok) => navigator.serviceWorker.addEventListener('controllerchange', ok, { once: true }));
      return { script: registration.active && registration.active.scriptURL, controlled: !!navigator.serviceWorker.controller };
    });
    expect(controlled.controlled && /sw\.js$/.test(controlled.script), `the worker is active and controls the page (${controlled.script})`);
    const state = await page.evaluate(() => ({ install: globalThis.__stapelPwa.state.install, update: globalThis.__stapelPwa.state.update }));
    results.pwaState = state;
    expect(['unsupported', 'prompt'].includes(state.install) && state.update === 'current', `the page script reports install=${state.install}, update=${state.update}`);
    const caches = await page.evaluate(async () => (await caches.keys()).filter((k) => k.startsWith('stapel-pwa-')));
    expect(caches.length === 1, `one versioned precache (${caches.join(', ')})`);
    results.pwaCache = caches[0];

    // A push the backend's shape describes, delivered to the shipped worker.
    const cdp = await context.newCDPSession(page);
    const registrations = [];
    cdp.on('ServiceWorker.workerRegistrationUpdated', (e) => registrations.push(...e.registrations));
    await cdp.send('ServiceWorker.enable');
    await page.waitForTimeout(300);
    const registration = registrations.find((r) => !r.isDeleted && r.scopeURL.startsWith(server.origin));
    if (registration) {
      results.notificationPermission = await page.evaluate(() => Notification.permission);
      await page.evaluate(() => {
        globalThis.__pushes = [];
        navigator.serviceWorker.addEventListener('message', (e) => { if (e.data && e.data.type === 'stapel.push' && e.data.push) globalThis.__pushes.push(e.data.push); });
      });
      await cdp.send('ServiceWorker.deliverPushMessage', {
        origin: server.origin,
        registrationId: registration.registrationId,
        data: JSON.stringify({ title: 'New message', body: 'Hello from the shop', data: { url: `${server.origin}/index.html#/chat`, group: 'messages' } }),
      });
      const seen = await page.waitForFunction(() => globalThis.__pushes.length ? globalThis.__pushes[0] : null, null, { timeout: 10000 })
        .then((h) => h.jsonValue(), () => null);
      results.pushSeen = seen;
      expect(seen && seen.title === 'New message' && seen.data.group === 'messages', `a pushed message reaches the shipped worker and the page (${JSON.stringify(seen)})`);
      const shown = await page.evaluate(async () => (await (await navigator.serviceWorker.ready).getNotifications()).map((n) => ({ title: n.title, tag: n.tag })));
      console.log(`info notification permission ${results.notificationPermission}; displayed ${seen && seen.displayed}; notifications ${JSON.stringify(shown)}`);
    } else {
      expect(false, 'CDP lists the worker registration');
    }
    results.pushSubscribe = await page.evaluate(async () => {
      try {
        const r = await navigator.serviceWorker.ready;
        const key = 'BEl62iUYgUivxIkv69yViEuiBIa-Ib9-SkvMeAtA3LFgDzkrxZJjSgSnfckjBJuBkr3qBUYIHBQFLXYp5Nksh8U';
        const pad = '='.repeat((4 - key.length % 4) % 4);
        const bytes = Uint8Array.from(atob(key.replace(/-/g, '+').replace(/_/g, '/') + pad), (c) => c.charCodeAt(0));
        const s = await r.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: bytes });
        return 'subscribed ' + new URL(s.endpoint).host;
      } catch (e) { return 'refused: ' + e.name + ' ' + e.message; }
    });
    console.log(`info push subscription in this Chrome: ${results.pushSubscribe}`);

    // The server is gone: a navigation gets the offline page from the precache.
    server.down(true);
    await page.goto(`${server.origin}/index.html?offline=1`).catch(() => null);
    const offline = await page.waitForSelector('[data-stapel-offline]', { timeout: 10000 }).then(() => true, () => false);
    expect(offline, 'with the server gone a navigation shows the offline page');
    server.down(false);

    // A new build: its worker installs and waits; the page applies it and reloads once, on a quiet page.
    // PWA_BUSY_ROUND=1 adds a round with the page's own requests reaching the running worker as the switch
    // starts: Chromium restarts that worker and holds the activation, under DevTools indefinitely; that round
    // reproduces an open defect (it fails in about half the runs) and is not part of the default check.
    const rounds = process.env.PWA_BUSY_ROUND === '1' ? [[1, false], [2, true]] : [[1, false]];
    for (const [round, racing] of rounds) {
      await page.goto(`${server.origin}/index.html`);
      await page.evaluate(() => navigator.serviceWorker.ready);
      server.swSuffix(`\n// next build ${round}\n`);
      await page.evaluate(() => globalThis.__stapelPwa.checkForUpdate());
      const waiting = await page.waitForFunction(() => globalThis.__stapelPwa.state.update === 'waiting', null, { timeout: 30000 }).then(() => true, () => false);
      expect(waiting, `a new build waits instead of taking over (${racing ? 'busy' : 'quiet'} page)`);
      const before = await page.evaluate(() => { const r = globalThis.__stapelPwa.state.registration; return { waiting: !!(r && r.waiting), state: r && r.waiting && r.waiting.state }; });
      const reloaded = page.waitForEvent('load', { timeout: 30000 }).then(() => true, () => false);
      const applied = await page.evaluate((busy) => {
        const ok = globalThis.__stapelPwa.applyUpdate();
        if (busy) for (let i = 0; i < 10; i++) setTimeout(() => fetch(`icons/icon-192.png?busy=${i}`).catch(() => null), i * 2);
        return ok;
      }, racing);
      const didReload = await reloaded;
      expect(applied && didReload, `applying it reloads the page into the new build (${racing ? 'busy' : 'quiet'} page; waiting ${JSON.stringify(before)}, applied ${applied}, reloaded ${didReload})`);
      // Bounded: a page whose navigation is held by a stuck worker never resolves `ready`.
      const after = await Promise.race([
        page.evaluate(async () => {
          await navigator.serviceWorker.ready;
          return globalThis.__stapelPwa.state.update;
        }),
        new Promise((ok) => setTimeout(() => ok('no answer within 30 s'), 30000)),
      ]).catch((e) => `failed: ${e.message}`);
      expect(after === 'current', `after the reload the page runs the newest build (${racing ? 'busy' : 'quiet'} page: ${after})`);
    }
    server.swSuffix('');
  } finally {
    await context.close();
  }
}
