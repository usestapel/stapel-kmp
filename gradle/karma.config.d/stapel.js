// Merged into every module's generated karma.conf.js (build-logic: useConfigDirectory).
//
// Skiko: a Compose test bundle starts its tests only after Skiko's wasm (several MB) is loaded, through
// loaders/await-skiko.js (see there).
//
// Timeouts: Mocha's default 2 s per test is not enough for the first Compose test, nor on a loaded machine.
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
      ].concat(
        // A module whose tests record (stapel-audio-platform) sets STAPEL_FAKE_MEDIA=1 on its test task:
        // Chrome's synthetic microphone (a beep) and the permission prompt answered "allow".
        process.env.STAPEL_FAKE_MEDIA === "1"
          ? ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream", "--autoplay-policy=no-user-gesture-required"]
          : [],
      ),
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

// `skiko.mjs` of this module's test bundle waits for Skiko. basePath is build/wasm/packages/<module> under the
// root project.
(function () {
  const path = require("path");
  const fs = require("fs");
  const loader = path.resolve(config.basePath, "../../../..", "gradle/karma.config.d/loaders/await-skiko.js");
  if (!fs.existsSync(loader)) throw new Error("await-skiko loader not found at " + loader);
  config.webpack.module.rules.push({ test: /[\\/]kotlin[\\/]skiko\.mjs$/, use: [loader] });
})();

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

