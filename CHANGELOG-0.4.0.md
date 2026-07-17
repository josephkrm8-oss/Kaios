# Kai Runtime 0.4.0

## Security

- Per-origin prompts for external-site camera, microphone, geolocation, and notifications
- Hardened `systemXHR` destination, DNS, redirect, size, and timeout validation
- Privileged network requests restricted to the trusted installed-origin bridge
- Removed the hardcoded third-party cloud-build backend and added required artifact SHA-256 verification plus optional APK signer pinning
- Preserved stable app origins instead of changing ports on runtime startup

## Compatibility

- Child-frame, `about:blank`, and `srcdoc` injection
- Focus-aware key routing without duplicate top/frame events
- Adaptive and legacy viewport profiles
- Native fetch/XHR preserved unless `systemXHR` is declared
- Synchronous XHR return/exception behavior corrected
- Invalid JSON response semantics aligned with native XHR
- Legacy callable HLS `loadLevel` behavior enabled only when detected in the package
- Incremental media/shadow-root tracking and targeted sound recovery
- Android-backed wake locks and media-state-driven audio focus

## Server and lifecycle

- Bounded loopback-server workers and request/header limits
- HLS, transport-stream, subtitle, and raw AAC MIME types
- Bounded HTML runtime injection
- Manifest orientation support
- Location, wake-lock, audio-focus, port, and GeckoSession cleanup improvements

## Tooling

- App, WebExtension, runtime, user agent, tests, and documentation synchronized to 0.4.0/GeckoView 152
- Wrapper bootstrap downloads only the official Gradle 8.11.1 wrapper JAR and validates SHA-256
- Expanded JavaScript and server smoke tests
