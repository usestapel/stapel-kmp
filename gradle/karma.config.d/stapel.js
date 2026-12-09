// Merged into every module's generated karma.conf.js (build-logic: useConfigDirectory).
//
// Timeouts: the first test of a Compose module loads and compiles Skiko's wasm (several MB) before any
// test code runs; Mocha's default 2 s per test is not enough for that first one, nor on a loaded machine.
//
// Browser: a headless Chrome started by Karma with a fresh profile; never an existing browser. The binary is
// $CHROME_BIN (build-logic fails the task up front when it is missing). The fixed DevTools port of
// karma-chrome-launcher's ChromeHeadless is dropped so parallel test tasks do not compete for it.
//
// Test server: `/stapel-test/echo` answers with the request's method, headers (cookie included) and body as
// JSON. stapel-network's browser test reads it to prove that the transport sends no cookies.

config.set({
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
        "--enable-unsafe-swiftshader",
      ],
    },
  },
  client: Object.assign({}, config.client, {
    mocha: Object.assign({}, (config.client || {}).mocha, { timeout: 60000 }),
  }),
  captureTimeout: 120000,
  browserNoActivityTimeout: 300000,
  browserDisconnectTimeout: 60000,
  browserDisconnectTolerance: 1,
  processKillTimeout: 10000,
});

function stapelEchoFactory() {
  return function (req, res, next) {
    if (!req.url || req.url.indexOf("/stapel-test/echo") !== 0) return next();
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      const body = JSON.stringify({
        method: req.method,
        url: req.url,
        headers: req.headers,
        body: Buffer.concat(chunks).toString("utf8"),
      });
      res.setHeader("Content-Type", "application/json");
      res.setHeader("Cache-Control", "no-store");
      // A cookie the browser would store and send back if the transport let it (credentials "omit" must not).
      res.setHeader("Set-Cookie", "stapel_echo=set-by-server; Path=/; SameSite=Lax");
      res.end(body);
    });
  };
}

config.plugins = (config.plugins || ["karma-*"]).concat([
  { "middleware:stapelEcho": ["factory", stapelEchoFactory] },
]);
config.beforeMiddleware = (config.beforeMiddleware || []).concat(["stapelEcho"]);

// Compose resources: the test page loads them from `/composeResources/…` like an app page does; Karma
// serves the copies the test build put next to the test bundle.
(function () {
  const path = require("path");
  const fs = require("fs");
  const resources = path.join(config.basePath, "kotlin", "composeResources");
  if (!fs.existsSync(resources)) return;
  config.files = (config.files || []).concat([{ pattern: resources + "/**/*", included: false, served: true, watched: false, nocache: true }]);
  config.proxies = Object.assign({}, config.proxies, { "/composeResources/": "/absolute" + resources + "/" });
})();
