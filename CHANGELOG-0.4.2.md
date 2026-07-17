# Kai Runtime 0.4.2

## Installer

- Added support for exported Firefox OS/KaiOS packaged apps with a nested `application.zip` payload.
- Supports optional outer `manifest.webapp`, `metadata.json`, and `update.webapp` files.
- Prefers the inner payload manifest and falls back to the outer manifest when needed.
- Applies cumulative entry and extracted-byte limits across both ZIP levels.
- Applies traversal and native-binary rejection to nested payload entries.
- Removes wrapper metadata before committing the installed application.
- Marks normalized wrapped packages with `kai_runtime.package_format = "wrapped_application_zip"`.

## Tests and release metadata

- Added package-wrapper tests for inner manifests, outer fallback, and nested traversal rejection.
- Synchronized Android app, WebExtension, injected runtime, smoke test, and documentation versions to 0.4.2.
