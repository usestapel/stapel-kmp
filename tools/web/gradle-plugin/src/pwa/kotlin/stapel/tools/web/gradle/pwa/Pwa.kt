package stapel.tools.web.gradle.pwa

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO

// Shared by the published `io.github.usestapel.web` plugin and the repository's `stapel.web-app` convention
// (build-logic compiles this directory too): one generator for every Stapel web app.

/**
 * `stapelPwa { }`: the installable web app, off until [enabled]. The production distribution
 * (`wasmJsBrowserDistribution`) then also holds `manifest.webmanifest`, `sw.js`, `pwa.js`, `offline.html`
 * and the icons, and its `index.html` links them.
 */
public abstract class StapelPwaExtension {
    /** Off by default: a web app is installable only when it says so. */
    public abstract val enabled: Property<Boolean>

    /** The installed app's name (manifest `name`, the iOS home-screen title). */
    public abstract val name: Property<String>

    /** The name under the icon; [name] when unset. */
    public abstract val shortName: Property<String>

    /** Manifest `description`; none when unset. */
    public abstract val description: Property<String>

    /** The browser chrome's colour (`theme-color`, manifest `theme_color`), `#rrggbb`: the app's own, required. */
    public abstract val themeColor: Property<String>

    /** The splash background (manifest `background_color`), `#rrggbb`: the app's own, required. */
    public abstract val backgroundColor: Property<String>

    /** A square PNG of at least 512 px scaled to every icon size; without it a plain icon is drawn from [name]. */
    public abstract val icon: RegularFileProperty

    /** The page language (manifest `lang`, the offline page). */
    public abstract val lang: Property<String>

    /** The offline page's heading. */
    public abstract val offlineTitle: Property<String>

    /** The offline page's line under the heading. */
    public abstract val offlineBody: Property<String>

    /** The offline page's retry button. */
    public abstract val offlineRetry: Property<String>
}

/** Registers [StapelPwaExtension] as `stapelPwa` and generates the PWA files after the production distribution. */
public fun Project.installStapelPwa(): StapelPwaExtension {
    val ext = extensions.create("stapelPwa", StapelPwaExtension::class.java)
    ext.enabled.convention(false)
    ext.lang.convention("en")
    ext.offlineTitle.convention("You are offline")
    ext.offlineBody.convention("This page needs a connection. Check it and try again.")
    ext.offlineRetry.convention("Try again")
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        tasks.matching { it.name == "wasmJsBrowserDistribution" }.configureEach(
            object : Action<Task> {
                override fun execute(task: Task) {
                    task.inputs.property("stapelPwa.enabled", ext.enabled)
                    task.inputs.property("stapelPwa.config", provider { if (ext.enabled.get()) ext.toSpec().fingerprint() else "" })
                    task.inputs.files(ext.icon).optional().withPropertyName("stapelPwa.icon")
                    val outputs = task.outputs.files
                    val path = task.path
                    task.doLast(
                        "stapelPwa",
                        object : Action<Task> {
                            override fun execute(ignored: Task) {
                                if (!ext.enabled.get()) return
                                val dir = outputs.files.singleOrNull { it.isDirectory }
                                    ?: throw GradleException("stapelPwa: $path has no single output directory")
                                writePwa(dir, ext.toSpec())
                            }
                        },
                    )
                }
            },
        )
    }
    return ext
}

/** What the generator needs, resolved. */
public class PwaSpec(
    public val name: String,
    public val shortName: String,
    public val description: String?,
    public val themeColor: String,
    public val backgroundColor: String,
    public val icon: File?,
    public val lang: String,
    public val offlineTitle: String,
    public val offlineBody: String,
    public val offlineRetry: String,
) {
    internal fun fingerprint(): String =
        listOf(name, shortName, description, themeColor, backgroundColor, lang, offlineTitle, offlineBody, offlineRetry).joinToString("\u0000")
}

