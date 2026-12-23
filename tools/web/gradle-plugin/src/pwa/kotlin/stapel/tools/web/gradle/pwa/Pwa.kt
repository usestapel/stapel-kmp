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
 * waits until the page asks it to take over: `STAPEL_SKIP_WAITING`); activate drops older precaches.
 * Same-origin GETs of precached files come from the cache; navigations go to the network and fall back
 * to `offline.html`; everything else passes through.
 *
 * Push shows the notification (stapel-notifications' `{title, body, data}` and FCM's
 * `{notification, data, fcmOptions}`; `data.group` is the tag), always, the app open too, and posts it to
 * the app's windows as `{type: 'stapel.push', push: {title, body, url, data, id, displayed}}`. The tap
 * target is `data.url`, else FCM's `fcmOptions.link`, else `notification.click_action`, else the start
 * page, and only a same-origin URL inside the worker's scope is ever used.
 *
 * A tap spends the click's ONE window interaction (Chromium's `focus()` and `openWindow()` share it, Firefox
 * allows it only about a second after the click) exactly once, and nothing waits on a timer: a window
 * already on the URL, else a window this worker controls (the focused one first), is focused, the route
 * `{tap, client, url, at, id, here}` is kept (one per window: a newer tap replaces it), then posted to it as
 * `{type: 'stapel.push.open', url, tap, here, data, title, body}` (`here`: the window is already on the URL,
 * so the app marks the notification read without opening the screen again); with no such window a new one
 * is opened on the URL and the route is kept for it. Never `openWindow` or `navigate` after a focus: the
 * page navigates when the app does not route ([PWA_SCRIPT]). Routes are answered
 * `{type: 'stapel.push.opened', tap}` (forgotten) and asked for with `{type: 'stapel.push.ready'}` from a
 * window inside the scope (it gets the route kept for its id once, else the newest one when the window it
 * was meant for is gone; `data` then holds only `notification_id`); they live 30 s, at most 8, in Cache
 * Storage (`stapel-push`, kept across worker restarts and builds, expired ones dropped on activate), in
 * memory without it. At rest a route holds no notification content: only its URL and the notification
 * id. The message types are those of `@stapel/pwa`'s worker (one contract for both stacks; `here`, `data`,
 * `title` and `body` are extra fields a page may ignore).
 */
