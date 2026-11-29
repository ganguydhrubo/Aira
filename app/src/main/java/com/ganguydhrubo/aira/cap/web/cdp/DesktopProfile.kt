package com.ganguydhrubo.aira.cap.web.cdp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** A brand and version the engine reports about itself (one version each for UA-CH brands / fullVersionList). */
data class Brand(val brand: String, val major: String, val full: String)

/**
 * The desktop web identity: Linux desktop UA and UA-CH, the engine version taken truthfully from this device's WebView, the brands from the engine itself (minus Android WebView).
 * Everything the page can read must agree with this identity: UA / UA-CH / navigator.platform and viewport, screen and pixel ratio are set by emulation ([userAgentOverride],
 * [metricsOverride], [emulationCalls]); what emulation cannot set (touch capability, pointer and hover media queries, the window frame, WebView-specific traces)
 * is filled in by [identityScript] injected at document start. Time zone is untouched and follows the device; language also follows the device by default, and when the user chose a language in Aira
 * the request header and navigator.language(s) are switched to that one (see [PageLanguage]).
 * Mobile-version sites are never altered and use the device's real mobile identity.
 */
object DesktopProfile {
    /** Viewport width of the desktop version (CSS pixels). */
    const val WIDTH = 1280
    const val FALLBACK_HEIGHT = 800
    /** Host display of a desktop-version tab: draws the desktop viewport at 1 CSS pixel to 1 pixel. */
    const val HOST_WIDTH = WIDTH
    const val HOST_HEIGHT = 800
    const val HOST_DPI = 160
    const val NAVIGATOR_PLATFORM = "Linux x86_64"
    const val PLATFORM = "Linux"
    /** Height of the parts of a desktop browser window outside the web page (tab bar, address bar): the window frame is this much taller than the page viewport. */
    const val WINDOW_CHROME_PX = 85
    private const val WEBVIEW_BRAND = "Android WebView"
    private val CHROME = Regex("""Chrome/(\d+)((?:\.\d+)*)""")

    /** Takes the version from the engine's default UA: (major version, full version). */
    fun version(defaultUa: String): Pair<String, String>? =
        CHROME.find(defaultUa)?.let { m -> m.groupValues[1] to (m.groupValues[1] + m.groupValues[2]) }

    /** By convention the version in the UA carries only the major version (the rest is 0). */
    fun userAgent(major: String): String =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"

    /** Takes the brands the engine gives and removes Android WebView; when unavailable uses Chromium plus a placeholder brand. */
    fun brands(engine: List<Brand>?, major: String, full: String): List<Brand> =
        engine?.filter { it.brand != WEBVIEW_BRAND }?.takeIf { l -> l.any { it.brand == "Chromium" } }
            ?: listOf(Brand("Chromium", major, full), Brand("Not_A Brand", "24", "24.0.0.0"))

    /**
     * Parameters of `Emulation.setUserAgentOverride`. It carries no acceptLanguage here: when following the system the language stays the user's;
     * when the user chose a language in Aira it is added by [PageLanguage.withLanguage].
     */
    fun userAgentOverride(major: String, full: String, brands: List<Brand>): JsonObject = buildJsonObject {
        put("userAgent", userAgent(major))
        put("platform", NAVIGATOR_PLATFORM)
        put("userAgentMetadata", metadata(brands, full, PLATFORM, "", "x86", "", mobile = false, bitness = "64", wow64 = false))
    }

    /** CDP's `Emulation.UserAgentMetadata` (UA-CH); shared by the desktop identity and the default mobile identity ([PageLanguage.mobileOverride]). */
    fun metadata(
        brands: List<Brand>, fullVersion: String, platform: String, platformVersion: String,
        architecture: String, model: String, mobile: Boolean, bitness: String, wow64: Boolean,
    ): JsonObject = buildJsonObject {
        put("brands", JsonArray(brands.map { b -> buildJsonObject { put("brand", b.brand); put("version", b.major) } }))
        put("fullVersionList", JsonArray(brands.map { b -> buildJsonObject { put("brand", b.brand); put("version", b.full) } }))
        put("fullVersion", fullVersion)
        put("platform", platform)
        put("platformVersion", platformVersion)
        put("architecture", architecture)
        put("model", model)
        put("mobile", mobile)
        put("bitness", bitness)
        put("wow64", wow64)
    }

    /** The viewport height is scaled up to the desktop width by the host's aspect ratio so the whole page just fills the host; 800 when the host size is unknown. */
    fun height(viewW: Int, viewH: Int): Int =
        if (viewW > 0 && viewH > 0) (WIDTH.toDouble() * viewH / viewW).roundToInt() else FALLBACK_HEIGHT

    /**
     * Scaling of the emulated picture: without scaling one CSS pixel takes [density] (the page's devicePixelRatio without emulation) view pixels,
     * and a desktop-width page might show only a strip on the left; scaled so the whole page [WIDTH] just fills the view width, the ratio of view pixels to CSS pixels is viewW / WIDTH
     * (screen reading converts by it). On the desktop host the view width is [WIDTH], one to one.
     */
    fun fitScale(viewW: Int, density: Float): Double? =
        if (viewW > 0 && density > 0f) viewW / (WIDTH * density.toDouble()) else null

