# Architecture

## Runtime flow

1. `MainActivity` selects a ZIP through Android's Storage Access Framework.
2. `KaiPackageInstaller` extracts it into private staging storage with traversal, native-binary, entry-count, single-file, and total-size limits.
3. Ordinary app ZIPs are flattened when wrapped in one directory. Exported packages containing `application.zip` are safely unwrapped before the KaiOS/PWA manifest is normalized to `manifest.webapp`.
4. The installer writes deterministic `kai_runtime` compatibility options and records metadata plus a stable per-app loopback port.
5. `RuntimeActivity` starts `AppHttpServer`, opens a GeckoSession, and installs the built-in WebExtension.
6. The extension injects `page-runtime.js` into the top page and child frames.
7. Native API calls are accepted only from the exact installed localhost origin and are checked against package and Android permissions.


## Package import formats

- Ordinary packaged apps and PWAs may store their manifest/resources at ZIP root or inside one enclosing directory.
- Firefox OS/KaiOS export wrappers may contain `application.zip`, an outer `manifest.webapp`, and optional `metadata.json` / `update.webapp` files.
- Outer and nested ZIP entries share one extraction budget. Nested traversal and native-binary checks are identical to top-level checks.
- The inner payload manifest is authoritative when present; the outer manifest is used only as a fallback.
- Wrapper metadata and the nested archive are removed before the app is committed to private storage.

## Origin and permission model

- Every installed package has a stable `http://127.0.0.1:<port>` origin.
- The package origin may use allowed native compatibility APIs.
- Navigated external pages and frames cannot call privileged native APIs or `systemXHR`.
- External web camera, microphone, location, and notification requests require a per-origin user decision for the current session.
- Android runtime permissions remain package-capability gated.

## Network model

- Ordinary same-origin and normal web traffic uses Gecko's native networking stack.
- The custom fetch/XHR layer is installed only when the normalized manifest enables `systemXHR`.
- The WebExtension proxy accepts messages only from a trusted installed-origin bridge.
- Destination URLs and every redirect hop are restricted to HTTP(S), cannot include userinfo, and are checked against private, loopback, link-local, reserved, and documentation IP ranges.
- DNS answers are checked when the extension DNS API is available.
- Requests, responses, redirects, and execution time are bounded.

## Viewport profiles

- `adaptive` leaves Gecko screen dimensions native and is the default for PWAs/browser packages.
- `legacy` exposes a detected fixed screen facade: normally 240 × 320 portrait or 320 × 240 landscape, with manifest overrides available.
- The Android host also fits legacy GeckoView surfaces to the same 3:4 ratio so width scaling cannot clip the bottom of games when overlays are visible.
- `input_profile: keypad` lets detected keypad-first apps open with the virtual keypad already visible.
- The Android activity honors manifest orientation and its touch/key overlays dynamically reserve safe layout space.

## Input and frames

- Hardware and virtual keypad events are sent over the WebExtension ports.
- A focused child frame receives the key; the top page does not receive a duplicate event while an embedded browsing context is focused.
- Child frames receive compatibility and media tracking, including `about:blank` and `srcdoc` descendants.

## Media model

- Media elements are registered incrementally from DOM mutations and shadow roots.
- The runtime does not globally replace media `muted` or `volume` properties.
- Sound recovery targets active/selected media after a real user gesture.
- Frames report active media to Android; audio focus is held only while needed.
- Legacy callable `loadLevel` emulation is package-scoped and installer-detected.

## Loopback server

- Binds only to `127.0.0.1`.
- Supports `GET`, `HEAD`, and single byte ranges.
- Uses a bounded executor and bounded HTTP request/header parsing.
- Streams files and injects runtime/configuration only into reasonably sized HTML documents.
- Provides media, HLS, subtitle, font, WASM, manifest, and document MIME types.

## Compatibility APIs

The injected layer supplies pragmatic implementations for keypad events, Gamepad, `mozApps`, DeviceStorage, mobile connection, wake locks, audio channels, system messages, local contacts, alarms/settings, `MozActivity`, localization, and selected native battery/network/location/notification functions.

These are compatibility implementations, not exact replicas of KaiOS certified services.

## Remaining work

- Persistent alarms/settings and Android-backed scheduling
- Downloads/save-as integration
- Optional persistent site-permission management UI
- Web Push and background execution
- More device profiles and landscape game tuning
- Android instrumentation tests against a representative app corpus
