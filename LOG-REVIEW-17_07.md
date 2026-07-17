# Runtime log review — 17 July 2026

## Observed failure

The Android process stayed alive; the captured log does not show a `FATAL EXCEPTION`, ANR, or process death. The failed workflow is the external X/Twitter OAuth page:

- The installed localhost application navigates to the X OAuth endpoint.
- X dynamic JavaScript bundles from `abs.twimg.com` are rejected by the response Content Security Policy.
- A nested Google identity frame runs `page-runtime.js` and immediately accesses the compatibility IndexedDB database.
- GeckoView later reports internal session-store warnings after the external frames change or close.

## Root cause addressed in 0.4.4

Version 0.4.3 injected the complete KaiOS compatibility runtime into every external document and forced a KaiOS User-Agent for the entire GeckoSession. That included top-level OAuth pages and their nested login/identity frames.

Version 0.4.4:

1. Injects the generic compatibility runtime only into a direct remote iframe embedded by the installed localhost app.
2. Leaves top-level external pages and nested login/OAuth/payment/identity frames untouched.
3. Injects inherited `about:blank`/`about:srcdoc` frames only after native origin trust succeeds.
4. Removes the session-wide KaiOS User-Agent and applies it only while the main tab is running an installed package.
5. Keeps JavaScript-visible KaiOS UA values inside intentionally injected app documents.
6. Opens DeviceStorage and Contacts IndexedDB databases lazily.

## Validation

- JavaScript syntax checks passed for background, content, and page runtime scripts.
- Runtime compatibility, network proxy, legacy viewport, and external-page isolation smoke tests passed.
- Extension JSON and Android manifest XML parsing passed.
- Shell syntax checks passed.
- A complete Android build was not run in this environment because the Gradle wrapper dependency could not be downloaded due unavailable DNS/network access.
