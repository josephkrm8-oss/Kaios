# Kai Runtime for Android

Kai Runtime is an Android compatibility shell for packaged KaiOS/Firefox OS applications and small PWAs. It embeds GeckoView, maps Android and on-screen controls to KaiOS keyboard events, serves each installed package from its own loopback origin, and supplies selected legacy APIs.

It is not full KaiOS firmware. Certified-only services, carrier APIs, DRM, telephony, Web Push/background execution, and proprietary system components may still require dedicated implementations.

## Version 0.4.4

- Keeps the KaiOS compatibility layer out of top-level external pages and nested OAuth/login frames.
- Preserves generic compatibility injection for direct hosted-app frames embedded by the installed localhost package.
- Applies the KaiOS User-Agent only while the tab is running the installed app; external top-level navigation uses GeckoView's normal mobile identity.
- Opens DeviceStorage and Contacts IndexedDB databases only when an app actually calls those APIs.
- Retains all 0.4.3 legacy landscape, fixed-canvas, and keypad-stage corrections.

- Detects legacy landscape games from manifest orientation and fixed canvas dimensions such as 320 × 240.
- Reports the detected legacy width and height through the page viewport and `window.screen` compatibility facade.
- Replaces incompatible existing viewport metadata for legacy apps with the detected fixed width.
- Fits landscape games at their real 4:3 ratio instead of forcing every keypad app into a portrait 3:4 surface.
- Treats a keypad game and its virtual keys as one fitted vertical stage, removing the large empty gap visible in key mode.
- Keeps the virtual keypad open when a keypad-first game receives touchscreen input; it now closes only through the `APP` control.
- Applies the same detection to newly installed apps and older already-installed packages that do not yet contain viewport dimensions.
- Retains the wrapped `application.zip` installer support added in 0.4.2.

## Package compatibility options

The installer writes a normalized `manifest.webapp` and a `kai_runtime` object. Applications may set these options explicitly:

```json
{
  "kai_runtime": {
    "viewport_profile": "legacy",
    "viewport_width": 320,
    "viewport_height": 240,
    "legacy_hls_load_level": false
  }
}
```

`viewport_profile` values:

- `legacy`: reports a fixed KaiOS-style screen. The installer detects portrait 240 × 320 or landscape 320 × 240 canvases, and packages may override `viewport_width` / `viewport_height`.
- `adaptive`: uses the real responsive GeckoView dimensions for PWAs, browsers, touch apps, and modern sites.

When omitted, PWAs and packages with the `browser` permission default to `adaptive`; other packaged apps default to `legacy`.

## Build

Open the project in Android Studio, or run:

```sh
./gradlew assembleDebug
```

Requirements:

- JDK 17+
- Android SDK 36 (target SDK 35)
- Android Gradle Plugin 8.10.1
- Kotlin 2.3.20
- Gradle 8.11.1
- GeckoView `152.0.20260713164047`

The repository's `gradlew` bootstraps the official Gradle 8.11.1 wrapper JAR when it is missing and verifies its published SHA-256 before execution. Network access is required on the first run if the JAR is absent.

Run the JavaScript compatibility and proxy-safety tests with:

```sh
node tools/runtime-smoke-test.mjs
node tools/network-proxy-smoke-test.mjs
node tools/legacy-viewport-smoke-test.mjs
node tools/external-page-isolation-smoke-test.mjs
```

## Package layout

A normal app ZIP may place files at its root or inside one enclosing directory. Supported manifests:

- `manifest.webapp`
- `manifest.webmanifest`
- `manifest.json`

The installer also accepts the Firefox OS/KaiOS exported packaged-app wrapper format:

```text
application.zip
manifest.webapp
metadata.json       # optional runtime metadata
update.webapp       # optional store/update metadata
```

`application.zip` contains the actual HTML, JavaScript, CSS, icons, and other app resources. A manifest inside the payload is preferred. If it is absent, the outer `manifest.webapp` is copied into the normalized application root. Only one wrapper level is unpacked, and outer plus inner extraction share the same safety budget.

For a PWA manifest, `start_url` becomes the launch path and a canonical `manifest.webapp` is generated for the compatibility layer.

## Native bridge

The injected runtime exposes `window.KaiRuntime` and `navigator.kaiRuntime`:

```js
const battery = await navigator.kaiRuntime.getBattery();
await navigator.kaiRuntime.vibrate(200);
const position = await navigator.kaiRuntime.getLocation();
await navigator.kaiRuntime.showNotification("Title", "Body");
```

Native calls require both the installed localhost origin and the matching package permission.

See [`documentation/architecture.md`](documentation/architecture.md), [`REVIEW.md`](REVIEW.md), and [`CHANGELOG-0.4.4.md`](CHANGELOG-0.4.4.md).