// A second origin and a WebSocket server for the cookie and socket tests (stapel-network, stapel-realtime,
// stapel-session). Both listen on loopback on ports the system picks; `/stapel-test/ports` tells the page.
// The page is `http://localhost:<karma port>`; the second origin is `http://localhost:<port>`: same site (the
// browser sends the page's cookies there when a request includes credentials), another origin (CORS applies).
//
// Second origin, `/echo`: like `/stapel-test/echo`, with CORS that admits credentials for the calling origin,
// so a request with `credentials: "include"` would deliver the cookie: the tests prove the transport omits it.
// Same-origin session routes (`/stapel-test/session/*`, a fake backend for cookie sessions):
//   POST login   -> sets the httpOnly `stapel_test_jwt` and the readable `stapel_test_hint`, answers 200
//   GET  me      -> 200 with the cookie value when `stapel_test_jwt` came, else 401
//   POST logout  -> clears both cookies
// Media download (`/stapel-test/media/<case>/*`; a test picks its own <case>, so parallel tests stay apart):
//   GET link  -> 302 with a relative Location to `file`
//   GET away  -> 302 to `/media/<case>/file` on the second origin
//   GET file  -> 200 audio/webm without CORS headers (the second origin's has them)
//   GET seen  -> what `file` received, on both origins: [{origin, method, authorization, cookie, asked}], where
//                `asked` is a preflight's Access-Control-Request-Headers
// WebSocket server, by path:
//   /ws/echo?protocol=1|0  -> first frame: JSON of the handshake (cookie, protocol, origin); then echoes text;
//                             a text `close:<code>:<reason>` closes with that code. `protocol=1` selects
//                             `bearer` when the client offered it, `0` selects none.
//   /ws/refuse             -> the upgrade is refused with HTTP 403 (a backend closing before accept)
//   /ws/rt/<key>?closes=c1,c2,...  -> the realtime v1 protocol: `hello` is answered `welcome{server_seq: 0}`
//                             and `replay_done`; connection n of <key> is closed with code c_n right after
//                             the welcome while the list lasts, then stays open; `ping` texts get `pong`.
//                             A text frame of type `echo` is answered with a `live` frame of seq+1.
(function () {
  const http = require("http");
  const crypto = require("crypto");
  let WebSocketServer = null;
  try {
    WebSocketServer = require("ws").WebSocketServer;
  } catch (e) {
    WebSocketServer = null;
  }
  const ports = { http: 0, ws: 0 };

  const mediaSeen = {};
  const mediaBytes = Buffer.from([0x1a, 0x45, 0xdf, 0xa3, 1, 2, 3, 4]);
  function recordMedia(where, name, req) {
    (mediaSeen[name] = mediaSeen[name] || []).push({
      origin: where,
      method: req.method,
      authorization: req.headers.authorization || null,
      cookie: req.headers.cookie || null,
      asked: req.headers["access-control-request-headers"] || null,
    });
  }
  function sendMedia(res) {
    res.setHeader("Content-Type", "audio/webm");
    res.setHeader("Cache-Control", "no-store");
    res.end(mediaBytes);
  }

  const second = http.createServer((req, res) => {
    const media = /^\/media\/([^/?]+)\/file/.exec(req.url || "");
    if (media) recordMedia("second", media[1], req);
    const origin = req.headers.origin || "";
    if (origin) {
      res.setHeader("Access-Control-Allow-Origin", origin);
      res.setHeader("Access-Control-Allow-Credentials", "true");
      res.setHeader("Access-Control-Allow-Headers", req.headers["access-control-request-headers"] || "*");
      res.setHeader("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE");
      res.setHeader("Vary", "Origin");
    }
    if (req.method === "OPTIONS") {
      res.statusCode = 204;
      return res.end();
    }
    if (media) return sendMedia(res);
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      res.setHeader("Content-Type", "application/json");
      res.setHeader("Cache-Control", "no-store");
      res.setHeader("Set-Cookie", "stapel_second=set-by-second; Path=/; SameSite=Lax");
      res.end(JSON.stringify({ method: req.method, url: req.url, headers: req.headers, body: Buffer.concat(chunks).toString("utf8") }));
    });
  });
  second.listen(0, "localhost", () => {
    ports.http = second.address().port;
  });
  second.unref();

  if (WebSocketServer) {
    const counters = {};
    const wsHttp = http.createServer((req, res) => {
      res.statusCode = 426;
      res.end();
    });
    wsHttp.on("upgrade", (req, socket, head) => {
      if (req.url.indexOf("/ws/refuse") === 0) {
        socket.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        socket.destroy();
        return;
      }
      wss.handleUpgrade(req, socket, head, (ws) => wss.emit("connection", ws, req));
    });
    const wss = new WebSocketServer({
      noServer: true,
      handleProtocols: (protocols, req) => {
        if (req.url.indexOf("protocol=0") >= 0) return false;
        return protocols.has("bearer") ? "bearer" : false;
      },
    });
    wss.on("connection", (ws, req) => {
      const url = new URL(req.url, "http://localhost");
      if (url.pathname === "/ws/echo") {
        ws.send(JSON.stringify({ cookie: req.headers.cookie || null, protocol: req.headers["sec-websocket-protocol"] || null, origin: req.headers.origin || null }));
        ws.on("message", (data) => {
          const text = data.toString();
          if (text.indexOf("close:") === 0) {
            const parts = text.split(":");
            ws.close(parseInt(parts[1], 10), parts.slice(2).join(":"));
          } else {
            ws.send(text);
          }
        });
        return;
      }
      if (url.pathname.indexOf("/ws/rt/") === 0) {
        const key = url.pathname.substring("/ws/rt/".length);
        const n = (counters[key] = (counters[key] || 0) + 1);
        const closes = (url.searchParams.get("closes") || "").split(",").filter((c) => c.length > 0);
        let seq = 0;
        ws.on("message", (data) => {
          let frame;
          try {
            frame = JSON.parse(data.toString());
          } catch (e) {
            return;
          }
          const stream = frame.stream;
          if (frame.type === "hello") {
            ws.send(JSON.stringify({ v: 1, type: "welcome", stream: stream, payload: { server_seq: seq } }));
            ws.send(JSON.stringify({ v: 1, type: "replay_done", stream: stream, payload: { up_to_seq: seq } }));
            if (n <= closes.length) setTimeout(() => ws.close(parseInt(closes[n - 1], 10), "scripted"), 20);
          } else if (frame.type === "echo") {
            seq += 1;
            ws.send(JSON.stringify({ v: 1, type: "live", stream: stream, seq: seq, payload: frame.payload || {} }));
          } else if (frame.type === "ping") {
            ws.send(JSON.stringify({ v: 1, type: "pong", stream: stream, payload: {} }));
          }
        });
        return;
      }
      ws.close(4404, "unknown path");
    });
    wsHttp.listen(0, "localhost", () => {
      ports.ws = wsHttp.address().port;
    });
    wsHttp.unref();
  }

  function cookieValue(req, name) {
    const raw = req.headers.cookie || "";
    const found = raw.split(";").map((c) => c.trim()).find((c) => c.indexOf(name + "=") === 0);
    return found ? found.substring(name.length + 1) : null;
  }

  function stapelTestRoutesFactory() {
    return function (req, res, next) {
      if (!req.url) return next();
      if (req.url.indexOf("/stapel-test/ports") === 0) {
        res.setHeader("Content-Type", "application/json");
        res.setHeader("Cache-Control", "no-store");
        return res.end(JSON.stringify(ports));
      }
      const media = /^\/stapel-test\/media\/([^/?]+)\/(link|away|file|seen)$/.exec(req.url);
      if (media && media[2] === "file") {
        recordMedia("page", media[1], req);
        return sendMedia(res);
      }
      if (media && media[2] === "seen") {
        res.setHeader("Content-Type", "application/json");
        res.setHeader("Cache-Control", "no-store");
        return res.end(JSON.stringify(mediaSeen[media[1]] || []));
      }
      if (media) {
        res.statusCode = 302;
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("Location", media[2] === "link" ? "/stapel-test/media/" + media[1] + "/file" : "http://localhost:" + ports.http + "/media/" + media[1] + "/file");
        return res.end();
      }
      if (req.url.indexOf("/stapel-test/session/") !== 0) return next();
      res.setHeader("Content-Type", "application/json");
      res.setHeader("Cache-Control", "no-store");
      const route = req.url.substring("/stapel-test/session/".length).split("?")[0];
      if (route === "login" && req.method === "POST") {
        const value = crypto.randomBytes(8).toString("hex");
        res.setHeader("Set-Cookie", [
          "stapel_test_jwt=" + value + "; Path=/; HttpOnly; SameSite=Lax",
          "stapel_test_hint=1; Path=/; SameSite=Lax",
        ]);
        return res.end(JSON.stringify({ ok: true }));
      }
      if (route === "me") {
        const jwt = cookieValue(req, "stapel_test_jwt");
        res.statusCode = jwt ? 200 : 401;
        return res.end(JSON.stringify({ jwt: jwt, csrf: req.headers["x-requested-with"] || null }));
      }
      if (route === "logout" && req.method === "POST") {
        res.setHeader("Set-Cookie", [
          "stapel_test_jwt=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax",
          "stapel_test_hint=; Path=/; Max-Age=0; SameSite=Lax",
        ]);
        return res.end(JSON.stringify({ ok: true, csrf: req.headers["x-requested-with"] || null }));
      }
      res.statusCode = 404;
      return res.end("{}");
    };
  }

  config.plugins = config.plugins.concat([{ "middleware:stapelTestRoutes": ["factory", stapelTestRoutesFactory] }]);
  config.beforeMiddleware = config.beforeMiddleware.concat(["stapelTestRoutes"]);
})();
