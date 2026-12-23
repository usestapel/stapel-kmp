// Webpack loader for the browser-test bundle's `skiko.mjs` (wired by ../stapel.js).
//
// `skiko.mjs` starts loading `skiko.wasm` when it is imported and publishes the promise as `awaitSkiko`
// without waiting for it. The test entry imports the module and starts the tests at once, so a test bundle
// that compiles faster than Skiko would run every Compose UI test against missing Skia functions. The
// appended top-level await makes every importer of `skiko.mjs`, the test entry included, wait for Skiko.
module.exports = function (source) {
  if (!/export const awaitSkiko\b/.test(source)) {
    throw new Error("await-skiko loader: skiko.mjs no longer exports `awaitSkiko`; the browser tests cannot wait for Skiko");
  }
  return source + "\nawait awaitSkiko;\n";
};