    /**
     * Parameters of `Emulation.setDeviceMetricsOverride`: desktop width, pixel ratio 1, not mobile; [scale] shrinks the whole page to display within the host width.
     * The screen is computed as "the window fills the whole screen": width the same as the viewport, height the viewport plus the browser window frame ([WINDOW_CHROME_PX]), consistent with the outerHeight the script gives.
     */
    fun metricsOverride(viewW: Int, viewH: Int, scale: Double?): JsonObject = buildJsonObject {
        val h = height(viewW, viewH)
        put("width", WIDTH)
        put("height", h)
        put("deviceScaleFactor", 1)
        put("mobile", false)
        put("screenWidth", WIDTH)
        put("screenHeight", h + WINDOW_CHROME_PX)
        put("screenOrientation", buildJsonObject {
            val landscape = WIDTH >= h + WINDOW_CHROME_PX
            put("type", if (landscape) "landscapePrimary" else "portraitPrimary")
            put("angle", 0)
        })
        scale?.let { put("scale", it) }
    }

    /**
     * Emulation commands for the desktop version to send besides UA and viewport (method, parameters): touch emulation off, the mouse does not derive touch events,
     * pointer and hover reported as a mouse (when the engine does not know these media features this one has no effect, and [identityScript] covers it).
     * Each is sent separately, and a rejection of one does not affect the others.
     */
    fun emulationCalls(): List<Pair<String, JsonObject>> = listOf(
        "Emulation.setTouchEmulationEnabled" to buildJsonObject { put("enabled", false) },
        "Emulation.setEmitTouchEventsForMouse" to buildJsonObject { put("enabled", false) },
        "Emulation.setEmulatedMedia" to buildJsonObject {
            put("features", JsonArray(DESKTOP_MEDIA.map { (n, v) -> buildJsonObject { put("name", n); put("value", v) } }))
        },
    )

    /**
     * Which viewport path the desktop version uses: the agent's tab uses emulation to shrink the whole [WIDTH] page into the view ([metricsOverride], screen reading and input coordinates converted by [scale]);
     * a tab the user views and taps in person ([handOperated]) gets no viewport emulation (that one is revoked) and is left to WebView's own wide viewport and overview mode,
     * so the whole page is shrunk into the screen on opening and two fingers can zoom in; emulation fixes the scale and zooming in is impossible. UA, UA-CH and the identity patch are the same for both kinds of tab.
     */
    fun viewportCall(handOperated: Boolean, viewW: Int, viewH: Int, scale: Double?): Pair<String, JsonObject> =
        if (handOperated) "Emulation.clearDeviceMetricsOverride" to JsonObject(emptyMap())
        else "Emulation.setDeviceMetricsOverride" to metricsOverride(viewW, viewH, scale)

    /** When switching back to mobile, revokes the media features changed in [emulationCalls] (an empty list is the revoke). */
    fun clearMediaCall(): Pair<String, JsonObject> =
        "Emulation.setEmulatedMedia" to buildJsonObject { put("features", JsonArray(emptyList())) }

    private val DESKTOP_MEDIA = listOf("pointer" to "fine", "any-pointer" to "fine", "hover" to "hover", "any-hover" to "hover")

    /**
     * The patch injected at the start of every document (frames included) for the desktop version, filling in only what emulation cannot set:
     * - Touch: navigator.maxTouchPoints is 0, ontouch* handler properties removed, `document.createEvent('TouchEvent')` reports unsupported like on desktop;
     * - Pointer and hover: in matchMedia, pointer / any-pointer / hover / any-hover answer as a mouse (the rest is handed to the engine as is),
     *   the returned object's media is still the page's original text (changed on the prototype getter, no extra own property on the object);
     * - Window frame: outerWidth = innerWidth, outerHeight = innerHeight + [WINDOW_CHROME_PX];
     * - navigator.platform is [NAVIGATOR_PLATFORM] (matching the UA even without DevTools); navigator.webdriver is false;
     *   navigator.connection loses the type that only phones have; when window.chrome is absent an empty object is added (it is always there on desktop browsers).
     * Replaced getters call the original first (still reporting Illegal invocation for a wrong receiver) and then give the new value; replaced methods keep the original length;
     * their source shows like a built-in function, and toString seen from other windows is the same (the patch source is identical in every window, recognised by the source).
     * Same-origin frames created by page scripts (about:blank, srcdoc) do not necessarily go through document-start injection: the first time they are reached through contentWindow / contentDocument
     * the same patch is applied in the frame's own environment (if the frame forbids eval, it is applied from this environment instead). A window that already reports 0 touch points is not patched again.
     * UA, language, time zone and hardware parameters are not touched.
     */
    fun identityScript(): String = IDENTITY_SCRIPT
        .replace("__PLATFORM__", NAVIGATOR_PLATFORM)
        .replace("__CHROME_PX__", WINDOW_CHROME_PX.toString())