internal fun serviceWorker(hash: String, files: List<String>): String {
    val list = files.joinToString(",\n  ") { json(it) }
    return """// Generated by stapelPwa. Build $hash.
const CACHE = 'stapel-pwa-$hash';
const PRECACHE = [
  $list
];
const OFFLINE = 'offline.html';
const SCOPE = self.registration.scope;
const ORIGIN = self.location.origin;
const ROUTES = 'stapel-push';
const ROUTE_KEY = SCOPE + '__stapel-push-route';
const ROUTE_TTL_MS = 30000;
const ROUTE_MAX = 8;

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(PRECACHE.map((u) => new Request(u, { cache: 'reload' })))));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k.startsWith('stapel-pwa-') && k !== CACHE).map((k) => caches.delete(k))))
    .then(() => pending((routes) => [routes, undefined]))
    .then(() => self.clients.claim()));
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

// Same origin and inside this worker's scope only: a push link never takes a window elsewhere.
const inScope = (value) => {
  if (typeof value !== 'string' || value === '') return null;
  try {
    const url = new URL(value, SCOPE);
    return url.origin === ORIGIN && url.href.startsWith(SCOPE) ? url.href : null;
  } catch (e) { return null; }
};

const strings = (data) => {
  const out = {};
  for (const k of Object.keys(data || {})) if (typeof data[k] === 'string') out[k] = data[k];
  return out;
};

// The pending tap routes, read-change-write one at a time: in Cache Storage (the worker may be stopped
// between a tap and the page's ready), in memory where there is none.
let memory = [];
let queue = Promise.resolve();
const pending = (change) => {
  const step = queue.then(async () => {
    let routes = memory;
    const store = typeof caches === 'undefined' ? undefined : await caches.open(ROUTES).catch(() => undefined);
    if (store) {
      try { const hit = await store.match(ROUTE_KEY); if (hit) routes = await hit.json(); } catch (e) { /* unreadable: empty */ }
    }
    const now = Date.now();
    const live = (Array.isArray(routes) ? routes : []).filter((r) =>
      r && typeof r === 'object' && typeof r.url === 'string' && typeof r.tap === 'string' && r.at <= now && now - r.at < ROUTE_TTL_MS);
    const [next, result] = await change(live);
    memory = next.slice(-ROUTE_MAX);
    if (store) await store.put(ROUTE_KEY, new Response(JSON.stringify(memory))).catch(() => undefined);
    return result;
  });
  queue = step.catch(() => undefined);
  return step;
};

// The kept route carries no content; [content] is the tap's own, when posted right away.
const openMessage = (route, content) => ({
  type: 'stapel.push.open', url: route.url, tap: route.tap, here: route.here === true,
  data: content ? content.data : (route.id ? { notification_id: route.id } : {}),
  title: content ? content.title : '', body: content ? content.body : '',
});

self.addEventListener('message', (event) => {
  const data = event.data;
  if (!data || typeof data !== 'object') return;
  if (data.type === 'STAPEL_SKIP_WAITING') { self.skipWaiting(); return; }
  const source = event.source;
  let done;
  if (data.type === 'stapel.push.opened') {
    done = pending((routes) => [routes.filter((r) => r.tap !== data.tap), undefined]);
  } else if (data.type === 'stapel.push.ready' && source && typeof source.postMessage === 'function' && inScope(source.url) !== null) {
    const id = source.id || '';
    done = pending(async (routes) => {
      let route = routes.find((r) => r.client === id);
      const latest = routes[routes.length - 1];
      // A window that changed its id across a navigation (or one opened for the tap) gets the newest
      // route, unless the window that route was meant for is still there.
      if (!route && latest) {
        const meant = latest.client && self.clients.get ? await self.clients.get(latest.client).catch(() => undefined) : undefined;
        if (!meant) route = latest;
      }
      return [routes.filter((r) => r !== route), route];
    }).then((route) => { if (route) source.postMessage(openMessage(route)); });
  }
  if (done && event.waitUntil) event.waitUntil(done.catch(() => undefined));
});

self.addEventListener('push', (event) => {
  let payload = {};
  if (event.data) {
    try { payload = event.data.json() || {}; } catch (e) { payload = { body: event.data.text() }; }
  }
  const shown = (payload.notification && typeof payload.notification === 'object') ? payload.notification : payload;
  const data = strings(payload.data);
  const fcm = payload.fcmOptions || payload.fcm_options || {};
  const url = (typeof data.url === 'string' && data.url !== '') ? data.url
    : (typeof fcm.link === 'string' && fcm.link !== '') ? fcm.link
    : (typeof shown.click_action === 'string' && shown.click_action !== '') ? shown.click_action
    : './';
  data.url = url;
  const id = payload.fcmMessageId || payload.messageId || data.notification_id || null;
  const title = typeof shown.title === 'string' ? shown.title : '';
  const body = typeof shown.body === 'string' ? shown.body : '';
  // Always shown, the app open too: a browser (iOS above all) may end a subscription whose pushes are not.
  const options = { body: body, data: data, tag: data.group || undefined, icon: shown.icon || 'icons/icon-192.png' };
  if (shown.badge) options.badge = shown.badge;
  if (typeof shown.image === 'string' && shown.image !== '') options.image = shown.image;
  event.waitUntil(self.registration.showNotification(title, options)
    .then(() => true, () => false)
    .then((displayed) => self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windows) => {
      for (const w of windows) w.postMessage({ type: 'stapel.push', push: { title: title, body: body, url: url, data: data, id: id, displayed: displayed } });
    })));
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const data = strings(event.notification.data);
  const target = inScope(data.url) || SCOPE;
  data.url = target;
  const tap = String(Date.now()) + '-' + Math.random().toString(36).slice(2);
  const content = { data: data, title: event.notification.title || '', body: event.notification.body || '' };
  const route = (client, here) => ({ tap: tap, client: client, url: target, at: Date.now(), id: data.notification_id || null, here: here });
  // One window interaction per tap: each branch spends it at most once.
  event.waitUntil(Promise.all([
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }),
    self.clients.matchAll({ type: 'window' }),
  ]).then(([windows, controlled]) => {
    const exact = windows.find((w) => w.url === target);
    const client = exact || controlled.find((w) => w.focused) || controlled[0];
    if (!client) {
      // The window opened for the tap asks for its route when its page starts.
      const kept = pending((routes) => [routes.concat([route('', false)]), undefined]);
      return Promise.all([self.clients.openWindow(target), kept]);
    }
    const focused = typeof client.focus === 'function' ? client.focus().catch(() => undefined) : undefined;
    const r = route(client.id || '', client === exact);
    const kept = pending((routes) => [routes.filter((x) => x.client !== r.client).concat([r]), undefined]);
    return Promise.all([focused, kept]).then(() => { client.postMessage(openMessage(r, content)); });
  }).catch(() => undefined));
});
"""
}