private fun StapelPwaExtension.toSpec(): PwaSpec {
    val name = name.orNull?.takeIf { it.isNotBlank() } ?: throw GradleException("stapelPwa: set name (the installed app's name)")
    for ((label, colour) in listOf("themeColor" to themeColor.orNull, "backgroundColor" to backgroundColor.orNull)) {
        if (colour == null || !HEX.matches(colour)) throw GradleException("stapelPwa: set $label to the app's #rrggbb (not $colour)")
    }
    return PwaSpec(
        name = name,
        shortName = shortName.orNull?.takeIf { it.isNotBlank() } ?: name,
        description = description.orNull,
        themeColor = themeColor.get(),
        backgroundColor = backgroundColor.get(),
        icon = icon.orNull?.asFile,
        lang = lang.get(),
        offlineTitle = offlineTitle.get(),
        offlineBody = offlineBody.get(),
        offlineRetry = offlineRetry.get(),
    )
}

private val HEX = Regex("#[0-9a-fA-F]{6}")

/** The icon sizes written to `icons/`: the manifest's 192 and 512 (also maskable) and iOS's 180. */
public val PWA_ICON_SIZES: List<Int> = listOf(180, 192, 512)

/** Files the worker never precaches: source maps, licences, the worker itself. */
internal fun precached(relative: String): Boolean =
    !relative.endsWith(".map") && !relative.endsWith(".LICENSE.txt") && relative != SW_FILE

internal const val SW_FILE = "sw.js"

/**
 * Writes the PWA into the distribution [dir]: icons, manifest, offline page, the page script, the worker
 * (precaching every file, its cache named by the hash of their contents) and the head tags in `index.html`.
 */
public fun writePwa(dir: File, spec: PwaSpec) {
    val index = File(dir, "index.html")
    if (!index.isFile) throw GradleException("stapelPwa: ${index.path} is missing (the page must be in the distribution)")
    File(dir, "icons").mkdirs()
    val source = spec.icon?.let { ImageIO.read(it) ?: throw GradleException("stapelPwa: ${it.path} is not an image") }
    if (source != null && (source.width < 512 || source.width != source.height)) {
        throw GradleException("stapelPwa: the icon must be square and at least 512 px (${source.width}x${source.height})")
    }
    for (size in PWA_ICON_SIZES) {
        val image = source?.let { scaled(it, size) } ?: drawnIcon(spec.name, spec.themeColor, size)
        ImageIO.write(image, "png", File(dir, "icons/icon-$size.png"))
    }
    File(dir, "manifest.webmanifest").writeText(manifestJson(spec))
    File(dir, "offline.html").writeText(offlinePage(spec))
    File(dir, PWA_SCRIPT_FILE).writeText(PWA_SCRIPT)
    index.writeText(withHeadTags(index.readText(), spec))
    val files = dir.walkTopDown().filter { it.isFile }
        .map { it.relativeTo(dir).invariantSeparatorsPath to it }
        .filter { (relative, _) -> precached(relative) }
        .sortedBy { it.first }
        .toList()
    val hash = contentHash(files.map { (relative, file) -> relative to file.readBytes() })
    File(dir, SW_FILE).writeText(serviceWorker(hash, files.map { it.first }))
}

/** The first 16 hex digits of SHA-256 over each path and its bytes, in order. */
internal fun contentHash(files: List<Pair<String, ByteArray>>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for ((path, bytes) in files) {
        digest.update(path.toByteArray())
        digest.update(0)
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }.take(16)
}

private fun scaled(source: BufferedImage, size: Int): BufferedImage {
    val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.drawImage(source, 0, 0, size, size, null)
    g.dispose()
    return out
}

/** A full-bleed square in [colour] with the name's initial centred inside the maskable safe zone. */
private fun drawnIcon(name: String, colour: String, size: Int): BufferedImage {
    val background = Color.decode(colour)
    val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = background
    g.fillRect(0, 0, size, size)
    val luminance = (0.299 * background.red + 0.587 * background.green + 0.114 * background.blue) / 255
    g.color = if (luminance > 0.6) Color.BLACK else Color.WHITE
    g.font = Font(Font.SANS_SERIF, Font.BOLD, size * 2 / 5)
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
    val metrics = g.fontMetrics
    g.drawString(initial, (size - metrics.stringWidth(initial)) / 2, (size - metrics.height) / 2 + metrics.ascent)
    g.dispose()
    return out
}

private fun json(value: String): String = buildString {
    append('"')
    for (c in value) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }
    append('"')
}

private fun html(value: String): String =
    value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** The manifest: relative `id`, `start_url` and `scope` (the app may live under any path), standalone. */
