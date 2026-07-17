# Kai Runtime 0.4.3 implementation review

## Applied fixes

The 0.4.3 codebase retains the previously applied high-risk fixes, wrapped-package installation support, and corrects legacy landscape game layout:

- External HTTPS pages no longer inherit silent camera, microphone, location, or notification approval from the package manifest.
- `systemXHR` is restricted to the trusted installed origin and validates DNS results and redirect destinations against private/reserved address ranges.
- The cloud-build script no longer uploads source to a hardcoded third-party service.
- Child-frame injection, `about:blank`, and `srcdoc` support are enabled.
- The fixed global 240 × 320 Gecko screen override was removed in favor of per-package adaptive/legacy profiles.
- Native fetch/XHR are not replaced for packages without `systemXHR`.
- The legacy HLS workaround is package-scoped instead of global.
- Media discovery is incremental and no longer repeatedly scans every DOM element.
- The local server uses bounded workers, bounded header parsing, and expanded streaming MIME coverage.
- Location listeners, wake locks, media audio focus, and GeckoSession teardown are cleaned up more defensively.
- Version metadata and build documentation are synchronized at 0.4.3.

## Validation completed

- JavaScript syntax checks for the background, content, and page runtime scripts
- Runtime compatibility smoke tests for XHR events/return semantics, DOMCursor, DeviceStorage, scoped HLS behavior, and private-network proxy rejection
- JVM compilation and live socket smoke testing of `AppHttpServer`
- Legacy viewport detector tests for 320 × 240 canvas selection, manifest-orientation precedence, viewport-meta replacement, and game/keypad stage fitting
- Extension JSON and Android XML parsing
- Shell syntax validation for `gradlew` and `termux-cloud-build.sh`
- ZIP/package structure and path-safety checks

## Remaining limitations

This remains a compatibility runtime rather than firmware virtualization. Certified APIs, telephony, DRM, push/background services, carrier integration, and exact device quirks are outside the current implementation.

The network proxy substantially reduces SSRF exposure but should still be treated as privileged code. Platform DNS capabilities can vary across GeckoView versions, so blocked-host string checks remain as a second layer.

A complete Android APK build requires Android SDK 36 and network access to obtain Gradle/Android/Gecko dependencies. Those are not available in the current execution environment, so final device compilation must be performed locally or in a trusted CI environment.


## 0.4.1 legacy layout correction

Legacy 240 × 320 applications are now fitted to an exact 3:4 GeckoView surface, and keypad-oriented packages can open with the virtual keypad without clipping their canvas or WebGL viewport.


## 0.4.2 wrapped package installation

The installer now recognizes exported packaged-app archives containing an outer manifest plus a nested `application.zip`. The nested ZIP is processed through the same safe extractor and a shared cumulative budget, so wrapping cannot bypass file-count or extracted-size limits. The payload manifest wins when present; the outer manifest is a fallback only. Wrapper metadata is discarded before final installation.

The supplied `duo (1).zip` fixture normalized successfully into `index.html`, JavaScript bundles, CSS, icons, and its inner `manifest.webapp`.


## 0.4.3 landscape keypad correction

Legacy applications are no longer assumed to be portrait-only. The installer and runtime scan manifest orientation and fixed canvas dimensions, select either a 240 × 320 portrait facade or a 320 × 240 landscape facade, and pass those dimensions consistently to the HTTP viewport metadata, `window.screen`, and native GeckoView fitting logic. When keys are visible, the game and keypad are laid out as a single stage so the canvas remains large and the keypad sits close to it instead of at the opposite end of a mostly empty screen.