internal const val PWA_SCRIPT_FILE = "pwa.js"

/** How long the page keeps a tap route for the app to take it before it navigates to the URL itself. */
internal const val PUSH_ROUTE_HOLD_MS: Int = 10_000

/**
 * The page script, loaded before the app: registers the worker, keeps Chromium's `beforeinstallprompt`
 * (it fires before the app has started) and exposes `globalThis.__stapelPwa` to stapel-pwa:
 * `state.install` (`installed`, `prompt`, `ios`, `unsupported`), `state.update` (`current`, `waiting`),
 * `subscribe(listener)`, `install()`, `applyUpdate()`, `checkForUpdate()`, `ready` (the registration),
 * `onPushOpen(router)`.
 *
 * It is also the page's half of a notification tap, installed whenever the app is built with `stapelPwa`:
 * a `stapel.push.open` whose URL is same-origin and inside the worker's scope (any other is ignored) goes
 * to the app's router (`onPushOpen((url, tap, data, title, body, here) => boolean)`, set by the push provider;
 * `here`: the URL is `location.href` when the route reaches the router; information only, since the
 * address need not follow the app's screen);
 * a tap id already taken is not routed again. Without a router yet (the app still starting) the route is
 * held for [PUSH_ROUTE_HOLD_MS]; a router set meanwhile gets it. When the router answers false or throws, or
 * none came, the page navigates to the URL (`location.assign`; not when it is already there). Every tap is
 * answered `stapel.push.opened` before any navigation. On start and on `controllerchange` it posts
 * `stapel.push.ready`, so a route this window could not hear (mid-navigation, a window opened for the tap)
 * comes now.
 */