internal fun manifestJson(spec: PwaSpec): String = buildString {
    appendLine("{")
    appendLine("  \"id\": \"./\",")
    appendLine("  \"name\": ${json(spec.name)},")
    appendLine("  \"short_name\": ${json(spec.shortName)},")
    spec.description?.let { appendLine("  \"description\": ${json(it)},") }
    appendLine("  \"lang\": ${json(spec.lang)},")
    appendLine("  \"start_url\": \"./\",")
    appendLine("  \"scope\": \"./\",")
    appendLine("  \"display\": \"standalone\",")
    appendLine("  \"theme_color\": ${json(spec.themeColor)},")
    appendLine("  \"background_color\": ${json(spec.backgroundColor)},")
    appendLine("  \"icons\": [")
    appendLine("    { \"src\": \"icons/icon-192.png\", \"sizes\": \"192x192\", \"type\": \"image/png\", \"purpose\": \"any\" },")
    appendLine("    { \"src\": \"icons/icon-512.png\", \"sizes\": \"512x512\", \"type\": \"image/png\", \"purpose\": \"any\" },")
    appendLine("    { \"src\": \"icons/icon-512.png\", \"sizes\": \"512x512\", \"type\": \"image/png\", \"purpose\": \"maskable\" }")
    appendLine("  ]")
    appendLine("}")
}

internal const val HEAD_MARKER = "<!-- stapel-pwa -->"

/** [page] with the manifest, theme colour, iOS tags and the page script before `</head>` (once). */
internal fun withHeadTags(page: String, spec: PwaSpec): String {
    if (page.contains(HEAD_MARKER)) return page
    val at = page.indexOf("</head>")
    if (at < 0) throw GradleException("stapelPwa: index.html has no </head>")
    val tags = """
  $HEAD_MARKER
  <link rel="manifest" href="manifest.webmanifest">
  <meta name="theme-color" content="${html(spec.themeColor)}">
  <meta name="mobile-web-app-capable" content="yes">
  <meta name="apple-mobile-web-app-capable" content="yes">
  <meta name="apple-mobile-web-app-title" content="${html(spec.shortName)}">
  <meta name="apple-mobile-web-app-status-bar-style" content="default">
  <link rel="apple-touch-icon" href="icons/icon-180.png">
  <link rel="icon" type="image/png" sizes="192x192" href="icons/icon-192.png">
  <script src="$PWA_SCRIPT_FILE"></script>
""".trimEnd() + "\n"
    return page.substring(0, at) + tags + page.substring(at)
}

internal fun offlinePage(spec: PwaSpec): String = """<!DOCTYPE html>
<html lang="${html(spec.lang)}">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="theme-color" content="${html(spec.themeColor)}">
  <title>${html(spec.name)}</title>
  <style>
    body { margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
      font: 16px/1.5 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; color: #1f2328; background: ${spec.backgroundColor}; }
    main { max-width: 28rem; padding: 2rem 1.5rem; text-align: center; }
    h1 { font-size: 1.5rem; line-height: 1.25; margin: 0 0 .75rem; }
    button { font: inherit; padding: .6rem 1.4rem; border-radius: 999px; border: 0; cursor: pointer;
      background: ${spec.themeColor}; color: #fff; box-shadow: inset 0 0 0 1px rgba(0,0,0,.15); }
    @media (prefers-color-scheme: dark) { body { color: #e6edf3; background: #0d1117; } }
  </style>
</head>
<body>
  <main data-stapel-offline>
    <h1>${html(spec.offlineTitle)}</h1>
    <p>${html(spec.offlineBody)}</p>
    <button type="button" onclick="location.reload()">${html(spec.offlineRetry)}</button>
  </main>
</body>
</html>
"""

/**
 * The service worker. Install precaches [files] into `stapel-pwa-<hash>` (a new build is a new worker that
 * waits until the page asks it to take over: `STAPEL_SKIP_WAITING`); activate drops older caches.
 * Same-origin GETs of precached files come from the cache; navigations go to the network and fall back
 * to `offline.html`; everything else passes through. Push shows the notification (stapel-notifications'
 * `{title, body, data}` and FCM's `{notification, data}`; `data.group` is the tag) and posts it to the
 * open windows as `{type: 'stapel-push', id, title, body, data, displayed}` (FCM's `fcmOptions.link`
 * stands in for a missing `data.url`). A click targets `data.url` when it is same-origin, else the app's
 * start page: an app window is focused and asked to route it (`{type: 'stapel-push-open', …}`, answered
 * `{handled}` on the message's port within [OPEN_ANSWER_MS]); one that does not answer is navigated; with
 * no app window a new one opens.
 */