    private val IDENTITY_SCRIPT = """
(function desktopIdentity(W) {
  'use strict';
  try { if (!W.navigator || W.navigator.maxTouchPoints === 0) return; } catch (e) { return; }
  var FP = W.Function.prototype, readSource = FP.toString, ours = new Set(), lists = new WeakMap();
  function ownFn(fn) { ours.add(readSource.call(fn)); return fn; }
  function accessor(target, prop, answer) {
    var old = target && Object.getOwnPropertyDescriptor(target, prop);
    if (!old || typeof old.get !== 'function' || !old.configurable) return;
    var realGet = old.get;
    var get = ownFn(Object.getOwnPropertyDescriptor({ get [prop]() { return answer(realGet.call(this), this); } }, prop).get);
    Object.defineProperty(target, prop, { get: get, set: old.set, enumerable: old.enumerable, configurable: true });
  }
  function method(target, prop, body) {
    var old = target && Object.getOwnPropertyDescriptor(target, prop);
    if (!old || typeof old.value !== 'function' || !old.configurable) return;
    var real = old.value;
    var fn = ownFn({ [prop]() { return body.call(this, real, arguments); } }[prop]);
    Object.defineProperty(fn, 'length', { value: real.length, configurable: true });
    Object.defineProperty(target, prop, { value: fn, writable: old.writable, enumerable: old.enumerable, configurable: true });
  }
  function constant(v) { return function () { return v; }; }

  method(FP, 'toString', function (real, args) {
    var text = real.apply(this, args);
    return ours.has(text) ? 'function ' + this.name + '() { [native code] }' : text;
  });

  var nav = W.Navigator && W.Navigator.prototype;
  accessor(nav, 'maxTouchPoints', constant(0));
  accessor(nav, 'platform', constant('__PLATFORM__'));
  accessor(nav, 'webdriver', constant(false));

  [W, W.Document && W.Document.prototype, W.Element && W.Element.prototype,
   W.HTMLElement && W.HTMLElement.prototype, W.SVGElement && W.SVGElement.prototype].forEach(function (o) {
    if (!o) return;
    ['ontouchstart', 'ontouchend', 'ontouchmove', 'ontouchcancel'].forEach(function (p) {
      var d = Object.getOwnPropertyDescriptor(o, p);
      if (d && d.configurable) delete o[p];
    });
  });
  method(W.Document && W.Document.prototype, 'createEvent', function (real, args) {
    if (args.length && /^\s*touchevents?\s*${'$'}/i.test(String(args[0]))) {
      throw new W.DOMException("Failed to execute 'createEvent' on 'Document': The provided event type ('" + args[0] + "') is invalid.", 'NotSupportedError');
    }
    return real.apply(this, args);
  });

  var FEATURE = /\(\s*(any-)?(pointer|hover)\s*(?::\s*([a-z-]+)\s*)?\)/gi;
  var TRUE_Q = '(min-width: 0px)', FALSE_Q = '(max-width: 0px) and (min-width: 1px)';
  function asMouse(all, any, feature, value) {
    if (!value) return TRUE_Q;
    value = value.toLowerCase();
    return (feature.toLowerCase() === 'pointer' ? value === 'fine' : value === 'hover') ? TRUE_Q : FALSE_Q;
  }
  method(W, 'matchMedia', function (real, args) {
    if (!args.length) return real.apply(this, args);
    var query = String(args[0]);
    FEATURE.lastIndex = 0;
    if (!FEATURE.test(query)) return real.apply(this, args);
    var list = real.call(this, query.replace(FEATURE, asMouse));
    lists.set(list, real.call(this, query).media);
    return list;
  });
  accessor(W.MediaQueryList && W.MediaQueryList.prototype, 'media', function (v, self) { return lists.has(self) ? lists.get(self) : v; });

  accessor(W, 'outerWidth', function () { return W.innerWidth; });
  accessor(W, 'outerHeight', function () { return W.innerHeight + __CHROME_PX__; });

  var conn = W.NetworkInformation && W.NetworkInformation.prototype;
  ['type', 'ontypechange'].forEach(function (p) {
    var d = conn && Object.getOwnPropertyDescriptor(conn, p);
    if (d && d.configurable) delete conn[p];
  });

  if (!('chrome' in W)) Object.defineProperty(W, 'chrome', { value: {}, writable: true, enumerable: true, configurable: true });

  // An about:blank / srcdoc frame created in a script does not necessarily go through document-start injection: apply the same patch the first time it is reached
  var self = desktopIdentity, source = readSource.call(self);
  function adopt(child) {
    try { if (!child || child === W || child.navigator.maxTouchPoints === 0) return; } catch (e) { return; }
    try { child.Function('W', 'return (' + source + ')(W);')(child); } catch (e) { try { self(child); } catch (e2) {} }
  }
  var frame = W.HTMLIFrameElement && W.HTMLIFrameElement.prototype;
  accessor(frame, 'contentWindow', function (v) { adopt(v); return v; });
  accessor(frame, 'contentDocument', function (v) { if (v) adopt(v.defaultView); return v; });
})(window);
"""
}