internal val PWA_SCRIPT: String = """// Generated by stapelPwa.
(function () {
  if (globalThis.__stapelPwa) return;
  var listeners = [];
  var state = { install: 'unsupported', update: 'current', registration: null, error: null };
  var stashed = null;
  var updating = false;
  var APPLY_NUDGE_MS = 500;
  var APPLY_FALLBACK_MS = 10000;
  var ROUTE_HOLD_MS = $PUSH_ROUTE_HOLD_MS;
  var emit = function () { listeners.slice().forEach(function (l) { try { l(); } catch (e) { /* a listener's own fault */ } }); };
  var standalone = function () {
    return (typeof matchMedia === 'function' && matchMedia('(display-mode: standalone)').matches) || navigator.standalone === true;
  };
  var iosSafari = function () {
    var ua = navigator.userAgent || '';
    var apple = /iPad|iPhone|iPod/.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
    return apple && /Safari/.test(ua) && !/CriOS|FxiOS|EdgiOS|OPiOS/.test(ua);
  };
  // The worker's scope: the directory of this script, next to which sw.js is registered.
  var scope = (function () {
    try { return new URL('./', (document.currentScript && document.currentScript.src) || location.href).href; } catch (e) { return null; }
  })();
  state.install = standalone() ? 'installed' : iosSafari() ? 'ios' : 'unsupported';
  addEventListener('beforeinstallprompt', function (event) {
    event.preventDefault();
    stashed = event;
    state.install = 'prompt';
    emit();
  });
  addEventListener('appinstalled', function () { stashed = null; state.install = 'installed'; emit(); });

  var router = null;
  var taps = {};
  var held = [];
  var container = ('serviceWorker' in navigator) ? navigator.serviceWorker : null;
  var tell = function (worker, message) {
    try { if (worker && typeof worker.postMessage === 'function') worker.postMessage(message); } catch (e) { /* replaced: its successor asks again */ }
  };
  var land = function (route) {
    var handled = false;
    // The page's own answer, not the worker's: the window the tap opened is on the URL too.
    var here = route.url === location.href;
    if (router) {
      try { handled = router(route.url, route.tap, route.data, route.title, route.body, here) === true; } catch (e) { handled = false; }
    }
    if (route.tap !== null) taps[route.tap] = 'landed';
    tell(route.worker, { type: 'stapel.push.opened', tap: route.tap });
    if (!handled && route.url !== location.href) location.assign(route.url);
  };
  var hold = function (route) {
    held.push(route);
    setTimeout(function () {
      var i = held.indexOf(route);
      if (i >= 0) { held.splice(i, 1); land(route); }
    }, ROUTE_HOLD_MS);
  };
  var onWorkerMessage = function (event) {
    var m = event.data;
    if (!m || typeof m !== 'object' || m.type !== 'stapel.push.open' || typeof m.url !== 'string' || scope === null) return;
    var url;
    try { url = new URL(m.url, location.href); } catch (e) { return; }
    if (url.origin !== location.origin || url.href.indexOf(scope) !== 0) return;
    var tap = typeof m.tap === 'string' ? m.tap : null;
    var source = event.source;
    var worker = source && typeof source.postMessage === 'function' ? source : container && container.controller;
    if (tap !== null && taps[tap]) {
      // Delivered twice (the post, then the ready reply): answered, routed once.
      if (taps[tap] === 'landed') tell(worker, { type: 'stapel.push.opened', tap: tap });
      return;
    }
    if (tap !== null) taps[tap] = 'held';
    var data = {};
    if (m.data && typeof m.data === 'object') {
      Object.keys(m.data).forEach(function (k) { if (typeof m.data[k] === 'string') data[k] = m.data[k]; });
    }
    data.url = url.href;
    var route = { url: url.href, tap: tap, data: data, title: typeof m.title === 'string' ? m.title : '', body: typeof m.body === 'string' ? m.body : '', worker: worker };
    if (router) land(route); else hold(route);
  };
  var ready = function () { if (container) tell(container.controller, { type: 'stapel.push.ready' }); };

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
      if (updating) return true;
      updating = true;
      waiting.postMessage({ type: 'STAPEL_SKIP_WAITING' });
      // A workaround for Chromium: it stops the running worker to activate the new one, a page's request queued
      // at that moment starts the old one again, and the new one then keeps waiting until a navigation inside the
      // scope. A hidden frame is that navigation. Reloading this page instead goes through the old worker, which is
      // stopped while it answers: seconds late, and with DevTools attached the page never loads. The reload at the
      // end is for a page where the frame does not help. To remove: pwa-check.mjs's round with requests in flight
      // must pass repeatedly in Chromium without the frame.
      var since = Date.now();
      var frame = null;
      var nudge = function () {
        if (frame) { frame.remove(); frame = null; }
        if (!updating) return;
        if (Date.now() - since >= APPLY_FALLBACK_MS) { updating = false; location.reload(); return; }
        frame = document.createElement('iframe');
        frame.hidden = true;
        frame.src = new URL('offline.html', state.registration.scope).href;
        document.documentElement.appendChild(frame);
        setTimeout(nudge, APPLY_NUDGE_MS);
      };
      setTimeout(nudge, APPLY_NUDGE_MS);
      return true;
    },
    checkForUpdate: function () {
      return state.registration ? state.registration.update().then(function () { return true; }, function () { return false; }) : Promise.resolve(false);
    },
    onPushOpen: function (handler) {
      router = handler;
      held.splice(0).forEach(land);
      return function () { if (router === handler) router = null; };
    },
    ready: Promise.resolve(null),
  };
  if (container && typeof container.addEventListener === 'function') {
    container.addEventListener('message', onWorkerMessage);
    container.addEventListener('controllerchange', ready);
    if (typeof container.startMessages === 'function') container.startMessages();
    ready();
  }
  // A browser the page's check turned away (templates/web-app's browser-check.js) gets no worker: it would
  // precache an app that cannot run there.
  var check = globalThis.stapelBrowserCheck;
  if (container && globalThis.isSecureContext && !(check && check.supported === false)) {
    container.addEventListener('controllerchange', function () { if (updating) { updating = false; location.reload(); } });
    var waitingNow = function (worker) {
      if (!worker) return;
      worker.addEventListener('statechange', function () {
        if (worker.state === 'installed' && container.controller) { state.update = 'waiting'; emit(); }
      });
    };
    api.ready = container.register('$SW_FILE').then(function (registration) {
      state.registration = registration;
      if (registration.scope) scope = registration.scope;
      if (registration.waiting && container.controller) state.update = 'waiting';
      waitingNow(registration.installing);
      registration.addEventListener('updatefound', function () { waitingNow(registration.installing); });
      emit();
      return registration;
    }, function (error) { state.error = String(error); emit(); return null; });
  }
  globalThis.__stapelPwa = api;
})();
"""