internal fun serviceWorker(hash: String, files: List<String>): String {
    val list = files.joinToString(",\n  ") { json(it) }
    return """// Generated by stapelPwa. Build $hash.
const CACHE = 'stapel-pwa-$hash';
const PRECACHE = [
  $list
];
const OFFLINE = 'offline.html';

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(PRECACHE.map((u) => new Request(u, { cache: 'reload' })))));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k.startsWith('stapel-pwa-') && k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener('message', (event) => {
  if (event.data && event.data.type === 'STAPEL_SKIP_WAITING') self.skipWaiting();
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  if (request.mode === 'navigate') {
    event.respondWith(fetch(request).catch(() => caches.open(CACHE).then((cache) => cache.match(OFFLINE))
      .then((page) => page || Response.error())));
    return;
  }
  event.respondWith(caches.open(CACHE).then((cache) => cache.match(request)).then((hit) => hit || fetch(request)));
});

self.addEventListener('push', (event) => {
  let payload = {};
  if (event.data) {
    try { payload = event.data.json(); } catch (e) { payload = { body: event.data.text() }; }
  }
  const shown = payload.notification || payload;
  const data = Object.assign({}, payload.data || {});
  // FCM web: the server sets fcm_options.link only for a same-origin link; data.url is the canonical one.
  const fcm = payload.fcmOptions || payload.fcm_options || {};
  if (typeof data.url !== 'string' && typeof fcm.link === 'string') data.url = fcm.link;
  const id = payload.fcmMessageId || payload.messageId || data.notification_id || null;
  const title = shown.title || '';
  const body = shown.body || '';
  // Always shown, the app open too: a browser (iOS above all) may end a subscription whose pushes are not.
  const options = { body: body, data: data, tag: data.group || undefined, icon: shown.icon || 'icons/icon-192.png' };
  if (shown.badge) options.badge = shown.badge;
  event.waitUntil(self.registration.showNotification(title, options)
    .then(() => true, () => false)
    .then((displayed) => self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windows) => {
      for (const w of windows) w.postMessage({ type: 'stapel-push', id: id, title: title, body: body, data: data, displayed: displayed });
    })));
});

// Asks an app window to route the tap itself; true when it answered that it did.
const routedInApp = (client, message) => new Promise((resolve) => {
  const channel = new MessageChannel();
  const timer = setTimeout(() => resolve(false), $OPEN_ANSWER_MS);
  channel.port1.onmessage = (answer) => { clearTimeout(timer); resolve(!!(answer.data && answer.data.handled)); };
  try { client.postMessage(message, [channel.port2]); } catch (e) { clearTimeout(timer); resolve(false); }
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const data = event.notification.data || {};
  const scope = self.registration.scope;
  let target = new URL('./', scope).href;
  if (typeof data.url === 'string') {
    try {
      const url = new URL(data.url, scope);
      if (url.origin === self.location.origin) target = url.href;
    } catch (e) { /* not a URL: the start page */ }
  }
  const message = { type: 'stapel-push-open', title: event.notification.title, body: event.notification.body, data: data, url: target };
  event.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(async (windows) => {
    // An app window: bring it forward and let the app route without a reload; else navigate it; else a new window.
    const ours = windows.filter((w) => w.url.startsWith(scope));
    const window = ours.find((w) => w.focused) || ours.find((w) => w.visibilityState === 'visible') || ours[0];
    if (window) {
      let focused = window;
      try { if ('focus' in window) focused = (await window.focus()) || window; } catch (e) { /* focus needs the click's activation */ }
      if (await routedInApp(focused, message)) return;
      try { if ('navigate' in focused && await focused.navigate(target)) return; } catch (e) { /* not controlled: a new window */ }
    }
    await self.clients.openWindow(target);
  }));
});
"""
}

internal const val PWA_SCRIPT_FILE = "pwa.js"

/** How long the worker waits for an app window to answer that it routed a tap. */
internal const val OPEN_ANSWER_MS: Int = 1500

