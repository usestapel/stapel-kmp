// The chat e2e suite in a browser (wasmJsBrowserTest): a headless Chrome with its own profile, the page served
// on a FIXED port, http://localhost:18790, because the stand admits exactly that origin (CORS with
// credentials and the WebSocket origin allow-list in stand/e2e_settings.py). The stand is http://localhost:18781:
// the same site, so the httpOnly SameSite=Lax session cookies travel with the page's credentialed calls.
// Karma moves to the next port when 18790 is taken; the test then fails on the origin check, naming it.

config.set({
  port: 18790,
  browsers: ["StapelChromeHeadless"],
  customLaunchers: {
    StapelChromeHeadless: {
      base: "Chrome",
      flags: [
        "--headless=new",
        "--no-first-run",
        "--no-default-browser-check",
        "--disable-dev-shm-usage",
        "--disable-background-timer-throttling",
        "--disable-renderer-backgrounding",
      ],
    },
  },
  client: Object.assign({}, config.client, {
    mocha: Object.assign({}, (config.client || {}).mocha, { timeout: 240000 }),
  }),
  captureTimeout: 120000,
  browserNoActivityTimeout: 300000,
  browserDisconnectTimeout: 60000,
  browserDisconnectTolerance: 0,
  processKillTimeout: 10000,
});
