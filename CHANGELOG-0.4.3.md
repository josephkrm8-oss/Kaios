# Kai Runtime 0.4.3

## Legacy landscape and keypad layout

- Added fixed-canvas detection for landscape legacy games.
- Added `kai_runtime.viewport_width`, `viewport_height`, `viewport_orientation`, and diagnostic `viewport_detection` values.
- Existing installed packages without dimensions are rescanned at launch.
- Legacy viewport metadata is normalized even when the app already contains an incompatible `width=device-width` tag.
- The page runtime now reports configured dimensions through `window.screen`.
- The Android runtime fits portrait and landscape apps with their own aspect ratio.
- Keypad-first apps keep their keypad open after touching the game surface.
- The game and keypad are fitted as a single stage when keys are open, avoiding clipping and the large empty separation.

## Package formats

- Retains the 0.4.2 one-level `application.zip` wrapped packaged-app importer and shared extraction safety budget.