/**
 * The page script, loaded before the app: registers the worker, keeps Chromium's `beforeinstallprompt`
 * (it fires before the app has started) and exposes `globalThis.__stapelPwa` to stapel-pwa:
 * `state.install` (`installed`, `prompt`, `ios`, `unsupported`), `state.update` (`current`, `waiting`),
 * `subscribe(listener)`, `install()`, `applyUpdate()`, `checkForUpdate()`, `ready` (the registration).
 */
internal val PWA_SCRIPT: String = """// Generated by stapelPwa.
(function () {
  if (globalThis.__stapelPwa) return;
  var listeners = [];
  var state = { install: 'unsupported', update: 'current', registration: null, error: null };
  var stashed = null;
  var updating = false;
  var APPLY_FALLBACK_MS = 3000;
  var emit = function () { listeners.slice().forEach(function (l) { try { l(); } catch (e) { /* a listener's own fault */ } }); };
  var standalone = function () {
    return (typeof matchMedia === 'function' && matchMedia('(display-mode: standalone)').matches) || navigator.standalone === true;
  };
  var iosSafari = function () {
    var ua = navigator.userAgent || '';
    var apple = /iPad|iPhone|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
    return apple && /Safari/.test(ua) && !/CriOS|FxiOS|EdgiOS|OPiOS/.test(ua);
  };
  state.install = standalone() ? 'installed' : iosSafari() ? 'ios' : 'unsupported';
  addEventListener('beforeinstallprompt', function (event) {
    event.preventDefault();
    stashed = event;
    state.install = 'prompt';
    emit();
  });
  addEventListener('appinstalled', function () { stashed = null; state.install = 'installed'; emit(); });
  var api = {
    state: state,
    subscribe: function (listener) {
      listeners.push(listener);
      return function () { listeners = listeners.filter(function (l) { return l !== listener; }); };
    },
    install: function () {
      var event = stashed;
      if (!event) return Promise.resolve('unavailable');
      stashed = null;
      return Promise.resolve(event.prompt()).then(function () { return event.userChoice; }).then(function (choice) {
        var accepted = choice && choice.outcome === 'accepted';
        state.install = accepted ? 'installed' : 'unsupported';
        emit();
        return accepted ? 'accepted' : 'dismissed';
      }, function () { emit(); return 'unavailable'; });
    },
    applyUpdate: function () {
      var waiting = state.registration && state.registration.waiting;
      if (!waiting) return false;
      updating = true;
      waiting.postMessage({ type: 'STAPEL_SKIP_WAITING' });
      // Chromium stops the running worker to activate the new one; a request of this page reaching it at
      // that moment restarts it, and the activation then waits until that worker idles (never while DevTools
      // is attached). A navigation releases it: reload if the switch has not happened by then.
      setTimeout(function () { if (updating) { updating = false; location.reload(); } }, APPLY_FALLBACK_MS);
      return true;
    },
    checkForUpdate: function () {
      return state.registration ? state.registration.update().then(function () { return true; }, function () { return false; }) : Promise.resolve(false);
    },
    ready: Promise.resolve(null),
  };
  // A browser the page's check turned away (templates/web-app's browser-check.js) gets no worker: it would
  // precache an app that cannot run there.
  var check = globalThis.stapelBrowserCheck;
  if ('serviceWorker' in navigator && globalThis.isSecureContext && !(check && check.supported === false)) {
    navigator.serviceWorker.addEventListener('controllerchange', function () { if (updating) { updating = false; location.reload(); } });
    var waitingNow = function (worker) {
      if (!worker) return;
      worker.addEventListener('statechange', function () {
        if (worker.state === 'installed' && navigator.serviceWorker.controller) { state.update = 'waiting'; emit(); }
      });
    };
    api.ready = navigator.serviceWorker.register('$SW_FILE').then(function (registration) {
      state.registration = registration;
      if (registration.waiting && navigator.serviceWorker.controller) state.update = 'waiting';
      waitingNow(registration.installing);
      registration.addEventListener('updatefound', function () { waitingNow(registration.installing); });
      emit();
      return registration;
    }, function (error) { state.error = String(error); emit(); return null; });
  }
  globalThis.__stapelPwa = api;
})();
"""
